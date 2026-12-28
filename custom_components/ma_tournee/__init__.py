"""Ma tournée : suit tes tournées en scooter (km, temps dehors, arrêts)."""

from __future__ import annotations

from dataclasses import asdict
from datetime import datetime, timedelta
import logging
from pathlib import Path
from typing import Any

import voluptuous as vol

from homeassistant.components.frontend import add_extra_js_url
from homeassistant.components.http import StaticPathConfig
from homeassistant.config_entries import ConfigEntry, ConfigEntryState
from homeassistant.const import (
    ATTR_GPS_ACCURACY,
    ATTR_LATITUDE,
    ATTR_LONGITUDE,
    EVENT_HOMEASSISTANT_STARTED,
    STATE_HOME,
    Platform,
)
from homeassistant.core import (
    Event,
    HomeAssistant,
    ServiceCall,
    ServiceResponse,
    State,
    SupportsResponse,
    callback,
)
from homeassistant.exceptions import ServiceValidationError
from homeassistant.helpers import config_validation as cv, entity_registry as er
from homeassistant.helpers.dispatcher import async_dispatcher_send
from homeassistant.helpers.event import async_track_state_change_event, async_track_time_interval
from homeassistant.helpers.storage import Store
from homeassistant.helpers.typing import ConfigType
from homeassistant.util import dt as dt_util

from .const import (
    CARD_URL,
    CARD_VERSION,
    CONF_CONSUMPTION,
    CONF_MAX_ACCURACY,
    CONF_STOP_MINUTES,
    CONF_TRACKER,
    CONF_VEHICLE,
    CONF_WORK_ZONE,
    DEFAULT_CONSUMPTION,
    DEFAULT_MAX_ACCURACY,
    DEFAULT_STOP_MINUTES,
    DOMAIN,
    FRONTEND_URL_BASE,
    MAX_HISTORY,
    MAX_NOTE_LENGTH,
    PLATFORMS,
    SAVE_DEBOUNCE_SECONDS,
    SAVE_FAST_DEBOUNCE_SECONDS,
    SEND_DISTANCE_M,
    SERVICE_ADD_STOP,
    SERVICE_DELETE_STOP,
    SERVICE_DELETE_TOUR,
    SERVICE_EDIT_STOP,
    SERVICE_END,
    SERVICE_EXPORT_GPX,
    SERVICE_GET_TOURS,
    SERVICE_RECLASSIFY_LAST_TOUR,
    SERVICE_SET_AUTO_STOPS,
    SERVICE_START,
    SIGNAL_EVENT,
    SIGNAL_UPDATE,
    STORAGE_VERSION,
    ZONE_MARGIN_M,
)
from .repairs import async_check_repairs, async_clear_repairs
from .tracker import (
    AWAY,
    HOME,
    WORK,
    Totals,
    TourError,
    TourState,
    TourTracker,
    Trip,
    haversine_m,
    trip_to_gpx,
)
from .vehicles import add_distance, vehicles

CONFIG_SCHEMA = cv.config_entry_only_config_schema(DOMAIN)

ATTR_ENTRY = "config_entry_id"
ATTR_NAME = "name"
ATTR_NOTE = "note"
ATTR_TIP = "tip"
ATTR_KIND = "kind"
ATTR_LIMIT = "limit"
ATTR_STOP_INDEX = "stop_index"
ATTR_TOUR_INDEX = "tour_index"
ATTR_ENABLED = "enabled"

_ENTRY = {vol.Optional(ATTR_ENTRY): cv.string}
_POSITION = {
    vol.Inclusive(ATTR_LATITUDE, "position"): cv.latitude,
    vol.Inclusive(ATTR_LONGITUDE, "position"): cv.longitude,
}
START_SCHEMA = vol.Schema({**_ENTRY, **_POSITION})
END_SCHEMA = vol.Schema(_ENTRY)
ADD_STOP_SCHEMA = vol.Schema(
    {
        **_ENTRY,
        **_POSITION,
        vol.Optional(ATTR_GPS_ACCURACY): vol.All(vol.Coerce(float), vol.Range(min=0)),
        vol.Optional(ATTR_NAME): vol.All(cv.string, vol.Length(max=120)),
        vol.Optional(ATTR_NOTE): vol.All(cv.string, vol.Length(max=MAX_NOTE_LENGTH)),
        vol.Optional(ATTR_TIP): vol.All(vol.Coerce(float), vol.Range(min=0, max=10_000)),
        vol.Optional(ATTR_KIND): vol.All(cv.string, vol.Length(max=40)),
    }
)
GET_TOURS_SCHEMA = vol.Schema(
    {
        **_ENTRY,
        vol.Optional(ATTR_LIMIT, default=50): vol.All(
            vol.Coerce(int), vol.Range(min=1, max=MAX_HISTORY)
        ),
    }
)
EDIT_STOP_SCHEMA = vol.Schema(
    {
        **_ENTRY,
        vol.Required(ATTR_STOP_INDEX): vol.All(vol.Coerce(int), vol.Range(min=0)),
        vol.Optional(ATTR_TOUR_INDEX): vol.All(
            vol.Coerce(int), vol.Range(min=0, max=MAX_HISTORY - 1)
        ),
        vol.Optional(ATTR_NAME): vol.All(cv.string, vol.Length(max=120)),
        vol.Optional(ATTR_NOTE): vol.All(cv.string, vol.Length(max=MAX_NOTE_LENGTH)),
        vol.Optional(ATTR_TIP): vol.All(vol.Coerce(float), vol.Range(min=0, max=10_000)),
        vol.Optional(ATTR_KIND): vol.All(cv.string, vol.Length(max=40)),
    }
)
DELETE_STOP_SCHEMA = vol.Schema(
    {
        **_ENTRY,
        vol.Required(ATTR_STOP_INDEX): vol.All(vol.Coerce(int), vol.Range(min=0)),
        vol.Optional(ATTR_TOUR_INDEX): vol.All(
            vol.Coerce(int), vol.Range(min=0, max=MAX_HISTORY - 1)
        ),
    }
)
DELETE_TOUR_SCHEMA = vol.Schema(
    {
        **_ENTRY,
        vol.Optional(ATTR_TOUR_INDEX, default=0): vol.All(
            vol.Coerce(int), vol.Range(min=0, max=MAX_HISTORY - 1)
        ),
    }
)
RECLASSIFY_SCHEMA = vol.Schema(_ENTRY)
EXPORT_GPX_SCHEMA = vol.Schema(
    {
        **_ENTRY,
        vol.Optional(ATTR_TOUR_INDEX): vol.All(
            vol.Coerce(int), vol.Range(min=0, max=MAX_HISTORY - 1)
        ),
    }
)
SET_AUTO_STOPS_SCHEMA = vol.Schema(
    {
        **_ENTRY,
        vol.Required(ATTR_ENABLED): cv.boolean,
    }
)

COMMUTE_ENTITY_KEYS: tuple[tuple[str, str], ...] = (
    (Platform.BINARY_SENSOR, "en_trajet"),
    (Platform.SENSOR, "trajet_distance_aujourdhui"),
    (Platform.SENSOR, "trajet_temps_aujourdhui"),
    (Platform.SENSOR, "trajet_distance_semaine"),
    (Platform.SENSOR, "trajet_distance_mois"),
)

_LOGGER = logging.getLogger(__name__)

type TourConfigEntry = ConfigEntry[TourManager]


class TourManager:
    """Relie le traceur Home Assistant à la logique de tournée."""

    def __init__(self, hass: HomeAssistant, entry: TourConfigEntry) -> None:
        # Objectifs du jour, tenus à jour par les entités « number ».
        self.goals: dict[str, float] = {}
        self.hass = hass
        self.entry = entry
        self._store: Store[dict[str, Any]] = Store(
            hass, STORAGE_VERSION, f"{DOMAIN}.{entry.entry_id}"
        )
        self.tracker = TourTracker(
            stop_minutes=self._opt(CONF_STOP_MINUTES, DEFAULT_STOP_MINUTES),
            has_work=bool(self.work_zone),
            on_event=self._emit_event,
            on_distance=self._on_distance,
            vehicle=vehicle.title if (vehicle := self._vehicle) else None,
        )
        # Mètres pas encore envoyés au carnet du deux-roues choisi.
        self._to_send = 0.0
        self._watching: str | None = None

    def _opt(self, key: str, default: Any) -> Any:
        if key in self.entry.options:
            return self.entry.options[key]
        return self.entry.data.get(key, default)

    @property
    def tracker_entity(self) -> str:
        if vehicle := self._vehicle:
            return str(vehicle.options["tracker"])
        return str(self.entry.data[CONF_TRACKER])

    @property
    def _vehicle(self) -> ConfigEntry | None:
        return vehicles(self.hass).get(self.entry.options.get(CONF_VEHICLE) or "")

    @property
    def vehicle_id(self) -> str | None:
        """Deux-roues choisi, s'il existe encore et a toujours un traceur."""
        return vehicle.entry_id if (vehicle := self._vehicle) else None

    @callback
    def choose_vehicle(self, vehicle_id: str | None) -> None:
        """Change de deux-roues ; l'intégration se recharge avec son traceur."""
        if vehicle_id == self.vehicle_id:
            return
        self._send_distance(everything=True)
        self._to_send = 0.0
        # Avant d'enregistrer le choix : le rechargement sauvegarde aussitôt la tournée.
        vehicle = vehicles(self.hass).get(vehicle_id or "")
        tracker = vehicle.options["tracker"] if vehicle else self.entry.data[CONF_TRACKER]
        if tracker != self.tracker_entity:
            self.tracker.change_tracker(dt_util.utcnow(), self._position(tracker)[0])
        options = {**self.entry.options, CONF_VEHICLE: vehicle_id}
        self.hass.config_entries.async_update_entry(self.entry, options=options)

    @callback
    def vehicles_changed(self) -> None:
        """Le traceur du deux-roues choisi a pu changer dans Carnet deux-roues."""
        if self.tracker_entity != self._watching:
            self.hass.config_entries.async_schedule_reload(self.entry.entry_id)
        self._notify()

    @callback
    def _on_distance(self, meters: float) -> None:
        if self.vehicle_id:
            self._to_send += meters

    @callback
    def _send_distance(self, *, everything: bool = False) -> None:
        """Envoie les km par tranches, et le reste à la fin de la tournée ou du trajet."""
        vehicle_id = self.vehicle_id
        moving = self.tracker.active or self.tracker.commuting
        if vehicle_id is None or self._to_send < (
            SEND_DISTANCE_M if moving and not everything else 1
        ):
            return
        if add_distance(self.hass, vehicle_id, round(self._to_send / 1000, 3)):
            self._to_send = 0.0

    @property
    def work_zone(self) -> str | None:
        return self._opt(CONF_WORK_ZONE, None) or None

    def _in_zone(self, zone_id: str, lat: float | None, lon: float | None) -> bool:
        zone = self.hass.states.get(zone_id)
        if zone is None or lat is None or lon is None:
            return False
        z_lat = zone.attributes.get(ATTR_LATITUDE)
        z_lon = zone.attributes.get(ATTR_LONGITUDE)
        if z_lat is None or z_lon is None:
            return False
        radius = float(zone.attributes.get("radius", 100)) + ZONE_MARGIN_M
        return haversine_m(lat, lon, float(z_lat), float(z_lon)) <= radius

    def _place(self, state: State, lat: float | None, lon: float | None) -> str:
        if state.state == STATE_HOME:
            return HOME
        work = self.work_zone
        if work:
            zone = self.hass.states.get(work)
            if self._in_zone(work, lat, lon) or (zone and state.state == zone.name):
                return WORK
        return AWAY

    @property
    def consumption_wh_km(self) -> float:
        return float(self._opt(CONF_CONSUMPTION, DEFAULT_CONSUMPTION))

    @property
    def signal(self) -> str:
        return SIGNAL_UPDATE.format(self.entry.entry_id)

    @property
    def event_signal(self) -> str:
        return SIGNAL_EVENT.format(self.entry.entry_id)

    @callback
    def _emit_event(self, event_type: str, event_data: dict[str, Any]) -> None:
        async_dispatcher_send(self.hass, self.event_signal, event_type, event_data)

    async def async_setup(self) -> None:
        data = await self._store.async_load()
        if data:
            try:
                self.tracker.state = TourState.from_dict(data)
            except (TypeError, KeyError, ValueError) as err:
                _LOGGER.error(
                    "Historique de tournée corrompu pour %s (%s) : sauvegarde de secours créée",
                    self.entry.entry_id,
                    err,
                )
                backup_store: Store[dict[str, Any]] = Store(
                    self.hass,
                    STORAGE_VERSION,
                    f"{DOMAIN}.{self.entry.entry_id}.corrupt_backup",
                )
                await backup_store.async_save(
                    {"backed_up_at": dt_util.utcnow().isoformat(), "raw": data}
                )
                # Récupération partielle de l'historique lisible le cas échéant.
                if isinstance(data, dict) and isinstance(data.get("history"), list):
                    salvaged = [
                        item
                        for item in data["history"]
                        if isinstance(item, dict) and item.get("start")
                    ]
                    if salvaged:
                        self.tracker.state.history = salvaged[-MAX_HISTORY:]
                        try:
                            self.tracker.state.last = Trip.from_dict(salvaged[-1])
                        except (TypeError, ValueError):
                            self.tracker.state.last = None

        self.tracker.roll_periods(dt_util.now())
        self._handle_state(dt_util.utcnow())

        self._watching = self.tracker_entity
        watched = [self._watching]
        if self.work_zone:
            watched.append(self.work_zone)
        self.entry.async_on_unload(
            async_track_state_change_event(self.hass, watched, self._on_change)
        )
        self.entry.async_on_unload(
            async_track_time_interval(self.hass, self._on_tick, timedelta(minutes=1))
        )

        if self.hass.is_running:
            async_check_repairs(self.hass, self)
        else:
            self.entry.async_on_unload(
                self.hass.bus.async_listen_once(EVENT_HOMEASSISTANT_STARTED, self._on_ha_started)
            )

    @callback
    def _on_ha_started(self, _event: Event) -> None:
        async_check_repairs(self.hass, self)

    @callback
    def _on_change(self, event: Event) -> None:
        async_check_repairs(self.hass, self)
        if event.data.get("entity_id") == self.tracker_entity:
            self._handle_state(dt_util.utcnow())

    @callback
    def _on_tick(self, now: datetime) -> None:
        async_check_repairs(self.hass, self)
        self.tracker.roll_periods(dt_util.as_local(now))
        if self.tracker.tick(dt_util.utcnow()):
            self._save()
        self._notify()

    @callback
    def _handle_state(self, now: datetime) -> None:
        state = self.hass.states.get(self.tracker_entity)
        if state is None or state.state in ("unavailable", "unknown"):
            return
        self.tracker.roll_periods(dt_util.as_local(now))
        lat = state.attributes.get(ATTR_LATITUDE)
        lon = state.attributes.get(ATTR_LONGITUDE)
        place = self._place(state, lat, lon)
        accuracy = state.attributes.get(ATTR_GPS_ACCURACY)
        max_accuracy = float(self._opt(CONF_MAX_ACCURACY, DEFAULT_MAX_ACCURACY))
        if self.tracker.update(now, place, lat, lon, accuracy, max_accuracy):
            self._save()
        self._notify()

    def _save(self, *, immediate: bool = False) -> None:
        delay = SAVE_FAST_DEBOUNCE_SECONDS if immediate else SAVE_DEBOUNCE_SECONDS
        self._store.async_delay_save(self.tracker.state.to_dict, delay)

    # ------------------------------------------------------------ actions

    def _position(
        self, tracker: str | None = None
    ) -> tuple[str | None, float | None, float | None, float | None]:
        """Lieu, latitude, longitude et précision actuels du traceur."""
        state = self.hass.states.get(tracker or self.tracker_entity)
        if state is None or state.state in ("unavailable", "unknown"):
            return None, None, None, None
        lat = state.attributes.get(ATTR_LATITUDE)
        lon = state.attributes.get(ATTR_LONGITUDE)
        return self._place(state, lat, lon), lat, lon, state.attributes.get(ATTR_GPS_ACCURACY)

    def _commit(self, *, immediate: bool = True) -> None:
        self._save(immediate=immediate)
        self._notify()

    @callback
    def start(self, lat: float | None, lon: float | None) -> bool:
        now = dt_util.utcnow()
        self.tracker.roll_periods(dt_util.as_local(now))
        if lat is None or lon is None:
            _, lat, lon, _ = self._position()
        started = self.tracker.start_manual(now, lat, lon)
        self._commit(immediate=True)
        return started

    @callback
    def end(self) -> Trip | None:
        now = dt_util.utcnow()
        self.tracker.roll_periods(dt_util.as_local(now))
        place, lat, lon, _ = self._position()
        trip = self.tracker.end_manual(now, place, lat, lon)
        self._commit(immediate=True)
        return trip

    @callback
    def add_stop(self, data: dict[str, Any]) -> dict[str, Any]:
        now = dt_util.utcnow()
        self.tracker.roll_periods(dt_util.as_local(now))
        lat, lon = data.get(ATTR_LATITUDE), data.get(ATTR_LONGITUDE)
        accuracy = data.get(ATTR_GPS_ACCURACY)
        if lat is None or lon is None:
            _, lat, lon, accuracy = self._position()
        stop = self.tracker.add_delivery(
            now,
            lat,
            lon,
            accuracy=accuracy,
            name=data.get(ATTR_NAME),
            note=data.get(ATTR_NOTE),
            tip=data.get(ATTR_TIP),
            kind=data.get(ATTR_KIND),
        )
        self._commit(immediate=True)
        return stop

    @callback
    def edit_stop(self, data: dict[str, Any]) -> dict[str, Any]:
        self.tracker.roll_periods(dt_util.now())
        stop = self.tracker.edit_stop(
            data[ATTR_STOP_INDEX],
            tour_index=data.get(ATTR_TOUR_INDEX),
            name=data.get(ATTR_NAME),
            note=data.get(ATTR_NOTE),
            tip=data.get(ATTR_TIP),
            kind=data.get(ATTR_KIND),
        )
        self._commit(immediate=True)
        return stop

    @callback
    def delete_stop(self, data: dict[str, Any]) -> dict[str, Any]:
        self.tracker.roll_periods(dt_util.now())
        removed = self.tracker.delete_stop(
            data[ATTR_STOP_INDEX],
            tour_index=data.get(ATTR_TOUR_INDEX),
        )
        self._commit(immediate=True)
        return removed

    @callback
    def delete_tour(self, tour_index: int) -> dict[str, Any]:
        self.tracker.roll_periods(dt_util.now())
        removed = self.tracker.delete_tour(tour_index)
        self._commit(immediate=True)
        return removed

    @callback
    def reclassify_last_tour(self) -> dict[str, Any]:
        self.tracker.roll_periods(dt_util.now())
        reclassified = self.tracker.reclassify_last_tour()
        self._commit(immediate=True)
        return reclassified

    @callback
    def set_auto_stops(self, enabled: bool) -> bool:
        active = self.tracker.set_auto_stops(enabled)
        self._commit(immediate=True)
        return active

    def export_gpx(self, tour_index: int | None = None) -> dict[str, Any]:
        trip = self.tracker.get_trip(tour_index)
        gpx = trip_to_gpx(trip, name=self.entry.title)
        stamp = trip.start[:19].replace(":", "-")
        return {"gpx": gpx, "filename": f"ma-tournee-{stamp}.gpx"}

    def tours(self, limit: int) -> dict[str, Any]:
        """Tout sur les tournées : en cours, totaux et historique (récent d'abord)."""
        now = dt_util.utcnow()
        s = self.tracker.state
        history: list[dict[str, Any]] = []
        for raw in reversed(s.history[-limit:]):
            try:
                history.append(_trip_view(Trip.from_dict(raw), now))
            except (TypeError, ValueError):
                continue
        return {
            "on_tour": self.tracker.active,
            "manual": s.manual_tour,
            "auto_stops": s.auto_stops and self.tracker.stop_minutes > 0,
            "stop_minutes": self.tracker.stop_minutes,
            "current": _trip_view(s.current, now) if s.current else None,
            "today": _totals_view(s.today),
            "week": _totals_view(s.this_week),
            "month": _totals_view(s.this_month),
            "consumption_wh_km": self.consumption_wh_km,
            "history": history,
            "history_total": len(s.history),
        }

    @callback
    def notify(self) -> None:
        """Rafraîchit les entités (objectif modifié)."""
        self._notify()

    @callback
    def _notify(self) -> None:
        self._send_distance()
        async_dispatcher_send(self.hass, self.signal)

    async def async_shutdown(self) -> None:
        self._send_distance(everything=True)
        await self._store.async_save(self.tracker.state.to_dict())


def _trip_view(trip: Trip, now: datetime) -> dict[str, Any]:
    data = asdict(trip)
    for key in (
        "today_distance_m",
        "today_seconds",
        "week_distance_m",
        "week_seconds",
        "month_distance_m",
        "month_seconds",
    ):
        data.pop(key, None)
    data["distance_km"] = round(trip.distance_m / 1000, 2)
    data["duration_min"] = round(trip.duration_s(now) / 60, 1)
    data["tips"] = round(sum(float(d.get("tip") or 0) for d in trip.deliveries), 2)
    return data


def _totals_view(totals: Totals) -> dict[str, Any]:
    return {
        "distance_km": round(totals.distance_m / 1000, 2),
        "minutes": round(totals.seconds / 60, 1),
        "stops": totals.stops,
        "tours": totals.trips,
        "commute_distance_km": round(totals.commute_distance_m / 1000, 2),
        "commute_minutes": round(totals.commute_seconds / 60, 1),
        "tips": round(totals.tips, 2),
    }


def _manager(hass: HomeAssistant, call: ServiceCall) -> TourManager:
    """Trouve l'entrée visée (la seule, ou celle de config_entry_id)."""
    entry_id = call.data.get(ATTR_ENTRY)
    entries = [
        e for e in hass.config_entries.async_entries(DOMAIN) if e.state is ConfigEntryState.LOADED
    ]
    if entry_id:
        entries = [e for e in entries if e.entry_id == entry_id]
        if not entries:
            raise ServiceValidationError(
                translation_domain=DOMAIN, translation_key="entry_not_found"
            )
    if not entries:
        raise ServiceValidationError(translation_domain=DOMAIN, translation_key="not_loaded")
    if len(entries) > 1:
        raise ServiceValidationError(translation_domain=DOMAIN, translation_key="several_entries")
    return entries[0].runtime_data


def _cleanup_orphaned_commute_entities(hass: HomeAssistant, entry_id: str) -> None:
    """Supprime les entités de trajet orphelines quand la zone de travail est retirée."""
    registry = er.async_get(hass)
    for domain, key in COMMUTE_ENTITY_KEYS:
        entity_id = registry.async_get_entity_id(domain, DOMAIN, f"{entry_id}_{key}")
        if entity_id is not None:
            registry.async_remove(entity_id)


async def _async_register_frontend(hass: HomeAssistant) -> None:
    """Enregistre les fichiers statiques et la carte Lovelace."""
    www_dir = Path(__file__).parent / "www"
    if getattr(hass, "http", None) is not None:
        await hass.http.async_register_static_paths(
            [StaticPathConfig(FRONTEND_URL_BASE, str(www_dir), cache_headers=False)]
        )
    if "frontend" in hass.config.components:
        add_extra_js_url(hass, f"{CARD_URL}?v={CARD_VERSION}")


async def async_setup(hass: HomeAssistant, config: ConfigType) -> bool:
    """Actions de l'intégration (pour l'appli Android, la carte Lovelace, les scripts…)."""
    await _async_register_frontend(hass)

    async def _start(call: ServiceCall) -> ServiceResponse:
        manager = _manager(hass, call)
        started = manager.start(call.data.get(ATTR_LATITUDE), call.data.get(ATTR_LONGITUDE))
        if not call.return_response:
            return None
        return {"started": started, **manager.tours(1)}

    async def _end(call: ServiceCall) -> ServiceResponse:
        manager = _manager(hass, call)
        trip = manager.end()
        if not call.return_response:
            return None
        return {"ended": _trip_view(trip, dt_util.utcnow()) if trip else None}

    async def _add_stop(call: ServiceCall) -> ServiceResponse:
        manager = _manager(hass, call)
        stop = manager.add_stop(dict(call.data))
        if not call.return_response:
            return None
        return {"stop": stop}

    async def _get_tours(call: ServiceCall) -> ServiceResponse:
        return _manager(hass, call).tours(call.data[ATTR_LIMIT])

    async def _edit_stop(call: ServiceCall) -> ServiceResponse:
        manager = _manager(hass, call)
        try:
            stop = manager.edit_stop(dict(call.data))
        except TourError as err:
            raise ServiceValidationError(
                translation_domain=DOMAIN, translation_key=err.key
            ) from err
        if not call.return_response:
            return None
        return {"stop": stop}

    async def _delete_stop(call: ServiceCall) -> ServiceResponse:
        manager = _manager(hass, call)
        try:
            deleted = manager.delete_stop(dict(call.data))
        except TourError as err:
            raise ServiceValidationError(
                translation_domain=DOMAIN, translation_key=err.key
            ) from err
        if not call.return_response:
            return None
        return {"deleted": deleted}

    async def _delete_tour(call: ServiceCall) -> ServiceResponse:
        manager = _manager(hass, call)
        try:
            deleted = manager.delete_tour(call.data[ATTR_TOUR_INDEX])
        except TourError as err:
            raise ServiceValidationError(
                translation_domain=DOMAIN, translation_key=err.key
            ) from err
        if not call.return_response:
            return None
        return {"deleted": _trip_view(Trip.from_dict(deleted), dt_util.utcnow())}

    async def _reclassify_last_tour(call: ServiceCall) -> ServiceResponse:
        manager = _manager(hass, call)
        try:
            reclassified = manager.reclassify_last_tour()
        except TourError as err:
            raise ServiceValidationError(
                translation_domain=DOMAIN, translation_key=err.key
            ) from err
        if not call.return_response:
            return None
        return {"reclassified": _trip_view(Trip.from_dict(reclassified), dt_util.utcnow())}

    async def _export_gpx(call: ServiceCall) -> ServiceResponse:
        manager = _manager(hass, call)
        try:
            return manager.export_gpx(call.data.get(ATTR_TOUR_INDEX))
        except TourError as err:
            raise ServiceValidationError(
                translation_domain=DOMAIN, translation_key=err.key
            ) from err

    async def _set_auto_stops(call: ServiceCall) -> ServiceResponse:
        manager = _manager(hass, call)
        active = manager.set_auto_stops(call.data[ATTR_ENABLED])
        if not call.return_response:
            return None
        return {"auto_stops": active, "stop_minutes": manager.tracker.stop_minutes}

    hass.services.async_register(
        DOMAIN, SERVICE_START, _start, START_SCHEMA, supports_response=SupportsResponse.OPTIONAL
    )
    hass.services.async_register(
        DOMAIN, SERVICE_END, _end, END_SCHEMA, supports_response=SupportsResponse.OPTIONAL
    )
    hass.services.async_register(
        DOMAIN,
        SERVICE_ADD_STOP,
        _add_stop,
        ADD_STOP_SCHEMA,
        supports_response=SupportsResponse.OPTIONAL,
    )
    hass.services.async_register(
        DOMAIN,
        SERVICE_GET_TOURS,
        _get_tours,
        GET_TOURS_SCHEMA,
        supports_response=SupportsResponse.ONLY,
    )
    hass.services.async_register(
        DOMAIN,
        SERVICE_EDIT_STOP,
        _edit_stop,
        EDIT_STOP_SCHEMA,
        supports_response=SupportsResponse.OPTIONAL,
    )
    hass.services.async_register(
        DOMAIN,
        SERVICE_DELETE_STOP,
        _delete_stop,
        DELETE_STOP_SCHEMA,
        supports_response=SupportsResponse.OPTIONAL,
    )
    hass.services.async_register(
        DOMAIN,
        SERVICE_DELETE_TOUR,
        _delete_tour,
        DELETE_TOUR_SCHEMA,
        supports_response=SupportsResponse.OPTIONAL,
    )
    hass.services.async_register(
        DOMAIN,
        SERVICE_RECLASSIFY_LAST_TOUR,
        _reclassify_last_tour,
        RECLASSIFY_SCHEMA,
        supports_response=SupportsResponse.OPTIONAL,
    )
    hass.services.async_register(
        DOMAIN,
        SERVICE_EXPORT_GPX,
        _export_gpx,
        EXPORT_GPX_SCHEMA,
        supports_response=SupportsResponse.ONLY,
    )
    hass.services.async_register(
        DOMAIN,
        SERVICE_SET_AUTO_STOPS,
        _set_auto_stops,
        SET_AUTO_STOPS_SCHEMA,
        supports_response=SupportsResponse.OPTIONAL,
    )
    return True


async def async_setup_entry(hass: HomeAssistant, entry: TourConfigEntry) -> bool:
    manager = TourManager(hass, entry)
    entry.runtime_data = manager
    if not manager.work_zone:
        _cleanup_orphaned_commute_entities(hass, entry.entry_id)
    await manager.async_setup()
    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)
    entry.async_on_unload(entry.add_update_listener(_reload))
    return True


async def _reload(hass: HomeAssistant, entry: TourConfigEntry) -> None:
    await hass.config_entries.async_reload(entry.entry_id)


async def async_unload_entry(hass: HomeAssistant, entry: TourConfigEntry) -> bool:
    await entry.runtime_data.async_shutdown()
    return await hass.config_entries.async_unload_platforms(entry, PLATFORMS)


async def async_remove_entry(hass: HomeAssistant, entry: TourConfigEntry) -> None:
    """Nettoie les issues de réparation lors de la suppression d'une entrée."""
    async_clear_repairs(hass, entry.entry_id)
