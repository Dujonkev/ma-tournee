"""« En tournée » : allumé de ton départ de la maison à ton retour."""

from __future__ import annotations

from typing import Any

from homeassistant.components.binary_sensor import (
    BinarySensorDeviceClass,
    BinarySensorEntity,
)
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from . import TourConfigEntry
from .entity import TourEntity

PARALLEL_UPDATES = 0


async def async_setup_entry(
    hass: HomeAssistant,
    entry: TourConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    """Configure les capteurs binaires de Ma tournée."""
    manager = entry.runtime_data
    entities: list[BinarySensorEntity] = [OnTourSensor(manager, "en_tournee")]
    if manager.work_zone:
        entities.append(CommutingSensor(manager, "en_trajet"))
    async_add_entities(entities)


class OnTourSensor(TourEntity, BinarySensorEntity):
    """Indique qu'une tournée est en cours."""

    _attr_device_class = BinarySensorDeviceClass.RUNNING

    @property
    def is_on(self) -> bool:
        return self.manager.tracker.active

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        trip = self.manager.tracker.state.current
        if trip is None:
            return {}
        return {
            "depart": trip.start,
            "distance_km": round(trip.distance_m / 1000, 2),
            "arrets": trip.stops,
            "manual": trip.manual,
            "track_points": len(trip.track),
        }


class CommutingSensor(TourEntity, BinarySensorEntity):
    """Trajet maison ↔ travail en cours."""

    _attr_device_class = BinarySensorDeviceClass.MOVING

    @property
    def is_on(self) -> bool:
        return self.manager.tracker.commuting
