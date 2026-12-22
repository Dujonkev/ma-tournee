"""Logique de tournée, sans Home Assistant."""

from datetime import UTC, datetime, timedelta, timezone
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from custom_components.ma_tournee.const import (
    EVENT_STOP_DETECTED,
    EVENT_TOUR_ENDED,
    EVENT_TOUR_STARTED,
    MAX_TRACK_POINTS,
)
from custom_components.ma_tournee.tracker import (
    TourState,
    TourTracker,
    Trip,
    haversine_m,
    trip_to_gpx,
)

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
    assert 4.3 < t.state.last.distance_m / 1000 < 4.5  # aller + retour complets : 4,4 km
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
    assert 2.3 < t.state.today.distance_m / 1000 < 2.5  # aller-retour complet : 2,4 km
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
    # Retour direct vers la maison (au sud du travail)
    t.update(start + timedelta(minutes=1), "away", *_move(*WORK, -200))
    t.update(start + timedelta(minutes=4), "away", *_move(*WORK, -2000))

    after_midnight = start + timedelta(minutes=6)
    t.roll_periods(after_midnight)
    t.update(after_midnight, "away", *_move(*WORK, -2600))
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


# --- Traceurs qui remontent peu de positions (ex. Google Localiser) -----------


def _sparse_ride(t, start, minutes, step_m, every_min=6, place="away", accuracy=10):
    """Avance vers le nord, une position toutes les ``every_min`` minutes, avec le tic de chaque minute."""
    lat, lon = start
    for m in range(1, minutes + 1):
        now = T0 + timedelta(minutes=m)
        if m % every_min == 0:
            lat, lon = _move(lat, lon, step_m)
            t.update(now, place, lat, lon, accuracy, 100)
        else:
            t.tick(now)
    return lat, lon


def test_minute_tick_does_not_drop_distance_of_sparse_positions():
    """Le tic d'une minute ne doit pas fausser la vitesse entre deux positions espacées."""
    t = TourTracker(stop_minutes=3)
    t.roll_periods(T0)
    t.update(T0, "home", *HOME)
    # 3 km toutes les 6 minutes = 30 km/h, pendant 36 minutes : 18 km (avant : ~0 km)
    _sparse_ride(t, HOME, 36, 3000)
    assert 17.5 < t.state.today.distance_m / 1000 < 18.5


def test_imprecise_position_kept_when_the_move_is_much_larger():
    t = TourTracker(stop_minutes=3)
    t.roll_periods(T0)
    t.update(T0, "home", *HOME)
    t.update(T0 + timedelta(minutes=1), "away", *_move(*HOME, 100), 10, 100)
    # 150 m d'imprécision mais 2 km parcourus : la position compte
    t.update(T0 + timedelta(minutes=5), "away", *_move(*HOME, 2100), 150, 100)
    assert 2.0 < t.state.today.distance_m / 1000 < 2.2  # 0,1 km + 2 km
    # 150 m d'imprécision pour 200 m de déplacement : ignorée
    t.update(T0 + timedelta(minutes=6), "away", *_move(*HOME, 2300), 150, 100)
    assert t.state.today.distance_m / 1000 < 2.2


def test_imprecise_arrival_keeps_last_good_position():
    """Une arrivée imprécise au travail ne doit pas effacer le point de départ de la tournée suivante."""
    work = _move(*HOME, 4000)
    t = TourTracker(stop_minutes=3, has_work=True)
    t.roll_periods(T0)
    t.update(T0, "work", *work, 5, 100)
    t.update(T0 + timedelta(minutes=5), "work", *_move(*work, 20), 160, 100)  # imprécise
    t.update(T0 + timedelta(minutes=8), "away", *_move(*work, 300), 160, 100)  # départ imprécis
    t.update(T0 + timedelta(minutes=12), "away", *_move(*work, 1500), 5, 100)
    assert t.active
    assert 1.4 < t.state.today.distance_m / 1000 < 1.6


def test_return_home_with_long_detour_is_a_tour():
    """Parti du travail, rentré à la maison sans arrêt détecté mais avec un gros détour : c'est une tournée."""
    work = _move(*HOME, 4000)
    t = TourTracker(stop_minutes=3, has_work=True)
    t.roll_periods(T0)
    t.update(T0, "work", *work)
    t.update(T0 + timedelta(minutes=1), "away", *_move(*work, 500))
    t.update(T0 + timedelta(minutes=8), "away", *_move(*work, 4000))  # livraisons au nord
    t.update(T0 + timedelta(minutes=16), "away", *_move(*work, 500))
    t.update(T0 + timedelta(minutes=25), "home", *HOME)
    assert t.state.last is not None
    assert t.state.today.trips == 1
    assert t.state.today.commute_distance_m == 0


def test_direct_return_home_is_a_commute():
    work = _move(*HOME, 4000)
    t = TourTracker(stop_minutes=3, has_work=True)
    t.roll_periods(T0)
    t.update(T0, "work", *work)
    t.update(T0 + timedelta(minutes=1), "away", *_move(*work, -500))
    t.update(T0 + timedelta(minutes=6), "away", *_move(*work, -2500))
    t.update(T0 + timedelta(minutes=10), "home", *HOME)
    assert t.state.today.trips == 0
    assert t.state.today.distance_m == 0
    assert 3.9 < t.state.today.commute_distance_m / 1000 < 4.1  # premier tronçon compris


def test_old_saved_state_without_new_fields_loads():
    old = {
        "day": "2026-12-10",
        "week": "2026-W50",
        "last_lat": 43.5,
        "last_lon": 6.9,
        "last_time": T0.isoformat(),
        "current": {"start": T0.isoformat()},
        "mode": "tournee",
    }
    state = TourState.from_dict(old)
    assert state.last_fix_time is None
    assert state.current.start_lat is None


def _way_home(start_local):
    """Retour direct travail → maison, positions en UTC comme dans Home Assistant."""
    t = TourTracker(has_work=True)
    for minutes, place, lat, lon in (
        (0, "work", *WORK),
        (2, "away", 43.57, 6.99),
        (6, "away", 43.555, 6.98),
        (9, "home", *HOME),
    ):
        now = start_local + timedelta(minutes=minutes)
        t.roll_periods(now)
        t.update(now.astimezone(UTC), place, lat, lon)
    return t


def test_way_home_after_midnight_is_not_a_tour():
    try:
        winter = summer = ZoneInfo("Europe/Paris")
    except ZoneInfoNotFoundError:
        winter = timezone(timedelta(hours=1))
        summer = timezone(timedelta(hours=2))
    for start in (
        datetime(2026, 12, 19, 22, 20, tzinfo=winter),
        datetime(2026, 12, 19, 0, 20, tzinfo=winter),  # encore la veille en UTC
        datetime(2027, 1, 1, 0, 20, tzinfo=winter),  # encore le mois d'avant en UTC
        datetime(2026, 7, 14, 1, 30, tzinfo=summer),  # heure d'été : UTC+2
    ):
        t = _way_home(start)
        for totals in (t.state.today, t.state.this_week, t.state.this_month):
            assert totals.trips == 0, start
            assert totals.distance_m == 0
            assert totals.commute_distance_m > 0


def test_month_totals_reset_on_first_day():
    t = TourTracker()
    start = datetime(2026, 12, 31, 18, 0, tzinfo=UTC)
    t.roll_periods(start)
    t.add_delivery(start, *HOME, tip=3)
    t.end_manual(start + timedelta(minutes=10))
    assert (t.state.this_month.trips, t.state.this_month.stops, t.state.this_month.tips) == (
        1,
        1,
        3,
    )
    t.roll_periods(start + timedelta(hours=3))
    assert t.state.this_month.tips == 3
    t.roll_periods(start + timedelta(days=1))
    assert t.state.this_month.trips == 0
    # Le 1er janvier 2027 est un vendredi : la semaine, elle, continue.
    assert t.state.this_week.trips == 1


def test_month_is_rebuilt_from_history_after_update():
    t = TourTracker()
    for day in (datetime(2026, 11, 30, 18, 0, tzinfo=UTC), T0):
        t.roll_periods(day)
        t.add_delivery(day, *HOME, tip=2)
        t.end_manual(day + timedelta(minutes=30))
    old = t.state.to_dict()
    del old["month"], old["this_month"]
    for trip in old["history"]:
        del trip["month_distance_m"], trip["month_seconds"]
    restored = TourTracker(TourState.from_dict(old))
    restored.roll_periods(T0 + timedelta(hours=1))
    month = restored.state.this_month
    assert (month.trips, month.stops, month.tips, month.seconds) == (1, 1, 2, 1800)
    restored.roll_periods(T0 + timedelta(hours=2))
    assert restored.state.this_month.trips == 1  # une seule reconstitution


def test_month_rebuild_includes_running_tour_once():
    t = TourTracker()
    t.roll_periods(T0)
    t.start_manual(T0, *HOME)
    t.tick(T0 + timedelta(minutes=10))
    old = t.state.to_dict()
    del old["month"], old["this_month"]
    restored = TourTracker(TourState.from_dict(old))
    restored.roll_periods(T0 + timedelta(minutes=15))
    restored.tick(T0 + timedelta(minutes=15))
    assert restored.state.this_month.seconds == 15 * 60


def test_stationary_tracker_detects_stop_via_tick():
    """Un traceur qui cesse d'envoyer des positions à l'arrêt détecte l'arrêt via tick()."""
    t = TourTracker(stop_minutes=3)
    t.roll_periods(T0)
    t.update(T0, "home", *HOME)
    spot = _move(*HOME, 1500)
    t.update(T0 + timedelta(minutes=2), "away", *spot)
    assert t.active
    assert t.state.current.stops == 0

    # Aucune nouvelle position GPS pendant 4 minutes : seuls les tics d'une minute passent.
    t.tick(T0 + timedelta(minutes=3))
    t.tick(T0 + timedelta(minutes=4))
    assert t.state.current.stops == 0
    t.tick(T0 + timedelta(minutes=5))  # 3 min écoulées à l'arrêt
    assert t.state.current.stops == 1
    assert t.state.today.stops == 1
    # Les tics suivants ne doivent pas recompter le même arrêt.
    t.tick(T0 + timedelta(minutes=6))
    t.tick(T0 + timedelta(minutes=7))
    assert t.state.current.stops == 1
    assert t.state.today.stops == 1


def test_stationary_tracker_detects_stop_on_departure_without_tick():
    """Un arrêt est aussi compté au moment du départ si aucun tic n'a tourné entre-temps."""
    t = TourTracker(stop_minutes=3)
    t.roll_periods(T0)
    t.update(T0, "home", *HOME)
    spot = _move(*HOME, 1500)
    t.update(T0 + timedelta(minutes=2), "away", *spot)
    assert t.state.current.stops == 0

    # 4 minutes immobile sans tic, puis redémarrage 200 m plus loin.
    t.update(T0 + timedelta(minutes=6), "away", *_move(*spot, 200))
    assert t.state.current.stops == 1
    assert t.state.today.stops == 1


def test_unknown_keys_in_totals_and_trip_do_not_wipe_history():
    """Des clés inconnues dans Totals, Trip ou history ne doivent jamais effacer l'historique."""
    t = TourTracker()
    t.roll_periods(T0)
    t.add_delivery(T0, *HOME, name="Client A", tip=4.0)
    t.end_manual(T0 + timedelta(minutes=15), "home", *HOME)
    payload = t.state.to_dict()
    payload["future_top"] = True
    payload["today"]["future_metric"] = 99
    payload["this_week"]["future_metric"] = 99
    payload["this_month"]["future_metric"] = 99
    payload["last"]["future_trip_key"] = "v2"
    payload["history"][0]["future_trip_key"] = "v2"

    restored = TourState.from_dict(payload)
    assert len(restored.history) == 1
    assert restored.last is not None
    assert restored.today.tips == 4.0
    parsed = Trip.from_dict(restored.history[0])
    assert parsed.stops == 1


def test_track_polyline_recorded_and_downsampled():
    """La trace GPS enregistre les points espacés de >= 15 m et reste bornée."""
    t = TourTracker(stop_minutes=3)
    t.roll_periods(T0)
    t.update(T0, "home", *HOME)
    # 350 points espacés de 50 m à ~30 km/h (1 point toutes les 6 secondes).
    for i in range(1, 360):
        now = T0 + timedelta(seconds=i * 6)
        t.update(now, "away", *_move(*HOME, i * 50))
    assert t.state.current is not None
    track = t.state.current.track
    assert len(track) > 100
    assert len(track) <= MAX_TRACK_POINTS
    # Le point initial est préservé après décimation.
    assert abs(track[0][0] - HOME[0]) < 0.001


def test_trip_to_gpx_output():
    """L'export GPX 1.1 contient la trace et les arrêts échappés en XML."""
    trip = Trip(
        start=T0.isoformat(),
        end=(T0 + timedelta(minutes=20)).isoformat(),
        start_lat=HOME[0],
        start_lon=HOME[1],
        track=[[HOME[0], HOME[1]], [*_move(*HOME, 500)]],
        deliveries=[
            {
                "time": (T0 + timedelta(minutes=10)).isoformat(),
                "latitude": _move(*HOME, 500)[0],
                "longitude": HOME[1],
                "name": "M. Dupont & Fils",
                "note": "Code <1234>",
                "kind": "Livraison",
                "tip": 2.5,
            }
        ],
    )
    gpx = trip_to_gpx(trip, name="Ma tournée")
    assert 'version="1.1"' in gpx
    assert "<trkpt " in gpx
    assert "<wpt " in gpx
    assert "M. Dupont &amp; Fils" in gpx
    assert "Code &lt;1234&gt;" in gpx


def test_event_callback_emits_lifecycle_events():
    """Les événements tour_started, stop_detected et tour_ended sont émis."""
    events: list[tuple[str, dict]] = []
    t = TourTracker(stop_minutes=3, on_event=lambda kind, data: events.append((kind, data)))
    t.roll_periods(T0)
    t.update(T0, "home", *HOME)
    spot = _move(*HOME, 800)
    t.update(T0 + timedelta(minutes=2), "away", *spot)
    t.tick(T0 + timedelta(minutes=6))
    t.update(T0 + timedelta(minutes=10), "home", *HOME)

    kinds = [e[0] for e in events]
    assert kinds == [EVENT_TOUR_STARTED, EVENT_STOP_DETECTED, EVENT_TOUR_ENDED]
    assert events[1][1]["manual"] is False
    assert events[2][1]["stops"] == 1


def test_waiting_at_manual_start_is_not_a_stop():
    t = TourTracker(stop_minutes=3)
    t.roll_periods(T0)
    t.update(T0, "home", *HOME)
    t.start_manual(T0, *HOME)
    for i in range(1, 6):
        t.tick(T0 + timedelta(minutes=i))
    assert t.state.current.stops == 0
    # Un vrai arrêt plus loin est toujours détecté.
    client = _move(*HOME, 1500)
    t.update(T0 + timedelta(minutes=8), "away", *client)
    t.tick(T0 + timedelta(minutes=12))
    assert t.state.current.stops == 1


def test_manual_delivery_completes_the_stop_seen_by_gps():
    t = TourTracker(stop_minutes=3)
    t.roll_periods(T0)
    t.update(T0, "away", *HOME)
    client = _move(*HOME, 1500)
    t.update(T0 + timedelta(minutes=2), "away", *client)
    t.tick(T0 + timedelta(minutes=6))
    assert t.state.current.stops == 1
    t.add_delivery(T0 + timedelta(minutes=7), *_move(*HOME, 1505), tip=2.0)
    assert t.state.current.stops == 1
    assert t.state.today.stops == 1
    assert t.state.today.tips == 2.0
    # Deuxième client à la même adresse : compté.
    t.add_delivery(T0 + timedelta(minutes=8), *client)
    assert t.state.current.stops == 2
    # Saisie loin de l'arrêt détecté : comptée aussi.
    t.update(T0 + timedelta(minutes=10), "away", *_move(*HOME, 3000))
    t.tick(T0 + timedelta(minutes=14))
    t.add_delivery(T0 + timedelta(minutes=15), *_move(*HOME, 4000))
    assert t.state.current.stops == 4
