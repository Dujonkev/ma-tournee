"""Actions start_tour, add_stop, end_tour et get_tours dans Home Assistant."""

from datetime import timedelta

import pytest
from pytest_homeassistant_custom_component.common import MockConfigEntry
import voluptuous as vol

from homeassistant.exceptions import ServiceValidationError
from homeassistant.helpers import entity_registry as er

from custom_components.ma_tournee.const import DOMAIN

TRACKER = "device_tracker.scooter"
HOME = (43.5482, 6.9727)


def _pos(hass, state, meters_north):
    hass.states.async_set(
        TRACKER,
        state,
        {"latitude": HOME[0] + meters_north / 111_111, "longitude": HOME[1], "gps_accuracy": 10},
    )


async def _setup(hass, tracker=TRACKER, unique_id=TRACKER):
    entry = MockConfigEntry(
        domain=DOMAIN, title="Ma tournée", unique_id=unique_id, data={"tracker": tracker}
    )
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    await hass.async_block_till_done()
    return entry


async def test_manual_tour_through_actions(hass, freezer):
    _pos(hass, "home", 0)
    entry = await _setup(hass)
    on_tour = er.async_get(hass).async_get_entity_id(
        "binary_sensor", DOMAIN, f"{entry.entry_id}_en_tournee"
    )

    result = await hass.services.async_call(
        DOMAIN, "start_tour", {}, blocking=True, return_response=True
    )
    assert result["started"] is True
    await hass.async_block_till_done()
    assert hass.states.get(on_tour).state == "on"

    freezer.tick(timedelta(minutes=4))
    stop = await hass.services.async_call(
        DOMAIN,
        "add_stop",
        {
            "latitude": 43.56,
            "longitude": 6.98,
            "gps_accuracy": 8,
            "name": "Cde 42",
            "note": "Code 1234",
            "tip": 3,
        },
        blocking=True,
        return_response=True,
    )
    assert stop["stop"]["latitude"] == 43.56 and stop["stop"]["tip"] == 3.0
    # Sans position : celle du traceur.
    _pos(hass, "not_home", 2000)
    await hass.services.async_call(
        DOMAIN, "add_stop", {"note": "Sans GPS du téléphone"}, blocking=True
    )

    # Un passage à la maison ne termine pas une tournée manuelle.
    _pos(hass, "home", 0)
    await hass.async_block_till_done()
    assert hass.states.get(on_tour).state == "on"

    freezer.tick(timedelta(minutes=6))
    ended = await hass.services.async_call(
        DOMAIN, "end_tour", {}, blocking=True, return_response=True
    )
    assert ended["ended"]["stops"] == 2
    assert ended["ended"]["tips"] == 3.0
    await hass.async_block_till_done()
    assert hass.states.get(on_tour).state == "off"

    tours = await hass.services.async_call(
        DOMAIN, "get_tours", {"limit": 5}, blocking=True, return_response=True
    )
    assert tours["on_tour"] is False and tours["current"] is None
    assert tours["history_total"] == 1
    trip = tours["history"][0]
    assert trip["manual"] is True and trip["duration_min"] == 10.0
    assert [d.get("note") for d in trip["deliveries"]] == ["Code 1234", "Sans GPS du téléphone"]
    assert trip["deliveries"][1]["latitude"] == pytest.approx(HOME[0] + 2000 / 111_111)
    assert tours["today"]["stops"] == 2 and tours["today"]["tours"] == 1

    # L'historique survit à un rechargement.
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    again = await hass.services.async_call(
        DOMAIN, "get_tours", {}, blocking=True, return_response=True
    )
    assert again["history_total"] == 1


async def test_validation_and_entry_choice(hass):
    _pos(hass, "home", 0)
    with pytest.raises(ServiceValidationError):
        await hass.services.async_call(DOMAIN, "end_tour", {}, blocking=True)  # rien de configuré

    first = await _setup(hass)
    hass.states.async_set(
        "device_tracker.velo", "home", {"latitude": HOME[0], "longitude": HOME[1]}
    )
    second = await _setup(hass, "device_tracker.velo", "device_tracker.velo")

    with pytest.raises(ServiceValidationError):
        await hass.services.async_call(DOMAIN, "start_tour", {}, blocking=True)  # laquelle ?
    with pytest.raises(ServiceValidationError):
        await hass.services.async_call(
            DOMAIN, "start_tour", {"config_entry_id": "nope"}, blocking=True
        )

    await hass.services.async_call(
        DOMAIN, "start_tour", {"config_entry_id": second.entry_id}, blocking=True
    )
    assert second.runtime_data.tracker.active
    assert not first.runtime_data.tracker.active

    with pytest.raises(vol.Invalid):  # latitude sans longitude
        await hass.services.async_call(
            DOMAIN,
            "add_stop",
            {"config_entry_id": second.entry_id, "latitude": 43.5},
            blocking=True,
        )


async def test_edit_delete_reclassify_and_export_gpx_services(hass, freezer):
    _pos(hass, "home", 0)
    await _setup(hass)

    await hass.services.async_call(DOMAIN, "start_tour", {}, blocking=True)
    freezer.tick(timedelta(minutes=5))
    _pos(hass, "not_home", 1500)
    await hass.services.async_call(
        DOMAIN, "add_stop", {"name": "Client 1", "tip": 2.0, "kind": "Livraison"}, blocking=True
    )

    edited = await hass.services.async_call(
        DOMAIN,
        "edit_stop",
        {"stop_index": 0, "name": "Client 1 bis", "tip": 4.5},
        blocking=True,
        return_response=True,
    )
    assert edited["stop"]["name"] == "Client 1 bis"
    assert edited["stop"]["tip"] == 4.5

    gpx = await hass.services.async_call(
        DOMAIN, "export_gpx", {}, blocking=True, return_response=True
    )
    assert 'version="1.1"' in gpx["gpx"]
    assert "Client 1 bis" in gpx["gpx"]
    assert gpx["filename"].endswith(".gpx")

    deleted_stop = await hass.services.async_call(
        DOMAIN, "delete_stop", {"stop_index": 0}, blocking=True, return_response=True
    )
    assert deleted_stop["deleted"]["name"] == "Client 1 bis"

    freezer.tick(timedelta(minutes=5))
    await hass.services.async_call(DOMAIN, "end_tour", {}, blocking=True)

    reclassified = await hass.services.async_call(
        DOMAIN, "reclassify_last_tour", {}, blocking=True, return_response=True
    )
    assert reclassified["reclassified"] is not None

    with pytest.raises(ServiceValidationError):
        await hass.services.async_call(DOMAIN, "delete_tour", {"tour_index": 0}, blocking=True)


async def test_daily_goals(hass, freezer):
    _pos(hass, "home", 0)
    entry = await _setup(hass)
    reg = er.async_get(hass)
    stops = reg.async_get_entity_id("number", DOMAIN, f"{entry.entry_id}_objectif_arrets")
    tips = reg.async_get_entity_id("number", DOMAIN, f"{entry.entry_id}_objectif_pourboires")
    reached = reg.async_get_entity_id("binary_sensor", DOMAIN, f"{entry.entry_id}_objectif_atteint")
    # Sans objectif fixé, rien n'est « atteint ».
    assert hass.states.get(reached).state != "on"

    for entity_id, value in ((stops, 1), (tips, 4)):
        await hass.services.async_call(
            "number", "set_value", {"entity_id": entity_id, "value": value}, blocking=True
        )
    await hass.services.async_call(DOMAIN, "add_stop", {"tip": 2}, blocking=True)
    await hass.async_block_till_done()
    assert hass.states.get(reached).state == "off"
    await hass.services.async_call(DOMAIN, "add_stop", {"tip": 2}, blocking=True)
    await hass.async_block_till_done()
    assert hass.states.get(reached).state == "on"
