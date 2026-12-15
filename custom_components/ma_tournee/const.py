"""Constantes de Ma tournée."""

from __future__ import annotations

DOMAIN = "ma_tournee"
PLATFORMS = ["binary_sensor", "sensor"]

CONF_TRACKER = "tracker"
CONF_STOP_MINUTES = "stop_minutes"
CONF_CONSUMPTION = "consumption"
CONF_MAX_ACCURACY = "max_accuracy"
CONF_WORK_ZONE = "work_zone"
ZONE_MARGIN_M = 60  # marge GPS autour des zones (parking…)

DEFAULT_NAME = "Ma tournée"
DEFAULT_STOP_MINUTES = 3
DEFAULT_CONSUMPTION = 40  # Wh/km, scooter électrique 50 cm³ équivalent
DEFAULT_MAX_ACCURACY = 100  # m : positions moins précises ignorées

STOP_RADIUS_M = 60  # rester dans ce rayon = à l'arrêt
MIN_MOVE_M = 15  # bruit GPS ignoré en dessous
MAX_SPEED_KMH = 120  # saut de position aberrant ignoré au-dessus
WAY_HOME_FACTOR = 1.5  # retour = au plus 1,5× la ligne droite travail → maison…
WAY_HOME_MARGIN_M = 1000  # … plus 1 km de détour
KEEP_FIX_MINUTES = 15  # dernière bonne position réutilisée si plus récente
ACCURACY_FACTOR = 3  # position imprécise gardée si le déplacement vaut 3× l'imprécision
MAX_HISTORY = 500  # tournées terminées conservées (avec leurs arrêts)
MAX_NOTE_LENGTH = 500  # longueur maximale d'une note d'arrêt

SERVICE_START = "start_tour"
SERVICE_END = "end_tour"
SERVICE_ADD_STOP = "add_stop"
SERVICE_GET_TOURS = "get_tours"

SIGNAL_UPDATE = f"{DOMAIN}_update_{{}}"
STORAGE_VERSION = 1
