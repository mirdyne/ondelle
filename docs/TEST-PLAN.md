# Ondelle — Plan de test : MockDeviceKit puis gate matériel Gen2

> Lot Ondelle 15/18 · 2026-12-27 · Périmètre : MVP de `../CONTRACT.md`
> (`fr.mirdyne.ondelle`, DAT 1.2.0 épinglé, assistant simulé, aucun compte,
> aucun secret, aucune publication). Vie privée associée : `PRIVACY-DRAFT.md`.
> Sources internes : `../notes/16-mockdevice.md`, `../notes/17-matrice-tests.md`,
> `../notes/35-tests-auto.md`, `../notes/03-permissions.md`.

## 1. Stratégie : trois niveaux, dans cet ordre

| Niveau | Moyen | Ce qu'il prouve | Ce qu'il ne prouve pas |
|---|---|---|---|
| N1 — Unitaires JVM purs | Tests JVM (JUnit 4.13.2) | Logique sans Android ni DAT : mock assistant, consentements par défaut, `SafeLog`, modèles | Tout ce qui touche session, capteurs, audio réel |
| N2 — MockDeviceKit | `mwdat-mockdevice` en **debug uniquement**, émulateur ou téléphone, tests instrumentés + passe manuelle | Logique d'app face au DAT simulé : enregistrement, permissions, session, aperçu, photo, erreurs, états UI | Bluetooth réel, audio lunettes, LED, thermique/batterie, vrai parcours d'enregistrement |
| N3 — Gate matériel Gen2 | Lunettes Gen2 réelles + téléphone de référence + app compagnon | Le parcours réel de bout en bout, dans les conditions d'usage | La compatibilité large parc (autres téléphones/lunettes) : campagne ultérieure, hors MVP |

Règle de progression : **N3 ne démarre que si N1 et N2 sont verts** sur le
même build. Un échec N3 ne se « corrige » pas en affaiblissant N2. Le mock
valide la logique ; seul le matériel valide le produit.

Hors périmètre explicite : publication, compte, cloud réel, keystore de
release, autres modèles de lunettes, parc multi-constructeurs, performance
longue durée au-delà des mesures du gate (§6).

## 2. Préconditions communes

- Versions figées du contrat : AGP 8.11.1, Kotlin 2.2.21, Gradle 8.13,
  JDK 17, compile/target 35, minSdk 31, Compose BOM 2025.09.00.
- DAT 1.2.0 épinglé : `mwdat-core` + `mwdat-camera` en `implementation`,
  `mwdat-mockdevice` en `debugImplementation` uniquement. Seul
  `dat/DatGateway.kt` (+ init dans `OndelleApp`) importe `com.meta.wearable.*`.
- **Dérive d'API** : les notes MockDeviceKit décrivent des versions
  antérieures (ex. `pairGlasses` vs anciens noms, config d'état initial,
  permissions simulées, captouch). Avant d'écrire un test N2, recopier les
  signatures depuis le sample officiel de la version 1.2.0 épinglée et noter
  la version dans la fiche de campagne (§8). Ne jamais mélanger des snippets
  de versions différentes. Idem pour `RequestPermissionContract` (TODO du
  contrat) : encapsuler et documenter, ne pas inventer.
- Placeholders manifest `mwdat_application_id=0` / `mwdat_client_token=0`
  (Developer Mode), scheme deep link `ondelle`, `ANALYTICS_OPT_OUT=true`,
  `allowBackup=false`.
- Aucun secret dans le repo ni dans les logs de test ; médias de test
  synthétiques ou libres de droits, sans visage de tiers identifiable.

## 3. N1 — Tests unitaires JVM purs

Commande de référence (adapter le nom de module si différent) :
`./gradlew :app:testDebugUnitTest`

| ID | Cas | Attendu |
|---|---|---|
| U-01 | `MockAssistantProvider.ask` avec question seule | Réponse française explicite, `simulated=true`, ne prétend jamais être un assistant réel |
| U-02 | `MockAssistantProvider.ask` avec `photoJpeg` | Même garantie ; la photo n'est ni journalisée ni conservée par le provider |
| U-03 | `ConsentState()` par défaut | `camera=false`, `microphone=false`, `cloud=false` |
| U-04 | `ConsentStore` : `save` puis `load` (fake/préférences de test) | Aller-retour fidèle des 3 booléens, indépendance de chaque champ |
| U-05 | `SafeLog` : messages hors liste blanche, contenus sensibles (transcription, octets photo, secret factice) | Refusés/rédigés ; seuls les événements de la liste blanche passent |
| U-06 | `AssistantRequest` equals/hashCode avec `ByteArray` | Égalité par contenu, hash cohérent, `null` géré |
| U-07 | Transitions `LoopState` documentées (IDLE → REGISTERING → CONNECTED → PREVIEW → LISTENING → THINKING → SPEAKING → IDLE/ERROR) | Aucune transition interdite dans la logique testable sans DAT |

Critère N1 : suite verte, aucun test désactivé sans justification écrite.

## 4. N2 — Plan MockDeviceKit

### 4.1 Mise en place

- Activer le mock en build debug (menu debug dans l'app, calqué sur le sample
  officiel, ou activation dans le setup de test instrumenté) ; vérifier
  `isEnabled` avant pairing. Pairer sans activation doit produire l'erreur
  explicite du kit, gérée sans crash.
- Entre deux tests, **désactiver puis réactiver** le mock : une activation
  déjà en cours ignore les suivantes, donc l'état initial (enregistré ou
  non, permissions accordées ou non) se règle à chaque `enable(config)`,
  typiquement `disable()` en teardown.
- Séquence nominale du device simulé : pair → power on → unfold (charnière
  ouverte) → don (portées) avant tout streaming ; doff/fold/power off pour
  simuler retrait, pliage, extinction.
- Médias de test versionnés dans les assets de test instrumenté :
  vidéo **HEVC/H.265 obligatoire** pour le flux (un fichier H.264 est rejeté
  au démarrage — c'est un cas d'erreur à tester, pas un bug), image JPEG/PNG
  pour la capture. Réutiliser d'abord les assets du sample officiel pour
  valider la chaîne, puis nos médias courts et légers.
- Distinguer permission caméra **DAT** (simulée par le kit : état courant et
  résultat de demande réglables séparément) et permission Android `CAMERA`
  du téléphone (requise seulement si la caméra du téléphone sert de source
  au mock ; le MVP ne la déclare pas au contrat — préférer une source
  fichier). Permissions runtime du téléphone accordées explicitement dans
  le setup instrumenté (`BLUETOOTH_CONNECT`, `RECORD_AUDIO` selon le cas).
- Lancement instrumenté : `./gradlew :app:connectedDebugAndroidTest`
  (émulateur ou téléphone connecté ; aucun Bluetooth ni lunettes requis,
  compatible CI headless).

### 4.2 Cas N2

| ID | Scénario | Réglage mock | Attendu (UI + états) |
|---|---|---|---|
| M-01 | Démarrage nominal | Enregistré, permissions accordées, flux HEVC | Connecter → `CONNECTED`, Aperçu → `PREVIEW`, frames affichées dans l'aperçu |
| M-02 | Non enregistré au départ | État initial non enregistré | UI d'enregistrement, pas de crash, pas d'état « connecté » faux |
| M-03 | Permission caméra DAT refusée (état) | Permission caméra = refusée | Message français lisible, aucun stream démarré, reste de l'app utilisable |
| M-04 | Permission refusée à la demande | Résultat de demande = refusé | Chemin « refus utilisateur » géré, réessai possible sans boucle |
| M-05 | Consentement caméra coupé, permission accordée | `ConsentState.camera=false` | Aperçu et Photo bloqués par le gate consentement, explication affichée |
| M-06 | Consentement micro coupé | `microphone=false` | Poser question bloqué/expliqué, aperçu et photo toujours possibles |
| M-07 | Cloud en mock | Toute réponse du mock | Interrupteur cloud non activable, mention « Réponse simulée » visible, aucun appel réseau initié par l'app |
| M-08 | Capture photo | Image de capture configurée | Photo reçue = asset, affichée, conservée en mémoire de session uniquement |
| M-09 | Photo sans aperçu préalable / aperçu arrêté | Selon API 1.2.0 | Comportement documenté : réussite propre ou erreur lisible, jamais de crash |
| M-10 | Lunettes retirées en plein aperçu | doff pendant le stream | Pause/erreur propre, état exact affiché, reprise possible après don |
| M-11 | Pliage puis extinction | fold, power off | Session terminée proprement, retour `IDLE`, device disparu |
| M-12 | Déconnexion puis retour | power off → power on/unfold/don | Reconnexion sans redémarrer l'app |
| M-13 | Flux invalide | Source vidéo H.264 | Erreur explicite remontée (`error`), pas de crash, pas de gel UI |
| M-14 | Pairing sans activation | pair avant enable | Erreur du kit gérée et affichée proprement |
| M-15 | Arrêter depuis chaque état | Arrêter en PREVIEW / LISTENING / SPEAKING | Session, écoute et parole stoppées, retour `IDLE`, micro fermé |
| M-16 | Séquence vocale | Question push-to-talk (micro téléphone en repli) | `LISTENING` → micro fermé → `THINKING` → `SPEAKING` → `IDLE` ; pas de réécoute de sa propre voix |
| M-17 | Erreur de session injectée | Erreur DAT simulée si le kit 1.2.0 le permet, sinon cas documenté non testable en mock | `ERROR` + message lisible, reprise possible |
| M-18 | Accessibilité des écrans clés | TalkBack / inspection Compose | `contentDescription` sur aperçu et boutons, consentements et états annoncés, aucun texte bloquant coupé |
| M-19 | Persistance minimale | Fermer/rouvrir l'app après photo + question | Consentements retrouvés ; photo et transcription **absentes** |
| M-20 | Logs | Parcours complet M-01→M-08 avec capture des logs | Aucune photo, transcription, question, réponse ni secret dans les logs |

### 4.3 Garde-fous build (vérifiés à chaque campagne N2)

- `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` :
  `mwdat-mockdevice` **absent** du graphe release.
- Manifest fusionné release inspecté : permissions limitées à la liste du
  contrat, `ANALYTICS_OPT_OUT=true`, `allowBackup=false`, pas de permission
  publicitaire, placeholders Developer Mode assumés (pas de faux identifiant
  de production).
- Aucun import `com.meta.wearable.*` hors `dat/DatGateway.kt` (+ init
  `OndelleApp`) : contrôle par recherche dans le code source.

### 4.4 Limites assumées du mock

Le mock ne prouve ni le Bluetooth réel (appairage, routage audio micro/
haut-parleurs, pertes et reconnexions radio), ni le vrai parcours
d'enregistrement et de permission via l'app compagnon, ni la LED de capture,
ni thermique/batterie/champ réel de la caméra, ni le comportement STT/TTS
sur la route audio des lunettes. Tout cas N2 vert reste donc « logique
validée », jamais « produit validé ».

## 5. N3 — Gate matériel Gen2 : préconditions

Le gate est un **point de décision**, pas une simple passe de test : il
autorise ou non l'étape suivante (test externe restreint). Préconditions,
toutes requises avant de commencer :

- [ ] N1 et N2 verts sur le build exact présenté au gate (versionName,
      versionCode, commit consignés).
- [ ] Lunettes Gen2 réelles, chargées, firmware et app compagnon à jour
      (versions consignées, numéro de série masqué dans la fiche).
- [ ] Téléphone de référence Android (modèle, version Android, patch de
      sécurité consignés), Bluetooth actif, app compagnon installée et
      lunettes déjà appairées à cette app.
- [ ] Developer Mode actif côté lunettes/app compagnon, cohérent avec les
      placeholders `0` du manifest ; si le parcours exige un identifiant
      réel, le gate s'arrête et le blocage est consigné — aucun contournement.
- [ ] Environnement de test maîtrisé : personnes présentes informées,
      aucun tiers filmé sans accord, lieux sensibles exclus (voir
      `PRIVACY-DRAFT.md` §4).
- [ ] Fiche de campagne ouverte (§8) et moyen de preuve prêt (captures,
      vidéo du parcours, logs `SafeLog`).

## 6. N3 — Cas du gate Gen2

| ID | Cas | Critère de réussite |
|---|---|---|
| G-01 | Premier lancement, consentements par défaut | Tout à `false`, rien ne démarre seul, textes FR lisibles |
| G-02 | Enregistrement DAT réel (aller-retour app compagnon, deep link `ondelle`) | Retour dans Ondelle avec état enregistré, sans boucle ; refus/annulation gérés proprement (tester aussi le refus) |
| G-03 | Permission caméra DAT : accord, puis révocation dans l'app compagnon, puis nouvel accord | Chaque état détecté à la session suivante, messages exacts, aucun contournement |
| G-04 | Permissions Android : `BLUETOOTH_CONNECT`, `RECORD_AUDIO`, notifications — accord et refus | Refus = explication + chemin de réactivation, pas de crash ni de boucle |
| G-05 | Aperçu réel 10 min continues | Image fluide à l'écran, aucun crash, aucun gel durable, état `PREVIEW` exact ; consigné : temps de première image, gels observés |
| G-06 | Photo pendant l'aperçu | Photo reçue, orientation et qualité correctes, LED de capture observée, photo en mémoire de session seulement |
| G-07 | Question vocale complète push-to-talk | Transcription fr-FR affichée, micro fermé avant la réponse, réponse simulée étiquetée et lue en TTS fr-FR ; route audio réelle consignée (micro/haut-parleurs lunettes ou téléphone) |
| G-08 | Comportement STT/TTS local ou distant | Vérifié et consigné (mode hors-ligne testé avion coupé/réseau coupé) ; `PRIVACY-DRAFT.md` aligné sur le résultat |
| G-09 | Arrêter depuis aperçu, écoute, parole | Tout s'arrête réellement, retour `IDLE`, LED éteinte, micro fermé |
| G-10 | Retrait des lunettes / fermeture des charnières en session, puis remise | Pause ou arrêt propre, état exact, reprise ou reconnexion sans redémarrer l'app |
| G-11 | Lunettes dans l'étui fermé puis ressorties | Déconnexion détectée, reconnexion sans manipulation dans Ondelle au-delà du geste prévu |
| G-12 | Éloignement téléphone ↔ lunettes jusqu'à perte, puis retour | Perte signalée, reconnexion au retour, aucun état « connecté » faux |
| G-13 | Écran verrouillé puis déverrouillé pendant l'aperçu ; app en arrière-plan | Comportement conforme à la promesse MVP (maintien via service au premier plan connecté ou pause explicite), notification exacte |
| G-14 | Appel entrant pendant écoute/parole | Interruption propre, reprise ou arrêt explicite, pas de micro resté ouvert |
| G-15 | Bluetooth éteint puis rallumé ; mode avion | États détectés, fonctions locales cohérentes, reprise sans redémarrage de l'app |
| G-16 | Redémarrage du téléphone, réouverture d'Ondelle | Reconnexion sans réappairage complet ; consentements retrouvés, aucune photo/transcription résiduelle |
| G-17 | Session longue 60 min (aperçu intermittent + questions) | Pas de coupure thermique bloquante ; batterie téléphone et lunettes consommée consignée |
| G-18 | Accessibilité sur matériel | TalkBack sur le parcours principal, police agrandie, descriptions présentes |
| G-19 | Logs et résidus après parcours complet | Logs sans contenu sensible ; fermeture de l'app sans résidu photo/transcription ; effacement des données = retour aux consentements par défaut |
| G-20 | Rappel tiers au premier usage caméra/micro | Texte affiché (prévenir, LED, lieux sensibles), compréhensible, non bloquant ensuite |

Mesures à consigner (médiane et pire cas, pas seulement la moyenne) : temps
d'enregistrement DAT, temps de première image, temps de reconnexion après
étui/perte, gels d'aperçu sur 10 min, latence perçue question → réponse
parlée, batterie %/heure téléphone et lunettes, échauffement ressenti.
Seuils chiffrés définitifs : fixés **après** cette première campagne de
référence, pas inventés avant.

## 7. Critères d'acceptation et verdict

Gravités : **S1** bloquant, **S2** majeur (contournement ou guidage
possible), **S3** mineur. Tout S1/S2 corrigé est retesté sur le matériel qui
l'a révélé avant clôture.

**NO-GO automatique (un seul suffit)** :

- Crash sur un cas N2 ou sur G-01…G-09 ; enregistrement DAT réel impossible ;
  aperçu qui ne démarre pas ; reconnexion impossible après étui ou
  redémarrage.
- État affiché faux (connecté/écoute/capture alors que ce n'est pas vrai),
  micro resté ouvert après Arrêter ou après la question, capture sans
  consentement caméra, écoute sans consentement micro.
- Réponse non étiquetée « Réponse simulée », envoi réseau initié par l'app
  en mock, contenu sensible dans les logs, photo/transcription persistante
  après fermeture.
- `mwdat-mockdevice` présent dans le build release, permission hors contrat
  dans le manifest fusionné, secret dans le repo ou les logs.

**GO** : N1 + N2 verts, G-01…G-20 réussis (ou échecs S3 documentés avec
contournement), mesures consignées, fiche de campagne complète, écarts
vie privée de `PRIVACY-DRAFT.md` §8 cochés ou explicitement reportés avec
propriétaire. **GO avec réserves** : aucun S1, S2 listés avec plan et date
de retest ; les réserves ne portent jamais sur consentement, micro, logs
ou étiquetage de la simulation.

Un cas qui échoue sur le matériel de référence reste un échec : on corrige,
on guide, ou on exclut explicitement le périmètre — jamais « le mock passe
donc on livre ».

## 8. Fiche de campagne (une par campagne et par niveau)

Sans fiche remplie, le résultat n'existe pas.

```text
Campagne / date :
Niveau : N1 / N2 MockDeviceKit / N3 Gate Gen2
Build app (versionName + versionCode + commit) :
Version DAT (1.2.0 épinglée ?) / app compagnon / firmware lunettes :
Téléphone (modèle, Android, patch) ou émulateur (image, API) :
Lunettes Gen2 (série masquée) ou device mock (modèle simulé, config initiale) :
Cas exécutés (IDs) :          Réussis :      Échoués :
Mesures (gate §6) :
Anomalies (ID, gravité S1/S2/S3, lien ou description) :
Preuves (captures / vidéo / logs SafeLog) :
Écarts PRIVACY-DRAFT §8 :
Verdict : GO / GO avec réserves / NO-GO
```

## 9. Points ouverts à trancher avant exécution

1. Signatures MockDeviceKit et `RequestPermissionContract` dans le sample
   DAT 1.2.0 (remplacer les hypothèses des notes par l'API épinglée).
2. Source du flux mock : fichier HEVC (préféré) vs caméra téléphone
   (permission Android supplémentaire hors contrat).
3. Promesse arrière-plan du MVP : aperçu maintenu écran éteint via service
   au premier plan `connectedDevice`, ou pause explicite — conditionne
   G-13 et le texte utilisateur.
4. Route audio réelle attendue (micro/haut-parleurs des lunettes via
   Bluetooth ou téléphone) — conditionne G-07/G-08 et la déclaration
   vie privée STT/TTS.
5. Seuils chiffrés du gate après première campagne de référence.
