# Journal des versions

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
