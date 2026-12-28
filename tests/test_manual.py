"""Tournées pilotées à la main (appli, actions) et historique."""

from datetime import UTC, datetime, timedelta

import pytest

from custom_components.ma_tournee.const import MAX_HISTORY
from custom_components.ma_tournee.tracker import TourError, TourState, TourTracker

T0 = datetime(2026, 12, 10, 18, 0, tzinfo=UTC)
HOME = (43.5482, 6.9727)
WORK = (43.5814, 6.9975)


def _north(lat, lon, meters):
    return lat + meters / 111_111, lon


def test_manual_tour_with_stops_goes_to_history():
    t = TourTracker(stop_minutes=3, has_work=True)
    t.roll_periods(T0)
    t.update(T0, "work", *WORK)
    assert t.start_manual(T0 + timedelta(minutes=1), *WORK)
    assert t.active and t.state.manual_tour
    assert not t.start_manual(T0 + timedelta(minutes=2))  # déjà en cours

    stop = t.add_delivery(
        T0 + timedelta(minutes=5), *_north(*WORK, 1500), name="Cde 42", note="3e étage", tip=2.5
    )
    assert stop["name"] == "Cde 42" and stop["tip"] == 2.5 and "kind" not in stop
    assert t.state.current.stops == 1
    assert t.state.today.stops == 1

    # Repasser au travail ne termine pas une tournée manuelle.
    t.update(T0 + timedelta(minutes=10), "work", *WORK)
    assert t.active

    trip = t.end_manual(T0 + timedelta(minutes=12), "work")
    assert trip is not None and trip.end
    assert not t.active and not t.state.manual_tour
    assert t.state.last is trip
    assert len(t.state.history) == 1
    saved = t.state.history[0]
    assert saved["manual"] is True
    assert saved["deliveries"][0]["note"] == "3e étage"
    assert t.end_manual(T0 + timedelta(minutes=13)) is None  # plus rien en cours


def test_gps_does_not_double_count_a_manual_stop():
    t = TourTracker(stop_minutes=3)
    t.roll_periods(T0)
    t.update(T0, "home", *HOME)
    spot = _north(*HOME, 1000)
    t.update(T0 + timedelta(minutes=1), "away", *spot)
    t.add_delivery(T0 + timedelta(minutes=2), *spot)
    for i in range(3, 9):
        t.update(T0 + timedelta(minutes=i), "away", *spot)
    assert t.state.current.stops == 1


def test_add_stop_starts_a_tour_and_end_away_holds_auto_restart():
    t = TourTracker(stop_minutes=3)
    t.roll_periods(T0)
    t.update(T0, "home", *HOME)
    far = _north(*HOME, 3000)
    t.add_delivery(T0 + timedelta(minutes=1), *far)
    assert t.active and t.state.manual_tour

    t.end_manual(T0 + timedelta(minutes=2), "away")
    assert t.state.hold_auto
    # Le GPS continue loin de la maison : pas de nouvelle tournée.
    t.update(T0 + timedelta(minutes=3), "away", *_north(*HOME, 2500))
    assert not t.active
    # Retour à la maison, puis nouveau départ : la détection reprend.
    t.update(T0 + timedelta(minutes=10), "home", *HOME)
    assert not t.state.hold_auto
    t.update(T0 + timedelta(minutes=11), "away", *_north(*HOME, 300))
    assert t.active and not t.state.manual_tour


def test_gps_tour_becomes_manual_and_history_is_capped():
    t = TourTracker()
    t.roll_periods(T0)
    t.update(T0, "home", *HOME)
    t.update(T0 + timedelta(minutes=1), "away", *_north(*HOME, 300))
    assert t.active and not t.state.manual_tour
    assert t.start_manual(T0 + timedelta(minutes=2))  # reprise en main
    assert t.state.manual_tour and t.state.current.manual

    t.state.history = [{"start": "x"}] * (MAX_HISTORY + 5)
    t.end_manual(T0 + timedelta(minutes=3), "home")
    assert len(t.state.history) == MAX_HISTORY
    assert t.state.history[-1]["manual"] is True


def test_old_storage_still_loads():
    old = TourState().to_dict()
    for key in ("manual_tour", "hold_auto", "history"):
        old.pop(key)
    old["current"] = {"start": T0.isoformat(), "distance_m": 10.0, "stops": 1}
    old["mode"] = "tournee"
    old["unknown_future_key"] = 1
    state = TourState.from_dict(old)
    assert state.history == [] and not state.manual_tour
    assert state.current.deliveries == [] and not state.current.manual


def test_tips_are_summed_for_today_and_week():
    t = TourTracker(stop_minutes=3, has_work=True)
    t.roll_periods(T0)
    t.update(T0, "work", *WORK)
    t.add_delivery(T0 + timedelta(minutes=5), *_north(*WORK, 800), tip=2.5)
    t.add_delivery(T0 + timedelta(minutes=9), *_north(*WORK, 1600), tip="1,5")  # illisible : ignoré
    t.add_delivery(T0 + timedelta(minutes=12), *_north(*WORK, 2400), tip="3")
    t.add_delivery(T0 + timedelta(minutes=15), *_north(*WORK, 3200))
    assert t.state.today.tips == 5.5
    assert t.state.this_week.tips == 5.5
    assert t.state.today.stops == 4

    # Le lendemain, le jour repart à zéro mais pas la semaine.
    t.roll_periods(T0 + timedelta(days=1))
    assert t.state.today.tips == 0
    assert t.state.this_week.tips == 5.5

    # Les pourboires survivent à un redémarrage (sauvegarde / rechargement).
    restored = TourState.from_dict(t.state.to_dict())
    assert restored.this_week.tips == 5.5


def test_end_manual_counts_final_gps_leg_and_start_clears_hold_auto():
    t = TourTracker(stop_minutes=3)
    t.roll_periods(T0)
    t.start_manual(T0, *HOME)
    far = _north(*HOME, 1500)
    # Fin manuelle avec coordonnées courantes : le dernier tronçon est compté.
    trip = t.end_manual(T0 + timedelta(minutes=5), "away", *far)
    assert trip is not None
    assert 1450 < trip.distance_m < 1550
    assert t.state.hold_auto is True

    # Un nouveau démarrage manuel lève hold_auto immédiatement.
    assert t.start_manual(T0 + timedelta(minutes=6), *far)
    assert t.state.hold_auto is False


def test_edit_and_delete_stop_updates_totals():
    t = TourTracker(stop_minutes=3)
    t.roll_periods(T0)
    t.add_delivery(T0, *_north(*HOME, 500), name="Cde 1", tip=2.0, kind="Livraison")
    t.add_delivery(T0 + timedelta(minutes=5), *_north(*HOME, 1000), name="Cde 2", tip=3.0)
    assert t.state.today.tips == 5.0
    assert t.state.today.stops == 2

    edited = t.edit_stop(0, name="Cde 1 bis", note="Code 99", tip=4.5)
    assert edited["name"] == "Cde 1 bis"
    assert edited["note"] == "Code 99"
    assert t.state.today.tips == 7.5
    assert t.state.this_week.tips == 7.5
    assert t.state.this_month.tips == 7.5

    removed = t.delete_stop(1)
    assert removed["name"] == "Cde 2"
    assert t.state.today.tips == 4.5
    assert t.state.today.stops == 1
    assert t.state.current.stops == 1

    # Édition d'une tournée terminée dans l'historique (tour_index=0).
    t.end_manual(T0 + timedelta(minutes=12), "home", *HOME)
    t.edit_stop(0, tour_index=0, tip=1.5)
    assert t.state.today.tips == 1.5
    assert t.state.last.deliveries[0]["tip"] == 1.5

    with pytest.raises(TourError):
        t.edit_stop(99, tour_index=0, note="nope")


def test_delete_tour_and_reclassify_last_tour():
    t = TourTracker(stop_minutes=3, has_work=True)
    t.roll_periods(T0)
    # Tournée 1
    t.start_manual(T0, *WORK)
    t.update(T0 + timedelta(minutes=5), "away", *_north(*WORK, 2000))
    t.add_delivery(T0 + timedelta(minutes=6), *_north(*WORK, 2000), tip=5.0)
    t.end_manual(T0 + timedelta(minutes=10), "work", *WORK)

    # Tournée 2 (qui sera reclassée en trajet)
    t.start_manual(T0 + timedelta(minutes=20), *WORK)
    t.update(T0 + timedelta(minutes=25), "away", *_north(*WORK, -2000))
    t.end_manual(T0 + timedelta(minutes=30), "home", *HOME)

    assert t.state.today.trips == 2
    assert len(t.state.history) == 2

    t.reclassify_last_tour()
    assert len(t.state.history) == 1
    assert t.state.today.trips == 1
    assert t.state.today.commute_distance_m > 1900
    assert t.state.today.commute_seconds == 600
    assert t.state.last is not None
    assert t.state.last.start == T0.isoformat()

    # Suppression de la dernière tournée restante.
    t.delete_tour(0)
    assert len(t.state.history) == 0
    assert t.state.last is None
    assert t.state.today.trips == 0
    assert t.state.today.stops == 0
    assert t.state.today.tips == 0

    with pytest.raises(TourError):
        t.delete_tour(0)
    with pytest.raises(TourError):
        t.reclassify_last_tour()


def test_disable_auto_stops_via_toggle_and_zero_minutes():
    """Désactiver les arrêts automatiques (set_auto_stops ou stop_minutes=0) empêche tout arrêt GPS."""
    t = TourTracker(stop_minutes=3)
    t.roll_periods(T0)
    t.start_manual(T0, 43.55, 6.97)
    assert t.set_auto_stops(False) is False

    t.update(T0 + timedelta(minutes=1), "away", 43.555, 6.975)
    t.update(T0 + timedelta(minutes=10), "away", 43.555, 6.975)
    t.tick(T0 + timedelta(minutes=11))
    t.update(T0 + timedelta(minutes=12), "away", 43.57, 6.99)
    assert t.state.current.stops == 0
    assert t.state.today.stops == 0

    t.add_delivery(T0 + timedelta(minutes=13), 43.57, 6.99, name="Client A", tip=2.0)
    assert t.state.current.stops == 1
    assert t.state.today.stops == 1

    assert t.set_auto_stops(True) is True
    t.update(T0 + timedelta(minutes=14), "away", 43.58, 7.00)
    t.tick(T0 + timedelta(minutes=18))
    assert t.state.current.stops == 2

    t0 = TourTracker(stop_minutes=0)
    t0.roll_periods(T0)
    t0.start_manual(T0, 43.55, 6.97)
    t0.update(T0 + timedelta(minutes=1), "away", 43.555, 6.975)
    t0.tick(T0 + timedelta(minutes=15))
    t0.update(T0 + timedelta(minutes=16), "away", 43.57, 6.99)
    assert t0.state.current.stops == 0
    assert t0.set_auto_stops(True) is False
