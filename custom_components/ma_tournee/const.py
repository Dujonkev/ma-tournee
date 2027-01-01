"""Constantes de Ma tournée."""

from __future__ import annotations

from homeassistant.const import Platform

DOMAIN = "ma_tournee"
PLATFORMS: list[Platform] = [
    Platform.BINARY_SENSOR,
    Platform.EVENT,
    Platform.NUMBER,
    Platform.SELECT,
    Platform.SENSOR,
]

# Objectifs du jour (0 = pas d'objectif).
GOAL_TIPS = "objectif_pourboires"
GOAL_STOPS = "objectif_arrets"

CONF_TRACKER = "tracker"
CONF_STOP_MINUTES = "stop_minutes"
CONF_CONSUMPTION = "consumption"
CONF_MAX_ACCURACY = "max_accuracy"
CONF_WORK_ZONE = "work_zone"
CONF_VEHICLE = "vehicle"  # deux-roues choisi (entrée de Carnet deux-roues)
ZONE_MARGIN_M = 60  # marge GPS autour des zones (parking…)

DEFAULT_NAME = "Ma tournée"
DEFAULT_STOP_MINUTES = 3
DEFAULT_CONSUMPTION = 40  # Wh/km, scooter électrique 50 cm³ équivalent
DEFAULT_MAX_ACCURACY = 100  # m : positions moins précises ignorées

STOP_RADIUS_M = 60  # rester dans ce rayon = à l'arrêt
DEPARTURE_STOP_MAX_SPEED_KMH = 15  # vitesse moyenne max pour compter un arrêt au départ
MIN_MOVE_M = 15  # bruit GPS ignoré en dessous
MAX_SPEED_KMH = 120  # saut de position aberrant ignoré au-dessus
WAY_HOME_FACTOR = 1.5  # retour = au plus 1,5× la ligne droite travail → maison…
WAY_HOME_MARGIN_M = 1000  # … plus 1 km de détour
KEEP_FIX_MINUTES = 15  # dernière bonne position réutilisée si plus récente
ACCURACY_FACTOR = 3  # position imprécise gardée si le déplacement vaut 3× l'imprécision
SEND_DISTANCE_M = 100  # km envoyés au carnet du deux-roues par tranches
MAX_HISTORY = 500  # tournées terminées conservées (avec leurs arrêts)
MAX_NOTE_LENGTH = 500  # longueur maximale d'une note d'arrêt
MAX_TRACK_POINTS = 300  # points GPS conservés par tournée pour la carte / GPX
TRACK_MIN_MOVE_M = 15  # espacement minimal entre deux points de la trace GPS

SAVE_DEBOUNCE_SECONDS = 30
SAVE_FAST_DEBOUNCE_SECONDS = 1

SERVICE_START = "start_tour"
SERVICE_END = "end_tour"
SERVICE_ADD_STOP = "add_stop"
SERVICE_GET_TOURS = "get_tours"
SERVICE_EDIT_STOP = "edit_stop"
SERVICE_DELETE_STOP = "delete_stop"
SERVICE_DELETE_TOUR = "delete_tour"
SERVICE_RECLASSIFY_LAST_TOUR = "reclassify_last_tour"
SERVICE_EXPORT_GPX = "export_gpx"
SERVICE_SET_AUTO_STOPS = "set_auto_stops"

SIGNAL_UPDATE = f"{DOMAIN}_update_{{}}"
SIGNAL_EVENT = f"{DOMAIN}_event_{{}}"

EVENT_TOUR_STARTED = "tour_started"
EVENT_TOUR_ENDED = "tour_ended"
EVENT_STOP_DETECTED = "stop_detected"
EVENT_TYPES: list[str] = [EVENT_TOUR_STARTED, EVENT_TOUR_ENDED, EVENT_STOP_DETECTED]

ISSUE_TRACKER_MISSING = "tracker_missing"
ISSUE_WORK_ZONE_MISSING = "work_zone_missing"

FRONTEND_URL_BASE = f"/{DOMAIN}_static"
CARD_FILENAME = "ma-tournee-card.js"
CARD_URL = f"{FRONTEND_URL_BASE}/{CARD_FILENAME}"
CARD_VERSION = "1.11.2"

STORAGE_VERSION = 1
