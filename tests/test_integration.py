"""Intégration complète dans Home Assistant."""

from unittest.mock import AsyncMock

from datetime import timedelta

from pytest_homeassistant_custom_component.common import MockConfigEntry, async_fire_time_changed

from homeassistant import config_entries
from homeassistant.helpers import entity_registry as er, issue_registry as ir

from custom_components.ma_tournee.const import DOMAIN, ISSUE_TRACKER_MISSING

TRACKER = "device_tracker.scooter"
HOME = (43.5482, 6.9727)


def _eid(hass, domain, key, entry):
    return er.async_get(hass).async_get_entity_id(domain, DOMAIN, f"{entry.entry_id}_{key}")


def _pos(hass, state, meters_north, accuracy=10):
    hass.states.async_set(
        TRACKER,
        state,
        {
            "latitude": HOME[0] + meters_north / 111_111,
            "longitude": HOME[1],
            "gps_accuracy": accuracy,
        },
    )


async def test_tour_in_home_assistant(hass, freezer):
    _pos(hass, "home", 0)
    entry = MockConfigEntry(
        domain=DOMAIN, title="Ma tournée", unique_id=TRACKER, data={"tracker": TRACKER}
    )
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
        {
            "name": "Tournée Cosmo",
            "tracker": TRACKER,
            "stop_minutes": 3,
            "consumption": 40,
            "max_accuracy": 100,
        },
    )
    assert result["type"] == "create_entry"
    assert result["title"] == "Tournée Cosmo"


async def test_work_zone_splits_commute(hass, freezer):
    hass.states.async_set(
        "zone.cosmo",
        "0",
        {"latitude": 43.5813, "longitude": 6.9975, "radius": 40, "friendly_name": "Cosmo"},
    )
    _pos(hass, "home", 0)
    entry = MockConfigEntry(
        domain=DOMAIN,
        title="Ma tournée",
        unique_id=TRACKER,
        data={"tracker": TRACKER},
        options={"work_zone": "zone.cosmo"},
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
    commute_km = float(
        hass.states.get(_eid(hass, "sensor", "trajet_distance_aujourdhui", entry)).state
    )
    assert commute_km > 3
    assert float(hass.states.get(_eid(hass, "sensor", "distance_aujourdhui", entry)).state) == 0

    freezer.tick(timedelta(minutes=5))
    hass.states.async_set(
        TRACKER, "not_home", {"latitude": 43.5813 + 0.01, "longitude": 6.9975, "gps_accuracy": 10}
    )
    await hass.async_block_till_done()
    assert hass.states.get(on_tour).state == "on"
    assert await hass.config_entries.async_unload(entry.entry_id)


async def test_reconfigure_tracker_preserves_entry_id(hass, monkeypatch):
    _pos(hass, "home", 0)
    hass.states.async_set(
        "device_tracker.scooter_v2", "home", {"latitude": HOME[0], "longitude": HOME[1]}
    )
    entry = MockConfigEntry(
        domain=DOMAIN, title="Ma tournée", unique_id=TRACKER, data={"tracker": TRACKER}
    )
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    await hass.async_block_till_done()

    result = await hass.config_entries.flow.async_init(
        DOMAIN,
        context={"source": config_entries.SOURCE_RECONFIGURE, "entry_id": entry.entry_id},
    )
    assert result["type"] == "form"
    reload = AsyncMock(wraps=hass.config_entries.async_reload)
    monkeypatch.setattr(hass.config_entries, "async_reload", reload)
    result = await hass.config_entries.flow.async_configure(
        result["flow_id"], {"tracker": "device_tracker.scooter_v2"}
    )
    await hass.async_block_till_done()
    assert result["type"] == "abort"
    assert result["reason"] == "reconfigure_successful"
    assert reload.await_count == 1
    assert entry.data["tracker"] == "device_tracker.scooter_v2"
    assert entry.unique_id == "device_tracker.scooter_v2"
    assert await hass.config_entries.async_unload(entry.entry_id)


async def test_repairs_created_and_cleared_for_missing_tracker(hass):
    entry = MockConfigEntry(
        domain=DOMAIN, title="Ma tournée", unique_id=TRACKER, data={"tracker": TRACKER}
    )
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    await hass.async_block_till_done()

    issue_reg = ir.async_get(hass)
    issue_id = f"{ISSUE_TRACKER_MISSING}_{entry.entry_id}"
    assert issue_reg.async_get_issue(DOMAIN, issue_id) is not None

    _pos(hass, "home", 0)
    await hass.async_block_till_done()
    assert issue_reg.async_get_issue(DOMAIN, issue_id) is None
    assert await hass.config_entries.async_unload(entry.entry_id)


async def test_clearing_work_zone_removes_orphaned_commute_entities(hass):
    hass.states.async_set(
        "zone.cosmo",
        "0",
        {"latitude": 43.5813, "longitude": 6.9975, "radius": 40, "friendly_name": "Cosmo"},
    )
    _pos(hass, "home", 0)
    entry = MockConfigEntry(
        domain=DOMAIN,
        title="Ma tournée",
        unique_id=TRACKER,
        data={"tracker": TRACKER, "work_zone": "zone.cosmo"},
    )
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    await hass.async_block_till_done()
    assert _eid(hass, "binary_sensor", "en_trajet", entry) is not None
    assert _eid(hass, "sensor", "trajet_distance_aujourdhui", entry) is not None

    hass.config_entries.async_update_entry(
        entry,
        options={"work_zone": None, "stop_minutes": 3, "consumption": 40, "max_accuracy": 100},
    )
    await hass.async_block_till_done()
    assert _eid(hass, "binary_sensor", "en_trajet", entry) is None
    assert _eid(hass, "sensor", "trajet_distance_aujourdhui", entry) is None
    assert await hass.config_entries.async_unload(entry.entry_id)


async def test_new_sensors_state_classes_and_event_entity(hass, freezer):
    _pos(hass, "home", 0)
    entry = MockConfigEntry(
        domain=DOMAIN, title="Ma tournée", unique_id=TRACKER, data={"tracker": TRACKER}
    )
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    await hass.async_block_till_done()

    dist_state = hass.states.get(_eid(hass, "sensor", "distance_aujourdhui", entry))
    tips_state = hass.states.get(_eid(hass, "sensor", "pourboires_aujourdhui", entry))
    assert dist_state.attributes["state_class"] == "total"
    assert tips_state.attributes["state_class"] == "total"

    event_eid = _eid(hass, "event", "tour_event", entry)
    assert event_eid is not None

    await hass.services.async_call(DOMAIN, "start_tour", {}, blocking=True)
    await hass.async_block_till_done()
    assert hass.states.get(event_eid).attributes["event_type"] == "tour_started"

    freezer.tick(timedelta(minutes=10))
    _pos(hass, "not_home", 2000)
    await hass.services.async_call(DOMAIN, "add_stop", {"tip": 5.0}, blocking=True)
    await hass.async_block_till_done()
    assert hass.states.get(event_eid).attributes["event_type"] == "stop_detected"
    assert (
        float(hass.states.get(_eid(hass, "sensor", "tournee_en_cours_distance", entry)).state) > 1.9
    )
    assert (
        float(hass.states.get(_eid(hass, "sensor", "tournee_en_cours_duree", entry)).state) == 10.0
    )
    assert float(hass.states.get(_eid(hass, "sensor", "arrets_par_heure", entry)).state) > 0
    assert float(hass.states.get(_eid(hass, "sensor", "pourboires_par_heure", entry)).state) > 0
    assert (
        float(hass.states.get(_eid(hass, "sensor", "distance_moyenne_livraison", entry)).state)
        > 1.9
    )

    await hass.services.async_call(DOMAIN, "end_tour", {}, blocking=True)
    await hass.async_block_till_done()
    assert hass.states.get(event_eid).attributes["event_type"] == "tour_ended"
    assert await hass.config_entries.async_unload(entry.entry_id)
