# Application Android Ma tournée

Petite application Android (Java, sans dépendance externe) pour piloter l'intégration Ma tournée depuis le téléphone :

![Aperçu de l'application](../docs/appli-android.png)

- **Tournée** : démarrer et terminer, **livraison express** en un appui, arrêt détaillé (type, client, note, pourboire), chrono, rythme, plan du trajet et objectif du jour ;
- **Historique** : mois par mois, plan et arrêts de chaque tournée, modification, suppression, reclassement en trajet, export **GPX** et **CSV** (avec protection contre l'injection de formules) ;
- **Stats** : pourboires, arrêts, km et heures sur 7 jours, 30 jours ou 12 mois, avec bilan à partager ;
- **Clients** : carnet chiffré (nom, téléphone, adresse, codes, note, pourboires), appel, SMS prêts à envoyer, itinéraire, import et synchronisation avec les contacts du téléphone, et clients déjà livrés à proximité proposés à l'ajout d'un arrêt ;
- **notification** pendant la tournée et **raccourcis** (appui long sur l'icône) ;
- **widgets** pour l'écran d'accueil : tournée, pourboires du jour et livraison express ;
- **hors ligne** : dernières données consultables, actions `start_tour`, `add_stop` et `end_tour` gardées et envoyées au retour du réseau (Home Assistant note alors l'heure de l'envoi).

Elle utilise l'API REST **HTTPS** de Home Assistant avec un jeton d'accès longue durée (chiffré au repos via Android Keystore) et nécessite Ma tournée **1.6.0 ou plus**.

## Carnet de clients et vie privée

- Le carnet reste dans l'appli : téléphone, adresse, codes, position et historique ne sont **jamais envoyés à Home Assistant**. Seul le nom choisi pour un arrêt l'est, comme un nom tapé à la main.
- L'accès aux contacts n'est demandé que si vous touchez **Importer** ou **Synchroniser**. Seuls le nom, le numéro et l'adresse des clients reliés sont échangés ; les codes, notes et pourboires restent dans l'appli. Vos contacts peuvent être copiés par Android sur votre compte Google ou Samsung.
- « Enregistrer dans mes contacts » ouvre la fiche préremplie de l'appli Contacts. Les codes et les pourboires n'y sont ajoutés que si la case est cochée : la note d'un contact peut être synchronisée et lue par d'autres applis.
- Désinstaller l'appli efface le carnet : utilisez **Sauvegarder** et **Restaurer**. Le fichier n'est pas chiffré.
- Ce sont des données personnelles : prévenez les clients, ne notez que l'utile et supprimez une fiche sur demande.

## Contacts du téléphone

![Clients, import et synchronisation](../docs/appli-contacts.png)

## Widgets

![Nouvelle icône et widgets de l'écran d'accueil](../docs/appli-widgets.png)

Dans l'appli : **Réglages → Widgets de l'écran d'accueil**, puis choisissez-en un. Ou, sur l'écran d'accueil : appui long → **Widgets**.

Android limite l'actualisation en arrière-plan à une fois toutes les 15 minutes environ, parfois moins si l'économie de batterie est active. Le bouton ↻ force la mise à jour. Les boutons d'action ouvrent l'appli, qui a besoin d'être au premier plan pour lire la position du téléphone.

Les données affichées sont une petite copie chiffrée, sans trajet ni position.

## Installation

1. Téléchargez `MaTournee-<version>.apk` sur le téléphone et ouvrez-le (autorisez l'installation depuis cette source si Android le demande).
2. Au premier lancement, saisissez l'adresse de Home Assistant et un jeton : **profil → Sécurité → Jetons d'accès longue durée → Créer un jeton**.
3. Autorisez la localisation au premier arrêt pour enregistrer la position du téléphone. Sans autorisation, Ma tournée utilise la position du traceur configuré dans l'intégration.

Vous avez plusieurs entrées Ma tournée ? Renseignez l'**identifiant d'entrée** dans les réglages de l'appli (Paramètres → Appareils et services → Ma tournée → ⋮ → identifiant visible dans l'adresse de la page de l'entrée).

## Plans et vie privée

Le fond de carte des plans est téléchargé depuis [OpenStreetMap](https://www.openstreetmap.org/copyright), qui voit donc la zone affichée. Choisissez **Tracé seul** dans les réglages pour ne rien demander à ce site.

Icônes : [Material Icons](https://github.com/google/material-design-icons) (licence Apache 2.0).

## Compilation

Prérequis : JDK 17+, Android SDK avec `platforms;android-35` et `build-tools;35.0.0`.

```bash
ANDROID_HOME=/chemin/vers/android-sdk ./build.sh
```

L'APK signé est créé dans `build/`. Au premier passage, le script crée une clé de signature `ma-tournee.keystore` (ignorée par Git). **Conservez-la** : Android refuse une mise à jour signée avec une autre clé. Pour réutiliser une clé existante : `KEYSTORE=... KEYSTORE_PASSWORD=... ./build.sh`.

## APK joint automatiquement aux releases

À chaque tag `vX.Y.Z`, GitHub Actions compile l'APK et le joint à la release, si ces deux secrets existent (**Settings → Secrets and variables → Actions**) :

- `ANDROID_KEYSTORE_BASE64` : la clé encodée, obtenue avec `base64 -w0 ma-tournee.keystore` ;
- `ANDROID_KEYSTORE_PASSWORD` : son mot de passe.

Sans ces secrets, la release est publiée sans APK et un avertissement l'indique.
