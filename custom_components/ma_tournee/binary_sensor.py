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
from .const import GOAL_STOPS, GOAL_TIPS
from .entity import TourEntity

PARALLEL_UPDATES = 0


async def async_setup_entry(
    hass: HomeAssistant,
    entry: TourConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    """Configure les capteurs binaires de Ma tournée."""
    manager = entry.runtime_data
    entities: list[BinarySensorEntity] = [
        OnTourSensor(manager, "en_tournee"),
        GoalReachedSensor(manager, "objectif_atteint"),
    ]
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


class GoalReachedSensor(TourEntity, BinarySensorEntity):
    """Allumé quand tous les objectifs du jour fixés sont atteints."""

    def _progress(self) -> dict[str, tuple[float, float]]:
        today = self.manager.tracker.state.today
        done = {GOAL_TIPS: round(today.tips, 2), GOAL_STOPS: today.stops}
        goals = self.manager.goals
        return {key: (value, goals[key]) for key, value in done.items() if goals.get(key, 0) > 0}

    @property
    def is_on(self) -> bool:
        progress = self._progress()
        return bool(progress) and all(value >= goal for value, goal in progress.values())

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        return {
            f"{key}_pct": min(100, round(100 * value / goal))
            for key, (value, goal) in self._progress().items()
        }


class CommutingSensor(TourEntity, BinarySensorEntity):
    """Trajet maison ↔ travail en cours."""

    _attr_device_class = BinarySensorDeviceClass.MOVING

    @property
    def is_on(self) -> bool:
        return self.manager.tracker.commuting
