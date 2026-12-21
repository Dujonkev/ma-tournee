"""Entité événementielle Ma tournée (départ, fin de tournée, arrêt)."""

from __future__ import annotations

from typing import Any

from homeassistant.components.event import EventEntity
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from . import TourConfigEntry, TourManager
from .const import EVENT_TYPES
from .entity import TourEntity

PARALLEL_UPDATES = 0


async def async_setup_entry(
    hass: HomeAssistant,
    entry: TourConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    """Configure l'entité événementielle de Ma tournée."""
    async_add_entities([TourEventEntity(entry.runtime_data)])


class TourEventEntity(TourEntity, EventEntity):
    """Émet les événements tour_started, tour_ended et stop_detected."""

    _attr_event_types = EVENT_TYPES

    def __init__(self, manager: TourManager) -> None:
        super().__init__(manager, "tour_event")

    async def async_added_to_hass(self) -> None:
        await super().async_added_to_hass()
        self.async_on_remove(
            async_dispatcher_connect(self.hass, self.manager.event_signal, self._handle_tour_event)
        )

    @callback
    def _handle_tour_event(self, event_type: str, event_data: dict[str, Any]) -> None:
        self._trigger_event(event_type, event_data)
        self.async_write_ha_state()
