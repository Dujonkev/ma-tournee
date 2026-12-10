"""« En tournée » : allumé de ton départ de la maison à ton retour."""

from __future__ import annotations

from typing import Any

from homeassistant.components.binary_sensor import BinarySensorEntity

from .entity import TourEntity

PARALLEL_UPDATES = 0


async def async_setup_entry(hass, entry, async_add_entities) -> None:
    manager = entry.runtime_data
    entities = [OnTourSensor(manager, "en_tournee")]
    if manager.work_zone:
        entities.append(CommutingSensor(manager, "en_trajet"))
    async_add_entities(entities)


class OnTourSensor(TourEntity, BinarySensorEntity):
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
        }


class CommutingSensor(TourEntity, BinarySensorEntity):
    """Trajet maison ↔ travail en cours."""

    @property
    def is_on(self) -> bool:
        return self.manager.tracker.commuting
