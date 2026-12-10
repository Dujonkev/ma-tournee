"""« En tournée » : allumé de ton départ de la maison à ton retour."""

from __future__ import annotations

from typing import Any

from homeassistant.components.binary_sensor import BinarySensorEntity

from .entity import TourEntity

PARALLEL_UPDATES = 0


async def async_setup_entry(hass, entry, async_add_entities) -> None:
    async_add_entities([OnTourSensor(entry.runtime_data, "en_tournee")])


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
