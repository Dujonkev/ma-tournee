"""Calcul des tournées : distance, durée, arrêts, à partir d'un traceur GPS."""

from __future__ import annotations

from dataclasses import asdict, dataclass, field
from datetime import datetime, timedelta
import math
from typing import Any

from .const import (
    ACCURACY_FACTOR,
    KEEP_FIX_MINUTES,
    MAX_SPEED_KMH,
    MIN_MOVE_M,
    STOP_RADIUS_M,
    WAY_HOME_FACTOR,
    WAY_HOME_MARGIN_M,
)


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
    # Trajets maison ↔ travail, comptés à part.
    commute_distance_m: float = 0.0
    commute_seconds: float = 0.0


@dataclass
class Trip:
    """Une tournée : du départ de la maison au retour."""

    start: str
    end: str | None = None
    distance_m: float = 0.0
    stops: int = 0
    # Point de départ, pour reconnaître un simple trajet de retour.
    start_lat: float | None = None
    start_lon: float | None = None
    # Parts of this active trip recorded in the current day/week. These reset
    # with the totals so a later reclassification never subtracts prior periods.
    today_distance_m: float = 0.0
    today_seconds: float = 0.0
    week_distance_m: float = 0.0
    week_seconds: float = 0.0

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
    # « tournee » (parti du travail), « trajet » (parti de la maison) ou None.
    mode: str | None = None
    last_place: str | None = None
    # Dernière position retenue et début de l'immobilité en cours.
    last_lat: float | None = None
    last_lon: float | None = None
    last_time: str | None = None
    # Heure de la dernière position retenue (last_lat/last_lon). Distincte de
    # last_time, que le tic de chaque minute avance pour compter la durée :
    # la vitesse entre deux positions doit se calculer sur le vrai écart.
    last_fix_time: str | None = None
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
        if state.current is not None and state.mode is None:
            state.mode = "tournee"  # historique d'avant la v1.1
        return state


HOME = "home"
WORK = "work"
AWAY = "away"
MODE_TOUR = "tournee"
MODE_COMMUTE = "trajet"


class TourTracker:
    """Machine à états des tournées (sans dépendance à Home Assistant).

    Avec un lieu de travail : une tournée part du travail et y revient ;
    les trajets qui partent de la maison sont des trajets domicile-travail,
    comptés à part. Sans lieu de travail : tout départ de la maison est une
    tournée.
    """

    def __init__(
        self, state: TourState | None = None, stop_minutes: float = 3, has_work: bool = False
    ) -> None:
        self.state = state or TourState()
        self.stop_minutes = stop_minutes
        self.has_work = has_work

    @property
    def active(self) -> bool:
        return self.state.mode == MODE_TOUR

    @property
    def commuting(self) -> bool:
        return self.state.mode == MODE_COMMUTE

    def roll_periods(self, local_now: datetime) -> None:
        """Remet à zéro le jour / la semaine quand ils changent."""
        day = local_now.date().isoformat()
        iso = local_now.isocalendar()
        week = f"{iso.year}-W{iso.week:02d}"
        if self.state.day != day:
            self.state.day = day
            self.state.today = Totals()
            if self.state.current is not None:
                self.state.current.today_distance_m = 0.0
                self.state.current.today_seconds = 0.0
        if self.state.week != week:
            self.state.week = week
            self.state.this_week = Totals()
            if self.state.current is not None:
                self.state.current.week_distance_m = 0.0
                self.state.current.week_seconds = 0.0

    def _add(self, **values: float) -> None:
        for totals in (self.state.today, self.state.this_week):
            for key, value in values.items():
                setattr(totals, key, getattr(totals, key) + value)

    def _add_time(self, seconds: float) -> None:
        if self.state.mode == MODE_TOUR:
            self._add(seconds=seconds)
            if self.state.current is not None:
                self.state.current.today_seconds += seconds
                self.state.current.week_seconds += seconds
        elif self.state.mode == MODE_COMMUTE:
            self._add(commute_seconds=seconds)

    def _add_distance(self, meters: float) -> None:
        if self.state.mode == MODE_TOUR:
            if self.state.current is not None:
                self.state.current.distance_m += meters
                self.state.current.today_distance_m += meters
                self.state.current.week_distance_m += meters
            self._add(distance_m=meters)
        elif self.state.mode == MODE_COMMUTE:
            self._add(commute_distance_m=meters)

    def _reclassify_tour_as_commute(self, trip: Trip) -> None:
        """Move only this period's portion; earlier totals have already rolled over."""
        today = self.state.today
        this_week = self.state.this_week
        today.distance_m = max(0.0, today.distance_m - trip.today_distance_m)
        today.seconds = max(0.0, today.seconds - trip.today_seconds)
        today.commute_distance_m += trip.today_distance_m
        today.commute_seconds += trip.today_seconds
        this_week.distance_m = max(0.0, this_week.distance_m - trip.week_distance_m)
        this_week.seconds = max(0.0, this_week.seconds - trip.week_seconds)
        this_week.commute_distance_m += trip.week_distance_m
        this_week.commute_seconds += trip.week_seconds

        started = datetime.fromisoformat(trip.start)
        started_iso = started.isocalendar()
        started_week = f"{started_iso.year}-W{started_iso.week:02d}"
        if started.date().isoformat() == self.state.day:
            today.trips = max(0, today.trips - 1)
        if started_week == self.state.week:
            this_week.trips = max(0, this_week.trips - 1)

    def update(
        self,
        now: datetime,
        place: str,
        lat: float | None,
        lon: float | None,
        accuracy: float | None = None,
        max_accuracy: float | None = None,
    ) -> bool:
        """Nouvelle position. ``place`` : "home", "work" ou "away".

        Une position moins précise que ``max_accuracy`` est ignorée pour les km,
        sauf si le déplacement depuis la dernière position est au moins
        ``ACCURACY_FACTOR`` fois plus grand que l'imprécision : l'erreur relative
        reste alors faible (traceurs peu précis qui remontent peu de positions).

        Renvoie True si quelque chose a changé.
        """
        s = self.state
        if (
            lat is not None
            and lon is not None
            and accuracy is not None
            and max_accuracy is not None
            and accuracy > max_accuracy
        ):
            far_enough = (
                s.last_lat is not None
                and s.last_lon is not None
                and haversine_m(s.last_lat, s.last_lon, lat, lon) >= ACCURACY_FACTOR * accuracy
            )
            if not far_enough:
                lat = lon = None
            imprecise = True
        else:
            imprecise = False
        if place in (HOME, WORK):
            changed = s.mode is not None or s.last_place != place
            if s.mode is not None:
                self._add_last_leg(now, lat, lon)
                self._add_time(self._elapsed_since_last(now))
                if s.mode == MODE_TOUR and s.current is not None:
                    s.current.end = now.isoformat()
                    if self.has_work and place == HOME and self._looks_like_way_home(s.current, lat, lon):
                        # Parti du travail, rentré à la maison sans livraison :
                        # c'était le trajet du retour, pas une tournée. Ne déplacer
                        # que la partie encore présente dans les compteurs actuels.
                        self._reclassify_tour_as_commute(s.current)
                    else:
                        s.last = s.current
                    s.current = None
                s.mode = None
            s.last_place = place
            self._reset_position(lat, lon, now)
            return changed

        if s.mode is None:
            from_work = s.last_place == WORK
            # Dernière position connue à la maison / au travail : le premier
            # tronçon jusqu'ici fait partie du trajet (traceurs peu fréquents).
            origin = (
                (s.last_lat, s.last_lon, s.last_fix_time) if self._recent_fix(now) else None
            )
            s.mode = MODE_TOUR if (from_work or not self.has_work) else MODE_COMMUTE
            if s.mode == MODE_TOUR:
                start_lat, start_lon = (origin[0], origin[1]) if origin else (lat, lon)
                s.current = Trip(start=now.isoformat(), start_lat=start_lat, start_lon=start_lon)
                self._add(trips=1)
            self._reset_position(lat, lon, now)
            if origin is not None and lat is not None and lon is not None:
                step = haversine_m(origin[0], origin[1], lat, lon)
                dt = (now - datetime.fromisoformat(origin[2])).total_seconds()
                if step >= MIN_MOVE_M and dt > 0 and step / dt * 3.6 <= MAX_SPEED_KMH:
                    self._add_distance(step)
            changed = True
        else:
            self._add_time(self._elapsed_since_last(now))
            changed = True

        if lat is None or lon is None:
            s.last_time = now.isoformat()
            return changed

        fix_time = s.last_fix_time or s.last_time
        if s.last_lat is not None and s.last_lon is not None and fix_time:
            step = haversine_m(s.last_lat, s.last_lon, lat, lon)
            dt = (now - datetime.fromisoformat(fix_time)).total_seconds()
            speed = step / dt * 3.6 if dt > 0 else 0
            if step >= MIN_MOVE_M and imprecise and speed > MAX_SPEED_KMH:
                pass  # position imprécise et invraisemblable : ignorée entièrement
            elif step >= MIN_MOVE_M:
                # Un saut aberrant (> 120 km/h) déplace le point sans compter de km.
                if speed <= MAX_SPEED_KMH:
                    self._add_distance(step)
                s.last_lat, s.last_lon = lat, lon
                s.last_fix_time = now.isoformat()
        else:
            s.last_lat, s.last_lon = lat, lon
            s.last_fix_time = now.isoformat()
        s.last_time = now.isoformat()

        # Arrêts (livraisons) : seulement en tournée.
        if s.mode != MODE_TOUR:
            return changed
        if s.anchor_lat is None or haversine_m(s.anchor_lat, s.anchor_lon, lat, lon) > STOP_RADIUS_M:
            s.anchor_lat, s.anchor_lon, s.anchor_time = lat, lon, now.isoformat()
            s.stop_counted = False
        elif not s.stop_counted and s.anchor_time and (
            now - datetime.fromisoformat(s.anchor_time)
        ) >= timedelta(minutes=self.stop_minutes):
            s.stop_counted = True
            if s.current is not None:
                s.current.stops += 1
            self._add(stops=1)
        return changed

    @staticmethod
    def _looks_like_way_home(trip: Trip, lat: float | None, lon: float | None) -> bool:
        """Parti du travail et rentré à la maison : simple retour ou vraie tournée ?

        Un retour n'a pas d'arrêt et ne fait pas beaucoup plus de chemin que la
        ligne droite travail → maison. Avec un traceur qui remonte peu de
        positions, les arrêts de livraison passent souvent inaperçus : la
        distance parcourue départage alors les deux cas.
        """
        if trip.stops > 0:
            return False
        if None in (trip.start_lat, trip.start_lon, lat, lon):
            return True  # pas de position : on garde l'ancienne règle
        direct = haversine_m(trip.start_lat, trip.start_lon, lat, lon)
        return trip.distance_m <= WAY_HOME_FACTOR * direct + WAY_HOME_MARGIN_M

    def _add_last_leg(self, now: datetime, lat: float | None, lon: float | None) -> None:
        """Dernier bout de chemin jusqu'à l'arrivée (maison / travail)."""
        s = self.state
        fix_time = s.last_fix_time or s.last_time
        if None in (lat, lon, s.last_lat, s.last_lon) or not fix_time:
            return
        step = haversine_m(s.last_lat, s.last_lon, lat, lon)
        dt = (now - datetime.fromisoformat(fix_time)).total_seconds()
        if step >= MIN_MOVE_M and dt > 0 and step / dt * 3.6 <= MAX_SPEED_KMH:
            self._add_distance(step)

    def tick(self, now: datetime) -> bool:
        """Appelé régulièrement : fait avancer la durée même sans nouvelle position."""
        if self.state.mode is None:
            return False
        self._add_time(self._elapsed_since_last(now))
        self.state.last_time = now.isoformat()
        return True

    def _recent_fix(self, now: datetime) -> bool:
        s = self.state
        if s.last_lat is None or s.last_lon is None or not s.last_fix_time:
            return False
        age = now - datetime.fromisoformat(s.last_fix_time)
        return age <= timedelta(minutes=KEEP_FIX_MINUTES)

    def _elapsed_since_last(self, now: datetime) -> float:
        last = self.state.last_time
        if not last:
            return 0.0
        return max(0.0, (now - datetime.fromisoformat(last)).total_seconds())

    def _reset_position(self, lat: float | None, lon: float | None, now: datetime) -> None:
        s = self.state
        if (lat is None or lon is None) and self._recent_fix(now):
            # Position inutilisable (imprécise) : on garde la dernière bonne, si
            # elle est récente, comme point de départ de la suite.
            lat, lon = s.last_lat, s.last_lon
            fix_time = s.last_fix_time
        else:
            fix_time = now.isoformat() if lat is not None and lon is not None else None
        s.last_lat, s.last_lon, s.last_time = lat, lon, now.isoformat()
        s.last_fix_time = fix_time
        s.anchor_lat, s.anchor_lon, s.anchor_time = lat, lon, now.isoformat()
        s.stop_counted = False
