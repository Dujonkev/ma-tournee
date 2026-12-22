"""Objectifs du jour : pourboires et arrêts (0 = pas d'objectif)."""

from __future__ import annotations

from typing import TYPE_CHECKING

from homeassistant.components.number import NumberMode, RestoreNumber
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from . import TourConfigEntry
from .const import GOAL_STOPS, GOAL_TIPS
from .entity import TourEntity

if TYPE_CHECKING:
    from . import TourManager

PARALLEL_UPDATES = 0


async def async_setup_entry(
    hass: HomeAssistant,
    entry: TourConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    """Configure les objectifs de Ma tournée."""
    manager = entry.runtime_data
    async_add_entities([GoalNumber(manager, GOAL_TIPS, 500), GoalNumber(manager, GOAL_STOPS, 200)])


class GoalNumber(TourEntity, RestoreNumber):
    """Objectif quotidien, conservé aux redémarrages."""

    _attr_mode = NumberMode.BOX
    _attr_native_min_value = 0
    _attr_native_step = 1

    def __init__(self, manager: TourManager, key: str, maximum: int) -> None:
        super().__init__(manager, key)
        self._key = key
        self._attr_native_max_value = maximum

    async def async_added_to_hass(self) -> None:
        await super().async_added_to_hass()
        last = await self.async_get_last_number_data()
        if last is not None and last.native_value is not None:
            self.manager.goals[self._key] = float(last.native_value)
            self.manager.notify()

    @property
    def native_value(self) -> float:
        return self.manager.goals.get(self._key, 0)

    @property
    def native_unit_of_measurement(self) -> str | None:
        return self.hass.config.currency if self._key == GOAL_TIPS and self.hass else None

    async def async_set_native_value(self, value: float) -> None:
        self.manager.goals[self._key] = value
        self.manager.notify()
