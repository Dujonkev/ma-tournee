"""Ma tournée : suit tes tournées en scooter (km, temps dehors, arrêts)."""

from __future__ import annotations

from dataclasses import asdict
from datetime import datetime, timedelta
import logging
from typing import Any

import voluptuous as vol

from homeassistant.config_entries import ConfigEntry, ConfigEntryState
from homeassistant.const import ATTR_GPS_ACCURACY, ATTR_LATITUDE, ATTR_LONGITUDE, STATE_HOME
from homeassistant.core import (
    Event,
    HomeAssistant,
    ServiceCall,
    ServiceResponse,
    SupportsResponse,
    callback,
)
from homeassistant.exceptions import ServiceValidationError
from homeassistant.helpers import config_validation as cv
from homeassistant.helpers.dispatcher import async_dispatcher_send
from homeassistant.helpers.event import async_track_state_change_event, async_track_time_interval
from homeassistant.helpers.storage import Store
from homeassistant.helpers.typing import ConfigType
from homeassistant.util import dt as dt_util

from .const import (
    CONF_CONSUMPTION,
    CONF_MAX_ACCURACY,
    CONF_STOP_MINUTES,
    CONF_TRACKER,
    CONF_WORK_ZONE,
    ZONE_MARGIN_M,
    DEFAULT_CONSUMPTION,
    DEFAULT_MAX_ACCURACY,
    DEFAULT_STOP_MINUTES,
    DOMAIN,
    MAX_HISTORY,
    MAX_NOTE_LENGTH,
    PLATFORMS,
    SERVICE_ADD_STOP,
    SERVICE_END,
    SERVICE_GET_TOURS,
    SERVICE_START,
    SIGNAL_UPDATE,
    STORAGE_VERSION,
)
from .tracker import AWAY, HOME, WORK, TourState, TourTracker, Trip, Totals, haversine_m

CONFIG_SCHEMA = cv.config_entry_only_config_schema(DOMAIN)

ATTR_ENTRY = "config_entry_id"
ATTR_NAME = "name"
ATTR_NOTE = "note"
ATTR_TIP = "tip"
ATTR_KIND = "kind"
ATTR_LIMIT = "limit"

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

_LOGGER = logging.getLogger(__name__)

type TourConfigEntry = ConfigEntry[TourManager]


class TourManager:
    """Relie le traceur Home Assistant à la logique de tournée."""

    def __init__(self, hass: HomeAssistant, entry: ConfigEntry) -> None:
        self.hass = hass
        self.entry = entry
        self._store: Store[dict] = Store(hass, STORAGE_VERSION, f"{DOMAIN}.{entry.entry_id}")
        self.tracker = TourTracker(
            stop_minutes=self._opt(CONF_STOP_MINUTES, DEFAULT_STOP_MINUTES),
            has_work=bool(self.work_zone),
        )

    def _opt(self, key: str, default):
        return self.entry.options.get(key, self.entry.data.get(key, default))

    @property
    def tracker_entity(self) -> str:
        return self.entry.data[CONF_TRACKER]

    @property
    def work_zone(self) -> str | None:
        return self._opt(CONF_WORK_ZONE, None) or None

    def _in_zone(self, zone_id: str, lat: float | None, lon: float | None) -> bool:
        zone = self.hass.states.get(zone_id)
        if zone is None or lat is None or lon is None:
            return False
        radius = float(zone.attributes.get("radius", 100)) + ZONE_MARGIN_M
        return (
            haversine_m(lat, lon, zone.attributes["latitude"], zone.attributes["longitude"])
            <= radius
        )

    def _place(self, state, lat, lon) -> str:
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

    async def async_setup(self) -> None:
        data = await self._store.async_load()
        if data:
            try:
                self.tracker.state = TourState.from_dict(data)
            except (TypeError, KeyError, ValueError):
                _LOGGER.warning("Historique de tournée illisible, on repart de zéro")
        self.tracker.roll_periods(dt_util.now())
        self._handle_state(dt_util.utcnow())
        self.entry.async_on_unload(
            async_track_state_change_event(self.hass, [self.tracker_entity], self._on_change)
        )
        self.entry.async_on_unload(
            async_track_time_interval(self.hass, self._on_tick, timedelta(minutes=1))
        )

    @callback
    def _on_change(self, _event: Event) -> None:
        self._handle_state(dt_util.utcnow())

    @callback
    def _on_tick(self, now: datetime) -> None:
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

    def _save(self) -> None:
        self._store.async_delay_save(self.tracker.state.to_dict, 30)

    # ------------------------------------------------------------ actions

    def _position(self) -> tuple[str | None, float | None, float | None, float | None]:
        """Lieu, latitude, longitude et précision actuels du traceur."""
        state = self.hass.states.get(self.tracker_entity)
        if state is None or state.state in ("unavailable", "unknown"):
            return None, None, None, None
        lat = state.attributes.get(ATTR_LATITUDE)
        lon = state.attributes.get(ATTR_LONGITUDE)
        return self._place(state, lat, lon), lat, lon, state.attributes.get(ATTR_GPS_ACCURACY)

    def _commit(self) -> None:
        self._save()
        self._notify()

    @callback
    def start(self, lat: float | None, lon: float | None) -> bool:
        now = dt_util.utcnow()
        self.tracker.roll_periods(dt_util.as_local(now))
        if lat is None or lon is None:
            _, lat, lon, _ = self._position()
        started = self.tracker.start_manual(now, lat, lon)
        self._commit()
        return started

    @callback
    def end(self) -> Trip | None:
        now = dt_util.utcnow()
        self.tracker.roll_periods(dt_util.as_local(now))
        place, _, _, _ = self._position()
        trip = self.tracker.end_manual(now, place)
        self._commit()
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
        self._commit()
        return stop

    def tours(self, limit: int) -> dict[str, Any]:
        """Tout sur les tournées : en cours, totaux et historique (récent d'abord)."""
        now = dt_util.utcnow()
        s = self.tracker.state
        history = [_trip_view(Trip(**t), now) for t in reversed(s.history[-limit:])]
        return {
            "on_tour": self.tracker.active,
            "manual": s.manual_tour,
            "current": _trip_view(s.current, now) if s.current else None,
            "today": _totals_view(s.today),
            "week": _totals_view(s.this_week),
            "month": _totals_view(s.this_month),
            "consumption_wh_km": self.consumption_wh_km,
            "history": history,
            "history_total": len(s.history),
        }

    @callback
    def _notify(self) -> None:
        async_dispatcher_send(self.hass, self.signal)

    async def async_shutdown(self) -> None:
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


async def async_setup(hass: HomeAssistant, config: ConfigType) -> bool:
    """Actions de l'intégration (pour l'appli Android, les scripts…)."""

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
    return True


async def async_setup_entry(hass: HomeAssistant, entry: TourConfigEntry) -> bool:
    manager = TourManager(hass, entry)
    entry.runtime_data = manager
    await manager.async_setup()
    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)
    entry.async_on_unload(entry.add_update_listener(_reload))
    return True


async def _reload(hass: HomeAssistant, entry: TourConfigEntry) -> None:
    await hass.config_entries.async_reload(entry.entry_id)


async def async_unload_entry(hass: HomeAssistant, entry: TourConfigEntry) -> bool:
    await entry.runtime_data.async_shutdown()
    return await hass.config_entries.async_unload_platforms(entry, PLATFORMS)
