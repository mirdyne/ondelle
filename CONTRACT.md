# Ondelle MVP — contrat d'interface (2026-12-27)
Nom provisoire interne: Ondelle. Package: fr.mirdyne.ondelle. Aucune marque Meta/Ray-Ban/Muse/Dot dans nom/icône/UI.
DAT officiel épinglé 1.2.0: com.meta.wearable:mwdat-core, mwdat-camera (implementation), mwdat-mockdevice (debugImplementation). Seul dat/DatGateway.kt (+ OndelleApp init) importe com.meta.wearable.*.
Versions: AGP 8.11.1, Kotlin 2.2.21, Gradle 8.13, JDK17, compile/target 35, minSdk 31, Compose BOM 2025.09.00, activity-compose 1.11.0, core-ktx 1.17.0, lifecycle 2.9.4, coroutines-android 1.10.2, junit 4.13.2.
Manifest placeholders mwdat_application_id=0, mwdat_client_token=0 (Developer Mode), meta-data APPLICATION_ID/CLIENT_TOKEN, ANALYTICS_OPT_OUT=true, scheme deep link "ondelle", permissions BLUETOOTH, BLUETOOTH_CONNECT, INTERNET, RECORD_AUDIO, POST_NOTIFICATIONS, FOREGROUND_SERVICE, FOREGROUND_SERVICE_CONNECTED_DEVICE. allowBackup=false.
API DAT vérifiée (skill officiel getting-started + camera-streaming):
- Wearables.initialize(context).onFailure{error,_ -> error.description}
- Wearables.startRegistration(activity); Wearables.registrationState: Flow<RegistrationState> (REGISTERED)
- Wearables.createSession(AutoDeviceSelector()).fold(onSuccess={session}, onFailure={error,_ ->})
- session.errors: Flow (error.description); session.state: Flow<DeviceSessionState> STARTED; session.start(); session.stop()
- session.addCamera(StreamConfiguration(videoQuality=VideoQuality.MEDIUM, frameRate=24)).fold(onSuccess={camera},...)
- camera.stream.start().onFailure{error,_}; camera.stream.state: Flow<StreamState> (STREAMING...); camera.stream.errorStream; camera.stream.videoStream: Flow<VideoFrame> (buffer:ByteBuffer,width,height,isCompressed,isCodecConfig); suspend camera.stream.capturePhoto().onSuccess{photoData -> photoData.data:ByteArray}.onFailure{error,_}; camera.stop()
- Wearables.checkPermissionStatus(Permission.CAMERA) == PermissionStatus.Granted ; demande via RequestPermissionContract (Activity Result) — si signature incertaine, encapsuler et documenter TODO vérif sample, ne pas inventer d'autre API.
Types partagés (core/Models.kt, package fr.mirdyne.ondelle.core):
enum class LoopState { IDLE, REGISTERING, CONNECTED, PREVIEW, LISTENING, THINKING, SPEAKING, ERROR }
data class ConsentState(val camera:Boolean=false,val microphone:Boolean=false,val cloud:Boolean=false)
data class AssistantRequest(val question:String,val photoJpeg:ByteArray?=null) // equals/hashCode custom
data class AssistantResponse(val text:String,val simulated:Boolean)
interface AssistantProvider { suspend fun ask(request:AssistantRequest):AssistantResponse }
MockAssistantProvider: réponse FR simulée explicite, simulated=true, jamais prétendre Muse.
DatGateway (dat/, package fr.mirdyne.ondelle.dat): class DatGateway(scope:CoroutineScope) { val state:StateFlow<LoopState>; val preview:StateFlow<Bitmap?>; val lastPhoto:StateFlow<ByteArray?>; val error:StateFlow<String?>; fun register(activity:Activity); fun startPreview(); suspend fun capturePhoto():ByteArray?; fun stop() }
SpeechController (voice/): class SpeechController(context:Context){ val transcript:StateFlow<String>; val error:StateFlow<String?>; fun startListening(); fun stopListening(); fun speak(text:String); fun stopSpeaking(); fun release() } STT fr-FR SpeechRecognizer, TTS fr-FR, séquence écouter→fermer micro→parler.
ConsentStore (core/): SharedPreferences, load()/save(ConsentState), défaut tout false.
SafeLog (log/): object, liste blanche, jamais photo/transcription/secret.
UI Compose fr: consentements séparés caméra/micro/cloud (cloud désactivé mock), boutons Connecter/Aperçu/Photo/Poser question (push-to-talk)/Arrêter, aperçu Image bitmap, transcription, réponse + mention "Réponse simulée", erreur lisible, accessibilité contentDescription.
Aucun secret, aucun keystore, aucune publication, aucun compte. Tests unitaires JVM purs (mock, consent défaut, safe log, modèles).

## UX prouvée fil X lucashilu76 2137024267061494097 (intégrée 2026-12-27)
Retour d'usage iOS, pas du code; DAT Android officiel uniquement, aucune copie de session.
- Gestes branche droite cible: 2 taps appeler, 1 tap raccrocher, 3 taps pause/reprise mains-libres; aucun wake word; tonalité avant parole. À valider: DAT Android expose-t-il ces gestes publiquement? Sinon fallback bouton téléphone/notification, ne pas promettre.
- Assistant/conversation choisis une fois dans l'app, reprise en marchant avec contexte du chat choisi (provider abstrait; mock actuel).
- Bouton caméra hors appel inchangé: photo/vidéo restent lunettes/Meta AI, jamais envoyés à l'assistant.
- Intention photo locale: demande explicite seulement; incertain = 3 tonalités + 7 s confirmation; sinon aucune photo.
- Photo explicite: image+question même tour, choix vitesse/détail, tonalité confirmation livraison, réponse parfois texte seul.
- Conflit musique 3 taps: pause 1 tap, tonalité, puis 3 taps reprise; micro coupé en attente.
- Session pré-préparée ≤30 s, ouverte 60 s après raccrochage; aucun audio/photo pendant attente.
- Batterie: tests 1 h téléphone+lunettes off/veille/appels; session préparée tôt peut consommer forfait.
- Reconnexion Bluetooth: activation mains-libres automatique Android à prévoir/tester.
- Mise à jour intégrée: bouton Vérifier les mises à jour, Play In-App Updates en production, canal bêta GitHub Releases en secours, aucun téléchargement/installation sans confirmation utilisateur.
- À chaque nouvelle fonction publiée, l'app prévient d'une mise à jour disponible avec nouveautés, sans installation forcée.
