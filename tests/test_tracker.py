"""Logique de tournée, sans Home Assistant."""

from datetime import UTC, datetime, timedelta

from custom_components.ma_tournee.tracker import TourState, TourTracker, haversine_m

T0 = datetime(2026, 12, 10, 18, 0, tzinfo=UTC)
HOME = (43.5482, 6.9727)


def _move(lat, lon, meters_north):
    return lat + meters_north / 111_111, lon


def test_haversine():
    assert abs(haversine_m(43.55, 7.0, 43.56, 7.0) - 1112) < 5


def test_full_tour():
    t = TourTracker(stop_minutes=3)
    t.roll_periods(T0)
    t.update(T0, "home", *HOME)
    # Départ
    assert t.update(T0 + timedelta(minutes=1), "away", *_move(*HOME, 200))
    assert t.active
    # 2 km vers le nord en 4 minutes
    for i in range(1, 5):
        t.update(T0 + timedelta(minutes=1 + i), "away", *_move(*HOME, 200 + i * 500))
    # Arrêt de 4 minutes (livraison)
    stop = _move(*HOME, 2200)
    for i in range(0, 5):
        t.update(T0 + timedelta(minutes=6 + i), "away", *stop)
    assert t.state.current.stops == 1
    # Retour
    t.update(T0 + timedelta(minutes=20), "home", *HOME)
    assert not t.active
    assert t.state.last is not None
    assert 4.0 < t.state.last.distance_m / 1000 < 4.4  # aller + retour
    assert t.state.today.trips == 1
    assert t.state.today.stops == 1
    assert 18 * 60 <= t.state.today.seconds <= 20 * 60


def test_gps_jump_is_not_counted():
    t = TourTracker()
    t.roll_periods(T0)
    t.update(T0, "away", *HOME)
    # 50 km en 10 secondes : impossible en scooter
    t.update(T0 + timedelta(seconds=10), "away", *_move(*HOME, 50_000))
    assert t.state.today.distance_m == 0
    # La suite repart du nouveau point
    t.update(T0 + timedelta(minutes=2), "away", *_move(*HOME, 50_500))
    assert 450 < t.state.today.distance_m < 550


def test_day_and_week_reset_and_persistence():
    t = TourTracker()
    t.roll_periods(T0)
    t.update(T0, "away", *HOME)
    t.update(T0 + timedelta(minutes=2), "away", *_move(*HOME, 1000))
    restored = TourTracker(TourState.from_dict(t.state.to_dict()))
    assert restored.state.today.distance_m == t.state.today.distance_m
    assert restored.active
    restored.roll_periods(T0 + timedelta(days=1))
    assert restored.state.today.distance_m == 0
    assert restored.state.this_week.distance_m > 0  # même semaine


WORK = (43.5813, 6.9975)


def test_commute_counted_apart_from_tour():
    t = TourTracker(stop_minutes=3, has_work=True)
    t.roll_periods(T0)
    t.update(T0, "home", *HOME)
    # Maison → Cosmo : trajet (pas une tournée)
    t.update(T0 + timedelta(minutes=1), "away", *_move(*HOME, 300))
    assert t.commuting and not t.active
    t.update(T0 + timedelta(minutes=5), "away", *_move(*HOME, 3300))
    t.update(T0 + timedelta(minutes=9), "work", *WORK)
    assert t.state.today.trips == 0
    assert t.state.today.commute_distance_m / 1000 > 2.9
    assert t.state.today.distance_m == 0
    # Cosmo → livraison → Cosmo : tournée
    t.update(T0 + timedelta(minutes=20), "away", *_move(*WORK, 200))
    assert t.active
    t.update(T0 + timedelta(minutes=24), "away", *_move(*WORK, 1200))
    t.update(T0 + timedelta(minutes=30), "work", *WORK)
    assert not t.active
    assert t.state.today.trips == 1
    assert 1.9 < t.state.today.distance_m / 1000 < 2.3  # aller-retour
    assert t.state.last is not None
    # Cosmo → maison : trajet
    commute_before = t.state.today.commute_distance_m
    tour_km = t.state.today.distance_m
    t.update(T0 + timedelta(minutes=60), "away", *_move(*WORK, -300))
    t.update(T0 + timedelta(minutes=64), "away", *_move(*WORK, -3000))
    t.update(T0 + timedelta(minutes=70), "home", *HOME)
    # Retour sans arrêt : reclassé en trajet, la tournée ne bouge pas.
    assert t.state.today.trips == 1
    assert abs(t.state.today.distance_m - tour_km) < 0.01
    assert t.state.today.commute_distance_m > commute_before + 2500



def _overnight_work_commute(start: datetime) -> TourTracker:
    t = TourTracker(has_work=True)
    t.roll_periods(start)
    t.update(start, "work", *WORK)
    t.update(start + timedelta(minutes=1), "away", *_move(*WORK, 200))
    t.update(start + timedelta(minutes=4), "away", *_move(*WORK, 2000))

    after_midnight = start + timedelta(minutes=6)
    t.roll_periods(after_midnight)
    t.update(after_midnight, "away", *_move(*WORK, 2600))
    t.update(after_midnight + timedelta(minutes=6), "home", *HOME)
    return t


def test_overnight_commute_reclassifies_only_current_day_and_week():
    start = datetime(2026, 12, 10, 23, 55, tzinfo=UTC)
    t = _overnight_work_commute(start)

    assert t.state.today.trips == 0
    assert t.state.today.distance_m == 0
    assert t.state.today.seconds == 0
    assert t.state.today.commute_distance_m > 0
    assert t.state.this_week.trips == 0
    assert t.state.this_week.distance_m == 0
    assert t.state.this_week.seconds == 0
    assert t.state.this_week.commute_distance_m > t.state.today.commute_distance_m


def test_overnight_commute_reclassification_after_week_rollover():
    start = datetime(2026, 12, 13, 23, 55, tzinfo=UTC)
    t = _overnight_work_commute(start)

    assert t.state.today.trips == 0
    assert t.state.today.distance_m == 0
    assert t.state.today.seconds == 0
    assert t.state.today.commute_distance_m > 0
    assert t.state.this_week.trips == 0
    assert t.state.this_week.distance_m == 0
    assert t.state.this_week.seconds == 0
    assert t.state.this_week.commute_distance_m > 0
