"""Intégration complète dans Home Assistant."""

from datetime import timedelta

from pytest_homeassistant_custom_component.common import MockConfigEntry, async_fire_time_changed

from homeassistant.helpers import entity_registry as er

from custom_components.ma_tournee.const import DOMAIN

TRACKER = "device_tracker.scooter"
HOME = (43.5482, 6.9727)


def _eid(hass, domain, key, entry):
    return er.async_get(hass).async_get_entity_id(domain, DOMAIN, f"{entry.entry_id}_{key}")


def _pos(hass, state, meters_north, accuracy=10):
    hass.states.async_set(
        TRACKER,
        state,
        {"latitude": HOME[0] + meters_north / 111_111, "longitude": HOME[1], "gps_accuracy": accuracy},
    )


async def test_tour_in_home_assistant(hass, freezer):
    _pos(hass, "home", 0)
    entry = MockConfigEntry(domain=DOMAIN, title="Ma tournée", unique_id=TRACKER, data={"tracker": TRACKER})
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    await hass.async_block_till_done()
    on_tour = _eid(hass, "binary_sensor", "en_tournee", entry)
    assert hass.states.get(on_tour).state == "off"

    _pos(hass, "not_home", 300)
    await hass.async_block_till_done()
    assert hass.states.get(on_tour).state == "on"
    for i in range(1, 4):
        freezer.tick(timedelta(minutes=1))
        _pos(hass, "not_home", 300 + i * 1000)
        await hass.async_block_till_done()
    # Position imprécise : ignorée pour les km
    freezer.tick(timedelta(minutes=1))
    _pos(hass, "not_home", 9000, accuracy=900)
    await hass.async_block_till_done()
    distance = float(hass.states.get(_eid(hass, "sensor", "distance_aujourdhui", entry)).state)
    assert 2.9 < distance < 3.1

    freezer.tick(timedelta(minutes=5))
    async_fire_time_changed(hass)
    _pos(hass, "home", 0)
    await hass.async_block_till_done()
    assert hass.states.get(on_tour).state == "off"
    last = hass.states.get(_eid(hass, "sensor", "derniere_tournee_distance", entry))
    # 3 km à l'aller + 3,3 km de retour ; la position imprécise à 9 km est ignorée.
    assert 6.2 < float(last.state) < 6.4
    assert hass.states.get(_eid(hass, "sensor", "tournees_aujourdhui", entry)).state == "1"
    energy = float(hass.states.get(_eid(hass, "sensor", "energie_aujourdhui", entry)).state)
    assert 0.24 < energy < 0.26  # 6,3 km × 40 Wh/km
    assert await hass.config_entries.async_unload(entry.entry_id)


async def test_config_flow(hass):
    result = await hass.config_entries.flow.async_init(DOMAIN, context={"source": "user"})
    assert result["type"] == "form"
    result = await hass.config_entries.flow.async_configure(
        result["flow_id"],
        {"name": "Tournée Cosmo", "tracker": TRACKER, "stop_minutes": 3, "consumption": 40, "max_accuracy": 100},
    )
    assert result["type"] == "create_entry"
    assert result["title"] == "Tournée Cosmo"


async def test_work_zone_splits_commute(hass, freezer):
    hass.states.async_set(
        "zone.cosmo", "0", {"latitude": 43.5813, "longitude": 6.9975, "radius": 40, "friendly_name": "Cosmo"}
    )
    _pos(hass, "home", 0)
    entry = MockConfigEntry(
        domain=DOMAIN, title="Ma tournée", unique_id=TRACKER,
        data={"tracker": TRACKER}, options={"work_zone": "zone.cosmo"},
    )
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    await hass.async_block_till_done()
    commuting = _eid(hass, "binary_sensor", "en_trajet", entry)
    on_tour = _eid(hass, "binary_sensor", "en_tournee", entry)

    _pos(hass, "not_home", 500)
    await hass.async_block_till_done()
    assert hass.states.get(commuting).state == "on"
    assert hass.states.get(on_tour).state == "off"

    freezer.tick(timedelta(minutes=8))
    hass.states.async_set(
        TRACKER, "Cosmo", {"latitude": 43.5813, "longitude": 6.9975, "gps_accuracy": 10}
    )
    await hass.async_block_till_done()
    assert hass.states.get(commuting).state == "off"
    commute_km = float(hass.states.get(_eid(hass, "sensor", "trajet_distance_aujourdhui", entry)).state)
    assert commute_km > 3
    assert float(hass.states.get(_eid(hass, "sensor", "distance_aujourdhui", entry)).state) == 0

    freezer.tick(timedelta(minutes=5))
    hass.states.async_set(
        TRACKER, "not_home", {"latitude": 43.5813 + 0.01, "longitude": 6.9975, "gps_accuracy": 10}
    )
    await hass.async_block_till_done()
    assert hass.states.get(on_tour).state == "on"
    assert await hass.config_entries.async_unload(entry.entry_id)
