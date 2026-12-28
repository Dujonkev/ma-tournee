"""Calcul des tournées : distance, durée, arrêts, à partir d'un traceur GPS."""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import asdict, dataclass, field
from datetime import datetime, timedelta, tzinfo
import math
from typing import Any
from xml.sax.saxutils import escape as xml_escape

from .const import (
    ACCURACY_FACTOR,
    DEPARTURE_STOP_MAX_SPEED_KMH,
    EVENT_STOP_DETECTED,
    EVENT_TOUR_ENDED,
    EVENT_TOUR_STARTED,
    KEEP_FIX_MINUTES,
    MAX_HISTORY,
    MAX_SPEED_KMH,
    MAX_TRACK_POINTS,
    MIN_MOVE_M,
    STOP_RADIUS_M,
    TRACK_MIN_MOVE_M,
    WAY_HOME_FACTOR,
    WAY_HOME_MARGIN_M,
)


class TourError(Exception):
    """Erreur métier traduisible côté service Home Assistant."""

    def __init__(self, key: str) -> None:
        super().__init__(key)
        self.key = key


def haversine_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    """Distance en mètres entre deux points GPS."""
    r = 6_371_000
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp, dl = p2 - p1, math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(math.sqrt(a))


def _as_amount(value: Any) -> float:
    """Montant d'un pourboire (0 si absent ou illisible)."""
    try:
        return max(0.0, float(value or 0))
    except (TypeError, ValueError):
        return 0.0


@dataclass
class Totals:
    """Cumul sur une période (jour, semaine, mois)."""

    distance_m: float = 0.0
    seconds: float = 0.0
    stops: int = 0
    trips: int = 0
    # Trajets maison ↔ travail, comptés à part.
    commute_distance_m: float = 0.0
    commute_seconds: float = 0.0
    # Pourboires saisis avec les arrêts (appli Android ou ma_tournee.add_stop).
    tips: float = 0.0

    @classmethod
    def from_dict(cls, data: Any) -> Totals:
        """Construit un Totals en ignorant les clés inconnues."""
        if not isinstance(data, dict):
            return cls()
        known = cls.__dataclass_fields__
        return cls(**{k: v for k, v in data.items() if k in known})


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
    # Parts of this active trip recorded in the current day/week/month. These reset
    # with the totals so a later reclassification never subtracts prior periods.
    today_distance_m: float = 0.0
    today_seconds: float = 0.0
    week_distance_m: float = 0.0
    week_seconds: float = 0.0
    month_distance_m: float = 0.0
    month_seconds: float = 0.0
    # Tournée démarrée à la main (appli, action) plutôt que par le GPS.
    manual: bool = False
    # Deux-roues utilisé, s'il a été choisi.
    vehicle: str | None = None
    # Arrêts saisis à la main : heure, position et infos (note, pourboire…).
    deliveries: list[dict[str, Any]] = field(default_factory=list)
    # Trace GPS simplifiée [[lat, lon], …] pour la carte et l'export GPX.
    track: list[list[float]] = field(default_factory=list)

    def duration_s(self, now: datetime) -> float:
        start = datetime.fromisoformat(self.start)
        end = datetime.fromisoformat(self.end) if self.end else now
        return max(0.0, (end - start).total_seconds())

    @classmethod
    def from_dict(cls, data: Any) -> Trip:
        """Construit un Trip en ignorant les clés inconnues."""
        if not isinstance(data, dict) or not data.get("start"):
            raise ValueError("Invalid trip payload")
        known = cls.__dataclass_fields__
        filtered = {k: v for k, v in data.items() if k in known}
        raw_deliveries = filtered.get("deliveries")
        if raw_deliveries is not None:
            filtered["deliveries"] = [
                dict(item) for item in raw_deliveries if isinstance(item, dict)
            ]
        raw_track = filtered.get("track")
        if raw_track is not None:
            filtered["track"] = [
                [float(pt[0]), float(pt[1])]
                for pt in raw_track
                if isinstance(pt, (list, tuple)) and len(pt) >= 2
            ]
        return cls(**filtered)


def trip_to_gpx(trip: Trip, name: str = "Ma tournée") -> str:
    """Exporte une tournée (trace GPS + arrêts) au format GPX 1.1."""
    title = xml_escape(f"{name} - {trip.start[:10]}")
    lines = [
        '<?xml version="1.0" encoding="UTF-8"?>',
        '<gpx version="1.1" creator="Ma tournee (Home Assistant)" '
        'xmlns="http://www.topografix.com/GPX/1/1">',
        "  <metadata>",
        f"    <name>{title}</name>",
        f"    <time>{xml_escape(trip.start)}</time>",
        "  </metadata>",
    ]
    for idx, stop in enumerate(trip.deliveries, start=1):
        lat = stop.get("latitude")
        lon = stop.get("longitude")
        if lat is None or lon is None:
            continue
        label = stop.get("name") or stop.get("kind") or f"Stop {idx}"
        desc_parts = []
        if stop.get("kind"):
            desc_parts.append(str(stop["kind"]))
        if stop.get("note"):
            desc_parts.append(str(stop["note"]))
        tip = _as_amount(stop.get("tip"))
        if tip > 0:
            desc_parts.append(f"Tip: {tip:.2f}")
        lines.append(f'  <wpt lat="{float(lat):.6f}" lon="{float(lon):.6f}">')
        lines.append(f"    <name>{xml_escape(str(label))}</name>")
        if desc_parts:
            lines.append(f"    <desc>{xml_escape(' | '.join(desc_parts))}</desc>")
        if stop.get("time"):
            lines.append(f"    <time>{xml_escape(str(stop['time']))}</time>")
        lines.append("  </wpt>")

    points: list[list[float]] = list(trip.track)
    if not points:
        if trip.start_lat is not None and trip.start_lon is not None:
            points.append([trip.start_lat, trip.start_lon])
        for stop in trip.deliveries:
            if stop.get("latitude") is not None and stop.get("longitude") is not None:
                points.append([float(stop["latitude"]), float(stop["longitude"])])

    lines.append("  <trk>")
    lines.append(f"    <name>{title}</name>")
    lines.append("    <trkseg>")
    for pt in points:
        lines.append(f'      <trkpt lat="{pt[0]:.6f}" lon="{pt[1]:.6f}" />')
    lines.append("    </trkseg>")
    lines.append("  </trk>")
    lines.append("</gpx>")
    return "\n".join(lines) + "\n"


@dataclass
class TourState:
    """Tout ce qui est conservé entre deux redémarrages."""

    day: str = ""
    week: str = ""
    month: str = ""
    today: Totals = field(default_factory=Totals)
    this_week: Totals = field(default_factory=Totals)
    this_month: Totals = field(default_factory=Totals)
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
    # L'arrêt compté à l'ancre vient du GPS et n'a pas encore été saisi à la main.
    auto_stop_open: bool = False
    # Tournée en cours lancée à la main : seule une fin manuelle la termine.
    manual_tour: bool = False
    # Fin manuelle loin de la maison / du travail : pas de redémarrage
    # automatique avant d'y être repassé.
    hold_auto: bool = False
    # Détection automatique des arrêts GPS (peut être coupée depuis l'appli).
    auto_stops: bool = True
    # Tournées terminées, la plus ancienne d'abord (bornées à MAX_HISTORY).
    history: list[dict[str, Any]] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> TourState:
        if not isinstance(data, dict):
            raise ValueError("Invalid state payload")
        known = set(cls.__dataclass_fields__)
        nested = {"today", "this_week", "this_month", "current", "last", "history"}
        state = cls(**{k: v for k, v in data.items() if k in known and k not in nested})
        state.today = Totals.from_dict(data.get("today"))
        state.this_week = Totals.from_dict(data.get("this_week"))
        state.this_month = Totals.from_dict(data.get("this_month"))
        state.current = Trip.from_dict(data["current"]) if data.get("current") else None
        state.last = Trip.from_dict(data["last"]) if data.get("last") else None
        raw_history = data.get("history")
        if isinstance(raw_history, list):
            history: list[dict[str, Any]] = []
            for item in raw_history:
                if isinstance(item, dict) and item.get("start"):
                    history.append(item)
            state.history = history[-MAX_HISTORY:]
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
        self,
        state: TourState | None = None,
        stop_minutes: float = 3,
        has_work: bool = False,
        on_event: Callable[[str, dict[str, Any]], None] | None = None,
        on_distance: Callable[[float], None] | None = None,
        vehicle: str | None = None,
    ) -> None:
        self.state = state or TourState()
        self.stop_minutes = stop_minutes
        self.has_work = has_work
        self._on_event = on_event
        self._on_distance = on_distance
        self.vehicle = vehicle
        # Fuseau local, donné par roll_periods : les heures stockées sont en UTC.
        self._tz: tzinfo | None = None

    def _emit(self, event_type: str, data: dict[str, Any]) -> None:
        if self._on_event is not None:
            self._on_event(event_type, data)

    @property
    def active(self) -> bool:
        return self.state.mode == MODE_TOUR

    @property
    def commuting(self) -> bool:
        return self.state.mode == MODE_COMMUTE

    def roll_periods(self, local_now: datetime) -> None:
        """Remet à zéro le jour / la semaine / le mois quand ils changent."""
        self._tz = local_now.tzinfo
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
        month = day[:7]
        if not self.state.month:
            # Mise à jour depuis une version sans totaux mensuels.
            self.state.month = month
            self._seed_month(local_now)
        elif self.state.month != month:
            self.state.month = month
            self.state.this_month = Totals()
            if self.state.current is not None:
                self.state.current.month_distance_m = 0.0
                self.state.current.month_seconds = 0.0

    def _local(self, value: str) -> datetime:
        """Date enregistrée (UTC) ramenée à l'heure locale, celle des périodes."""
        moment = datetime.fromisoformat(value)
        return moment.astimezone(self._tz) if self._tz and moment.tzinfo else moment

    def _seed_month(self, local_now: datetime) -> None:
        """Reconstitue le mois en cours avec l'historique des tournées."""
        totals = Totals()
        trips: list[Trip] = []
        for raw in self.state.history:
            try:
                trips.append(Trip.from_dict(raw))
            except (TypeError, ValueError):
                continue
        current = self.state.current
        if current is not None:
            trips.append(current)
        for trip in trips:
            if self._local(trip.start).date().isoformat()[:7] != self.state.month:
                continue
            seconds = trip.duration_s(local_now)
            if trip is current:
                if self.state.last_time:
                    # Le temps écoulé depuis last_time sera ajouté par le prochain tic.
                    seconds = trip.duration_s(datetime.fromisoformat(self.state.last_time))
                trip.month_distance_m, trip.month_seconds = trip.distance_m, seconds
            totals.distance_m += trip.distance_m
            totals.seconds += seconds
            totals.stops += trip.stops
            totals.trips += 1
            totals.tips += sum(_as_amount(d.get("tip")) for d in trip.deliveries)
        self.state.this_month = totals

    def _add(self, **values: float) -> None:
        for totals in (self.state.today, self.state.this_week, self.state.this_month):
            for key, value in values.items():
                setattr(totals, key, getattr(totals, key) + value)

    def _add_time(self, seconds: float) -> None:
        if self.state.mode == MODE_TOUR:
            self._add(seconds=seconds)
            if self.state.current is not None:
                self.state.current.today_seconds += seconds
                self.state.current.week_seconds += seconds
                self.state.current.month_seconds += seconds
        elif self.state.mode == MODE_COMMUTE:
            self._add(commute_seconds=seconds)

    def _add_distance(self, meters: float) -> None:
        if self.state.mode is not None and self._on_distance is not None:
            self._on_distance(meters)
        if self.state.mode == MODE_TOUR:
            if self.state.current is not None:
                self.state.current.distance_m += meters
                self.state.current.today_distance_m += meters
                self.state.current.week_distance_m += meters
                self.state.current.month_distance_m += meters
            self._add(distance_m=meters)
        elif self.state.mode == MODE_COMMUTE:
            self._add(commute_distance_m=meters)

    def _record_track_point(self, lat: float | None, lon: float | None) -> None:
        """Enregistre un point GPS dans la trace de la tournée en cours."""
        s = self.state
        if s.mode != MODE_TOUR or s.current is None or lat is None or lon is None:
            return
        pt = [round(lat, 6), round(lon, 6)]
        track = s.current.track
        if not track or haversine_m(track[-1][0], track[-1][1], lat, lon) >= TRACK_MIN_MOVE_M:
            track.append(pt)
            if len(track) > MAX_TRACK_POINTS:
                # Garde le début, la fin et 1 point sur 2 à l'intérieur.
                s.current.track = [track[0], *track[1:-1:2], track[-1]]

    def _check_anchor_stop(self, now: datetime) -> bool:
        """Enregistre un arrêt automatique si le traceur est immobile assez longtemps."""
        s = self.state
        if self.stop_minutes <= 0 or not s.auto_stops:
            return False
        if (
            s.mode == MODE_TOUR
            and not s.stop_counted
            and s.anchor_lat is not None
            and s.anchor_lon is not None
            and s.anchor_time
            and (now - datetime.fromisoformat(s.anchor_time))
            >= timedelta(minutes=self.stop_minutes)
        ):
            s.stop_counted = True
            s.auto_stop_open = True
            if s.current is not None:
                s.current.stops += 1
            self._add(stops=1)
            self._emit(
                EVENT_STOP_DETECTED,
                {
                    "manual": False,
                    "latitude": s.anchor_lat,
                    "longitude": s.anchor_lon,
                },
            )
            return True
        return False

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

        this_month = self.state.this_month
        this_month.distance_m = max(0.0, this_month.distance_m - trip.month_distance_m)
        this_month.seconds = max(0.0, this_month.seconds - trip.month_seconds)
        this_month.commute_distance_m += trip.month_distance_m
        this_month.commute_seconds += trip.month_seconds

        # Les périodes sont en heure locale : comparer le départ en heure locale
        # aussi, sinon un retour juste après minuit laisse une tournée en trop.
        started = self._local(trip.start)
        started_iso = started.isocalendar()
        started_week = f"{started_iso.year}-W{started_iso.week:02d}"
        if started.date().isoformat() == self.state.day:
            today.trips = max(0, today.trips - 1)
        if started_week == self.state.week:
            this_week.trips = max(0, this_week.trips - 1)
        if started.date().isoformat()[:7] == self.state.month:
            this_month.trips = max(0, this_month.trips - 1)

    def _period_keys(self, iso_ts: str) -> tuple[str, str, str]:
        dt = self._local(iso_ts)
        day = dt.date().isoformat()
        iso = dt.isocalendar()
        week = f"{iso.year}-W{iso.week:02d}"
        month = day[:7]
        return day, week, month

    def _adjust_period_totals(self, trip_start: str, **deltas: float) -> None:
        """Ajuste les totaux des périodes contenant ``trip_start``."""
        day, week, month = self._period_keys(trip_start)
        targets = (
            (day == self.state.day, self.state.today),
            (week == self.state.week, self.state.this_week),
            (month == self.state.month, self.state.this_month),
        )
        for matches, totals in targets:
            if not matches:
                continue
            for key, delta in deltas.items():
                current = getattr(totals, key)
                updated = current + delta
                if isinstance(current, int):
                    setattr(totals, key, max(0, int(round(updated))))
                else:
                    setattr(totals, key, max(0.0, float(updated)))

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
        if s.manual_tour and place in (HOME, WORK):
            # Tournée lancée à la main : passer au travail ou à la maison ne la
            # termine pas, seule la fin manuelle le fait. Les km continuent.
            place = AWAY
        if s.hold_auto:
            if place in (HOME, WORK):
                s.hold_auto = False
            elif s.mode is None:
                # Après une fin manuelle : on suit la position sans rouvrir de tournée.
                s.last_place = AWAY
                if lat is not None and lon is not None:
                    s.last_lat, s.last_lon = lat, lon
                    s.last_fix_time = now.isoformat()
                s.last_time = now.isoformat()
                return False
        if place in (HOME, WORK):
            changed = s.mode is not None or s.last_place != place
            if s.mode is not None:
                self._add_last_leg(now, lat, lon)
                self._add_time(self._elapsed_since_last(now))
                if s.mode == MODE_TOUR and s.current is not None:
                    s.current.end = now.isoformat()
                    if (
                        self.has_work
                        and place == HOME
                        and self._looks_like_way_home(s.current, lat, lon)
                    ):
                        # Parti du travail, rentré à la maison sans livraison :
                        # c'était le trajet du retour, pas une tournée. Ne déplacer
                        # que la partie encore présente dans les compteurs actuels.
                        self._reclassify_tour_as_commute(s.current)
                    else:
                        ended_trip = s.current
                        self._archive(ended_trip)
                        self._emit_tour_ended(ended_trip, now)
                    s.current = None
                s.mode = None
            s.last_place = place
            self._reset_position(lat, lon, now)
            return changed

        if s.mode is None:
            from_work = s.last_place == WORK
            # Dernière position connue à la maison / au travail : le premier
            # tronçon jusqu'ici fait partie du trajet (traceurs peu fréquents).
            origin = (s.last_lat, s.last_lon, s.last_fix_time) if self._recent_fix(now) else None
            s.mode = MODE_TOUR if (from_work or not self.has_work) else MODE_COMMUTE
            if s.mode == MODE_TOUR:
                start_lat, start_lon = (origin[0], origin[1]) if origin else (lat, lon)
                s.current = Trip(
                    start=now.isoformat(),
                    start_lat=start_lat,
                    start_lon=start_lon,
                    vehicle=self.vehicle,
                )
                self._add(trips=1)
                self._record_track_point(start_lat, start_lon)
                self._emit(EVENT_TOUR_STARTED, {"manual": False, "start": s.current.start})
            self._reset_position(lat, lon, now)
            if origin is not None and lat is not None and lon is not None:
                step = haversine_m(origin[0], origin[1], lat, lon)
                dt = (now - datetime.fromisoformat(origin[2])).total_seconds()
                if step >= MIN_MOVE_M and dt > 0 and step / dt * 3.6 <= MAX_SPEED_KMH:
                    self._add_distance(step)
            self._record_track_point(lat, lon)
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
                    self._record_track_point(lat, lon)
                s.last_lat, s.last_lon = lat, lon
                s.last_fix_time = now.isoformat()
        else:
            s.last_lat, s.last_lon = lat, lon
            s.last_fix_time = now.isoformat()
            self._record_track_point(lat, lon)
        s.last_time = now.isoformat()

        # Arrêts (livraisons) : seulement en tournée.
        if s.mode != MODE_TOUR:
            return changed
        if s.anchor_lat is None or s.anchor_lon is None:
            s.anchor_lat, s.anchor_lon, s.anchor_time = lat, lon, now.isoformat()
            s.stop_counted = False
            s.auto_stop_open = False
        else:
            dist = haversine_m(s.anchor_lat, s.anchor_lon, lat, lon)
            if dist > STOP_RADIUS_M:
                # Avant de réinitialiser l'ancre au départ, compter un arrêt si le
                # traceur était immobile assez longtemps sans qu'un tic ne l'ait vu.
                if (
                    self.stop_minutes > 0
                    and s.auto_stops
                    and not s.stop_counted
                    and s.anchor_time
                ):
                    anchor_dt = (now - datetime.fromisoformat(s.anchor_time)).total_seconds()
                    if (
                        anchor_dt >= self.stop_minutes * 60
                        and (dist / anchor_dt * 3.6) < DEPARTURE_STOP_MAX_SPEED_KMH
                    ):
                        self._check_anchor_stop(now)
                s.anchor_lat, s.anchor_lon, s.anchor_time = lat, lon, now.isoformat()
                s.stop_counted = False
                s.auto_stop_open = False
            else:
                self._check_anchor_stop(now)
        return changed

    # ------------------------------------------------------------ commandes

    def _emit_tour_ended(self, trip: Trip, now: datetime) -> None:
        self._emit(
            EVENT_TOUR_ENDED,
            {
                "manual": trip.manual,
                "start": trip.start,
                "end": trip.end,
                "distance_km": round(trip.distance_m / 1000, 2),
                "duration_min": round(trip.duration_s(now) / 60, 1),
                "stops": trip.stops,
                "tips": round(sum(_as_amount(d.get("tip")) for d in trip.deliveries), 2),
            },
        )

    def _archive(self, trip: Trip) -> None:
        """Range une tournée terminée : dernière tournée + historique."""
        self.state.last = trip
        self.state.history.append(asdict(trip))
        if len(self.state.history) > MAX_HISTORY:
            del self.state.history[: len(self.state.history) - MAX_HISTORY]

    def set_auto_stops(self, enabled: bool) -> bool:
        """Active ou désactive la détection automatique des arrêts GPS."""
        s = self.state
        s.auto_stops = bool(enabled)
        if not s.auto_stops:
            s.stop_counted = False
        else:
            s.anchor_lat = s.anchor_lon = s.anchor_time = None
            s.stop_counted = False
        return s.auto_stops and self.stop_minutes > 0

    def start_manual(
        self, now: datetime, lat: float | None = None, lon: float | None = None
    ) -> bool:
        """Démarre une tournée à la main. Renvoie False si une tournée est déjà en cours."""
        s = self.state
        s.hold_auto = False
        if s.mode == MODE_TOUR and s.current is not None:
            if not s.manual_tour:
                # Tournée détectée par le GPS : elle devient manuelle (fin manuelle).
                s.manual_tour = True
                s.current.manual = True
                return True
            return False
        if s.mode is not None:
            # Un trajet maison → travail était en cours : on le clôt (durée comptée).
            self._add_time(self._elapsed_since_last(now))
        if lat is None or lon is None:
            if self._recent_fix(now):
                lat, lon = s.last_lat, s.last_lon
        s.mode = MODE_TOUR
        s.manual_tour = True
        s.current = Trip(
            start=now.isoformat(),
            start_lat=lat,
            start_lon=lon,
            manual=True,
            vehicle=self.vehicle,
        )
        self._add(trips=1)
        self._reset_position(lat, lon, now)
        # Attendre au point de départ n'est pas une livraison.
        s.stop_counted = True
        self._record_track_point(lat, lon)
        self._emit(EVENT_TOUR_STARTED, {"manual": True, "start": s.current.start})
        return True

    def end_manual(
        self,
        now: datetime,
        place: str | None = None,
        lat: float | None = None,
        lon: float | None = None,
    ) -> Trip | None:
        """Termine la tournée en cours. Renvoie la tournée terminée, ou None.

        ``place`` : où est le traceur maintenant ("home", "work", "away" ou None).
        Hors de la maison et du travail, le GPS ne relance pas de tournée avant
        d'y être repassé.
        """
        s = self.state
        if s.mode != MODE_TOUR or s.current is None:
            return None
        self._add_last_leg(now, lat, lon)
        self._add_time(self._elapsed_since_last(now))
        trip = s.current
        trip.end = now.isoformat()
        self._archive(trip)
        self._emit_tour_ended(trip, now)
        s.current = None
        s.mode = None
        s.manual_tour = False
        s.hold_auto = place not in (HOME, WORK)
        if place in (HOME, WORK):
            s.last_place = place
        s.last_time = now.isoformat()
        s.stop_counted = False
        s.auto_stop_open = False
        return trip

    def add_delivery(
        self,
        now: datetime,
        lat: float | None,
        lon: float | None,
        *,
        accuracy: float | None = None,
        name: str | None = None,
        note: str | None = None,
        tip: float | None = None,
        kind: str | None = None,
    ) -> dict[str, Any]:
        """Ajoute un arrêt saisi à la main (démarre une tournée si besoin)."""
        s = self.state
        if s.mode != MODE_TOUR or s.current is None:
            self.start_manual(now, lat, lon)
        stop: dict[str, Any] = {"time": now.isoformat(), "latitude": lat, "longitude": lon}
        for key, value in (
            ("accuracy", accuracy),
            ("name", name),
            ("note", note),
            ("tip", tip),
            ("kind", kind),
        ):
            if value not in (None, ""):
                stop[key] = value
        assert s.current is not None
        s.current.deliveries.append(stop)
        # Le GPS a peut-être déjà compté cet arrêt : on le complète sans le recompter.
        already_counted = s.auto_stop_open and (
            None in (lat, lon, s.anchor_lat, s.anchor_lon)
            or haversine_m(s.anchor_lat, s.anchor_lon, lat, lon) <= STOP_RADIUS_M
        )
        s.auto_stop_open = False
        new_stops = 0 if already_counted else 1
        s.current.stops += new_stops
        self._add(stops=new_stops, tips=_as_amount(tip))
        self._record_track_point(lat, lon)
        if lat is not None and lon is not None:
            # Le GPS ne recomptera pas cet arrêt s'il reste au même endroit.
            s.anchor_lat, s.anchor_lon, s.anchor_time = lat, lon, now.isoformat()
            s.stop_counted = True
        self._emit(
            EVENT_STOP_DETECTED,
            {
                "manual": True,
                "latitude": lat,
                "longitude": lon,
                "kind": kind,
                "name": name,
                "tip": _as_amount(tip),
            },
        )
        return stop

    def _resolve_trip_for_edit(self, tour_index: int | None) -> tuple[Trip, int | None]:
        """Retourne ``(trip, raw_history_index)`` pour modification.

        ``tour_index=None`` vise la tournée en cours ; ``tour_index >= 0`` vise
        l'historique du plus récent (0) au plus ancien.
        """
        s = self.state
        if tour_index is None:
            if s.current is None:
                raise TourError("no_active_tour")
            return s.current, None
        if tour_index < 0 or tour_index >= len(s.history):
            raise TourError("no_tour_found")
        raw_idx = len(s.history) - 1 - tour_index
        return Trip.from_dict(s.history[raw_idx]), raw_idx

    def _sync_history_trip(self, trip: Trip, raw_idx: int | None) -> None:
        if raw_idx is None:
            return
        self.state.history[raw_idx] = asdict(trip)
        if raw_idx == len(self.state.history) - 1:
            self.state.last = trip

    def edit_stop(
        self,
        stop_index: int,
        *,
        tour_index: int | None = None,
        name: str | None = None,
        note: str | None = None,
        tip: float | None = None,
        kind: str | None = None,
    ) -> dict[str, Any]:
        """Modifie un arrêt existant et ajuste les totaux de pourboires."""
        trip, raw_idx = self._resolve_trip_for_edit(tour_index)
        if stop_index < 0 or stop_index >= len(trip.deliveries):
            raise TourError("stop_not_found")
        stop = trip.deliveries[stop_index]
        for key, value in (("name", name), ("note", note), ("kind", kind)):
            if value is not None:
                if value == "":
                    stop.pop(key, None)
                else:
                    stop[key] = value
        if tip is not None:
            old_tip = _as_amount(stop.get("tip"))
            new_tip = _as_amount(tip)
            if new_tip > 0:
                stop["tip"] = round(new_tip, 2)
            else:
                stop.pop("tip", None)
            delta = new_tip - old_tip
            if delta != 0:
                self._adjust_period_totals(trip.start, tips=delta)
        self._sync_history_trip(trip, raw_idx)
        return dict(stop)

    def delete_stop(self, stop_index: int, *, tour_index: int | None = None) -> dict[str, Any]:
        """Supprime un arrêt et ajuste les totaux."""
        trip, raw_idx = self._resolve_trip_for_edit(tour_index)
        if stop_index < 0 or stop_index >= len(trip.deliveries):
            raise TourError("stop_not_found")
        removed = trip.deliveries.pop(stop_index)
        trip.stops = max(0, trip.stops - 1)
        self._adjust_period_totals(trip.start, stops=-1, tips=-_as_amount(removed.get("tip")))
        self._sync_history_trip(trip, raw_idx)
        return dict(removed)

    def delete_tour(self, tour_index: int = 0) -> dict[str, Any]:
        """Supprime une tournée de l'historique (0 = la plus récente)."""
        s = self.state
        if not s.history:
            raise TourError("no_history")
        if tour_index < 0 or tour_index >= len(s.history):
            raise TourError("no_tour_found")
        raw_idx = len(s.history) - 1 - tour_index
        removed_raw = s.history.pop(raw_idx)
        trip = Trip.from_dict(removed_raw)
        end_dt = (
            datetime.fromisoformat(trip.end) if trip.end else datetime.fromisoformat(trip.start)
        )
        duration = trip.duration_s(end_dt)
        tips = sum(_as_amount(d.get("tip")) for d in trip.deliveries)
        self._subtract_completed_trip(trip, duration, tips, to_commute=False)
        s.last = Trip.from_dict(s.history[-1]) if s.history else None
        return removed_raw

    def reclassify_last_tour(self) -> dict[str, Any]:
        """Reclasse la dernière tournée terminée en trajet domicile ↔ travail."""
        s = self.state
        if not s.history:
            raise TourError("no_history")
        removed_raw = s.history.pop()
        trip = Trip.from_dict(removed_raw)
        end_dt = (
            datetime.fromisoformat(trip.end) if trip.end else datetime.fromisoformat(trip.start)
        )
        duration = trip.duration_s(end_dt)
        tips = sum(_as_amount(d.get("tip")) for d in trip.deliveries)
        self._subtract_completed_trip(trip, duration, tips, to_commute=True)
        s.last = Trip.from_dict(s.history[-1]) if s.history else None
        return removed_raw

    def _subtract_completed_trip(
        self, trip: Trip, duration_s: float, tips: float, *, to_commute: bool
    ) -> None:
        """Retire une tournée terminée des compteurs actuels (et la transfère en trajet si demandé)."""
        start_day, start_week, start_month = self._period_keys(trip.start)
        end_day, end_week, end_month = (
            self._period_keys(trip.end) if trip.end else (start_day, start_week, start_month)
        )
        periods = (
            (
                start_day == self.state.day,
                end_day == self.state.day,
                self.state.today,
                trip.today_distance_m,
                trip.today_seconds,
            ),
            (
                start_week == self.state.week,
                end_week == self.state.week,
                self.state.this_week,
                trip.week_distance_m,
                trip.week_seconds,
            ),
            (
                start_month == self.state.month,
                end_month == self.state.month,
                self.state.this_month,
                trip.month_distance_m,
                trip.month_seconds,
            ),
        )
        for started_in, ended_in, totals, p_dist, p_sec in periods:
            if started_in:
                dist = p_dist if p_dist > 0 else trip.distance_m
                sec = p_sec if p_sec > 0 else duration_s
                totals.distance_m = max(0.0, totals.distance_m - dist)
                totals.seconds = max(0.0, totals.seconds - sec)
                totals.stops = max(0, totals.stops - trip.stops)
                totals.trips = max(0, totals.trips - 1)
                totals.tips = max(0.0, totals.tips - tips)
                if to_commute:
                    totals.commute_distance_m += dist
                    totals.commute_seconds += sec
            elif ended_in and (p_dist > 0 or p_sec > 0):
                totals.distance_m = max(0.0, totals.distance_m - p_dist)
                totals.seconds = max(0.0, totals.seconds - p_sec)
                if to_commute:
                    totals.commute_distance_m += p_dist
                    totals.commute_seconds += p_sec

    def get_trip(self, tour_index: int | None = None) -> Trip:
        """Retourne la tournée demandée pour l'export (en cours ou historique)."""
        s = self.state
        if tour_index is None:
            if s.current is not None:
                return s.current
            if s.history:
                return Trip.from_dict(s.history[-1])
            raise TourError("no_tour_found")
        if tour_index < 0 or tour_index >= len(s.history):
            raise TourError("no_tour_found")
        return Trip.from_dict(s.history[len(s.history) - 1 - tour_index])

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
            self._record_track_point(lat, lon)

    def change_tracker(self, now: datetime, place: str | None) -> None:
        """Suit un autre traceur, hors tournée : oublie la position de l'ancien.

        Déjà dehors, le nouveau n'ouvre pas de tournée avant d'être repassé à la
        maison ou au travail : il est peut-être simplement garé ailleurs.
        """
        s = self.state
        if s.mode == MODE_COMMUTE:
            self._add_time(self._elapsed_since_last(now))
            s.mode = None
        s.last_place = place if place in (HOME, WORK) else AWAY
        s.hold_auto = place not in (HOME, WORK)
        s.last_lat = s.last_lon = s.last_fix_time = None
        s.anchor_lat = s.anchor_lon = s.anchor_time = None
        s.last_time = now.isoformat()
        s.stop_counted = s.auto_stop_open = False

    def tick(self, now: datetime) -> bool:
        """Appelé régulièrement : fait avancer la durée et détecte les arrêts immobiles."""
        if self.state.mode is None:
            return False
        self._add_time(self._elapsed_since_last(now))
        self.state.last_time = now.isoformat()
        self._check_anchor_stop(now)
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
        s.auto_stop_open = False
