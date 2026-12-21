"""Diagnostics Ma tournée (positions GPS masquées)."""

from __future__ import annotations

from typing import Any

from homeassistant.components.diagnostics import async_redact_data
from homeassistant.core import HomeAssistant

from . import TourConfigEntry, TourManager

# Les coordonnées permettent de retrouver le domicile et le lieu de travail.
TO_REDACT = {
    "last_lat",
    "last_lon",
    "anchor_lat",
    "anchor_lon",
    "start_lat",
    "start_lon",
    "latitude",
    "longitude",
    "track",
    # Infos perso saisies pour un arrêt (client, code de porte…).
    "name",
    "note",
}


async def async_get_config_entry_diagnostics(
    hass: HomeAssistant, entry: TourConfigEntry
) -> dict[str, Any]:
    """Diagnostics de l'entrée, sans position."""
    manager = entry.runtime_data
    tracker_state = hass.states.get(manager.tracker_entity)
    return {
        "entry": {
            "title": entry.title,
            "data": dict(entry.data),
            "options": dict(entry.options),
        },
        "tracker": {
            "entity_id": manager.tracker_entity,
            "available": tracker_state is not None,
            "state": tracker_state.state if tracker_state else None,
            "gps_accuracy": tracker_state.attributes.get("gps_accuracy") if tracker_state else None,
        },
        "work_zone": manager.work_zone,
        "consumption_wh_km": manager.consumption_wh_km,
        "state": _state(manager),
    }


def _state(manager: TourManager) -> dict[str, Any]:
    """État sans positions ni infos perso ; l'historique est seulement compté."""
    data = manager.tracker.state.to_dict()
    history = data.pop("history", [])
    data["history_count"] = len(history)
    return async_redact_data(data, TO_REDACT)
