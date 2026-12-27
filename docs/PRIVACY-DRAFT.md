# Ondelle — Brouillon vie privée, consentements et Data Safety

> Lot Ondelle 15/18 · 2026-12-27 · Statut : **brouillon interne, pas un avis juridique**.
> Périmètre strict : le MVP décrit par `../CONTRACT.md` (package `fr.mirdyne.ondelle`,
> DAT officiel épinglé 1.2.0, Developer Mode avec placeholders `0`, assistant **simulé**,
> aucun compte, aucun secret, aucune publication). Toute fonction cloud réelle, tout
> fournisseur IA et toute publication rouvrent ce document avant activation.
> Sources internes : `../notes/13-rgpd.md`, `../notes/25-data-safety.md`,
> `../notes/03-permissions.md`, `../notes/12-securite.md`, `../notes/20-logs.md`.

## 1. Principe en une phrase

Rien n'est capté sans le consentement séparé correspondant, rien n'est conservé
au-delà de la session sauf les choix de consentement, et dans le MVP **rien n'est
envoyé à un assistant cloud** : la réponse est produite localement par
`MockAssistantProvider`, étiquetée « Réponse simulée » (`simulated=true`), sans
jamais prétendre être un assistant réel.

Corollaires non négociables du MVP :

- Aucune écoute permanente, aucun flux vidéo continu envoyé hors du téléphone :
  aperçu et photo sont des actions explicites (boutons Aperçu / Photo /
  Poser question en push-to-talk / Arrêter).
- Aucune identification de personnes : pas de reconnaissance faciale, pas
  d'empreinte vocale, pas d'inférence d'émotions, de santé ou d'opinions.
- Aucune publicité, aucun analytics tiers, aucun identifiant publicitaire,
  aucune localisation, aucun contact/agenda/fichier.
- `ANALYTICS_OPT_OUT=true` dans le manifest (télémétrie/crash du SDK DAT
  désactivés) et `allowBackup=false` (pas de sauvegarde Android des données
  de l'app), conformément au contrat.
- Aucune marque tierce dans le nom, l'icône ou l'UI (contrat) ; les mentions
  nécessaires dans ce texte de transparence ne sont pas du branding.

## 2. Consentements séparés

Trois consentements distincts, jamais groupés, jamais pré-cochés, portés par
`ConsentState(camera, microphone, cloud)` — **tous à `false` par défaut** —
persistés par `ConsentStore` (SharedPreferences) via `load()`/`save()`.

| Consentement | Champ | Ce qu'il autorise | Ce qu'il n'autorise pas | État MVP |
|---|---|---|---|---|
| Caméra des lunettes | `camera` | Démarrer l'aperçu (`startPreview`) et capturer une photo (`capturePhoto`) via la session DAT, sur action explicite | Enregistrement vidéo conservé, envoi cloud, identification de personnes, capture en arrière-plan discret | Désactivé par défaut ; activation dans l'UI puis permission DAT (voir §3) |
| Microphone | `microphone` | Écoute push-to-talk (`startListening`, STT fr-FR) le temps de la question, puis fermeture du micro avant la réponse vocale (TTS fr-FR) | Écoute permanente, enregistrement audio conservé, empreinte vocale | Désactivé par défaut ; activation dans l'UI puis permission Android `RECORD_AUDIO` |
| Envoi cloud | `cloud` | (Futur) Envoyer question/photo à un fournisseur distant nommé, avec pays, rétention et non-entraînement documentés | Tout envoi tant qu'aucun fournisseur n'est nommé et validé ; entraînement IA (opt-in encore séparé, jamais implicite) | **Désactivé et non activable en mock** : aucun envoi, réponse simulée locale |

Règles d'UX associées (à vérifier en test, voir `TEST-PLAN.md`) :

1. Chaque consentement a son propre interrupteur, son propre texte en français
   simple (ce qui est capté, pourquoi, où ça va, combien de temps, comment
   arrêter), et « Autoriser » / « Pas maintenant » de même poids visuel.
2. Refuser un consentement ne bloque pas le reste : sans caméra, la question
   vocale reste possible ; sans micro, aperçu et photo restent possibles.
   Pas de re-demande harcelante à chaque lancement.
3. Retrait aussi simple que l'accord, au même endroit. Couper `camera` arrête
   aperçu/session caméra en cours ; couper `microphone` arrête l'écoute en
   cours ; le bouton **Arrêter** stoppe session, écoute et parole.
4. Le consentement cloud, le jour où il existera, sera demandé au premier
   envoi (pas au premier lancement), nommera le destinataire, et son retrait
   coupera tout envoi sans dégrader les fonctions locales.
5. Partage/publication et entraînement IA, s'ils apparaissent un jour, seront
   des opt-in encore séparés, désactivés par défaut — ils ne sont pas dans le
   MVP et ne doivent pas être suggérés par l'UI actuelle.

## 3. Trois couches à ne pas confondre

Le consentement dans Ondelle ne remplace ni les permissions système ni celles
des lunettes, et réciproquement :

| Couche | Qui décide | Exemples MVP | Comportement attendu |
|---|---|---|---|
| Consentement Ondelle | L'utilisateur, dans l'app | `ConsentState` caméra / micro / cloud | Gate fonctionnel : sans `camera=true`, aucun aperçu ni photo ; sans `microphone=true`, aucune écoute ; cloud toujours fermé en mock |
| Permission Android | L'utilisateur, dialogue système | `BLUETOOTH_CONNECT`, `RECORD_AUDIO`, `POST_NOTIFICATIONS` (permissions déclarées au contrat : `BLUETOOTH`, `BLUETOOTH_CONNECT`, `INTERNET`, `RECORD_AUDIO`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`) | Demandée au moment de l'usage, pas toutes au lancement ; refus = message lisible en français + chemin de réactivation, jamais de boucle de demande ni de contournement |
| Permission DAT / lunettes | L'utilisateur, via l'app compagnon des lunettes | Enregistrement (`startRegistration`, état `REGISTERED`), permission caméra DAT (`Permission.CAMERA`, statut vérifié avant usage) | Expliquer le saut vers l'app compagnon avant de le déclencher ; gérer accord, refus, « une fois » et révocation ultérieure sans crash ni état affiché faux |

Points de vigilance :

- La signature exacte de la demande de permission DAT
  (`RequestPermissionContract`) reste un TODO de vérification sur le sample de
  la version épinglée 1.2.0 (contrat) : ne pas inventer d'API, encapsuler.
- `INTERNET` est déclarée au contrat alors que le mock n'envoie rien : avant
  toute distribution, justifier chaque permission par un usage réel ou la
  retirer. Une permission inutilisée contredit ce brouillon et la déclaration
  Data Safety (§6).
- **STT système** : `SpeechRecognizer` (fr-FR) peut, selon l'appareil et le
  service de reconnaissance installé, traiter l'audio sur l'appareil ou via
  un service distant du fournisseur du téléphone. Tant que le comportement
  réel n'est pas vérifié sur l'appareil de référence (gate matériel,
  `TEST-PLAN.md`), Ondelle ne doit **pas** promettre « voix 100 % locale ».
  Issues possibles, à trancher avant tout test externe : forcer le mode
  hors-ligne si disponible, ou déclarer le destinataire réel dans ce texte
  et dans Data Safety. Même vigilance pour la synthèse vocale TTS fr-FR.
- L'enregistrement des lunettes et l'autorisation caméra passent par l'app
  compagnon du fabricant, régie par sa propre politique : le dire à
  l'utilisateur pour éviter la confusion « qui voit mes photos ? », sans
  reprendre ses marques dans l'UI.

## 4. Personnes autour du porteur (tiers)

La permission du porteur n'est pas le consentement des personnes filmées ou
enregistrées. Le MVP applique donc, par conception :

- Capture uniquement sur geste explicite, sessions bornées, bouton Arrêter
  toujours accessible ; aucun enregistrement continu ou discret.
- Rappel contextuel au premier usage caméra/micro : prévenir les personnes
  autour, la LED de capture des lunettes signale l'usage, éviter les lieux
  sensibles (vestiaires, soins, toilettes, lieux de culte, écoles, réunions
  privées) et les mineurs identifiables sans accord des titulaires de
  l'autorité parentale.
- Aucune fonction d'identification ou de surveillance de tiers ; si un jour
  un partage existe, floutage visages/plaques proposé par défaut et retrait
  des métadonnées (EXIF, localisation) avant export — hors MVP.
- Canal de contact pour les droits des tiers : `[E-MAIL DÉDIÉ À DÉFINIR]`
  (placeholder, voir §8) ; objectif d'accusé de réception sous 72 h et de
  décision sous un mois, à confirmer juridiquement.

## 5. Rétention de session

Principe : **éphémère par défaut**. Dans le MVP, les contenus vivent en
mémoire le temps de la session ; seuls les choix de consentement persistent.

| Donnée | Où elle vit (MVP) | Durée | Déclencheur de suppression |
|---|---|---|---|
| Frames d'aperçu vidéo | Mémoire (`preview: StateFlow<Bitmap?>`), écrasées en continu | Session d'aperçu | Arrêter, couper le consentement caméra, fin de session DAT, fermeture de l'app |
| Photo capturée | Mémoire (`lastPhoto: StateFlow<ByteArray?>`), jamais écrite en galerie ni sur disque par le MVP | Session, jusqu'à remplacement ou arrêt | Arrêter, nouvelle capture, coupure caméra, fermeture de l'app |
| Audio brut du micro | Traité par le STT système ; **aucun enregistrement conservé par Ondelle** | Temps de la transcription | Fin d'écoute (le micro est fermé avant la réponse parlée) |
| Transcription de la question | État d'UI de session (`transcript`) | Session | Arrêter, nouvelle question, fermeture de l'app |
| Réponse (simulée) | État d'UI de session, étiquette « Réponse simulée » | Session | Arrêter, nouvelle question, fermeture de l'app |
| Choix de consentement | SharedPreferences (`ConsentStore`), 3 booléens, aucun contenu | Jusqu'à modification par l'utilisateur | Changement dans l'UI, effacement des données de l'app, désinstallation |
| Erreurs affichées | État d'UI de session (`error`), texte lisible sans contenu média | Session | Action suivante, Arrêter, fermeture de l'app |
| Journaux techniques | `SafeLog`, liste blanche uniquement | Session / diagnostic local | Jamais de photo, transcription, question, réponse ni secret dans un log ; aucun envoi de log sans action explicite de l'utilisateur |
| Compte, historique, bibliothèque | **N'existent pas dans le MVP** | — | Tout ajout = mise à jour de ce document + Data Safety avant activation |

Garanties associées : `allowBackup=false` (les consentements et états ne
partent pas dans une sauvegarde Android), aucun secret ni keystore dans le
périmètre, aucun identifiant de compte, pas de géolocalisation ni de géotag.
La suppression « tout effacer » du MVP se résume donc à : Arrêter, couper les
consentements, effacer les données de l'app ou désinstaller — et le vérifier
par test (aucun résidu de photo/transcription après fermeture).

Si un cloud est ajouté plus tard, les durées cibles des notes s'appliqueront
et devront être figées avant activation : contenu envoyé supprimé après
réponse (rétention fournisseur nulle ou contractuellement bornée),
historique local sous contrôle de l'utilisateur, logs techniques sans
contenu ≤ 30–90 j, purge des sauvegardes ≤ 30 j, aucun entraînement sans
consentement séparé.

## 6. Data Safety (Google Play) — brouillon conditionnel

Règle d'or : formulaire Data Safety = ce texte = comportement réel du build.
Le MVP n'est pas publié ; ce qui suit est la déclaration **à confirmer sur le
build réel** avant toute soumission, pas une déclaration déjà vraie.

### 6.1 Scénario A — MVP mock actuel (aucun cloud Ondelle)

Conditions cumulatives à prouver par test avant de cocher quoi que ce soit :
réponse 100 % locale simulée, `ANALYTICS_OPT_OUT=true` effectif dans le
manifest fusionné, aucun SDK analytics/crash tiers, aucun identifiant
publicitaire (vérifier l'absence de la permission `AD_ID` dans le manifest
fusionné), STT/TTS vérifiés locaux sur l'appareil de référence (sinon
scénario A invalide, voir §3), aucune transmission réseau initiée par l'app.

Si — et seulement si — ces conditions sont prouvées :

| Question Play | Réponse brouillon (scénario A) |
|---|---|
| Collecte ou partage de données utilisateur ? | **Non** pour les données traitées uniquement sur l'appareil (aperçu, photo, transcription, réponse simulée) — « collectée » au sens Play = transmise hors de l'appareil |
| Chiffrement en transit | Sans objet si aucune transmission ; à requalifier dès qu'un flux réseau existe |
| Suppression des données | Oui : données de session éphémères, consentements effaçables (données de l'app / désinstallation) ; aucun compte créé |
| Types de données | Aucun type collecté/partagé ; en particulier pas de localisation, contacts, identifiants, diagnostics |

Réserves qui peuvent faire basculer en « collecte : Oui » dès le MVP :
STT système distant, télémétrie SDK non réellement coupée, ou tout appel
réseau résiduel. Dans ce cas, déclarer le type concerné (ex. enregistrements
vocaux) plutôt que nier : une sur-déclaration se corrige, une
sous-déclaration se sanctionne.

### 6.2 Scénario B — futur assistant cloud (non activé, pour mémoire)

Dès qu'une voix, une transcription, une photo ou un identifiant quitte le
téléphone vers un serveur/fournisseur, déclarer « collecte : Oui »,
chiffrement en transit « Oui » (HTTPS partout, pas de trafic en clair),
suppression « Oui » (in-app + canal externe), finalité unique
« App functionality », et au minimum :

| Type Play | Collectée | Partagée | Éphémère | Optionnel | Condition |
|---|---|---|---|---|---|
| Audio → Voice or sound recordings | Oui si STT distant, Non si STT local prouvé | Non si prestataire sous contrat sans entraînement, Oui sinon | Oui seulement si transcrit puis jeté sans journalisation du contenu | Oui si le mode sans voix fonctionne vraiment | Push-to-talk uniquement |
| Photos and videos → Photos | Oui (capture explicite) | Idem prestataire | Oui seulement si non stockée côté serveur | Oui (capture explicite) | EXIF/localisation retirés avant envoi |
| Photos and videos → Videos | Non | Non | — | — | Flux d'aperçu local, jamais envoyé |
| Messages → Other in-app messages | Oui | Idem prestataire | Non dès qu'un contexte/historique est conservé | Non (c'est le service) | Transcriptions, textes, réponses |
| Personal info → User IDs | Seulement si identifiant de testeur/compte créé | Non | Non | Non | Absent du MVP |
| App info and performance → Crash logs / Diagnostics | Non avec `ANALYTICS_OPT_OUT=true` prouvé | Non | — | — | Sinon Oui + partagée (fournisseur du SDK) |
| Location, Contacts, Calendar, Files, Health, Financial, Device or other IDs | Non | Non | — | — | Ne pas demander les permissions correspondantes |

Décisions bloquantes avant scénario B : fournisseur(s) nommé(s) (STT/LLM/
vision/TTS), pays d'hébergement et transferts hors UE, preuve écrite de
non-entraînement et de rétention, qualification prestataire vs partage,
âge minimum cohérent partout, URL publique de cette politique + lien dans
l'app. Sans ces éléments, le consentement `cloud` reste fermé.

## 7. Droits, transparence, sécurité (texte utilisateur à finaliser)

À reprendre dans la politique publiée le jour venu, placeholders à remplir :

- Responsable de traitement : `[NOM / STRUCTURE, VILLE, PAYS]`, contact
  confidentialité `[E-MAIL DÉDIÉ]`, version et date de la politique.
- Bases légales par finalité : consentement (caméra, micro, futur cloud —
  retirable à tout moment), exécution du service demandé (réponse à la
  question), intérêt légitime borné (sécurité, logs techniques sans contenu).
- Droits : accès, rectification, effacement, limitation, opposition,
  portabilité, retrait du consentement ; réponse sous un mois ; réclamation
  CNIL possible. Dans le MVP sans compte ni serveur, l'exercice se fait
  dans l'app et par effacement des données locales.
- Dire clairement que l'utilisateur parle à une IA — et, dans le MVP, à une
  **simulation** — que les réponses peuvent être fausses, et qu'aucune
  décision automatisée à effet juridique n'est prise.
- Sécurité : aucun secret en clair, logs en liste blanche (`SafeLog`),
  stockage app privé, transport chiffré dès qu'il y a réseau, procédure de
  violation (notification CNIL sous 72 h si applicable) à nommer avant
  ouverture externe.
- Mineurs : application non destinée aux enfants ; âge minimum
  `[13 / 15 / 18 — À TRANCHER]` écrit à l'identique dans la politique, la
  fiche Play et l'onboarding.
- Registre des traitements et analyse d'impact (AIPD) : à préparer avant
  tout lancement public (capture d'image/voix de tiers, technologie
  nouvelle) ; référent vie privée nommé à défaut de DPO obligatoire.

## 8. Critères d'acceptation vie privée (MVP)

Le brouillon est considéré comme respecté par le build si, preuves à
l'appui (voir `TEST-PLAN.md`) :

- [ ] Au premier lancement, les trois consentements sont à `false`, aucun
      aperçu, aucune écoute, aucun envoi ne démarre tout seul.
- [ ] Caméra refusée ou consentement coupé ⇒ pas d'aperçu ni de photo,
      message lisible, reste de l'app utilisable ; idem micro refusé ⇒
      pas d'écoute, aperçu/photo utilisables.
- [ ] Le consentement cloud est visible mais non activable en mock, et
      chaque réponse porte la mention « Réponse simulée ».
- [ ] Arrêter (et la coupure d'un consentement) termine réellement session,
      écoute et parole ; aucun état « connecté/écoute » affiché à tort.
- [ ] Après fermeture de l'app, aucune photo ni transcription ne réapparaît ;
      seuls les trois booléens de consentement persistent.
- [ ] Aucun log ne contient photo, transcription, question, réponse ou
      secret (`SafeLog` liste blanche, testé).
- [ ] Manifest fusionné vérifié : `ANALYTICS_OPT_OUT=true`,
      `allowBackup=false`, permissions limitées à la liste du contrat,
      pas de permission publicitaire, `mwdat-mockdevice` absent du build
      release (debug uniquement).
- [ ] Comportement STT/TTS (local ou distant) vérifié sur matériel réel et
      ce texte aligné sur le résultat avant tout test externe.
- [ ] Rappel tiers (prévenir, LED, lieux sensibles) présent au premier
      usage caméra/micro.
- [ ] Placeholders de §7 tranchés et texte relu juridiquement avant toute
      publication ou activation cloud — sinon, rester en interne.

## 9. Décisions ouvertes

1. STT/TTS : local prouvé, hors-ligne forcé, ou destinataire distant déclaré ?
2. Permission `INTERNET` du MVP : usage réel à documenter ou retrait ?
3. Éditeur responsable, e-mail dédié, âge minimum, URL de politique.
4. Cloud futur : fournisseur, région, non-entraînement, rétention (scénario B).
5. Historique/bibliothèque un jour : oui/non, local ou cloud, auto-purge ?
