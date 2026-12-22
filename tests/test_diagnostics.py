"""Diagnostics : contenu utile et positions masquées."""

from pytest_homeassistant_custom_component.common import MockConfigEntry

from custom_components.ma_tournee.const import DOMAIN
from custom_components.ma_tournee.diagnostics import async_get_config_entry_diagnostics

TRACKER = "device_tracker.scooter"


async def test_diagnostics_hide_positions(hass):
    hass.states.async_set(
        TRACKER, "not_home", {"latitude": 43.55, "longitude": 6.97, "gps_accuracy": 8}
    )
    entry = MockConfigEntry(
        domain=DOMAIN, title="Ma tournée", unique_id=TRACKER, data={"tracker": TRACKER}
    )
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    await hass.async_block_till_done()

    diag = await async_get_config_entry_diagnostics(hass, entry)

    assert diag["tracker"]["entity_id"] == TRACKER
    assert diag["tracker"]["gps_accuracy"] == 8
    assert "43.55" not in str(diag)
    assert diag["state"]["last_lat"] in (None, "**REDACTED**")


async def test_diagnostics_hide_stop_details(hass):
    hass.states.async_set(
        TRACKER, "not_home", {"latitude": 43.55, "longitude": 6.97, "gps_accuracy": 8}
    )
    entry = MockConfigEntry(
        domain=DOMAIN, title="Ma tournée", unique_id=TRACKER, data={"tracker": TRACKER}
    )
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    await hass.async_block_till_done()
    await hass.services.async_call(
        DOMAIN,
        "add_stop",
        {"latitude": 43.61, "longitude": 7.01, "name": "M. Martin", "note": "Code 1234"},
        blocking=True,
    )
    await hass.services.async_call(DOMAIN, "end_tour", {}, blocking=True)
    await hass.services.async_call(DOMAIN, "add_stop", {"note": "Code 9876"}, blocking=True)

    diag = await async_get_config_entry_diagnostics(hass, entry)

    text = str(diag)
    for secret in ("M. Martin", "Code 1234", "Code 9876", "43.61", "43.55"):
        assert secret not in text
    assert diag["state"]["history_count"] == 1
    assert "history" not in diag["state"]
    assert diag["state"]["current"]["track"] in ([], "**REDACTED**")
