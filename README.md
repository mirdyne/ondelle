# Ondelle

> **Nom provisoire interne.** Package Android : `fr.mirdyne.ondelle`.
>
> **Statut au 2026-12-27 : MVP interne en cours d'assemblage, non testé sur
> lunettes.** Rien dans ce dépôt ne prouve encore que la boucle fonctionne sur
> du matériel réel. Ce README ne promet ni publication, ni date de sortie, ni
> disponibilité pour des testeurs externes.

Ondelle est un prototype Android qui explore, via le SDK officiel DAT
(Device Access Toolkit) épinglé en version **1.2.0**, une boucle vocale
déclenchée manuellement depuis le téléphone : aperçu caméra des lunettes,
photo prise dans le flux, question en push-to-talk, transcription fr-FR,
réponse d'un assistant, puis lecture vocale fr-FR.

Dans le MVP, l'assistant est un **mock** : la réponse est simulée, affichée
comme telle (« Réponse simulée »), et ne doit jamais être présentée comme la
réponse d'un assistant réel. Aucun accès à un assistant personnel, aucun
compte, aucune clé d'API et aucun envoi cloud ne sont supposés ou fournis.

Le nom, l'icône et l'interface ne reprennent aucune marque tierce. Le SDK DAT
est une dépendance Maven officielle ; il n'est pas vendorisé dans ce dépôt.

## Prérequis

### Poste de développement

| Élément | Version / réglage du contrat |
|---|---|
| JDK | 17 |
| Gradle | 8.13 |
| Android Gradle Plugin | 8.11.1 |
| Kotlin | 2.2.21 |
| compileSdk / targetSdk | 35 |
| minSdk | 31 (Android 12) |
| Compose BOM | 2025.09.00 |
| activity-compose | 1.11.0 |
| core-ktx | 1.17.0 |
| lifecycle | 2.9.4 |
| coroutines-android | 1.10.2 |
| JUnit | 4.13.2 |

Dépendances DAT épinglées exactement (ne pas passer en version flottante) :

- `com.meta.wearable:mwdat-core:1.2.0` (`implementation`)
- `com.meta.wearable:mwdat-camera:1.2.0` (`implementation`)
- `com.meta.wearable:mwdat-mockdevice:1.2.0` (`debugImplementation` uniquement)

Seul `dat/DatGateway.kt` (et l'initialisation dans `OndelleApp`) importe
`com.meta.wearable.*`. Le reste du code passe par les types partagés de
`core/Models.kt` et par l'interface `AssistantProvider`.

### Téléphone et lunettes

- Un téléphone Android 12 ou plus récent, avec Bluetooth.
- Pour un essai réel : des lunettes compatibles DAT, associées au téléphone,
  avec le **Developer Mode** activé selon la documentation officielle du SDK.
  Cet essai n'a pas encore eu lieu (voir « Limites honnêtes »).
- Sans lunettes, les tests unitaires JVM et, côté debug, le MockDeviceKit du
  SDK permettent de travailler sur la logique et les écrans ; ils ne
  remplacent pas une validation matérielle.
- Permissions Android déclarées : `BLUETOOTH`, `BLUETOOTH_CONNECT`,
  `INTERNET`, `RECORD_AUDIO`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_CONNECTED_DEVICE`. Les accorder ne remplace pas les
  consentements dans l'application (voir plus bas).

## Build

Depuis la racine du projet :

```bash
# Tests unitaires JVM (mock, consentements par défaut, logs sûrs, modèles)
./gradlew testDebugUnitTest

# APK debug
./gradlew assembleDebug

# Installation debug sur un téléphone connecté
./gradlew installDebug
```

Ces commandes décrivent la cible du contrat ; les lancer avec succès fait
partie des portes à franchir et ne doit pas être tenu pour acquis tant que le
résultat n'a pas été constaté sur la branche concernée.

Il n'y a **aucun keystore, aucun secret et aucun compte** dans ce projet.
Ne jamais ajouter de clé développeur dans l'APK, dans Git ou dans les logs.
Une éventuelle signature de distribution relèvera d'une décision séparée et
explicite.

## Developer Mode : placeholders à `0`

Le manifeste utilise volontairement des valeurs factices :

```properties
mwdat_application_id=0
mwdat_client_token=0
```

Elles alimentent les meta-data `APPLICATION_ID` et `CLIENT_TOKEN` du SDK.
Conséquences à garder en tête :

- `0` / `0` correspond au mode développement local (Developer Mode). Ce ne
  sont **pas** des identifiants d'application enregistrée.
- Ne pas remplacer ces valeurs par un vrai identifiant ou un vrai token dans
  un commit. Un token réel est un secret : il ne va ni dans Git, ni dans un
  log, ni dans une capture d'écran.
- Toute diffusion au-delà du poste de développement supposerait un
  enregistrement réel et le franchissement des portes décrites plus bas.
  Les placeholders actuels ne donnent aucun droit de distribution.

Réglages associés du manifeste : `ANALYTICS_OPT_OUT=true`,
`allowBackup=false`, deep link de schéma `ondelle`.

## Boucle d'utilisation visée

1. **Consentir** : activer séparément les consentements caméra et micro
   (le consentement cloud reste désactivé dans le MVP mock).
2. **Connecter** : lancer l'enregistrement DAT depuis l'application et
   attendre l'état connecté.
3. **Aperçu** : démarrer le flux caméra (qualité moyenne, 24 i/s dans le
   contrat) et vérifier l'image affichée sur le téléphone.
4. **Photo** : capturer une photo **dans le flux** ; c'est la voie retenue
   pour le MVP.
5. **Poser une question** : maintenir le push-to-talk, parler en français,
   relâcher. La transcription fr-FR s'affiche.
6. **Réponse** : le `MockAssistantProvider` renvoie une réponse française
   explicitement simulée (`simulated=true`).
7. **Écouter** : la réponse est lue en synthèse vocale fr-FR, après fermeture
   du micro.
8. **Arrêter** : couper flux, écoute et lecture, et revenir à l'état de repos.

Séquence audio imposée : **écouter → fermer le micro → parler**. Le micro
Bluetooth (HFP/SCO) et la sortie audio (A2DP) sont mutuellement exclusifs, et
un SCO simultané peut faire chuter le flux caméra : on ne les fait donc pas
se chevaucher. Le déclencheur du MVP est le bouton push-to-talk sur le
téléphone ; l'invocation vocale mains libres n'est pas supposée disponible
(voir limites).

États de la boucle (`LoopState`) : `IDLE`, `REGISTERING`, `CONNECTED`,
`PREVIEW`, `LISTENING`, `THINKING`, `SPEAKING`, `ERROR`. Toute erreur doit
rester lisible dans l'interface, sans exposer de donnée sensible.

## Consentements et données

- **Trois consentements séparés** : caméra, micro, cloud. Tous valent
  `false` par défaut et sont persistés localement (`ConsentStore`).
- **Cloud désactivé dans le MVP** : le mock répond localement ; aucune photo
  ni transcription n'est envoyée à un service distant.
- Sans le consentement correspondant, la fonction associée ne doit pas
  démarrer. Le voyant LED des lunettes ne vaut pas consentement.
- **Pas d'identification de personnes**, pas de biométrie, pas
  d'enregistrement continu, pas de capture furtive : la capture est un geste
  explicite de l'utilisateur.
- **Logs en liste blanche** (`SafeLog`) : jamais de photo, de transcription,
  de question, de réponse ni de secret dans les journaux.
- Rétention courte visée : photo et transcription servent à la boucle en
  cours, pas à constituer un historique.
- Si un jour un fournisseur d'assistant réel était branché (clé fournie par
  l'utilisateur ou passerelle personnelle — décision non prise), le
  consentement cloud, la déclaration de collecte et les mentions légales
  devraient être revus **avant** le premier envoi.

## Limites honnêtes

- **Non testé sur lunettes.** Au 2026-12-27, aucune boucle complète n'a été
  démontrée sur du matériel réel, y compris sur la génération de lunettes
  visée. Les tests unitaires et le MockDeviceKit ne prouvent ni la connexion
  réelle, ni le flux, ni l'audio.
- **Simultanéité micro + caméra non prouvée** : le risque connu est la chute
  du flux quand le SCO est actif ; la séquence du MVP contourne le problème
  sans l'avoir mesuré.
- **Invocation vocale non retenue** : « Hey Meta, start [nom] » est
  expérimental, avec un risque signalé en français. Le bouton, une tuile ou
  une notification restent le déclencheur de référence.
- **Capacités expérimentales exclues du MVP publiable** : audio PCM
  synchronisé, photo autonome haute qualité, entrées motion/speech/voice
  invocations. Le plafond de streaming de référence est 720×1280 à 30 i/s ;
  le contrat MVP vise plus bas (qualité moyenne, 24 i/s).
- **Arrière-plan et batterie non validés** : comportement du service au
  premier plan (`connectedDevice`) et guidage batterie selon le fabricant du
  téléphone (référence de test envisagée : Galaxy S24 Ultra) restent à
  vérifier sur appareil.
- **Latences inconnues** : connexion, première image, capture,
  transcription et lecture vocale n'ont pas été mesurées.
- **Signatures d'API à confirmer** sur la version épinglée 1.2.0 et son
  sample officiel, notamment la demande de permission caméra via le contrat
  Activity Result. En cas de doute, encapsuler et documenter plutôt
  qu'inventer une API.
- **Éligibilité géographique et de compte non confirmées** : disponibilité
  des canaux de test et type/date du compte de distribution éventuel restent
  à vérifier dans les consoles officielles.
- **Nom non vérifié** : « Ondelle » est un nom de travail ; aucune recherche
  d'antériorité de marque n'a été faite.
- Le SDK DAT n'est pas open source (conditions développeur du fournisseur) ;
  la licence du code propre du projet reste à décider.

## Prochaines portes (GO / NO-GO)

Aucune étape ci-dessous n'est acquise, et franchir l'une ne garantit pas les
suivantes. **Aucune publication n'est promise**, ni en bêta fermée ni en
public, tant que les portes concernées ne sont pas franchies avec preuve.

1. **Build et tests** : `testDebugUnitTest` et `assembleDebug` verts sur la
   branche, sans secret ni keystore ajouté.
2. **MockDeviceKit** : parcours complet simulé (connexion, aperçu, photo,
   question, réponse simulée, lecture) sans lunettes.
3. **Porte matérielle** : boucle complète démontrée sur lunettes réelles —
   connexion, aperçu stable, photo dans le flux, push-to-talk, transcription
   fr-FR, fermeture du micro, lecture vocale, arrêt propre, reconnexion.
   Tant que cette porte n'est pas franchie, tout le reste reste théorique.
4. **Décisions produit** : nom et package définitifs (après vérification
   d'antériorité), licence du code propre, création éventuelle d'un keystore
   sur décision explicite, fournisseur d'assistant réel éventuel et plafond
   de budget associé.
5. **Porte fournisseur du SDK** : vérification d'identité/organisation dans
   la console développeur — étape humaine réalisée par le titulaire du
   compte lui-même, sans transmettre de document d'identité à l'équipe —
   puis revue de l'application avant tout canal de test externe
   (canaux sur invitation, testeurs identifiés par l'e-mail de leur compte).
6. **Porte magasin d'applications** : si une distribution via Google Play
   était un jour visée, test fermé conforme aux règles en vigueur pour le
   compte concerné (à ce jour, pour un compte personnel récent : 12 testeurs
   opt-in continus pendant 14 jours), avec de vrais possesseurs de lunettes
   Android, et déclarations de sécurité des données cohérentes avec les
   consentements ci-dessus.

Les lignes rouges restent valables à toutes les étapes : pas de
rétro-ingénierie, pas de capture furtive, pas de biométrie, pas
d'enregistrement continu, pas de distribution hors revue, pas de
contournement géographique, pas de marque tierce dans le nom, l'icône ou
l'interface.

## Références internes

- `CONTRACT.md` — contrat d'interface du MVP (versions, API vérifiée, types
  partagés, permissions, placeholders).
- `SYNTHESE-40-AGENTS.md` — synthèse de conception et verdict GO/NO-GO.
- `notes/33-mvp.md` — périmètre du MVP.
- `notes/38-roadmap.md` — feuille de route.
- `notes/40-checklist.md` — checklist des portes GO/NO-GO.
