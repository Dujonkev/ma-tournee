"""Deux-roues de l'intégration Carnet deux-roues, si elle est installée."""

from __future__ import annotations

from typing import TYPE_CHECKING

from homeassistant.config_entries import ConfigEntry, ConfigEntryState
from homeassistant.helpers import device_registry as dr

if TYPE_CHECKING:
    from homeassistant.core import HomeAssistant

CARNET = "carnet_deux_roues"
SERVICE_ADD_DISTANCE = "add_distance"


def vehicles(hass: HomeAssistant) -> dict[str, ConfigEntry]:
    """Deux-roues qui ont un traceur, par identifiant."""
    return {
        entry.entry_id: entry
        for entry in hass.config_entries.async_entries(CARNET, include_disabled=False)
        if entry.options.get("tracker")
    }


def _carnet_device(registry: dr.DeviceRegistry, entry_id: str) -> dr.DeviceEntry | None:
    """Appareil du carnet, sans l'API `async_get_device` dépréciée en HA 2027.1."""
    identifier = (CARNET, entry_id)
    if hasattr(registry, "async_get_device_by_identifier"):
        return registry.async_get_device_by_identifier(identifier, entry_id)
    return registry.async_get_device(identifiers={identifier})


def add_distance(hass: HomeAssistant, entry_id: str, kilometers: float) -> bool:
    """Envoie des km au carnet. Faux s'il n'est pas prêt : à renvoyer plus tard."""
    entry = hass.config_entries.async_get_entry(entry_id)
    device = _carnet_device(dr.async_get(hass), entry_id)
    if (
        entry is None
        or entry.state is not ConfigEntryState.LOADED
        or device is None
        or not hass.services.has_service(CARNET, SERVICE_ADD_DISTANCE)
    ):
        return False
    hass.async_create_task(
        hass.services.async_call(
            CARNET, SERVICE_ADD_DISTANCE, {"device_id": device.id, "distance": kilometers}
        )
    )
    return True
