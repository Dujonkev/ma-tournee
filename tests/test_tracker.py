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
    assert not t.update(T0, True, *HOME)
    # Départ
    assert t.update(T0 + timedelta(minutes=1), False, *_move(*HOME, 200))
    assert t.active
    # 2 km vers le nord en 4 minutes
    for i in range(1, 5):
        t.update(T0 + timedelta(minutes=1 + i), False, *_move(*HOME, 200 + i * 500))
    # Arrêt de 4 minutes (livraison)
    stop = _move(*HOME, 2200)
    for i in range(0, 5):
        t.update(T0 + timedelta(minutes=6 + i), False, *stop)
    assert t.state.current.stops == 1
    # Retour
    t.update(T0 + timedelta(minutes=20), True, *HOME)
    assert not t.active
    assert t.state.last is not None
    assert 1.9 < t.state.last.distance_m / 1000 < 2.2
    assert t.state.today.trips == 1
    assert t.state.today.stops == 1
    assert 18 * 60 <= t.state.today.seconds <= 20 * 60


def test_gps_jump_is_not_counted():
    t = TourTracker()
    t.roll_periods(T0)
    t.update(T0, False, *HOME)
    # 50 km en 10 secondes : impossible en scooter
    t.update(T0 + timedelta(seconds=10), False, *_move(*HOME, 50_000))
    assert t.state.today.distance_m == 0
    # La suite repart du nouveau point
    t.update(T0 + timedelta(minutes=2), False, *_move(*HOME, 50_500))
    assert 450 < t.state.today.distance_m < 550


def test_day_and_week_reset_and_persistence():
    t = TourTracker()
    t.roll_periods(T0)
    t.update(T0, False, *HOME)
    t.update(T0 + timedelta(minutes=2), False, *_move(*HOME, 1000))
    restored = TourTracker(TourState.from_dict(t.state.to_dict()))
    assert restored.state.today.distance_m == t.state.today.distance_m
    assert restored.active
    restored.roll_periods(T0 + timedelta(days=1))
    assert restored.state.today.distance_m == 0
    assert restored.state.this_week.distance_m > 0  # même semaine
