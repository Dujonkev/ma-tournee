# Journal des versions

## 1.11.3 — application Android 2.3.1

- **Application Android 2.3.1** : blocage des redirections sur les requêtes authentifiées (`Bearer`), fermeture garantie des connexions HTTP en cas d'erreur (`try/finally`), et plafond mémoire sur les lectures API et widgets.

## 1.11.2

- **Compatibilité Home Assistant 2027.1** : le lien avec Carnet deux-roues n'utilise plus `device_registry.async_get_device`, dépréciée (les kilomètres du jour arrivaient en erreur dans le bon carnet).

## 1.11.1

- **Éditeur visuel** de la carte, taille par défaut dans la grille des sections et bouton « Arrêts auto ».
- **Carte** : nombres au format français, unité km unique et devise € sur les barres des 7 derniers jours.

## 1.11.0 — application Android 2.3

- **Arrêts automatiques GPS désactivables** :
  - dans les **Réglages** de l'application Android (**Arrêts automatiques GPS : Activés / Désactivés**) pour ne compter que les arrêts ajoutés manuellement ;
  - dans les options de l'intégration Home Assistant (**Arrêt compté après = 0 min** pour désactiver) ;
  - nouvelle action `ma_tournee.set_auto_stops` pour activer ou couper la détection automatique des arrêts GPS à tout moment.

## 1.10.1

- **Carte** : les boutons de zoom ne cachent plus l'étiquette « Dernière tournée », placée maintenant à droite.

## 1.10.0

- **Choix du scooter** : avec l'intégration [Carnet deux-roues](https://github.com/Dujonkev/carnet-deux-roues) (1.2 ou plus récente), l'entité **Deux-roues utilisé** choisit quel scooter est suivi. Ma tournée prend son traceur et envoie les km au bon carnet.
- Chaque tournée garde le nom du deux-roues utilisé.
- Le choix est refusé pendant une tournée, pour ne pas mélanger deux scooters.

## 1.9.1

- **Reconfigurer** : l'intégration ne se recharge plus deux fois de suite après la modification.

## 1.9.0 — application Android 2.2

- **Importer les contacts du téléphone** : liste à cocher, avec recherche et filtre « Avec adresse ». Les doublons et les clients déjà dans le carnet sont masqués. Une note « Codes : … » remplit les codes.
- **Synchronisation avec les contacts**, automatique ou à la main : nom, numéro et adresse passent dans les deux sens. Un client déjà dans le carnet est relié à son contact par son numéro.
- Au choix, l'appli crée aussi dans le téléphone les clients qui n'y sont pas.
- Rien n'est supprimé d'un côté parce qu'il l'est de l'autre. **Les codes, notes et pourboires ne sont jamais écrits dans les contacts** par la synchronisation.
- **Supprimer plusieurs clients** d'un coup, avec recherche, filtre « Jamais livrés » et « Tout cocher ».

## 1.8.0 — application Android 2.1

- **Trois widgets pour l'écran d'accueil** :
  - **Tournée** : chrono, km, arrêts et pourboires, avec les boutons Express, Arrêt et Démarrer / Terminer ;
  - **Pourboires du jour** : montant, objectif et total de la semaine, en clair ou en sombre ;
  - **Livraison express** : un seul bouton.
- Les widgets s'actualisent toutes les 15 minutes environ, à chaque action dans l'appli, ou avec leur bouton ↻. Hors ligne, ils gardent les dernières données et leur heure.
- **Ajout en un appui** : Réglages → « Widgets de l'écran d'accueil ».
- **Nouvelle icône** : un scooter de livraison, compatible avec les icônes à thème d'Android 13 et plus.

## 1.7.2

- **Correction** : une livraison ajoutée à la main n'est plus comptée deux fois quand le GPS avait déjà détecté l'arrêt au même endroit.
- **Correction** : attendre au point de départ après avoir lancé une tournée à la main n'ajoute plus d'arrêt fantôme.
- Les tests tournent aussi sur la version actuelle de Home Assistant.

## 1.7.1

- **Correction** : le plan s'affiche de nouveau. OpenStreetMap renvoyait une image « Access blocked » à la place du fond de carte.

## 1.7.0

- **Objectifs du jour dans Home Assistant** : deux réglages « Objectif de pourboires » et « Objectif d'arrêts », et un capteur « Objectif du jour atteint » pour tes automatisations.
- **Carte refaite** : grand chrono, progression des objectifs et pourboires des 7 derniers jours.
- Les montants s'affichent en « € » au lieu de « EUR » dans la carte.

## 1.6.1 — application Android 2.0

- **Nouveau design** : quatre onglets (Tournée, Historique, Stats, Clients), thème clair ou sombre, fiches qui remontent du bas de l'écran, et affichage qui ne passe plus sous la barre d'état d'Android 15.
- **Livraison express** : un appui enregistre une livraison avec la position ; le reste se complète plus tard.
- **Plan de la tournée** : trajet et arrêts numérotés, en cours de route et dans l'historique.
- **Modifier ou supprimer** un arrêt ou une tournée, **reclasser** la dernière tournée en trajet, **exporter en GPX**.
- **Statistiques** sur 7 jours, 30 jours ou 12 mois : pourboires, arrêts, km et heures, gains par heure, meilleur jour, énergie du scooter, bilan à partager.
- **Objectif du jour** en pourboires et en arrêts.
- **Clients** : « Déjà livré ici » propose les clients connus à moins de 60 m, SMS prêts à envoyer, tri par date ou pourboires, recherche par code, et liste fluide avec des centaines de fiches.
- **Notification de tournée** avec chrono, et raccourcis sur l'icône de l'appli.
- **Hors ligne** : l'appli s'ouvre avec les dernières données connues (chiffrées) et montre tout de suite les actions en attente.
- **Moins de données** : l'actualisation automatique ne relit que les dernières tournées au lieu de tout l'historique.

## 1.6.0

- **Carte Lovelace intégrée** avec plan Leaflet embarqué.
- **Nouveaux capteurs** : activité de tournée, distance et durée de la tournée en cours, arrêts et pourboires moyens par heure, distance moyenne par livraison.
- **Nouvelles actions** : modifier ou supprimer un arrêt, supprimer une tournée, reclasser la dernière tournée en trajet, **exporter une tournée en GPX**.
- **Reconfigurer le traceur** sans supprimer l'intégration, et **réparations** si le traceur ou la zone de travail n'existe plus.
- **Application Android** : jeton chiffré sur le téléphone et file d'attente hors ligne (les actions sont envoyées au retour du réseau).
- Icônes pour toutes les entités, textes français et anglais complets.

## 1.5.0 — totaux du mois et carnet de clients

- **Correction** : un simple retour du travail commencé juste après minuit (avant 1 h en hiver, 2 h en été) comptait une tournée en trop. Les dates sont maintenant comparées en heure locale.
- **Nouveaux capteurs « ce mois-ci »** : distance, temps dehors, arrêts, tournées, pourboires et trajets maison ↔ travail. À la mise à jour, le mois en cours est reconstitué avec l'historique des tournées (sauf les trajets maison ↔ travail, qui n'y figurent pas). `ma_tournee.get_tours` renvoie aussi `month`.
- **Appli Android 1.1.0** : **carnet de clients** (nom, téléphone, adresse, codes d'immeuble, note, historique des pourboires), choix d'un client pour un arrêt, appel, itinéraire, ajout aux contacts du téléphone, sauvegarde et restauration. Le carnet reste sur le téléphone.

## 1.4.0 — pourboires et blueprints

- **Nouveaux capteurs « Pourboires aujourd'hui » et « Pourboires cette semaine »** : total des pourboires saisis avec les arrêts, dans la devise de Home Assistant. `ma_tournee.get_tours` les renvoie aussi (`today.tips`, `week.tips`).
- **Blueprints** : « Bilan de fin de service », « Rappel de recharge du scooter », « Départ en tournée » (gilet, sac LED, lumières) et « Retour à la maison ».
- **Carte « Ma semaine »** (`examples/carte-semaine.yaml`) : km et livraisons jour par jour.

## 1.3.0 — appli Android, tournées à la main et historique

- **Appli Android Ma tournée** (`android/`) : démarrer / terminer une tournée, ajouter un arrêt
  avec la position du téléphone et tes infos (type, nom, note, pourboire), tournée en cours,
  totaux, historique détaillé avec carte, export CSV. APK joint aux releases.
- Nouvelles **actions** : `start_tour`, `end_tour`, `add_stop` et `get_tours` (réponse).
- Une tournée démarrée à la main ne se termine qu'à la main ; après une fin manuelle loin de la
  maison et du travail, le GPS ne relance pas de tournée avant d'y être repassé.
- Un arrêt saisi n'est pas recompté par la détection GPS au même endroit.
- **Historique** des 500 dernières tournées avec leurs arrêts, conservé aux redémarrages.
- Diagnostics : noms et notes des arrêts masqués, historique seulement compté.

## 1.2.0 — distances justes avec les traceurs peu fréquents

- **Correction majeure** : le tic de chaque minute, qui fait avancer la durée, servait aussi
  d'heure de « dernière position ». La vitesse entre deux positions était donc calculée sur un
  temps trop court et dépassait 120 km/h : les kilomètres étaient jetés comme des sauts GPS.
  Sur une vraie soirée (traceur Google Localiser, une position toutes les ~6 min), une tournée
  de ~30 km était comptée 0,4 km ; elle est maintenant comptée 30,3 km.
- Une position imprécise est gardée quand le déplacement vaut au moins 3 fois l'imprécision ;
  une position imprécise et invraisemblable est ignorée entièrement.
- Une arrivée imprécise à la maison ou au travail ne fait plus perdre la dernière bonne
  position (si elle a moins de 15 minutes).
- Le premier tronçon, de la maison ou du travail jusqu'à la première position en route,
  est compté.
- Un départ du travail rentré à la maison n'est reclassé en trajet que s'il ressemble à un
  retour direct (sans arrêt et pas plus de 1,5 × la ligne droite + 1 km).
- Les diagnostics masquent aussi le point de départ des tournées.

Les compteurs déjà enregistrés ne sont pas recalculés : la correction s'applique aux
nouvelles positions.

## 1.1.0

- Lieu de travail : les tournées partent du travail, le trajet maison ↔ travail est compté à part.
- Totaux des trajets conservés au changement de jour et de semaine.

## 1.0.0

- Première version : distance, temps dehors, arrêts, tournées, énergie estimée.
