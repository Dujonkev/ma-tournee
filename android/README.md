# Application Android Ma tournée

Petite application Android (Java, sans dépendance externe) pour piloter l'intégration Ma tournée depuis le téléphone :

- **démarrer** et **terminer** une tournée ;
- **ajouter un arrêt** avec la position GPS du téléphone : type (livraison, retrait, pause, autre), nom ou n° de commande, note, pourboire ;
- tournée en cours : chrono, km, arrêts, pourboires, liste des arrêts ;
- totaux du jour, de la semaine et du mois (Ma tournée 1.5.0 ou plus) ;
- **carnet de clients** chiffré localement (Android Keystore AES-GCM) : nom, téléphone, adresse, codes d'immeuble, note, livraisons et pourboires ; appel, itinéraire et ajout aux contacts du téléphone ;
- **file d'attente hors ligne** : si le réseau coupe, les actions `start_tour`, `add_stop` et `end_tour` sont enregistrées localement (chiffrées) et synchronisées automatiquement au retour de la connexion ;
- **historique** jour par jour, détail de chaque tournée et emplacement de chaque arrêt sur la carte ;
- **export CSV** enregistré directement dans un fichier via le sélecteur Android (avec protection contre l'injection de formules).

Elle utilise l'API REST **HTTPS** de Home Assistant avec un jeton d'accès longue durée (chiffré au repos via Android Keystore) et nécessite Ma tournée **1.3.0 ou plus**.

## Carnet de clients et vie privée

- Le carnet reste dans l'appli : téléphone, adresse, codes et historique ne sont **jamais envoyés à Home Assistant**. Seul le nom choisi pour un arrêt l'est, comme un nom tapé à la main.
- « Enregistrer dans mes contacts » ouvre la fiche préremplie de l'appli Contacts, sans demander l'accès aux contacts. Les codes et les pourboires n'y sont ajoutés que si la case est cochée : la note d'un contact peut être synchronisée et lue par d'autres applis.
- Désinstaller l'appli efface le carnet : utilisez **Sauvegarder** et **Restaurer**. Le fichier n'est pas chiffré.
- Ce sont des données personnelles : prévenez les clients, ne notez que l'utile et supprimez une fiche sur demande.

## Installation

1. Téléchargez `MaTournee-<version>.apk` sur le téléphone et ouvrez-le (autorisez l'installation depuis cette source si Android le demande).
2. Au premier lancement, saisissez l'adresse de Home Assistant et un jeton : **profil → Sécurité → Jetons d'accès longue durée → Créer un jeton**.
3. Autorisez la localisation au premier arrêt pour enregistrer la position du téléphone. Sans autorisation, Ma tournée utilise la position du traceur configuré dans l'intégration.

Vous avez plusieurs entrées Ma tournée ? Renseignez l'**identifiant d'entrée** dans les réglages de l'appli (Paramètres → Appareils et services → Ma tournée → ⋮ → identifiant visible dans l'adresse de la page de l'entrée).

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
