"""Calcul des tournées : distance, durée, arrêts, à partir d'un traceur GPS."""

from __future__ import annotations

from dataclasses import asdict, dataclass, field
from datetime import datetime, timedelta
import math
from typing import Any

from .const import MAX_SPEED_KMH, MIN_MOVE_M, STOP_RADIUS_M


def haversine_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    """Distance en mètres entre deux points GPS."""
    r = 6_371_000
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp, dl = p2 - p1, math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(math.sqrt(a))


@dataclass
class Totals:
    """Cumul sur une période (jour, semaine)."""

    distance_m: float = 0.0
    seconds: float = 0.0
    stops: int = 0
    trips: int = 0


@dataclass
class Trip:
    """Une tournée : du départ de la maison au retour."""

    start: str
    end: str | None = None
    distance_m: float = 0.0
    stops: int = 0

    def duration_s(self, now: datetime) -> float:
        start = datetime.fromisoformat(self.start)
        end = datetime.fromisoformat(self.end) if self.end else now
        return max(0.0, (end - start).total_seconds())


@dataclass
class TourState:
    """Tout ce qui est conservé entre deux redémarrages."""

    day: str = ""
    week: str = ""
    today: Totals = field(default_factory=Totals)
    this_week: Totals = field(default_factory=Totals)
    current: Trip | None = None
    last: Trip | None = None
    # Dernière position retenue et début de l'immobilité en cours.
    last_lat: float | None = None
    last_lon: float | None = None
    last_time: str | None = None
    anchor_lat: float | None = None
    anchor_lon: float | None = None
    anchor_time: str | None = None
    stop_counted: bool = False

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> TourState:
        state = cls(**{k: v for k, v in data.items() if k not in ("today", "this_week", "current", "last")})
        state.today = Totals(**data.get("today", {}))
        state.this_week = Totals(**data.get("this_week", {}))
        state.current = Trip(**data["current"]) if data.get("current") else None
        state.last = Trip(**data["last"]) if data.get("last") else None
        return state


class TourTracker:
    """Machine à états d'une tournée (sans dépendance à Home Assistant)."""

    def __init__(self, state: TourState | None = None, stop_minutes: float = 3) -> None:
        self.state = state or TourState()
        self.stop_minutes = stop_minutes

    @property
    def active(self) -> bool:
        return self.state.current is not None

    def roll_periods(self, local_now: datetime) -> None:
        """Remet à zéro le jour / la semaine quand ils changent."""
        day = local_now.date().isoformat()
        iso = local_now.isocalendar()
        week = f"{iso.year}-W{iso.week:02d}"
        if self.state.day != day:
            self.state.day = day
            self.state.today = Totals()
        if self.state.week != week:
            self.state.week = week
            self.state.this_week = Totals()

    def _add(self, distance: float = 0, seconds: float = 0, stops: int = 0, trips: int = 0) -> None:
        for totals in (self.state.today, self.state.this_week):
            totals.distance_m += distance
            totals.seconds += seconds
            totals.stops += stops
            totals.trips += trips

    def update(
        self, now: datetime, at_home: bool, lat: float | None, lon: float | None
    ) -> bool:
        """Nouvelle position du traceur. Renvoie True si quelque chose a changé."""
        s = self.state
        if at_home:
            if s.current is None:
                return False
            # Retour à la maison : fin de tournée.
            self._add(seconds=self._elapsed_since_last(now))
            s.current.end = now.isoformat()
            s.last = s.current
            s.current = None
            self._reset_position(lat, lon, now)
            return True

        changed = False
        if s.current is None:
            s.current = Trip(start=now.isoformat())
            self._add(trips=1)
            self._reset_position(lat, lon, now)
            changed = True
        else:
            self._add(seconds=self._elapsed_since_last(now))
            changed = True

        if lat is None or lon is None:
            s.last_time = now.isoformat()
            return changed

        if s.last_lat is not None and s.last_lon is not None and s.last_time:
            step = haversine_m(s.last_lat, s.last_lon, lat, lon)
            dt = (now - datetime.fromisoformat(s.last_time)).total_seconds()
            speed = step / dt * 3.6 if dt > 0 else 0
            if step >= MIN_MOVE_M:
                # Un saut aberrant (> 120 km/h) déplace le point sans compter de km.
                if speed <= MAX_SPEED_KMH:
                    s.current.distance_m += step
                    self._add(distance=step)
                s.last_lat, s.last_lon = lat, lon
        else:
            s.last_lat, s.last_lon = lat, lon
        s.last_time = now.isoformat()

        # Arrêts : immobile dans un rayon de 60 m pendant `stop_minutes`.
        if s.anchor_lat is None or haversine_m(s.anchor_lat, s.anchor_lon, lat, lon) > STOP_RADIUS_M:
            s.anchor_lat, s.anchor_lon, s.anchor_time = lat, lon, now.isoformat()
            s.stop_counted = False
        elif not s.stop_counted and s.anchor_time and (
            now - datetime.fromisoformat(s.anchor_time)
        ) >= timedelta(minutes=self.stop_minutes):
            s.stop_counted = True
            s.current.stops += 1
            self._add(stops=1)
        return changed

    def tick(self, now: datetime) -> bool:
        """Appelé régulièrement : fait avancer la durée même sans nouvelle position."""
        if self.state.current is None:
            return False
        self._add(seconds=self._elapsed_since_last(now))
        self.state.last_time = now.isoformat()
        return True

    def _elapsed_since_last(self, now: datetime) -> float:
        last = self.state.last_time
        if not last:
            return 0.0
        return max(0.0, (now - datetime.fromisoformat(last)).total_seconds())

    def _reset_position(self, lat: float | None, lon: float | None, now: datetime) -> None:
        s = self.state
        s.last_lat, s.last_lon, s.last_time = lat, lon, now.isoformat()
        s.anchor_lat, s.anchor_lon, s.anchor_time = lat, lon, now.isoformat()
        s.stop_counted = False
