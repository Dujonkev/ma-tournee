<p align="center"><img src="custom_components/ma_tournee/brand/logo@2x.png" alt="Ma tournée" width="420"></p>

# Ma tournée pour Home Assistant

Suis tes **tournées de livraison en scooter** à partir de son traceur GPS.

Avec un **lieu de travail** (une zone, par exemple le restaurant) : une tournée part du travail
et y revient, et le **trajet maison ↔ travail est compté à part** (km et temps). Un départ du
travail qui finit à la maison sans aucun arrêt est aussi compté comme trajet de retour.
Sans lieu de travail : une tournée part de la maison et se termine au retour.

## Ce que tu obtiens

| Entité | Rôle |
|---|---|
| `binary_sensor` En tournée | Allumé du départ au retour (attributs : départ, km, arrêts de la tournée en cours) |
| `sensor` Distance aujourd'hui | Km parcourus depuis minuit |
| `sensor` Temps dehors aujourd'hui | Minutes passées en tournée |
| `sensor` Arrêts aujourd'hui | Arrêts de plus de 3 min (≈ livraisons) |
| `sensor` Tournées aujourd'hui | Nombre de départs |
| `sensor` Énergie estimée aujourd'hui | kWh à recharger (tous les km × consommation réglée) |
| `binary_sensor` Trajet maison ↔ travail | Allumé pendant le trajet (avec un lieu de travail) |
| `sensor` Trajet maison ↔ travail aujourd'hui / cette semaine | Km de trajet, à part des tournées |
| `sensor` Temps de trajet aujourd'hui | Minutes de trajet maison ↔ travail |
| `sensor` Distance / temps cette semaine | Cumul du lundi au dimanche |
| `sensor` Dernière tournée : distance, durée | Avec heure de départ, de retour et nombre d'arrêts |

Les compteurs « aujourd'hui » repartent à zéro à minuit ; les statistiques de Home Assistant
gardent l'historique jour par jour (graphique « Km par jour » dans la carte ci-dessous).
Tout est conservé si Home Assistant redémarre pendant une tournée.

## Installation

1. HACS → ⋮ → **Dépôts personnalisés** → `https://github.com/Dujonkev/ma-tournee`, catégorie **Intégration**.
2. Installe **Ma tournée**, redémarre Home Assistant.
3. **Paramètres → Appareils et services → Ajouter une intégration → Ma tournée**, puis choisis
   le traceur du scooter (un `device_tracker` ou une personne qui vaut « home » à la maison).

### Réglages (Configurer)

| Réglage | Par défaut | Rôle |
|---|---|---|
| Lieu de travail | — | Zone d'où partent les tournées ; les trajets depuis la maison sont comptés à part |
| Arrêt compté après | 3 min | Immobile dans un rayon de 60 m = un arrêt |
| Consommation | 40 Wh/km | Pour estimer l'énergie à recharger |
| Précision GPS minimale | 100 m | Positions moins précises ignorées pour les km |

Les sauts de position impossibles (plus de 120 km/h) ne sont pas comptés.

## 🎨 Carte prête à l'emploi

Colle [`examples/carte-dashboard.yaml`](examples/carte-dashboard.yaml) dans une carte manuelle :
km, temps dehors, arrêts, énergie, graphique des 14 derniers jours et résumé de la semaine.

## Limites

La distance dépend de la fréquence des positions envoyées par ton traceur : un traceur qui
remonte sa position toutes les 5 minutes sous-estime les trajets sinueux.

## Licence

MIT
