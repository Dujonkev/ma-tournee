<p align="center"><img src="custom_components/ma_tournee/brand/logo@2x.png" alt="Ma tournée" width="420"></p>

<h1 align="center">🛵 Ma tournée</h1>

<p align="center">
  <b>Tes tournées de livraison en scooter, comptées automatiquement dans Home Assistant.</b><br>
  Kilomètres, temps dehors, livraisons, énergie à recharger et trajet maison ↔ travail, à partir du traceur GPS.
</p>

<p align="center">
  <a href="https://github.com/Dujonkev/ma-tournee/releases/latest"><img src="https://img.shields.io/github/v/release/Dujonkev/ma-tournee?label=version" alt="Dernière version"></a>
  <img src="https://img.shields.io/badge/Marketplace-ajout%20par%20lien-41BDF5.svg" alt="Marketplace : ajout par lien">
  <img src="https://img.shields.io/badge/Home%20Assistant-2024.12%2B-blue.svg" alt="Home Assistant 2024.12+">
  <a href="https://github.com/Dujonkev/ma-tournee/actions/workflows/validate.yaml"><img src="https://github.com/Dujonkev/ma-tournee/actions/workflows/validate.yaml/badge.svg" alt="Validation"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/Dujonkev/ma-tournee" alt="Licence MIT"></a>
  <a href="https://forum.hacf.fr/t/86726"><img src="https://img.shields.io/badge/forum-HACF-18BCF2" alt="Sujet sur le forum HACF"></a>
  <a href="https://buymeacoffee.com/mrdjango"><img src="https://img.shields.io/badge/M'offrir%20un%20caf%C3%A9-FF813F?logo=buymeacoffee&logoColor=white" alt="M'offrir un café"></a>
</p>

Pas d'appli à lancer, pas de bouton à toucher : Ma tournée lit les positions du traceur de ton scooter et détecte seule les départs, les arrêts (≈ livraisons) et les retours. Tout reste dans ton Home Assistant.


<p align="center"><img src="docs/apercu.png" alt="Aperçu" width="900"></p>

## Sommaire

- [Démarrage rapide](#-démarrage-rapide)
- [Comment une tournée est détectée](#-comment-une-tournée-est-détectée)
- [Entités](#-entités)
- [Réglages](#️-réglages)
- [Appli Android et actions](#-appli-android-et-actions)
- [Carte prête à l'emploi](#-carte-prête-à-lemploi)
- [Blueprints et exemples](#-blueprints-et-exemples)
- [Précision et limites](#-précision-et-limites)
- [Dépannage](#-dépannage)

## 🚀 Démarrage rapide

1. **Installer** depuis le Marketplace, puis redémarrer Home Assistant :

   **Paramètres → Marketplace → Ajouter grâce à un lien** → collez `https://github.com/Dujonkev/ma-tournee` → **Ajouter**, installez **Ma tournée**.

2. **Ajouter l'intégration** et choisir le traceur du scooter :

   [![Ajouter l'intégration](https://my.home-assistant.io/badges/config_flow_start.svg)](https://my.home-assistant.io/redirect/config_flow_start/?domain=ma_tournee)

   Le traceur peut être un `device_tracker` (Tractive, Google Localiser, appli Home Assistant…) ou une **personne**, du moment que son état vaut `home` à la maison.

3. *(Conseillé)* Choisir ton **lieu de travail** (une zone, par exemple le restaurant) : les trajets maison ↔ travail seront comptés à part.

4. Coller la [carte prête à l'emploi](#-carte-prête-à-lemploi) sur un tableau de bord.

Prérequis : Home Assistant **2024.12 ou ultérieur**. Installation manuelle possible : copier `custom_components/ma_tournee` dans `/config/custom_components/` puis redémarrer.

## 🧭 Comment une tournée est détectée

**Avec un lieu de travail** (recommandé si tu livres depuis un restaurant) :

```
🏠 Maison ──(trajet)──▶ 🍣 Travail ──(tournée)──▶ 📦 📦 📦 ──▶ 🍣 Travail ──(trajet)──▶ 🏠 Maison
```

- Une **tournée** part du travail et y revient.
- Le **trajet maison ↔ travail** est compté à part (km et temps).
- Un départ du travail qui finit à la maison est compté comme **trajet de retour** s'il n'a aucun arrêt et ne fait pas beaucoup plus que la ligne droite travail → maison (au plus 1,5 × + 1 km). Sinon, c'est une tournée.

**Sans lieu de travail** : une tournée part de la maison et se termine au retour.

**Arrêt** : rester immobile dans un rayon de 60 m pendant plus de 3 minutes (réglable) compte pour un arrêt, c'est-à-dire en général une livraison.

Tout est conservé si Home Assistant redémarre pendant une tournée.

## 🧩 Entités

| Entité | Rôle |
|---|---|
| `binary_sensor` **En tournée** | Allumé du départ au retour; départ, km et arrêts de la tournée en cours en attributs |
| `number` **Objectif de pourboires** / **Objectif d'arrêts** | Objectifs du jour (0 = pas d'objectif) |
| `select` **Deux-roues utilisé** | Le scooter suivi, avec [Carnet deux-roues](https://github.com/Dujonkev/carnet-deux-roues) |
| `binary_sensor` **Objectif du jour atteint** | Allumé quand tous les objectifs fixés sont atteints ; pourcentages en attributs |
| `binary_sensor` **Trajet maison ↔ travail** | Allumé pendant le trajet (avec un lieu de travail) |
| `event` **Activité de tournée** | Émet `tour_started`, `tour_ended` et `stop_detected` pour tes automatisations |
| `sensor` **Tournée en cours : distance** / **durée** | Distance et durée en direct de la tournée active |
| `sensor` **Arrêts moyens par heure** / **Pourboires moyens par heure** | Cadence et rentabilité horaire (avec détail jour / semaine / mois en attributs) |
| `sensor` **Distance moyenne par livraison** | Km moyens parcourus par arrêt |
| `sensor` **Distance aujourd'hui** | Km parcourus en tournée depuis minuit |
| `sensor` **Temps dehors aujourd'hui** | Minutes passées en tournée |
| `sensor` **Arrêts aujourd'hui** | Arrêts de plus de 3 min (≈ livraisons) |
| `sensor` **Tournées aujourd'hui** | Nombre de départs |
| `sensor` **Énergie estimée aujourd'hui** | kWh à recharger (tous les km × consommation réglée) |
| `sensor` **Trajet maison ↔ travail aujourd'hui** / **cette semaine** / **ce mois-ci** | Km de trajet, à part des tournées |
| `sensor` **Temps de trajet aujourd'hui** | Minutes de trajet maison ↔ travail |
| `sensor` **Distance cette semaine** / **Temps dehors cette semaine** | Cumul du lundi au dimanche |
| `sensor` **Distance**, **Temps dehors**, **Arrêts** et **Tournées ce mois-ci** | Cumul depuis le 1er du mois |
| `sensor` **Pourboires aujourd'hui** / **cette semaine** / **ce mois-ci** | Total des pourboires saisis avec les arrêts (appli Android ou `ma_tournee.add_stop`), dans la devise de Home Assistant |
| `sensor` **Dernière tournée : distance** / **durée** | Avec heure de départ, de retour et nombre d'arrêts |

Les compteurs « aujourd'hui » repartent à zéro à minuit et ceux « cette semaine » le lundi et ceux « ce mois-ci » le 1er. Les statistiques de Home Assistant gardent l'historique jour par jour : idéal pour un graphique « km par jour ».

## ⚙️ Réglages

À l'ajout, puis à tout moment avec **Configurer** :

| Réglage | Par défaut | Rôle |
|---|---|---|
| Lieu de travail | — | Zone d'où partent les tournées; les trajets depuis la maison sont comptés à part |
| Arrêt compté après | 3 min | Immobile dans un rayon de 60 m = un arrêt |
| Consommation du scooter | 40 Wh/km | Pour estimer l'énergie à recharger |
| Précision GPS minimale | 100 m | Les positions moins précises sont ignorées pour les km (voir ci-dessous) |

Besoin de changer de téléphone ou de traceur GPS ? Utilise **Reconfigurer** sur l'intégration : ton historique (500 tournées) et tes statistiques sont conservés. Si le traceur ou la zone de travail disparaît, une alerte **Réparations** te prévient automatiquement.

### 🛵 Plusieurs scooters

Avec l'intégration [Carnet deux-roues](https://github.com/Dujonkev/carnet-deux-roues) (1.2 ou plus récente) :

1. Ajoute chaque scooter dans Carnet deux-roues, avec son **traceur**. Laisse **Capteur de distance** vide.
2. Dans Ma tournée, choisis le scooter du jour avec **Deux-roues utilisé**, sur un tableau de bord ou dans une automatisation.

Ma tournée suit alors son traceur, et les km des tournées et des trajets avancent son carnet d'entretien. Tes totaux et ton historique restent communs.

Choisis-le **avant de partir** : le changement est refusé pendant une tournée. Si le scooter choisi est déjà dehors, démarre la tournée à la main.

## 📱 Appli Android et actions

![Aperçu de l'application Android](docs/appli-android.png)

![Nouvelle icône et widgets de l'écran d'accueil](docs/appli-widgets.png)

![Import et synchronisation des contacts](docs/appli-contacts.png)

L'appli **Ma tournée** pour Android pilote l'intégration depuis le téléphone :

- **Démarrer** et **terminer** une tournée d'un bouton (une tournée démarrée à la main ne se termine qu'à la main, même en repassant au travail) ;
- **Ajouter un arrêt** avec la **position du téléphone** et tes infos : type (livraison, retrait, pause…), nom ou n° de commande, note (étage, code…), pourboire ;
- voir la tournée en cours (chrono, km, arrêts, pourboires) et les totaux du jour, de la semaine et du mois ;
- tenir un **carnet de clients** gardé sur le téléphone (nom, numéro, adresse, codes, pourboires) ;
- **importer tes contacts** ou les **synchroniser** dans les deux sens (nom, numéro, adresse), et supprimer plusieurs clients d'un coup. Les codes, notes et pourboires ne sont jamais écrits dans tes contacts par la synchronisation ;
- **trois widgets** pour l'écran d'accueil : Tournée, Pourboires du jour et Livraison express ;
- **historique** de toutes les tournées, jour par jour, avec le détail de chaque arrêt et son emplacement sur la carte ;
- **export CSV** de toutes les données (tournées et arrêts).

📥 **[Télécharger l'APK de la dernière version](https://github.com/Dujonkev/ma-tournee/releases/latest)** (fichier `MaTournee-x.y.z.apk` dans les *Assets*).

Au premier lancement, saisis l'adresse de Home Assistant et un **jeton d'accès longue durée** (**Profil → Sécurité → Jetons d'accès longue durée**). Détails et compilation : [`android/README.md`](android/README.md).

Les mêmes fonctions existent en **actions** Home Assistant, pour un script, un bouton ou une automatisation :

| Action | Rôle |
|---|---|
| `ma_tournee.start_tour` | Démarre une tournée (position facultative) |
| `ma_tournee.end_tour` | Termine la tournée en cours et la range dans l'historique |
| `ma_tournee.add_stop` | Ajoute un arrêt : `latitude`, `longitude`, `gps_accuracy`, `name`, `note`, `tip`, `kind` (tous facultatifs ; sans position, celle du traceur). Démarre une tournée s'il n'y en a pas |
| `ma_tournee.get_tours` | Renvoie la tournée en cours, les totaux du jour, de la semaine et du mois (km, minutes, arrêts, tournées, pourboires) et l'historique (`limit`, 50 par défaut, 500 au plus) |
| `ma_tournee.edit_stop` | Modifie un arrêt existant (`stop_index`, `tour_index` facultatif, `name`, `note`, `tip`, `kind`) et ajuste les totaux de pourboires |
| `ma_tournee.delete_stop` | Supprime un arrêt (`stop_index`, `tour_index` facultatif) et ajuste les totaux |
| `ma_tournee.delete_tour` | Supprime une tournée terminée de l'historique (`tour_index`, 0 = la plus récente) |
| `ma_tournee.reclassify_last_tour` | Reclasse la dernière tournée terminée en trajet maison ↔ travail |
| `ma_tournee.export_gpx` | Exporte la trace GPS et les arrêts d'une tournée au format GPX 1.1 |

```yaml
# Bouton « livraison faite » sur un tableau de bord
action: ma_tournee.add_stop
data:
  kind: Livraison
  note: "Déposé à l'accueil"
```

L'historique garde les **500 dernières tournées** avec leurs arrêts. Les diagnostics masquent positions, noms et notes.

## 🎨 Carte prête à l'emploi

### Carte personnalisée intégrée (`custom:ma-tournee-card`)

<p align="center"><img src="docs/carte.png" alt="Carte Ma tournée, thèmes clair et sombre" width="720"></p>

Ma tournée embarque et enregistre automatiquement une carte Lovelace dédiée avec **chrono en direct**, boutons **Démarrer / Ajouter un arrêt / Terminer**, **carte interactive Leaflet locale** (tracé GPS + marqueurs d'arrêts par type), **export GPX** et résumé **Jour / Semaine / Mois** :

```yaml
type: custom:ma-tournee-card
title: Ma tournée
show_map: true
map_height: 240
```

### Cartes natives uniquement

Si tu préfères des cartes natives : **Tableau de bord → ✏️ Modifier → + Ajouter une carte → Manuel**, puis colle [`examples/carte-dashboard.yaml`](examples/carte-dashboard.yaml). Elle affiche les km, le temps dehors, les arrêts, l'énergie, un graphique des 14 derniers jours et le résumé de la semaine.

**Autre carte : ma semaine.** Km, temps dehors et trajets de la semaine, dernière tournée, km et livraisons jour par jour sur 7 jours. YAML : [`examples/carte-semaine.yaml`](examples/carte-semaine.yaml).

## 🤖 Blueprints et exemples

| Blueprint | Rôle | Importer |
|---|---|---|
| 📊 **Bilan de fin de service** | Après la dernière tournée du soir : tournées, km, temps dehors, livraisons, pourboires et énergie à recharger | [![Importer](https://my.home-assistant.io/badges/blueprint_import.svg)](https://my.home-assistant.io/redirect/blueprint_import/?blueprint_url=https%3A%2F%2Fgithub.com%2FDujonkev%2Fma-tournee%2Fblob%2Fmain%2Fblueprints%2Fautomation%2Fma_tournee%2Fbilan_fin_service.yaml) |
| 🔌 **Rappel de recharge du scooter** | Le soir, si le scooter a beaucoup roulé et qu'il est à la maison (et pas déjà en charge) | [![Importer](https://my.home-assistant.io/badges/blueprint_import.svg)](https://my.home-assistant.io/redirect/blueprint_import/?blueprint_url=https%3A%2F%2Fgithub.com%2FDujonkev%2Fma-tournee%2Fblob%2Fmain%2Fblueprints%2Fautomation%2Fma_tournee%2Frecharge_scooter.yaml) |
| 🛵 **Départ en tournée** | Gilet chauffant selon la température, sac LED en mode livraison, lumières éteintes s'il n'y a plus personne : chaque partie facultative | [![Importer](https://my.home-assistant.io/badges/blueprint_import.svg)](https://my.home-assistant.io/redirect/blueprint_import/?blueprint_url=https%3A%2F%2Fgithub.com%2FDujonkev%2Fma-tournee%2Fblob%2Fmain%2Fblueprints%2Fautomation%2Fma_tournee%2Fdepart_tournee.yaml) |
| 🏠 **Retour à la maison** | Gilet et mode livraison coupés, lumières d'accueil la nuit tombée, rappel de recharge si besoin | [![Importer](https://my.home-assistant.io/badges/blueprint_import.svg)](https://my.home-assistant.io/redirect/blueprint_import/?blueprint_url=https%3A%2F%2Fgithub.com%2FDujonkev%2Fma-tournee%2Fblob%2Fmain%2Fblueprints%2Fautomation%2Fma_tournee%2Fretour_maison.yaml) |

Après l'import : **Paramètres → Automatisations et scènes → Blueprints**, puis crée l'automatisation. « Départ » et « Retour » fonctionnent avec mes intégrations [Gilet chauffant](https://github.com/Dujonkev/heating-vest) et [Sac à dos LED](https://github.com/Dujonkev/loy-backpack), mais ne les rendent pas obligatoires. Pour le sac pendant la tournée, voir aussi le blueprint [Tournée de livraison](https://github.com/Dujonkev/loy-backpack#-blueprints).

Les identifiants dépendent du nom donné à l'intégration : adapte `ma_tournee_` à tes entités (**Paramètres → Appareils et services → Ma tournée**).

<details>
<summary>🎛️ Lancer une scène au départ en tournée</summary>

```yaml
alias: Ma tournée — départ
triggers:
  - trigger: state
    entity_id: binary_sensor.ma_tournee_en_tournee
    to: "on"
actions:
  - action: scene.turn_on
    target:
      entity_id: scene.depart_tournee
```
</details>

## 📏 Précision et limites

- **La distance dépend de la fréquence des positions** : elle est mesurée en ligne droite entre deux positions. Un traceur qui remonte sa position toutes les 5 minutes sous-estime les trajets sinueux, et peut manquer les arrêts de livraison très courts.
- **Sauts GPS** : un déplacement impossible (plus de 120 km/h) n'est pas compté.
- **Positions imprécises** : une position moins précise que le réglage est quand même retenue si le déplacement depuis la dernière position vaut au moins **3 fois l'imprécision** (par exemple 150 m d'imprécision pour 2 km parcourus). C'est utile avec Google Localiser, qui envoie peu de positions, souvent à 100–200 m près.
- Une arrivée imprécise à la maison ou au travail ne fait pas perdre la dernière bonne position (si elle a moins de 15 minutes).

## 🩺 Dépannage

<details>
<summary>Les km restent à 0 ou sont trop faibles</summary>

Vérifie dans **Outils de développement → États** que le traceur expose `latitude`, `longitude` et `gps_accuracy`, et qu'il se met à jour souvent pendant la tournée. Si sa précision dépasse souvent 100 m, augmente la **précision GPS minimale**.
</details>

<details>
<summary>Aucune tournée n'est détectée</summary>

Le traceur doit valoir `home` à la maison et, avec un lieu de travail, entrer dans la zone choisie. Vérifie le rayon de ta zone maison et de ta zone travail.
</details>

<details>
<summary>Signaler un problème</summary>

**Paramètres → Appareils et services → Ma tournée → ⋮ → Télécharger les diagnostics** (positions masquées), puis ouvre une [issue](https://github.com/Dujonkev/ma-tournee/issues) avec ce fichier.
</details>

## 📄 Versions et licence

Nouveautés : [CHANGELOG.md](CHANGELOG.md). Distribué sous licence [MIT](LICENSE).
