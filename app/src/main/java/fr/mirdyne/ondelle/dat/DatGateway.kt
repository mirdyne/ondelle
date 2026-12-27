package fr.mirdyne.ondelle.dat

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.meta.wearable.dat.camera.Camera
import com.meta.wearable.dat.camera.addCamera
import com.meta.wearable.dat.camera.types.PhotoData
import com.meta.wearable.dat.camera.types.StreamConfiguration
import com.meta.wearable.dat.camera.types.StreamState
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.session.DeviceSession
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.core.types.RegistrationState
import fr.mirdyne.ondelle.core.LoopState
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Passerelle unique vers le SDK DAT (voir CONTRACT.md).
 *
 * Prérequis : `Wearables.initialize(context)` déjà appelé par OndelleApp,
 * permissions Android (Bluetooth) accordées, consentement caméra donné dans l'UI.
 *
 * TODO(permission caméra DAT, à brancher côté UI/Activity) :
 * la demande passe par un Activity Result, à enregistrer dans l'Activity
 * (jamais dans un click handler), par exemple :
 * ```
 * private val cameraPermissionLauncher =
 *     registerForActivityResult(Wearables.RequestPermissionContract()) { result ->
 *         result.onSuccess { status ->
 *             if (status == PermissionStatus.Granted) gateway.startPreview()
 *         }.onFailure { error, _ -> /* afficher error.description */ }
 *     }
 * // au clic « Aperçu », si l'erreur ci-dessous est affichée :
 * cameraPermissionLauncher.launch(Permission.CAMERA)
 * ```
 * Ici, on se contente de vérifier le statut et de produire une erreur
 * actionnable si la permission n'est pas accordée.
 */
class DatGateway(private val scope: CoroutineScope) {

    private val _state = MutableStateFlow(LoopState.IDLE)
    val state: StateFlow<LoopState> = _state.asStateFlow()

    private val _preview = MutableStateFlow<Bitmap?>(null)
    val preview: StateFlow<Bitmap?> = _preview.asStateFlow()

    private val _lastPhoto = MutableStateFlow<ByteArray?>(null)
    val lastPhoto: StateFlow<ByteArray?> = _lastPhoto.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private var registrationJob: Job? = null

    /** Vrai entre [register] et son issue (succès, échec, annulation, [stop]). */
    private var registrationPending = false
    private val sessionJobs = mutableListOf<Job>()
    private var session: DeviceSession? = null
    private var camera: Camera? = null
    private var addingCamera = false

    /**
     * Garde d'idempotence de [startPreview], posée de façon synchrone avant
     * toute suspension (la vérification de permission suspend alors que
     * `session`/`camera` valent encore null). Remise à faux par
     * [teardownSession] et sur tout échec, pour permettre une relance.
     */
    private var startingPreview = false

    /** Incrémente à chaque arrêt/redémarrage pour ignorer les collecteurs périmés. */
    private var generation = 0

    fun register(activity: Activity) {
        _error.value = null
        _state.value = LoopState.REGISTERING
        registrationPending = true
        registrationJob?.cancel()
        registrationJob = scope.launch {
            // Dernier état non-REGISTERED vu : sert à détecter un retour à
            // l'état initial (annulation/échec dans l'app compagnon) sans
            // dépendre des noms exacts des autres valeurs du SDK.
            var previous: RegistrationState? = null
            try {
                Wearables.registrationState.collect { registrationState ->
                    if (!registrationPending) return@collect
                    when {
                        registrationState == RegistrationState.REGISTERED -> {
                            registrationPending = false
                            _error.value = null
                            if (_state.value == LoopState.REGISTERING ||
                                _state.value == LoopState.ERROR
                            ) {
                                _state.value = LoopState.CONNECTED
                            }
                            endRegistrationCollection()
                        }
                        isRegistrationFailure(registrationState) ||
                            (isNotRegistered(registrationState) &&
                                previous != null && previous != registrationState) -> {
                            // Échec/annulation : ne jamais rester bloqué en
                            // REGISTERING, l'utilisateur peut relancer.
                            registrationPending = false
                            fail(
                                "La connexion aux lunettes n'a pas abouti. Vérifie qu'elles " +
                                    "sont allumées et à portée, valide la demande dans " +
                                    "l'application compagnon, puis réessaie.",
                            )
                            endRegistrationCollection()
                        }
                        else -> previous = registrationState
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (registrationPending) {
                    registrationPending = false
                    fail("La connexion aux lunettes a échoué. Réessaie.")
                }
            }
        }
        try {
            Wearables.startRegistration(activity)
        } catch (e: Exception) {
            // Échec synchrone : débloquer REGISTERING tout de suite.
            registrationPending = false
            endRegistrationCollection()
            fail("La connexion aux lunettes n'a pas pu démarrer. Réessaie.")
        }
    }

    /** Arrête le collecteur d'enregistrement (issue atteinte ou [stop]). */
    private fun endRegistrationCollection() {
        val job = registrationJob
        registrationJob = null
        job?.cancel()
    }

    /**
     * États terminaux d'échec, reconnus par libellé faute de valeurs SDK
     * vérifiées dans le contrat (seul `REGISTERED` y est garanti) :
     * on n'invente aucun membre d'énumération.
     */
    private fun isRegistrationFailure(state: RegistrationState): Boolean {
        val label = state.toString().uppercase()
        return "UNAVAILABLE" in label || "FAILED" in label || "FAILURE" in label ||
            "ERROR" in label || "CANCEL" in label || "DENIED" in label ||
            "REJECTED" in label
    }

    private fun isNotRegistered(state: RegistrationState): Boolean {
        val label = state.toString().uppercase()
        return "NOT_REGISTERED" in label || "UNREGISTERED" in label ||
            "NOTREGISTERED" in label
    }

    fun startPreview() {
        // Garde synchrone : un second appel pendant la suspension de la
        // vérification de permission ne relance pas une tentative concurrente.
        if (startingPreview || session != null || camera != null) return
        startingPreview = true
        _error.value = null
        val gen = ++generation
        scope.launch {
            try {
                if (!checkCameraPermission()) {
                    if (gen == generation) startingPreview = false
                    return@launch
                }
                if (gen != generation) return@launch
                createSession(gen)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Exception synchrone du SDK (permission, création de session…) :
                // état propre et garde libérée pour pouvoir relancer.
                if (gen == generation) {
                    teardownSession()
                    fail(
                        "La connexion aux lunettes a échoué. Vérifie qu'elles sont " +
                            "allumées, dépliées et à portée Bluetooth, puis relance l'aperçu.",
                    )
                }
            }
        }
    }

    /**
     * Purge immédiate de la dernière photo : les octets sont zéroïsés avant
     * de lâcher la référence. Attention, le tableau retourné par
     * [capturePhoto] est la même référence : il est invalidé aussi.
     * À appeler après réponse de l'assistant, sur révocation du
     * consentement caméra ; [stop] l'appelle déjà.
     */
    fun clearLastPhoto() {
        _lastPhoto.value?.fill(0)
        _lastPhoto.value = null
    }

    /**
     * Capture une photo du flux, **toujours normalisée en JPEG** : le
     * résultat (et [lastPhoto]) ne contient jamais de HEIC, il peut donc
     * alimenter `AssistantRequest.photoJpeg` sans ambiguïté. Un HEIC est
     * décodé puis ré-encodé en JPEG ; si le décodage échoue, erreur
     * explicite et `null`, jamais les octets HEIC bruts.
     */
    suspend fun capturePhoto(): ByteArray? {
        // Une nouvelle capture remplace l'ancienne : purge d'abord, pour ne
        // jamais resservir une photo périmée si celle-ci échoue.
        clearLastPhoto()
        val gen = generation
        val activeCamera = camera
        if (activeCamera == null) {
            fail("Aucun aperçu en cours : lance d'abord l'aperçu, puis réessaie la photo.")
            return null
        }
        var capturedBitmap: Bitmap? = null
        var heicBytes: ByteArray? = null
        var captureFailed = false
        try {
            activeCamera.stream.capturePhoto()
                .onSuccess { photoData ->
                    // PhotoData est un type scellé : Bitmap ou HEIC (pas un simple .data).
                    when (photoData) {
                        is PhotoData.Bitmap -> capturedBitmap = photoData.bitmap
                        is PhotoData.HEIC -> heicBytes = photoData.data.toByteArray()
                    }
                }
                .onFailure { error, _ ->
                    captureFailed = true
                    fail("La photo a échoué. Vérifie que l'aperçu est actif, puis réessaie.", error.description)
                }
        } catch (e: CancellationException) {
            heicBytes?.fill(0)
            throw e
        } catch (e: Exception) {
            heicBytes?.fill(0)
            if (gen == generation) {
                fail("La photo a échoué. Vérifie que l'aperçu est actif, puis réessaie.")
            }
            return null
        }
        if (captureFailed) return null
        if (gen != generation) {
            // Arrêt/redémarrage pendant la capture : ne pas ressusciter une
            // photo après la purge de stop().
            heicBytes?.fill(0)
            return null
        }

        var decodedHeic: Bitmap? = null
        val bitmap = capturedBitmap ?: heicBytes?.let { bytes ->
            try {
                // Décodage HEIC par la plateforme (minSdk 31) hors thread UI.
                withContext(Dispatchers.Default) {
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }.also { decodedHeic = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } finally {
                bytes.fill(0) // les octets HEIC source ne survivent pas
            }
        }
        if (bitmap == null) {
            fail(
                "La photo reçue n'a pas pu être convertie en JPEG. " +
                    "Vérifie que l'aperçu est actif, puis réessaie.",
            )
            return null
        }

        val photo = try {
            bitmap.toJpegBytesOrNull()
        } finally {
            // Seul le bitmap décodé du HEIC nous appartient ; celui du SDK, non.
            decodedHeic?.recycle()
        }
        if (gen != generation) {
            photo?.fill(0)
            return null
        }
        if (photo == null || !photo.isJpeg()) {
            photo?.fill(0)
            fail(
                "La photo n'a pas pu être encodée en JPEG. " +
                    "Vérifie que l'aperçu est actif, puis réessaie.",
            )
            return null
        }
        _lastPhoto.value = photo
        _error.value = null
        return photo
    }

    /**
     * Encode en JPEG en vérifiant le retour de [Bitmap.compress] :
     * `null` si l'encodage échoue ou produit un tableau vide, jamais un
     * succès vide. Les octets partiels sont zéroïsés.
     */
    private suspend fun Bitmap.toJpegBytesOrNull(): ByteArray? =
        withContext(Dispatchers.Default) {
            try {
                ByteArrayOutputStream().use { out ->
                    if (!compress(Bitmap.CompressFormat.JPEG, 90, out)) {
                        out.toByteArray().fill(0)
                        null
                    } else {
                        out.toByteArray().takeIf { it.isNotEmpty() }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }

    /** Marqueur de début d'image JPEG (FF D8) : garde-fou de normalisation. */
    private fun ByteArray.isJpeg(): Boolean =
        size >= 2 && this[0] == 0xFF.toByte() && this[1] == 0xD8.toByte()

    fun stop() {
        registrationPending = false
        endRegistrationCollection()
        clearLastPhoto()
        teardownSession()
        _state.value = LoopState.IDLE
    }

    /**
     * Retour à un état propre relançable : collecteurs de session annulés
     * et vidés, caméra/session arrêtées et oubliées (terminales, jamais
     * réutilisées), gardes libérées, génération incrémentée pour ignorer
     * tout collecteur périmé. Utilisé par [stop], par l'arrêt côté
     * lunettes (`STOPPED`) et après échec `addCamera`/`stream.start`.
     * Ne touche ni à l'état affiché ni à l'erreur : à l'appelant de dire
     * pourquoi on s'est arrêté.
     */
    private fun teardownSession() {
        generation++
        sessionJobs.forEach { it.cancel() }
        sessionJobs.clear()
        val stoppedCamera = camera
        camera = null
        val stoppedSession = session
        session = null
        addingCamera = false
        startingPreview = false
        _preview.value = null
        // Un stop() SDK qui lève ne doit pas empêcher le nettoyage local.
        try {
            stoppedCamera?.stop()
        } catch (e: Exception) {
            // Déjà terminale côté SDK : la référence locale est lâchée.
        }
        try {
            stoppedSession?.stop()
        } catch (e: Exception) {
            // Idem.
        }
    }

    /** true=accordée, false=refusée (demander via RequestPermissionContract), null=erreur. */
    suspend fun isCameraPermissionGranted(): Boolean? {
        var result: Boolean? = null
        Wearables.checkPermissionStatus(Permission.CAMERA)
            .onSuccess { status -> result = status == PermissionStatus.Granted }
            .onFailure { error, _ ->
                fail(
                    "Impossible de vérifier l'autorisation caméra des lunettes. " +
                        "Vérifie que les lunettes sont allumées, dépliées et à portée, puis réessaie.",
                    error.description,
                )
            }
        return result
    }

    private suspend fun checkCameraPermission(): Boolean {
        val granted = isCameraPermissionGranted()
        if (granted == false) {
            fail(
                "L'autorisation caméra des lunettes n'est pas accordée. " +
                    "Autorise l'accès caméra dans l'application compagnon des lunettes, puis relance l'aperçu.",
            )
        }
        return granted == true
    }

    private fun createSession(gen: Int) {
        Wearables.createSession(AutoDeviceSelector()).fold(
            onSuccess = { created ->
                if (gen != generation) {
                    created.stop()
                    return@fold
                }
                session = created
                observeSession(created, gen)
                created.start() // fire-and-forget : les échecs arrivent via session.errors
            },
            onFailure = { error, _ ->
                // Garde libérée : une relance de l'aperçu reste possible.
                if (gen == generation) startingPreview = false
                fail(
                    "Connexion aux lunettes impossible. Vérifie qu'elles sont allumées, " +
                        "dépliées, portées et à portée Bluetooth, puis réessaie.",
                    error.description,
                )
            },
        )
    }

    private fun observeSession(activeSession: DeviceSession, gen: Int) {
        sessionJobs += scope.launch {
            activeSession.errors.collect { error ->
                if (gen != generation) return@collect
                fail("La session avec les lunettes a signalé un problème.", error.description, fatal = false)
            }
        }
        sessionJobs += scope.launch {
            activeSession.state.collect { sessionState ->
                if (gen != generation) return@collect
                when (sessionState) {
                    DeviceSessionState.STARTED -> {
                        if (_state.value != LoopState.PREVIEW) _state.value = LoopState.CONNECTED
                        // addCamera uniquement une fois STARTED, et une seule fois
                        // (une reprise PAUSED -> STARTED garde la caméra existante).
                        if (camera == null && !addingCamera) addCamera(activeSession, gen)
                    }
                    DeviceSessionState.STOPPED -> {
                        // Arrêt côté lunettes : annuler/vider aussi les
                        // sessionJobs (dont ce collecteur), sinon fuite de
                        // coroutines et gardes jamais libérées.
                        if (session === activeSession || session == null) {
                            teardownSession()
                        }
                        if (_state.value != LoopState.ERROR) _state.value = LoopState.IDLE
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun addCamera(activeSession: DeviceSession, gen: Int) {
        addingCamera = true
        activeSession.addCamera(
            StreamConfiguration(videoQuality = VideoQuality.MEDIUM, frameRate = 24),
        ).fold(
            onSuccess = { added ->
                if (gen != generation) {
                    // Tentative périmée : ne pas toucher aux gardes de la nouvelle.
                    try {
                        added.stop()
                    } catch (e: Exception) {
                        // Déjà terminale côté SDK.
                    }
                    return@fold
                }
                addingCamera = false
                camera = added
                observeCamera(added, gen)
                added.stream.start().onFailure { error, _ ->
                    if (gen != generation) return@onFailure
                    // Nettoyage complet (caméra/session/jobs/gardes) : sans
                    // lui, la garde de startPreview bloquait toute relance
                    // alors que le message invite à relancer l'aperçu.
                    teardownSession()
                    fail(
                        "Le flux caméra n'a pas pu démarrer. Vérifie que les lunettes sont " +
                            "portées et dépliées, puis relance l'aperçu.",
                        error.description,
                    )
                }
            },
            onFailure = { error, _ ->
                if (gen != generation) return@fold
                // Idem : session/jobs/gardes nettoyés, relance possible.
                teardownSession()
                fail("Impossible d'activer la caméra des lunettes. Relance l'aperçu.", error.description)
            },
        )
    }

    private fun observeCamera(activeCamera: Camera, gen: Int) {
        sessionJobs += scope.launch {
            activeCamera.stream.state.collect { streamState ->
                if (gen != generation) return@collect
                when (streamState) {
                    StreamState.STREAMING -> {
                        _error.value = null
                        _state.value = LoopState.PREVIEW
                    }
                    StreamState.PAUSED -> {
                        // Pause côté lunettes (charnière, chaleur…) : peut reprendre seule.
                        _error.value = "Aperçu en pause côté lunettes : vérifie qu'elles sont portées et dépliées."
                    }
                    StreamState.STOPPED, StreamState.CLOSED -> {
                        if (camera === activeCamera) camera = null
                        _preview.value = null
                        if (_state.value == LoopState.PREVIEW) _state.value = LoopState.CONNECTED
                    }
                    else -> Unit
                }
            }
        }
        sessionJobs += scope.launch {
            activeCamera.stream.errorStream.collect { error ->
                if (gen != generation) return@collect
                // Erreur de flux : informative ou critique, l'état du flux dit la suite.
                _error.value = "Problème de flux caméra. Si l'aperçu ne revient pas, arrête puis relance-le." +
                    detail(error.description)
            }
        }
        sessionJobs += scope.launch {
            // Buffer d'1 frame : on jette les frames en retard au lieu de les accumuler,
            // et collectLatest abandonne une conversion dépassée par une frame plus récente.
            activeCamera.stream.videoStream
                .buffer(capacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
                .collectLatest { frame ->
                    if (gen != generation) return@collectLatest
                    if (frame.isCompressed || frame.isCodecConfig) return@collectLatest
                    try {
                        val bitmap = withContext(Dispatchers.Default) {
                            // Copie défensive : le buffer peut être réutilisé par le SDK.
                            FrameConverter.i420ToBitmap(frame.buffer.snapshot(), frame.width, frame.height)
                        }
                        if (bitmap != null && gen == generation) _preview.value = bitmap
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _error.value = "Une image de l'aperçu n'a pas pu être affichée."
                    }
                }
        }
    }

    private fun fail(message: String, description: String? = null, fatal: Boolean = true) {
        _error.value = message + detail(description)
        if (fatal) _state.value = LoopState.ERROR
    }

    private fun detail(description: String?): String =
        if (description.isNullOrBlank()) "" else " (détail technique : $description)"

    private fun ByteBuffer.snapshot(): ByteBuffer {
        val copy = duplicate()
        val bytes = ByteArray(copy.remaining())
        copy.get(bytes)
        return ByteBuffer.wrap(bytes)
    }

    private fun ByteBuffer.toByteArray(): ByteArray {
        val copy = duplicate()
        return ByteArray(copy.remaining()).also { copy.get(it) }
    }
}
