"""Choix du deux-roues utilisé (avec l'intégration Carnet deux-roues)."""

from __future__ import annotations

from typing import TYPE_CHECKING

from homeassistant.components.select import SelectEntity
from homeassistant.config_entries import SIGNAL_CONFIG_ENTRY_CHANGED, ConfigEntry, ConfigEntryChange
from homeassistant.core import HomeAssistant, callback
from homeassistant.exceptions import ServiceValidationError
from homeassistant.helpers import entity_registry as er
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from . import TourConfigEntry
from .const import DOMAIN
from .entity import TourEntity
from .vehicles import CARNET, vehicles

if TYPE_CHECKING:
    from . import TourManager

PARALLEL_UPDATES = 0
ORIGINAL = "original"


async def async_setup_entry(
    hass: HomeAssistant,
    entry: TourConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    """Ajoute le choix dès qu'un deux-roues avec traceur existe."""
    entity = VehicleSelect(entry.runtime_data)
    added = False

    @callback
    def update(
        _change: ConfigEntryChange | None = None, changed: ConfigEntry | None = None
    ) -> None:
        nonlocal added
        if changed is not None and changed.domain != CARNET:
            return
        if added:
            entry.runtime_data.vehicles_changed()
        elif vehicles(hass):
            added = True
            async_add_entities([entity])

    update()
    if not added:
        # Plus aucun deux-roues : pas d'entité indisponible laissée derrière.
        registry = er.async_get(hass)
        if old := registry.async_get_entity_id("select", DOMAIN, entity.unique_id):
            registry.async_remove(old)
    entry.async_on_unload(async_dispatcher_connect(hass, SIGNAL_CONFIG_ENTRY_CHANGED, update))


class VehicleSelect(TourEntity, SelectEntity):
    """Le deux-roues dont on suit le traceur et qui reçoit les kilomètres."""

    def __init__(self, manager: TourManager) -> None:
        super().__init__(manager, "deux_roues")

    def _names(self) -> dict[str, str | None]:
        """Nom affiché → identifiant (None : le traceur choisi à l'ajout)."""
        names: dict[str, str | None] = {ORIGINAL: None}
        for key, vehicle in vehicles(self.manager.hass).items():
            name, number = vehicle.title, 2
            while name in names:
                name, number = f"{vehicle.title} ({number})", number + 1
            names[name] = key
        return names

    @property
    def options(self) -> list[str]:
        return list(self._names())

    @property
    def current_option(self) -> str:
        chosen = self.manager.vehicle_id
        return next(name for name, key in self._names().items() if key == chosen)

    async def async_select_option(self, option: str) -> None:
        if self.manager.tracker.active:
            raise ServiceValidationError(
                translation_domain=DOMAIN, translation_key="tour_in_progress"
            )
        self.manager.choose_vehicle(self._names()[option])
