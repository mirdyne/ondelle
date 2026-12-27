package fr.mirdyne.ondelle

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import fr.mirdyne.ondelle.core.AssistantRequest
import fr.mirdyne.ondelle.core.AssistantResponse
import fr.mirdyne.ondelle.core.ConsentState
import fr.mirdyne.ondelle.core.ConsentStore
import fr.mirdyne.ondelle.core.LoopState
import fr.mirdyne.ondelle.core.MockAssistantProvider
import fr.mirdyne.ondelle.dat.DatGateway
import fr.mirdyne.ondelle.log.SafeLog
import fr.mirdyne.ondelle.ui.AppRoot
import fr.mirdyne.ondelle.update.GitHubReleasesUpdateSource
import fr.mirdyne.ondelle.update.UpdateLogic
import fr.mirdyne.ondelle.update.UpdateNotifier
import fr.mirdyne.ondelle.update.UpdateStatus
import android.net.Uri
import fr.mirdyne.ondelle.ui.OndelleTheme
import fr.mirdyne.ondelle.voice.AudioRouter
import fr.mirdyne.ondelle.voice.SpeechController
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Activity unique d'Ondelle : câblage et boucle question.
 *
 * Assemble [DatGateway] (appareil/caméra), [SpeechController] (STT/TTS
 * fr-FR), [MockAssistantProvider] (réponses simulées locales, aucun cloud)
 * et [ConsentStore] (consentements séparés, tout `false` par défaut), puis
 * passe l'état et les callbacks à `AppRoot` (signature lot 9, UI sans état).
 *
 * Boucle « Poser une question », strictement séquentielle :
 * photo optionnelle → écoute STT → fermeture du micro → réponse simulée →
 * lecture TTS. Le micro et la synthèse ne sont jamais actifs ensemble
 * ([SpeechController] le garantit aussi de son côté).
 *
 * Permissions runtime demandées au moment utile, jamais en rafale au
 * lancement : `POST_NOTIFICATIONS` au premier affichage (non bloquante),
 * `BLUETOOTH_CONNECT` à la première action appareil, `RECORD_AUDIO` à la
 * première question. Un refus affiche une erreur française actionnable et
 * n'exécute pas l'action en attente.
 *
 * Arrêt propre : bouton « Arrêter » (boucle annulée, micro et TTS coupés,
 * session appareil fermée) et [onDestroy] (idem + libération vocale).
 * Volontairement rien dans `onPause`/`onStop` : l'enregistrement de
 * l'appareil passe par l'application compagnon, donc quitter le premier
 * plan ne doit pas annuler l'enregistrement en cours.
 */
class MainActivity : ComponentActivity() {

    private lateinit var datGateway: DatGateway
    private lateinit var speech: SpeechController
    private lateinit var audioRouter: AudioRouter
    private lateinit var consentStore: ConsentStore

    /** Fournisseur du MVP : local et simulé, jamais un service réel. */
    private val assistant = MockAssistantProvider()

    private val consent = MutableStateFlow(ConsentState())
    private val updateStatus = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    private val response = MutableStateFlow<AssistantResponse?>(null)

    /**
     * État vocal qui surcharge celui de l'appareil pendant la boucle
     * (LISTENING/THINKING/SPEAKING), `null` hors boucle.
     */
    private val voiceState = MutableStateFlow<LoopState?>(null)

    /**
     * Erreur affichée, alimentée par la source la plus récente (appareil,
     * voix, initialisation SDK ou action locale). Un `StateFlow` ne réémet
     * pas une valeur inchangée : les échecs d'action réinjectent donc
     * explicitement le message courant pour ne pas le perdre.
     */
    private val displayError = MutableStateFlow<String?>(null)

    private var askJob: Job? = null
    private var photo: ByteArray? = null
    private var photoJob: Job? = null

    /** Incrémentée à chaque boucle/arrêt pour ignorer les fins périmées. */
    private var askGeneration = 0

    private var pendingDatAction: (() -> Unit)? = null
    private var previewPermissionJob: Job? = null

    // Permission caméra DAT 1.2.0 (sample officiel CameraAccess) :
    // ActivityResultContract<Permission, DatResult<PermissionStatus, PermissionError>>
    private val datPermissionLauncher =
        registerForActivityResult(Wearables.RequestPermissionContract()) { result ->
            val action = pendingDatAction
            pendingDatAction = null
            if (!consent.value.camera) return@registerForActivityResult
            result.onSuccess { status ->
                if (status == PermissionStatus.Granted) {
                    SafeLog.i(SafeLog.Event.PERMISSION_GRANTED)
                    action?.invoke()
                } else {
                    SafeLog.w(SafeLog.Event.PERMISSION_DENIED)
                    displayError.value = "Autorisation caméra des lunettes refusée : " +
                        "autorise l'accès caméra dans l'application compagnon des lunettes, puis réessaie."
                }
            }.onFailure { error, _ ->
                SafeLog.w(SafeLog.Event.PERMISSION_DENIED)
                displayError.value = "Demande d'autorisation caméra impossible. " +
                    "Vérifie que les lunettes sont allumées et à portée, puis réessaie. (${error.description})"
            }
        }

    private fun purgePhoto(local: ByteArray? = null) {
        local?.fill(0)
        if (::datGateway.isInitialized) datGateway.clearLastPhoto()
    }

    /** Action à exécuter si la permission en cours de demande est accordée. */
    private var pendingPermission: String? = null
    private var pendingAction: (() -> Unit)? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            val permission = pendingPermission
            val action = pendingAction
            pendingPermission = null
            pendingAction = null
            if (permission == null) return@registerForActivityResult
            if (results[permission] == true) {
                SafeLog.i(SafeLog.Event.PERMISSION_GRANTED)
                action?.invoke()
            } else {
                SafeLog.w(SafeLog.Event.PERMISSION_DENIED)
                // Les notifications sont un confort : leur refus ne bloque rien.
                if (permission != Manifest.permission.POST_NOTIFICATIONS) {
                    displayError.value = permissionDeniedMessage(permission)
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        consentStore = ConsentStore(this)
        // Cloud indisponible dans le MVP : forcer false même si une ancienne
        // valeur traînait dans les préférences, et le rendre durable.
        val loaded = consentStore.load()
        consent.value = loaded.copy(cloud = false)
        if (loaded.cloud) consentStore.save(consent.value)

        datGateway = DatGateway(lifecycleScope)
        speech = SpeechController(this)
        audioRouter = AudioRouter(this)

        // Erreurs asynchrones des trois sources, la plus récente gagne.
        lifecycleScope.launch {
            OndelleApp.initError.collect { it?.let { msg -> displayError.value = msg } }
        }
        lifecycleScope.launch {
            datGateway.error.collect { it?.let { msg -> displayError.value = msg } }
        }
        lifecycleScope.launch {
            speech.error.collect { it?.let { msg -> displayError.value = msg } }
        }

        setContent {
            OndelleTheme {
                val datState by datGateway.state.collectAsState()
                val voice by voiceState.collectAsState()
                val preview by datGateway.preview.collectAsState()
                val transcript by speech.transcript.collectAsState()
                val currentResponse by response.collectAsState()
                val error by displayError.collectAsState()
                val currentConsent by consent.collectAsState()
                val currentUpdate by updateStatus.collectAsState()

                AppRoot(
                    state = voice ?: datState,
                    preview = preview,
                    transcript = transcript,
                    response = currentResponse,
                    error = error,
                    consent = currentConsent,
                    onConsentChange = ::onConsentChange,
                    onConnect = ::onConnect,
                    onPreview = ::onPreview,
                    onPhoto = ::onPhoto,
                    onAsk = ::onAsk,
                    onStop = ::stopAll,
                    currentVersion = BuildConfig.VERSION_NAME,
                    updateStatus = currentUpdate,
                    onCheckUpdate = { checkForUpdate(manual = true) },
                    onOpenUpdate = ::openUpdate,
                )
            }
        }

        requestNotificationsIfNeeded()
        checkForUpdate(manual = false)
    }

    /** Vérification mise à jour : notification si nouvelle fonction publiée. */
    private fun checkForUpdate(manual: Boolean) {
        if (updateStatus.value == UpdateStatus.Checking) return
        updateStatus.value = UpdateStatus.Checking
        lifecycleScope.launch {
            try {
                val source = GitHubReleasesUpdateSource(
                    BuildConfig.UPDATE_GITHUB_OWNER, BuildConfig.UPDATE_GITHUB_REPO,
                )
                val status = UpdateLogic.statusFor(BuildConfig.VERSION_NAME, source.latestRelease())
                updateStatus.value = status
                if (status is UpdateStatus.Available) {
                    UpdateNotifier(this@MainActivity).notifyIfNew(status.release)
                }
            } catch (e: Exception) {
                updateStatus.value = if (manual) {
                    UpdateStatus.Failed("Vérification impossible pour le moment.")
                } else UpdateStatus.Idle
            }
        }
    }

    private fun openUpdate() {
        val status = updateStatus.value as? UpdateStatus.Available ?: return
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(status.release.url)))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Retour du deep link « ondelle:// » après l'enregistrement dans
        // l'application compagnon : rien à faire ici, DatGateway observe
        // déjà l'état d'enregistrement et fera passer l'UI à CONNECTED.
    }

    override fun onDestroy() {
        askGeneration++
        askJob?.cancel()
        photoJob?.cancel()
        previewPermissionJob?.cancel()
        pendingDatAction = null
        if (::speech.isInitialized) {
            speech.cancelListening()
            speech.stopSpeaking()
            speech.release()
        }
        if (::audioRouter.isInitialized) audioRouter.release()
        if (::datGateway.isInitialized) { datGateway.clearLastPhoto(); datGateway.stop() }
        super.onDestroy()
    }

    // ---------------------------------------------------------- Consentements

    private fun onConsentChange(requested: ConsentState) {
        val previous = consent.value
        // Le cloud reste désactivé dans le MVP, quoi que demande l'UI.
        val updated = requested.copy(cloud = false)
        consent.value = updated
        consentStore.save(updated)
        SafeLog.i(
            if (updated.camera || updated.microphone) {
                SafeLog.Event.CONSENT_CHANGED
            } else {
                SafeLog.Event.CONSENT_REVOKED
            },
        )
        if (previous.camera && !updated.camera) {
            // Révocation caméra : couper le flux immédiatement.
            photoJob?.cancel()
            previewPermissionJob?.cancel(); previewPermissionJob = null
            pendingDatAction = null
            purgePhoto()
            datGateway.stop()
        }
        if (previous.microphone && !updated.microphone) {
            // Révocation micro : annuler la boucle et couper la voix.
            askGeneration++
            askJob?.cancel()
            speech.cancelListening()
            speech.stopSpeaking()
            lifecycleScope.launch { audioRouter.releaseCommunicationDeviceForTts() }
            voiceState.value = null
        }
    }

    // --------------------------------------------------------------- Actions

    private fun onConnect() {
        if (!sdkReady()) return
        ensurePermission(Manifest.permission.BLUETOOTH_CONNECT) {
            displayError.value = null
            SafeLog.i(SafeLog.Event.REGISTRATION_STARTED)
            datGateway.register(this)
        }
    }

    private fun onPreview() {
        if (!sdkReady()) return
        if (!consent.value.camera) {
            displayError.value =
                "Active d'abord le consentement caméra pour lancer l'aperçu."
            return
        }
        if (previewPermissionJob?.isActive == true) return
        ensurePermission(Manifest.permission.BLUETOOTH_CONNECT) {
            displayError.value = null
            previewPermissionJob = lifecycleScope.launch {
                when (datGateway.isCameraPermissionGranted()) {
                    true -> { SafeLog.i(SafeLog.Event.PREVIEW_STARTED); datGateway.startPreview() }
                    false -> {
                        pendingDatAction = {
                            SafeLog.i(SafeLog.Event.PREVIEW_STARTED); datGateway.startPreview()
                        }
                        datPermissionLauncher.launch(Permission.CAMERA)
                    }
                    null -> displayError.value = datGateway.error.value
                        ?: "Impossible de vérifier l'autorisation caméra des lunettes."
                }
            }
        }
    }

    private fun onPhoto() {
        if (!sdkReady()) return
        if (!consent.value.camera) {
            displayError.value =
                "Active d'abord le consentement caméra pour prendre une photo."
            return
        }
        if (photoJob?.isActive == true) return
        ensurePermission(Manifest.permission.BLUETOOTH_CONNECT) {
            photoJob = lifecycleScope.launch {
                val photo = try {
                    datGateway.capturePhoto()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RuntimeException) {
                    SafeLog.e(SafeLog.Event.PHOTO_FAILED, e)
                    null
                }
                if (photo != null) {
                    displayError.value = null
                    SafeLog.i(SafeLog.Event.PHOTO_CAPTURED)
                } else {
                    SafeLog.w(SafeLog.Event.PHOTO_FAILED)
                    displayError.value = datGateway.error.value
                        ?: "La photo a échoué. Vérifie que l'aperçu est actif, puis réessaie."
                }
            }
        }
    }

    private fun onAsk() {
        if (askJob?.isActive == true) return
        if (!consent.value.microphone) {
            displayError.value =
                "Active d'abord le consentement microphone pour poser une question."
            return
        }
        ensurePermission(Manifest.permission.RECORD_AUDIO) {
            ensurePermission(Manifest.permission.BLUETOOTH_CONNECT) { startQuestionLoop() }
        }
    }

    /** Bouton « Arrêter » : tout couper, garder consentements et réponse. */
    private fun stopAll() {
        askGeneration++
        askJob?.cancel()
        askJob = null
        photoJob?.cancel()
        photoJob = null
        previewPermissionJob?.cancel(); previewPermissionJob = null
        pendingDatAction = null
        speech.cancelListening()
        speech.stopSpeaking()
        lifecycleScope.launch { audioRouter.releaseCommunicationDeviceForTts() }
        purgePhoto()
        datGateway.stop()
        voiceState.value = null
        SafeLog.i(SafeLog.Event.SESSION_STOPPED)
    }

    // --------------------------------------------------------- Boucle question

    private fun startQuestionLoop() {
        val generation = ++askGeneration
        askJob = lifecycleScope.launch {
            try {
                displayError.value = null
                response.value = null

                // 1. Photo optionnelle : fraîche si l'aperçu tourne, sinon
                // la dernière photo prise explicitement et pas encore
                // jointe à une question. Un échec de capture ne bloque pas
                // la question, elle part simplement sans photo.
                photo = optionalPhoto()

                // 2. Écoute STT fr-FR (push-to-talk, fin sur silence).
                voiceState.value = LoopState.LISTENING
                SafeLog.i(SafeLog.Event.LISTENING_STARTED)
                // Routage HFP/SCO confirmé avant écoute (fail-closed :
                // sans confirmation, erreur explicite, pas de repli muet).
                if (!audioRouter.routeToBluetoothAndAwaitConfirmation()) {
                    displayError.value = audioRouter.state.value.errorFr
                        ?: "Micro des lunettes indisponible : vérifie la connexion Bluetooth, puis réessaie."
                    purgePhoto(photo); photo = null
                    return@launch
                }
                speech.startListening()
                val question = speech.stopListeningAndAwaitResult()

                // 3. Fermer le micro, libérer HFP/SCO avant TTS A2DP.
                if (!audioRouter.releaseCommunicationDeviceForTts()) {
                    displayError.value = audioRouter.state.value.errorFr
                        ?: "Libération du micro des lunettes non confirmée."
                    purgePhoto(photo); photo = null
                    return@launch
                }
                SafeLog.i(SafeLog.Event.LISTENING_STOPPED)
                if (question.isNullOrBlank()) {
                    displayError.value = speech.error.value
                        ?: "Je n'ai rien entendu. Réessaie en parlant dès l'ouverture du micro."
                    return@launch
                }

                // 4. Réponse simulée locale (aucun envoi cloud).
                if (!consent.value.camera && photo != null) { purgePhoto(photo); photo = null }
                voiceState.value = LoopState.THINKING
                SafeLog.i(SafeLog.Event.ASSISTANT_REQUESTED)
                val answer = try {
                    assistant.ask(AssistantRequest(question = question, photoJpeg = photo))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RuntimeException) {
                    SafeLog.e(SafeLog.Event.ASSISTANT_FAILED, e)
                    displayError.value =
                        "La réponse simulée n'a pas pu être produite. Réessaie."
                    return@launch
                }
                purgePhoto(photo); photo = null
                response.value = answer
                SafeLog.i(SafeLog.Event.ASSISTANT_RESPONDED)

                // 5. Lecture TTS fr-FR, micro déjà fermé.
                voiceState.value = LoopState.SPEAKING
                SafeLog.i(SafeLog.Event.SPEAKING_STARTED)
                speech.speakAndAwait(answer.text)
                speech.error.value?.let { displayError.value = it }
                SafeLog.i(SafeLog.Event.SPEAKING_STOPPED)
            } finally {
                purgePhoto(photo); photo = null
                if (generation == askGeneration) {
                    speech.cancelListening()
                    voiceState.value = null
                }
            }
        }
    }

    private suspend fun optionalPhoto(): ByteArray? {
        if (!consent.value.camera || OndelleApp.initError.value != null) return null
        if (datGateway.state.value == LoopState.PREVIEW) {
            val captured = try {
                datGateway.capturePhoto()
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                SafeLog.e(SafeLog.Event.PHOTO_FAILED, e)
                null
            }
            if (captured != null) {
                SafeLog.i(SafeLog.Event.PHOTO_CAPTURED)
                return captured
            }
            // Capture impossible : question sans photo, erreur appareil
            // déjà remontée via datGateway.error.
            SafeLog.w(SafeLog.Event.PHOTO_FAILED)
            return null
        }
        return datGateway.lastPhoto.value
    }

    // ------------------------------------------------------------ Permissions

    private fun sdkReady(): Boolean {
        val initError = OndelleApp.initError.value
        if (initError != null) displayError.value = initError
        return initError == null
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) ==
            PackageManager.PERMISSION_GRANTED

    /** Exécute [action] si la permission est accordée, sinon la demande. */
    private fun ensurePermission(permission: String, action: () -> Unit) {
        if (hasPermission(permission)) {
            action()
        } else {
            pendingPermission = permission
            pendingAction = action
            permissionLauncher.launch(arrayOf(permission))
        }
    }

    private fun requestNotificationsIfNeeded() {
        // POST_NOTIFICATIONS n'existe qu'à partir d'Android 13 (API 33) ;
        // minSdk 31, donc vérification explicite. Refus non bloquant.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (hasPermission(Manifest.permission.POST_NOTIFICATIONS)) return
        pendingPermission = Manifest.permission.POST_NOTIFICATIONS
        pendingAction = null
        permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
    }

    private fun permissionDeniedMessage(permission: String): String = when (permission) {
        Manifest.permission.BLUETOOTH_CONNECT ->
            "Permission Bluetooth refusée : autorise le Bluetooth pour connecter " +
                "les lunettes (Réglages → Applications → Ondelle → Autorisations)."
        Manifest.permission.RECORD_AUDIO ->
            "Permission microphone refusée : autorise le micro pour poser une " +
                "question (Réglages → Applications → Ondelle → Autorisations)."
        else ->
            "Permission refusée : autorise-la dans Réglages → Applications → " +
                "Ondelle → Autorisations, puis réessaie."
    }

    private companion object {
    }
}
