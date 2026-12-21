"""Issues de réparation lorsque le traceur ou la zone de travail disparaît."""

from __future__ import annotations

from typing import TYPE_CHECKING

from homeassistant.core import HomeAssistant
from homeassistant.helpers import issue_registry as ir

from .const import DOMAIN, ISSUE_TRACKER_MISSING, ISSUE_WORK_ZONE_MISSING

if TYPE_CHECKING:
    from . import TourManager


def _issue_id(kind: str, entry_id: str) -> str:
    return f"{kind}_{entry_id}"


def async_check_repairs(hass: HomeAssistant, manager: TourManager) -> None:
    """Crée ou supprime les issues de réparation selon l'état des entités surveillées."""
    entry_id = manager.entry.entry_id
    entry_title = manager.entry.title

    tracker_issue = _issue_id(ISSUE_TRACKER_MISSING, entry_id)
    tracker_state = hass.states.get(manager.tracker_entity)
    if tracker_state is None:
        ir.async_create_issue(
            hass,
            DOMAIN,
            tracker_issue,
            is_fixable=False,
            severity=ir.IssueSeverity.WARNING,
            translation_key=ISSUE_TRACKER_MISSING,
            translation_placeholders={
                "entity_id": manager.tracker_entity,
                "entry_title": entry_title,
            },
        )
    else:
        ir.async_delete_issue(hass, DOMAIN, tracker_issue)

    work_issue = _issue_id(ISSUE_WORK_ZONE_MISSING, entry_id)
    work_zone = manager.work_zone
    if work_zone and hass.states.get(work_zone) is None:
        ir.async_create_issue(
            hass,
            DOMAIN,
            work_issue,
            is_fixable=False,
            severity=ir.IssueSeverity.WARNING,
            translation_key=ISSUE_WORK_ZONE_MISSING,
            translation_placeholders={
                "entity_id": work_zone,
                "entry_title": entry_title,
            },
        )
    else:
        ir.async_delete_issue(hass, DOMAIN, work_issue)


def async_clear_repairs(hass: HomeAssistant, entry_id: str) -> None:
    """Supprime toutes les issues liées à une entrée de configuration."""
    ir.async_delete_issue(hass, DOMAIN, _issue_id(ISSUE_TRACKER_MISSING, entry_id))
    ir.async_delete_issue(hass, DOMAIN, _issue_id(ISSUE_WORK_ZONE_MISSING, entry_id))
