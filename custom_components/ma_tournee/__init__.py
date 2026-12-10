"""Ma tournée : suit tes tournées en scooter (km, temps dehors, arrêts)."""

from __future__ import annotations

from datetime import datetime, timedelta
import logging

from homeassistant.config_entries import ConfigEntry
from homeassistant.const import ATTR_GPS_ACCURACY, ATTR_LATITUDE, ATTR_LONGITUDE, STATE_HOME
from homeassistant.core import Event, HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_send
from homeassistant.helpers.event import async_track_state_change_event, async_track_time_interval
from homeassistant.helpers.storage import Store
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
    PLATFORMS,
    SIGNAL_UPDATE,
    STORAGE_VERSION,
)
from .tracker import AWAY, HOME, WORK, TourState, TourTracker, haversine_m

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
        return haversine_m(lat, lon, zone.attributes["latitude"], zone.attributes["longitude"]) <= radius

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
        if accuracy is not None and accuracy > self._opt(CONF_MAX_ACCURACY, DEFAULT_MAX_ACCURACY):
            lat = lon = None  # position trop imprécise pour compter des km
        if self.tracker.update(now, place, lat, lon):
            self._save()
        self._notify()

    def _save(self) -> None:
        self._store.async_delay_save(self.tracker.state.to_dict, 30)

    @callback
    def _notify(self) -> None:
        async_dispatcher_send(self.hass, self.signal)

    async def async_shutdown(self) -> None:
        await self._store.async_save(self.tracker.state.to_dict())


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
