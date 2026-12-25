"""Choix du deux-roues, avec Carnet deux-roues."""

from datetime import timedelta

from homeassistant.config_entries import ConfigEntryState
from homeassistant.exceptions import ServiceValidationError
from homeassistant.helpers import device_registry as dr, entity_registry as er
import pytest
from pytest_homeassistant_custom_component.common import MockConfigEntry, async_mock_service

from custom_components.ma_tournee.const import DOMAIN

ORIGINAL = "device_tracker.origine"
CARNET = "carnet_deux_roues"
LAT, LON = 43.5482, 6.9727


def _pos(hass, tracker, state, meters=0):
    hass.states.async_set(
        tracker,
        state,
        {"latitude": LAT + meters / 111_111, "longitude": LON, "gps_accuracy": 10},
    )


def _vehicle(hass, name, tracker):
    entry = MockConfigEntry(
        domain=CARNET, title=name, options={"tracker": tracker}, state=ConfigEntryState.LOADED
    )
    entry.add_to_hass(hass)
    device = dr.async_get(hass).async_get_or_create(
        config_entry_id=entry.entry_id, identifiers={(CARNET, entry.entry_id)}, name=name
    )
    _pos(hass, tracker, "home")
    return entry, device


async def _setup(hass):
    _pos(hass, ORIGINAL, "home")
    entry = MockConfigEntry(
        domain=DOMAIN, title="Ma tournée", unique_id=ORIGINAL, data={"tracker": ORIGINAL}
    )
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    await hass.async_block_till_done()
    return entry


def _select(hass, entry):
    return er.async_get(hass).async_get_entity_id("select", DOMAIN, f"{entry.entry_id}_deux_roues")


async def _choose(hass, entry, option):
    await hass.services.async_call(
        "select",
        "select_option",
        {"entity_id": _select(hass, entry), "option": option},
        blocking=True,
    )
    await hass.async_block_till_done()


async def test_without_carnet(hass):
    """Sans Carnet deux-roues, rien de plus."""
    entry = await _setup(hass)
    assert _select(hass, entry) is None


async def test_distance_goes_to_the_chosen_vehicle(hass, freezer):
    """Le traceur et les km suivent le scooter choisi, et lui seul."""
    calls = async_mock_service(hass, CARNET, "add_distance")
    entry = await _setup(hass)
    _black, black_device = _vehicle(hass, "Noir", "person.noir")
    _white, white_device = _vehicle(hass, "Blanc", "person.blanc")
    await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    state = hass.states.get(_select(hass, entry))
    assert state.state == "original"
    assert state.attributes["options"] == ["original", "Noir", "Blanc"]

    async def ride(tracker):
        for meters in (300, 1300, 2300):
            freezer.tick(timedelta(minutes=2))
            _pos(hass, tracker, "not_home", meters)
            await hass.async_block_till_done()
        assert entry.runtime_data.tracker.active is True
        freezer.tick(timedelta(minutes=4))
        _pos(hass, tracker, "home")
        await hass.async_block_till_done()

    # Le traceur d'origine : aucun carnet.
    await ride(ORIGINAL)
    assert not calls

    await _choose(hass, entry, "Noir")
    assert entry.runtime_data.tracker_entity == "person.noir"
    _pos(hass, ORIGINAL, "not_home", 5000)
    await hass.async_block_till_done()
    assert not entry.runtime_data.tracker.active
    await ride("person.noir")
    assert {call.data["device_id"] for call in calls} == {black_device.id}
    assert sum(call.data["distance"] for call in calls) == pytest.approx(4.6, abs=0.05)
    assert entry.runtime_data.tracker.state.last.vehicle == "Noir"

    calls.clear()
    await _choose(hass, entry, "Blanc")
    await ride("person.blanc")
    assert {call.data["device_id"] for call in calls} == {white_device.id}


async def test_no_change_during_a_tour(hass, freezer):
    """Pendant une tournée, le changement est refusé."""
    entry = await _setup(hass)
    _vehicle(hass, "Noir", "person.noir")
    await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    freezer.tick(timedelta(minutes=1))
    _pos(hass, ORIGINAL, "not_home", 400)
    await hass.async_block_till_done()
    with pytest.raises(ServiceValidationError):
        await _choose(hass, entry, "Noir")
    assert entry.runtime_data.vehicle_id is None


async def test_vehicle_already_away(hass, freezer):
    """Un scooter garé ailleurs n'ouvre pas de tournée quand on le choisit."""
    entry = await _setup(hass)
    _vehicle(hass, "Noir", "person.noir")
    _pos(hass, "person.noir", "not_home", 5000)
    await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    await _choose(hass, entry, "Noir")
    freezer.tick(timedelta(minutes=5))
    _pos(hass, "person.noir", "not_home", 5010)
    await hass.async_block_till_done()
    assert not entry.runtime_data.tracker.active
    assert entry.runtime_data.tracker.state.today.trips == 0


async def test_options_keep_the_choice_and_removed_vehicle(hass):
    """Les réglages gardent le choix ; un deux-roues supprimé rend le traceur d'origine."""
    entry = await _setup(hass)
    vehicle, _device = _vehicle(hass, "Noir", "person.noir")
    await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    await _choose(hass, entry, "Noir")
    result = await hass.config_entries.options.async_init(entry.entry_id)
    await hass.config_entries.options.async_configure(
        result["flow_id"], {"stop_minutes": 4, "consumption": 40, "max_accuracy": 100}
    )
    await hass.async_block_till_done()
    assert entry.runtime_data.vehicle_id == vehicle.entry_id
    vehicle.mock_state(hass, ConfigEntryState.NOT_LOADED)
    await hass.config_entries.async_remove(vehicle.entry_id)
    await hass.async_block_till_done()
    assert entry.runtime_data.tracker_entity == ORIGINAL
    assert _select(hass, entry) is None
