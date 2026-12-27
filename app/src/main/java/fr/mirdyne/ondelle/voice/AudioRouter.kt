package fr.mirdyne.ondelle.voice

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import java.util.concurrent.Executor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Route de communication audio en vigueur, telle qu'elle doit être lue
 * par l'interface (jamais devinée).
 */
enum class AudioRoute {
    /** Aucun routage demandé par l'application. */
    IDLE,

    /** Demande Bluetooth envoyée, confirmation du système en attente. */
    BLUETOOTH_REQUESTED,

    /** Périphérique Bluetooth de communication confirmé par le système. */
    BLUETOOTH,

    /** Repli téléphone demandé explicitement, confirmation en attente. */
    PHONE_FALLBACK_REQUESTED,

    /** Repli téléphone explicite confirmé (micro et haut-parleur du téléphone). */
    PHONE_FALLBACK,

    /**
     * Libération du lien de communication demandée pour la synthèse
     * vocale, coupure HFP/SCO pas encore confirmée par le système :
     * ne pas encore parler.
     */
    RELEASE_FOR_TTS_REQUESTED,

    /**
     * Lien de communication libéré pour la synthèse vocale : aucun lien
     * HFP/SCO n'est maintenu pendant que l'assistant parle, la sortie suit
     * la route média par défaut du système (A2DP si actif, sinon téléphone).
     */
    RELEASED_FOR_TTS,

    /** Route posée par le système ou une autre application, pas par nous. */
    EXTERNAL,

    /** Route demandée impossible ou retirée ; aucun repli automatique. */
    UNAVAILABLE,
}

/**
 * État lisible du routage, prêt à afficher.
 *
 * [messageFr] décrit la route en français, [errorFr] explique un échec
 * sans jamais le masquer. [deviceName] est le nom du périphérique routé
 * quand le système le fournit (plusieurs casques peuvent coexister :
 * l'utilisateur doit voir lequel écoute) ; l'adresse du périphérique
 * n'est jamais exposée.
 */
data class AudioRouteState(
    val route: AudioRoute = AudioRoute.IDLE,
    val deviceId: Int? = null,
    val deviceName: String? = null,
    val deviceType: Int? = null,
    val messageFr: String = "Aucun routage de communication demandé.",
    val errorFr: String? = null,
) {
    /** Vrai seulement quand le système a confirmé le périphérique Bluetooth. */
    val isBluetoothConfirmed: Boolean get() = route == AudioRoute.BLUETOOTH

    /** Vrai quand le repli téléphone explicite est demandé ou confirmé. */
    val isPhoneFallback: Boolean
        get() = route == AudioRoute.PHONE_FALLBACK ||
            route == AudioRoute.PHONE_FALLBACK_REQUESTED

    /**
     * Vrai quand un lien de communication (HFP/SCO ou équivalent) est
     * demandé ou maintenu par nous : la synthèse vocale ne doit pas
     * démarrer dans cet état, appeler d'abord
     * [AudioRouter.releaseCommunicationDeviceForTts].
     */
    val isCommunicationRouteHeld: Boolean
        get() = route == AudioRoute.BLUETOOTH ||
            route == AudioRoute.BLUETOOTH_REQUESTED ||
            route == AudioRoute.RELEASE_FOR_TTS_REQUESTED ||
            isPhoneFallback

    /** Vrai quand le lien de communication a été libéré pour parler. */
    val isReleasedForTts: Boolean get() = route == AudioRoute.RELEASED_FOR_TTS
}

/**
 * Routage du périphérique de communication (API 31+, minSdk du contrat).
 *
 * Séquence vocale imposée par le Bluetooth : écouter via le profil
 * mains-libres (HFP/SCO, bande vocale), puis **fermer ce lien avant de
 * parler** pour que la réponse parte en qualité média (A2DP) et non en
 * qualité « appel ». HFP et A2DP sont mutuellement exclusifs en pratique.
 *
 * Règles :
 * - [routeToBluetoothForListening] / [routeToBluetoothAndAwaitConfirmation]
 *   ne retombent **jamais** silencieusement sur le téléphone : en cas
 *   d'absence ou de refus, l'état passe en [AudioRoute.UNAVAILABLE] avec
 *   une erreur lisible (fail-closed).
 * - Le repli téléphone n'existe que par [usePhoneFallbackExplicitly],
 *   appelé sur décision explicite (utilisateur ou interface), et il est
 *   étiqueté comme tel dans l'état.
 * - [releaseCommunicationDeviceForTts] (suspend, attend la confirmation
 *   de coupure) doit être appelé avant toute synthèse vocale et son
 *   résultat vérifié : `false` signifie qu'un périphérique Bluetooth
 *   de communication est encore actif, il ne faut pas parler par-dessus.
 * - Un appel en cours (`MODE_IN_CALL`/`MODE_RINGTONE`) n'est jamais
 *   perturbé : demande et libération sont refusées avec erreur lisible.
 * - Aucune journalisation ici : ni nom de périphérique, ni transcription.
 *
 * Prérequis manifest : `MODIFY_AUDIO_SETTINGS` (permission normale) pour
 * `setCommunicationDevice`/`mode`, `BLUETOOTH_CONNECT` pour lire le nom du
 * périphérique. Sans elles, les appels échouent proprement en
 * [AudioRoute.UNAVAILABLE] au lieu de planter.
 */
class AudioRouter(context: Context) {

    private val appContext: Context = context.applicationContext

    private val audioManager: AudioManager = requireNotNull(
        appContext.getSystemService(AudioManager::class.java),
    ) { "Service audio système indisponible." }

    private val lock = Any()

    private val _state = MutableStateFlow(AudioRouteState())

    /** État courant du routage, à afficher tel quel. */
    val state: StateFlow<AudioRouteState> = _state.asStateFlow()

    private enum class RequestedKind { BLUETOOTH, PHONE }

    /** Vrai quand la route en vigueur a été posée par nous. */
    private var ownsRoute = false

    private var requestedDeviceId: Int? = null
    private var requestedKind: RequestedKind? = null

    /** Intention du prochain effacement de route, pour l'état qui suit. */
    private var releasingIntent: AudioRoute? = null

    private var listenerRegistered = false

    /** Erreur du dernier enregistrement du rappel système, si échec. */
    private var listenerErrorFr: String? = null

    // Exécuteur direct : le rappel ne touche ni l'interface ni le disque,
    // il met seulement l'état à jour sous verrou. Évite les rappels
    // périmés en file sur le thread principal.
    private val directExecutor = Executor { command -> command.run() }

    private val deviceChangedListener =
        object : AudioManager.OnCommunicationDeviceChangedListener {
            override fun onCommunicationDeviceChanged(device: AudioDeviceInfo?) {
                synchronized(lock) { onDeviceChangedLocked(device) }
            }
        }

    init {
        synchronized(lock) {
            if (!ensureListenerLocked()) {
                _state.value = _state.value.copy(errorFr = listenerErrorFr)
            }
        }
    }

    /**
     * Demande le périphérique Bluetooth de communication pour écouter
     * (SCO de préférence, casque BLE sinon).
     *
     * Retourne `true` si la demande est acceptée par le système ; la
     * confirmation effective arrive via [state] ([AudioRoute.BLUETOOTH]).
     * Préférer [routeToBluetoothAndAwaitConfirmation] avant de capturer :
     * enregistrer avant confirmation capterait le début sur le mauvais
     * micro. Aucun repli téléphone automatique en cas d'échec.
     */
    fun routeToBluetoothForListening(): Boolean = synchronized(lock) {
        requestBluetoothLocked() != null
    }

    /**
     * Demande Bluetooth sous verrou ; retourne l'identifiant du
     * périphérique demandé, ou `null` si la demande a échoué (l'état
     * porte alors l'erreur). L'identifiant est capturé sous verrou pour
     * que l'attente de confirmation ne relise pas l'état hors verrou.
     */
    private fun requestBluetoothLocked(): Int? {
        val devices = availableDevicesLocked()
        if (devices == null) {
            failRequestLocked(
                "Permission audio manquante pour lister les périphériques " +
                    "de communication. Repli téléphone non activé.",
            )
            return null
        }
        val device = devices
            .filter { isBluetoothType(it.type) }
            .minByOrNull { if (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) 0 else 1 }
        if (device == null) {
            failRequestLocked(
                "Aucun périphérique Bluetooth de communication disponible. " +
                    "Repli téléphone non activé.",
            )
            return null
        }
        return if (requestDeviceLocked(device, RequestedKind.BLUETOOTH)) {
            device.id
        } else {
            null
        }
    }

    /**
     * Demande la route Bluetooth et attend sa confirmation par le système.
     *
     * Fail-closed : en cas de refus ou de dépassement de [timeoutMs], la
     * demande est retirée (lien libéré, mode restauré), l'état explique
     * l'échec et le résultat est `false` — ne pas commencer à écouter,
     * et ne pas basculer sur le téléphone sans décision explicite.
     */
    suspend fun routeToBluetoothAndAwaitConfirmation(
        timeoutMs: Long = DEFAULT_ROUTE_TIMEOUT_MS,
    ): Boolean {
        val targetId = synchronized(lock) { requestBluetoothLocked() }
            ?: return false
        val confirmed = try {
            withTimeoutOrNull(timeoutMs) {
                state.first {
                    it.route == AudioRoute.BLUETOOTH && it.deviceId == targetId
                }
            }
        } catch (cancelled: CancellationException) {
            abandonPendingRequest(targetId)
            throw cancelled
        }
        if (confirmed != null) return true
        synchronized(lock) {
            // Ne retirer que si cette demande est toujours la nôtre et
            // toujours en attente (pas confirmée entre-temps, pas remplacée).
            if (requestedDeviceId == targetId &&
                _state.value.route == AudioRoute.BLUETOOTH_REQUESTED
            ) {
                val timeoutErrorFr = "Le périphérique Bluetooth n'a pas " +
                    "confirmé le routage sous ${timeoutMs} ms. Écoute non " +
                    "démarrée, repli téléphone non activé."
                if (clearRouteLocked(AudioRoute.UNAVAILABLE)) {
                    _state.value = _state.value.copy(
                        messageFr = "Route Bluetooth non confirmée à temps.",
                        errorFr = timeoutErrorFr,
                    )
                } else {
                    // Libération échouée : garder la route réelle et son
                    // erreur, en y ajoutant le contexte du timeout au
                    // lieu de les écraser.
                    _state.value = _state.value.copy(
                        errorFr = listOfNotNull(
                            timeoutErrorFr,
                            _state.value.errorFr,
                        ).joinToString(" "),
                    )
                }
            }
        }
        return _state.value.let {
            it.route == AudioRoute.BLUETOOTH && it.deviceId == targetId
        }
    }

    /**
     * Repli téléphone **explicite** : micro et haut-parleur du téléphone.
     *
     * À n'appeler que sur décision visible (bouton, réglage), jamais en
     * réaction silencieuse à un échec Bluetooth. Sélectionne le
     * haut-parleur intégré comme périphérique de communication quand il
     * est proposé ; sinon libère toute route pour revenir à la route
     * téléphone par défaut, toujours étiquetée repli dans l'état.
     * Retourne `false` si un périphérique Bluetooth reste actif malgré
     * la demande (le repli n'est alors pas effectif).
     */
    fun usePhoneFallbackExplicitly(): Boolean = synchronized(lock) {
        val phoneDevice = availableDevicesLocked()
            ?.filter { isPhoneType(it.type) }
            ?.minByOrNull {
                if (it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) 0 else 1
            }
        if (phoneDevice != null) {
            // Demande refusée (appel en cours, permission…) : ne pas
            // enchaîner sur un effacement de route qui masquerait
            // l'erreur ou couperait la route d'un appel.
            return@synchronized requestDeviceLocked(
                phoneDevice,
                RequestedKind.PHONE,
            )
        }
        // Pas de périphérique intégré sélectionnable : effacer la route
        // ramène au téléphone par défaut, de façon explicite et étiquetée.
        clearRouteLocked(AudioRoute.PHONE_FALLBACK)
        _state.value.route == AudioRoute.PHONE_FALLBACK
    }

    /**
     * Libère le lien de communication avant la synthèse vocale et
     * **attend la confirmation de la coupure** : `clearCommunicationDevice()`
     * déclenche une déconnexion SCO asynchrone, relire immédiatement le
     * périphérique courant donnerait un faux négatif. L'attente se termine
     * sur le rappel système (ou, à défaut, sur relecture périodique du
     * périphérique courant) dès qu'aucun Bluetooth de communication n'est
     * plus actif, ou à l'expiration de [timeoutMs]. Pendant l'attente,
     * l'état est [AudioRoute.RELEASE_FOR_TTS_REQUESTED]. Aucun HFP n'est
     * maintenu pendant que l'assistant parle ; la réponse suit ensuite la
     * sortie média par défaut (A2DP si actif, sinon haut-parleur du
     * téléphone). [settleDelayMs] ajoute, après confirmation d'une
     * coupure Bluetooth effective, un délai de bascule HFP→A2DP avant de
     * rendre la main (à mesurer sur le matériel réel, 0 par défaut).
     *
     * Retourne `true` seulement s'il est confirmé qu'aucun périphérique
     * Bluetooth de communication n'est encore actif. Sur `false`, ne pas
     * lancer la synthèse : afficher l'erreur de [state] et réessayer ou
     * attendre la fin de l'usage concurrent (appel, autre application).
     * En cas d'annulation de la coroutine pendant l'attente, la demande
     * de libération reste en vigueur et l'état aboutira via le rappel
     * système ; l'annulation est propagée.
     */
    suspend fun releaseCommunicationDeviceForTts(
        timeoutMs: Long = DEFAULT_RELEASE_TIMEOUT_MS,
        settleDelayMs: Long = 0L,
    ): Boolean {
        val initiation = synchronized(lock) { initiateReleaseForTtsLocked() }
        when (initiation) {
            is ReleaseInitiation.Confirmed -> {
                if (initiation.hadBluetooth && settleDelayMs > 0) {
                    delay(settleDelayMs)
                }
                return true
            }
            is ReleaseInitiation.Refused -> return false
            is ReleaseInitiation.Pending -> Unit
        }

        val confirmed = try {
            withTimeoutOrNull(timeoutMs) {
                // Le rappel système pose RELEASED_FOR_TTS ; la relecture
                // périodique couvre un rappel manqué ou non enregistré.
                var result: Boolean? = null
                while (result == null) {
                    val route = _state.value.route
                    result = when {
                        route == AudioRoute.RELEASED_FOR_TTS -> true
                        route != AudioRoute.RELEASE_FOR_TTS_REQUESTED -> false
                        synchronized(lock) {
                            confirmReleaseIfBluetoothGoneLocked()
                        } -> true
                        else -> null
                    }
                    if (result == null) delay(RELEASE_POLL_INTERVAL_MS)
                }
                result
            }
        } catch (cancelled: CancellationException) {
            // Ne pas annuler la libération elle-même : releasingIntent
            // reste posé, le rappel système terminera la transition.
            throw cancelled
        }

        if (confirmed == true) {
            if (settleDelayMs > 0) delay(settleDelayMs)
            return true
        }
        // Timeout ou route reprise entre-temps : trancher sur la route
        // réelle relue, sans jamais prétendre la libération.
        return synchronized(lock) {
            when {
                _state.value.route == AudioRoute.RELEASED_FOR_TTS -> true
                confirmReleaseIfBluetoothGoneLocked() -> true
                _state.value.route == AudioRoute.RELEASE_FOR_TTS_REQUESTED -> {
                    releasingIntent = null
                    val currentResult =
                        runCatching { audioManager.communicationDevice }
                    val current = currentResult.getOrNull()
                    when {
                        currentResult.isFailure -> {
                            _state.value = AudioRouteState(
                                route = AudioRoute.UNAVAILABLE,
                                messageFr = "Route de communication illisible.",
                                errorFr = "Impossible de vérifier la " +
                                    "libération du lien de communication " +
                                    "sous ${timeoutMs} ms : ne pas lancer " +
                                    "la synthèse vocale.",
                            )
                        }
                        current != null -> externalStateLocked(
                            current,
                            errorFr = "La libération du lien Bluetooth " +
                                "n'a pas été confirmée sous ${timeoutMs} ms " +
                                "et un périphérique de communication est " +
                                "encore actif : ne pas lancer la synthèse " +
                                "vocale avant sa libération.",
                        )
                        else -> {
                            // Bluetooth disparu entre la dernière
                            // relecture et celle-ci.
                            _state.value = intentState(
                                AudioRoute.RELEASED_FOR_TTS,
                                errorFr = null,
                            )
                            return@synchronized true
                        }
                    }
                    false
                }
                // Route reprise par le système/une autre application :
                // l'état porte déjà la route réelle et son erreur.
                else -> false
            }
        }
    }

    /** Issue immédiate d'une demande de libération pour la TTS. */
    private sealed class ReleaseInitiation {
        /** Aucun Bluetooth actif, déjà confirmé. */
        data class Confirmed(val hadBluetooth: Boolean) : ReleaseInitiation()

        /** Libération impossible tout de suite ; l'état porte l'erreur. */
        object Refused : ReleaseInitiation()

        /** Coupure demandée, confirmation système en attente. */
        object Pending : ReleaseInitiation()
    }

    /**
     * Demande la coupure du lien de communication pour la TTS, sans
     * attendre : si un Bluetooth est encore présent juste après
     * `clearCommunicationDevice()`, c'est la déconnexion asynchrone en
     * cours, pas encore un échec — l'état passe en
     * [AudioRoute.RELEASE_FOR_TTS_REQUESTED] et l'appelant attend.
     */
    private fun initiateReleaseForTtsLocked(): ReleaseInitiation {
        ensureListenerLocked()
        if (isCallModeLocked()) {
            // Appel sonnerie/en cours : ne ni effacer sa route, ni
            // toucher au mode.
            val current = runCatching { audioManager.communicationDevice }
                .getOrNull()
            ownsRoute = false
            requestedDeviceId = null
            requestedKind = null
            releasingIntent = null
            val errorFr = "Appel en cours : le lien de communication " +
                "n'a pas été libéré pour la synthèse vocale."
            if (current != null) {
                externalStateLocked(current, errorFr = errorFr)
            } else {
                _state.value = AudioRouteState(
                    route = AudioRoute.UNAVAILABLE,
                    messageFr = "Appel en cours.",
                    errorFr = errorFr,
                )
            }
            return ReleaseInitiation.Refused
        }

        val hadBluetooth = runCatching {
            audioManager.communicationDevice
        }.getOrNull()?.let { isBluetoothType(it.type) } == true ||
            _state.value.route == AudioRoute.BLUETOOTH ||
            _state.value.route == AudioRoute.BLUETOOTH_REQUESTED

        releasingIntent = AudioRoute.RELEASED_FOR_TTS
        var clearErrorFr: String? = null
        try {
            audioManager.clearCommunicationDevice()
        } catch (denied: SecurityException) {
            clearErrorFr = "Permission audio manquante pour libérer le " +
                "périphérique de communication."
        }
        if (ownsRoute) restoreNormalModeLocked()
        ownsRoute = false
        requestedDeviceId = null
        requestedKind = null

        val currentResult = runCatching { audioManager.communicationDevice }
        val current = currentResult.getOrNull()
        return when {
            currentResult.isFailure -> {
                releasingIntent = null
                _state.value = AudioRouteState(
                    route = AudioRoute.UNAVAILABLE,
                    messageFr = "Route de communication illisible.",
                    errorFr = clearErrorFr
                        ?: "Impossible de vérifier la libération du lien " +
                        "de communication.",
                )
                ReleaseInitiation.Refused
            }

            current == null || !isBluetoothType(current.type) -> {
                releasingIntent = null
                _state.value = intentState(
                    AudioRoute.RELEASED_FOR_TTS,
                    clearErrorFr,
                )
                ReleaseInitiation.Confirmed(hadBluetooth = hadBluetooth)
            }

            clearErrorFr != null -> {
                // L'effacement lui-même a été refusé : attendre ne
                // servirait à rien, dire la route réelle et l'erreur.
                releasingIntent = null
                externalStateLocked(current, errorFr = clearErrorFr)
                ReleaseInitiation.Refused
            }

            else -> {
                _state.value = AudioRouteState(
                    route = AudioRoute.RELEASE_FOR_TTS_REQUESTED,
                    deviceId = current.id,
                    deviceName = deviceLabel(current),
                    deviceType = current.type,
                    messageFr = "Libération du lien Bluetooth demandée" +
                        nameSuffix(current) +
                        ", confirmation de la coupure en attente…",
                )
                ReleaseInitiation.Pending
            }
        }
    }

    /**
     * Sous verrou : si la libération pour la TTS est en attente et que
     * plus aucun Bluetooth de communication n'est actif, pose l'état
     * confirmé et retourne `true`. Ne confirme jamais sur une lecture
     * en échec.
     */
    private fun confirmReleaseIfBluetoothGoneLocked(): Boolean {
        if (_state.value.route != AudioRoute.RELEASE_FOR_TTS_REQUESTED) {
            return _state.value.route == AudioRoute.RELEASED_FOR_TTS
        }
        val current = runCatching { audioManager.communicationDevice }
            .getOrElse { return false }
        if (current != null && isBluetoothType(current.type)) return false
        releasingIntent = null
        _state.value = intentState(AudioRoute.RELEASED_FOR_TTS, errorFr = null)
        return true
    }

    /** Vrai si un appel (sonnerie ou conversation) possède le mode audio. */
    private fun isCallModeLocked(): Boolean =
        runCatching { audioManager.mode }.getOrNull()?.let { mode ->
            mode == AudioManager.MODE_IN_CALL ||
                mode == AudioManager.MODE_RINGTONE
        } == true

    /**
     * Libère la route et le rappel système. L'instance reste réutilisable :
     * le rappel est réenregistré à la prochaine demande de routage.
     */
    fun release(): Boolean = synchronized(lock) {
        val released = clearRouteLocked(AudioRoute.IDLE)
        if (listenerRegistered) {
            runCatching {
                audioManager.removeOnCommunicationDeviceChangedListener(
                    deviceChangedListener,
                )
            }
            listenerRegistered = false
        }
        released
    }

    /**
     * Relit la route réelle du système et réconcilie l'état, sans rien
     * demander ni libérer. Utile à l'affichage de l'écran de session.
     */
    fun refreshState(): AudioRouteState = synchronized(lock) {
        val currentResult = runCatching { audioManager.communicationDevice }
        if (currentResult.isFailure) {
            // Lecture impossible : le dire sans écraser la route connue,
            // ne pas confondre avec « aucun périphérique ».
            _state.value = _state.value.copy(
                errorFr = "Impossible de relire la route de communication " +
                    "du système.",
            )
            return@synchronized _state.value
        }
        val current = currentResult.getOrNull()
        val route = _state.value.route
        when {
            current == null -> when {
                // Libération en attente et plus aucun périphérique :
                // la coupure est confirmée par la relecture.
                releasingIntent != null -> {
                    val intent = releasingIntent!!
                    releasingIntent = null
                    ownsRoute = false
                    requestedDeviceId = null
                    requestedKind = null
                    _state.value = intentState(intent, errorFr = null)
                }
                // Notre route (confirmée ou en attente) a disparu.
                // requestedDeviceId reste posé après confirmation pour
                // identifier notre périphérique : il ne doit pas
                // empêcher cette détection.
                route == AudioRoute.BLUETOOTH ||
                    route == AudioRoute.BLUETOOTH_REQUESTED ||
                    route == AudioRoute.PHONE_FALLBACK_REQUESTED ||
                    (route == AudioRoute.PHONE_FALLBACK &&
                        _state.value.deviceId != null) -> {
                    ownsRoute = false
                    requestedDeviceId = null
                    requestedKind = null
                    _state.value = AudioRouteState(
                        route = AudioRoute.UNAVAILABLE,
                        messageFr = "Aucune route de communication active.",
                        errorFr = "La route de communication a disparu " +
                            "(déconnexion ou reprise par le système). " +
                            "Aucun repli automatique.",
                    )
                }
                route == AudioRoute.EXTERNAL -> {
                    ownsRoute = false
                    requestedDeviceId = null
                    requestedKind = null
                    _state.value = AudioRouteState()
                }
                // IDLE, UNAVAILABLE, RELEASED_FOR_TTS, repli téléphone
                // par défaut (sans périphérique sélectionné) : rien à
                // réconcilier.
                else -> Unit
            }

            // Libération pour la TTS en attente et même Bluetooth relu :
            // coupure encore en cours, ne pas la classer en reprise
            // externe ; l'attente de confirmation continue.
            releasingIntent != null &&
                route == AudioRoute.RELEASE_FOR_TTS_REQUESTED &&
                current.id == _state.value.deviceId -> Unit

            // Libération en attente et périphérique non-Bluetooth :
            // plus aucun lien HFP/SCO, coupure confirmée.
            releasingIntent != null && !isBluetoothType(current.type) -> {
                val intent = releasingIntent!!
                releasingIntent = null
                ownsRoute = false
                requestedDeviceId = null
                requestedKind = null
                _state.value = intentState(intent, errorFr = null)
            }

            // Le périphérique relu est celui que nous avons demandé.
            // Une demande en attente ne se confirme que par le rappel
            // système, jamais par la seule sélection relue ici ; une
            // route déjà confirmée est simplement rafraîchie.
            current.id == requestedDeviceId && requestedKind != null -> {
                if (route == AudioRoute.BLUETOOTH ||
                    route == AudioRoute.PHONE_FALLBACK
                ) {
                    confirmLocked(current, requestedKind!!)
                }
            }

            // Même périphérique externe qu'à l'état précédent.
            route == AudioRoute.EXTERNAL &&
                current.id == _state.value.deviceId ->
                externalStateLocked(current, errorFr = _state.value.errorFr)

            // Tout le reste est une route posée par le système ou une
            // autre application, y compris un changement silencieux
            // depuis notre route ou après une libération pour la TTS.
            else -> {
                val hadOurRoute = ownsRoute || requestedDeviceId != null ||
                    route == AudioRoute.RELEASE_FOR_TTS_REQUESTED ||
                    route == AudioRoute.RELEASED_FOR_TTS
                ownsRoute = false
                requestedDeviceId = null
                requestedKind = null
                releasingIntent = null
                externalStateLocked(
                    current,
                    errorFr = if (hadOurRoute) {
                        "La route de communication a été reprise par le " +
                            "système ou une autre application. Aucun " +
                            "repli automatique."
                    } else {
                        null
                    },
                )
            }
        }
        _state.value
    }

    // -- Interne, toujours sous [lock] sauf mention contraire. -----------

    /**
     * Enregistre le rappel système si besoin. Retourne `false` en cas
     * d'échec, avec l'erreur dans [listenerErrorFr] : sans rappel,
     * aucune confirmation de routage ne peut arriver, l'échec ne doit
     * pas être avalé silencieusement.
     */
    private fun ensureListenerLocked(): Boolean {
        if (listenerRegistered) return true
        return try {
            audioManager.addOnCommunicationDeviceChangedListener(
                directExecutor,
                deviceChangedListener,
            )
            listenerRegistered = true
            listenerErrorFr = null
            true
        } catch (denied: SecurityException) {
            listenerErrorFr = "Permission audio manquante pour suivre les " +
                "changements de périphérique de communication."
            false
        } catch (failure: RuntimeException) {
            listenerErrorFr = "Impossible de suivre les changements de " +
                "périphérique de communication du système."
            false
        }
    }

    /** `null` si le système refuse la liste (permission manquante). */
    private fun availableDevicesLocked(): List<AudioDeviceInfo>? =
        try {
            audioManager.availableCommunicationDevices
        } catch (denied: SecurityException) {
            null
        }

    private fun requestDeviceLocked(
        device: AudioDeviceInfo,
        kind: RequestedKind,
    ): Boolean {
        val previousOwnsRoute = ownsRoute
        val previousRequestedDeviceId = requestedDeviceId
        val previousRequestedKind = requestedKind
        val previousReleasingIntent = releasingIntent
        val previousState = _state.value

        if (!ensureListenerLocked()) {
            // Sans rappel système, aucune confirmation ne peut arriver :
            // refuser plutôt que partir en timeout systématique.
            failRequestLocked(
                (listenerErrorFr
                    ?: "Impossible de suivre les changements de " +
                    "périphérique de communication du système.") +
                    " Repli téléphone non activé.",
                previousOwnsRoute = previousOwnsRoute,
            )
            return false
        }

        if (isCallModeLocked()) {
            // Appel sonnerie/en cours : ne jamais écraser MODE_IN_CALL /
            // MODE_RINGTONE ni voler sa route.
            val current = runCatching { audioManager.communicationDevice }
                .getOrNull()
            val errorFr = "Appel en cours : routage de communication " +
                "non demandé, pour ne pas perturber l'appel. " +
                "Repli téléphone non activé."
            if (previousOwnsRoute) {
                _state.value = _state.value.copy(errorFr = errorFr)
            } else if (current != null) {
                ownsRoute = false
                requestedDeviceId = null
                requestedKind = null
                releasingIntent = null
                externalStateLocked(current, errorFr = errorFr)
            } else {
                failRequestLocked(errorFr, previousOwnsRoute = false)
            }
            return false
        }

        // Route déjà établie avant la demande : le rappel système peut
        // alors ne pas se déclencher. En revanche, relire
        // communicationDevice juste après setCommunicationDevice ne
        // prouve que la sélection, pas l'établissement du lien SCO :
        // ne jamais confirmer sur cette seule base.
        val wasEstablished = runCatching {
            audioManager.communicationDevice?.id == device.id &&
                audioManager.mode == AudioManager.MODE_IN_COMMUNICATION
        }.getOrDefault(false)

        // Enregistrer la demande AVANT setCommunicationDevice : avec
        // l'exécuteur direct, le rappel système peut arriver de façon
        // synchrone et réentrante pendant l'appel ; il doit déjà voir
        // requestedDeviceId/requestedKind et l'état « demandé » pour
        // confirmer au lieu d'être classé EXTERNAL puis écrasé.
        ownsRoute = true
        requestedDeviceId = device.id
        requestedKind = kind
        releasingIntent = null
        _state.value = AudioRouteState(
            route = when (kind) {
                RequestedKind.BLUETOOTH -> AudioRoute.BLUETOOTH_REQUESTED
                RequestedKind.PHONE -> AudioRoute.PHONE_FALLBACK_REQUESTED
            },
            deviceId = device.id,
            deviceName = deviceLabel(device),
            deviceType = device.type,
            messageFr = when (kind) {
                RequestedKind.BLUETOOTH ->
                    "Routage Bluetooth demandé" +
                        nameSuffix(device) + ", confirmation en attente…"
                RequestedKind.PHONE ->
                    "Repli téléphone explicite demandé, " +
                        "confirmation en attente…"
            },
        )

        fun rollback(errorFr: String) {
            // Si le rappel synchrone a déjà confirmé ce périphérique,
            // ne pas défaire une route établie sur un refus contradictoire.
            val confirmedRoute = when (kind) {
                RequestedKind.BLUETOOTH -> AudioRoute.BLUETOOTH
                RequestedKind.PHONE -> AudioRoute.PHONE_FALLBACK
            }
            if (_state.value.route == confirmedRoute &&
                _state.value.deviceId == device.id
            ) {
                return
            }
            ownsRoute = previousOwnsRoute
            requestedDeviceId = previousRequestedDeviceId
            requestedKind = previousRequestedKind
            releasingIntent = previousReleasingIntent
            _state.value = previousState
            failRequestLocked(
                errorFr,
                previousOwnsRoute = previousOwnsRoute,
            )
        }

        val accepted = try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager.setCommunicationDevice(device)
        } catch (denied: SecurityException) {
            rollback(
                "Permission audio manquante pour changer de périphérique " +
                    "de communication. Repli téléphone non activé.",
            )
            return _state.value.deviceId == device.id &&
                (_state.value.route == AudioRoute.BLUETOOTH ||
                    _state.value.route == AudioRoute.PHONE_FALLBACK)
        }
        if (!accepted) {
            rollback(
                "Le système a refusé le routage demandé. " +
                    "Repli téléphone non activé.",
            )
            return _state.value.deviceId == device.id &&
                (_state.value.route == AudioRoute.BLUETOOTH ||
                    _state.value.route == AudioRoute.PHONE_FALLBACK)
        }
        if (wasEstablished) {
            confirmLocked(device, kind)
        }
        // Sinon, l'état « demandé » posé avant l'appel reste en vigueur,
        // sauf si le rappel synchrone l'a déjà confirmé.
        return true
    }

    /**
     * Échec d'une demande sans détruire une route déjà tenue par nous :
     * l'état garde la route réelle et porte l'erreur.
     */
    private fun failRequestLocked(
        errorFr: String,
        previousOwnsRoute: Boolean = ownsRoute,
    ) {
        if (previousOwnsRoute) {
            _state.value = _state.value.copy(errorFr = errorFr)
            return
        }
        ownsRoute = false
        requestedDeviceId = null
        requestedKind = null
        releasingIntent = null
        restoreNormalModeLocked()
        _state.value = AudioRouteState(
            route = AudioRoute.UNAVAILABLE,
            messageFr = "Routage de communication indisponible.",
            errorFr = errorFr,
        )
    }

    /**
     * Efface notre route et pose l'état d'intention [intent], après
     * vérification de la route réelle : si un périphérique Bluetooth de
     * communication reste actif (posé par le système ou une autre
     * application), l'état le dit au lieu de prétendre la libération.
     * Retourne `true` si aucun Bluetooth de communication n'est actif.
     */
    private fun clearRouteLocked(intent: AudioRoute): Boolean {
        if (isCallModeLocked()) {
            // Appel sonnerie/en cours : ne ni effacer sa route, ni
            // toucher au mode ; dire la route réelle et l'erreur.
            val current = runCatching { audioManager.communicationDevice }
                .getOrNull()
            ownsRoute = false
            requestedDeviceId = null
            requestedKind = null
            releasingIntent = null
            val errorFr = "Appel en cours : le lien de communication " +
                "n'a pas été libéré, pour ne pas perturber l'appel."
            if (current != null) {
                externalStateLocked(current, errorFr = errorFr)
            } else {
                _state.value = AudioRouteState(
                    route = AudioRoute.UNAVAILABLE,
                    messageFr = "Appel en cours.",
                    errorFr = errorFr,
                )
            }
            return false
        }
        releasingIntent = intent
        var clearErrorFr: String? = null
        try {
            audioManager.clearCommunicationDevice()
        } catch (denied: SecurityException) {
            clearErrorFr = "Permission audio manquante pour libérer le " +
                "périphérique de communication."
        }
        if (ownsRoute) restoreNormalModeLocked()
        ownsRoute = false
        requestedDeviceId = null
        requestedKind = null

        val currentResult = runCatching { audioManager.communicationDevice }
        val current = currentResult.getOrNull()
        return when {
            currentResult.isFailure -> {
                releasingIntent = null
                _state.value = AudioRouteState(
                    route = AudioRoute.UNAVAILABLE,
                    messageFr = "Route de communication illisible.",
                    errorFr = clearErrorFr
                        ?: "Impossible de vérifier la libération du lien " +
                        "de communication.",
                )
                false
            }

            current != null && isBluetoothType(current.type) -> {
                releasingIntent = null
                externalStateLocked(
                    current,
                    errorFr = clearErrorFr
                        ?: "Un périphérique Bluetooth de communication est " +
                        "encore actif : ne pas lancer la synthèse vocale " +
                        "avant sa libération.",
                )
                false
            }

            else -> {
                // Libération vérifiée de façon synchrone : l'intention
                // ne doit pas rester posée et réécrire un état ultérieur
                // au prochain rappel « aucun périphérique ».
                releasingIntent = null
                _state.value = intentState(intent, clearErrorFr)
                true
            }
        }
    }

    private fun intentState(intent: AudioRoute, errorFr: String?): AudioRouteState =
        AudioRouteState(
            route = intent,
            messageFr = when (intent) {
                AudioRoute.RELEASED_FOR_TTS ->
                    "Lien de communication libéré : la réponse vocale " +
                        "partira sur la sortie média par défaut, sans lien " +
                        "HFP maintenu."
                AudioRoute.PHONE_FALLBACK ->
                    "Repli téléphone explicite : micro et haut-parleur du " +
                        "téléphone (route par défaut)."
                AudioRoute.UNAVAILABLE ->
                    "Aucune route de communication active."
                else -> "Aucun routage de communication demandé."
            },
            errorFr = errorFr,
        )

    private fun restoreNormalModeLocked() {
        // Ne jamais écraser un mode d'appel posé par le système.
        runCatching {
            if (audioManager.mode == AudioManager.MODE_IN_COMMUNICATION) {
                audioManager.mode = AudioManager.MODE_NORMAL
            }
        }
    }

    private fun confirmLocked(device: AudioDeviceInfo, kind: RequestedKind) {
        // requestedDeviceId/requestedKind restent posés après
        // confirmation : ils identifient notre périphérique pour
        // refreshState() et le rappel système.
        ownsRoute = true
        requestedDeviceId = device.id
        requestedKind = kind
        _state.value = AudioRouteState(
            route = when (kind) {
                RequestedKind.BLUETOOTH -> AudioRoute.BLUETOOTH
                RequestedKind.PHONE -> AudioRoute.PHONE_FALLBACK
            },
            deviceId = device.id,
            deviceName = deviceLabel(device),
            deviceType = device.type,
            messageFr = when (kind) {
                RequestedKind.BLUETOOTH ->
                    "Écoute via le périphérique Bluetooth" +
                        nameSuffix(device) + "."
                RequestedKind.PHONE ->
                    "Repli téléphone explicite : micro et haut-parleur " +
                        "du téléphone."
            },
        )
    }

    private fun externalStateLocked(device: AudioDeviceInfo, errorFr: String?) {
        _state.value = AudioRouteState(
            route = AudioRoute.EXTERNAL,
            deviceId = device.id,
            deviceName = deviceLabel(device),
            deviceType = device.type,
            messageFr = "Route de communication choisie par le système" +
                nameSuffix(device) + ", pas par l'application.",
            errorFr = errorFr,
        )
    }

    private fun onDeviceChangedLocked(device: AudioDeviceInfo?) {
        // Seul le périphérique annoncé par le système fait foi : c'est
        // ce rappel, pas la sélection, qui signale le lien établi.
        val effective = device
        when {
            effective == null -> {
                val intent = releasingIntent
                releasingIntent = null
                val wasOurs = ownsRoute || requestedDeviceId != null
                ownsRoute = false
                requestedDeviceId = null
                requestedKind = null
                _state.value = when {
                    intent != null -> intentState(intent, errorFr = null)
                    wasOurs -> AudioRouteState(
                        route = AudioRoute.UNAVAILABLE,
                        messageFr = "Aucune route de communication active.",
                        errorFr = "Route de communication retirée par le " +
                            "système (appel, déconnexion ou autre " +
                            "application). Aucun repli automatique.",
                    )
                    _state.value.route == AudioRoute.EXTERNAL ->
                        AudioRouteState()
                    else -> _state.value
                }
            }

            effective.id == requestedDeviceId && requestedKind != null ->
                confirmLocked(effective, requestedKind!!)

            // Libération pour la TTS en attente : le même Bluetooth
            // annoncé à nouveau est la coupure encore en cours, pas une
            // reprise externe ; continuer d'attendre la confirmation.
            releasingIntent != null &&
                _state.value.route == AudioRoute.RELEASE_FOR_TTS_REQUESTED &&
                effective.id == _state.value.deviceId -> Unit

            // Libération en attente et périphérique non-Bluetooth :
            // plus aucun lien HFP/SCO, coupure confirmée.
            releasingIntent != null && !isBluetoothType(effective.type) -> {
                val intent = releasingIntent!!
                releasingIntent = null
                ownsRoute = false
                requestedDeviceId = null
                requestedKind = null
                _state.value = intentState(intent, errorFr = null)
            }

            else -> {
                val hadPendingRequest = requestedDeviceId != null
                ownsRoute = false
                requestedDeviceId = null
                requestedKind = null
                releasingIntent = null
                externalStateLocked(
                    effective,
                    errorFr = if (hadPendingRequest) {
                        "La route demandée a été remplacée par le système. " +
                            "Aucun repli automatique."
                    } else {
                        null
                    },
                )
            }
        }
    }

    /** Hors verrou : abandonne une demande en attente après annulation. */
    private fun abandonPendingRequest(targetId: Int) {
        synchronized(lock) {
            if (requestedDeviceId == targetId &&
                _state.value.route == AudioRoute.BLUETOOTH_REQUESTED
            ) {
                if (clearRouteLocked(AudioRoute.UNAVAILABLE)) {
                    _state.value = _state.value.copy(
                        messageFr = "Demande de routage Bluetooth annulée.",
                        errorFr = null,
                    )
                }
                // Libération échouée : garder la route réelle (EXTERNAL)
                // et son erreur au lieu de les masquer.
            }
        }
    }

    private fun isBluetoothType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            type == AudioDeviceInfo.TYPE_BLE_HEADSET

    private fun isPhoneType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
            type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE

    /** Nom affichable, jamais l'adresse ; `null` si le système le masque. */
    private fun deviceLabel(device: AudioDeviceInfo): String? =
        runCatching {
            device.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()

    private fun nameSuffix(device: AudioDeviceInfo): String =
        deviceLabel(device)?.let { " « $it »" } ?: ""

    companion object {
        /** Délai de confirmation SCO par défaut, à mesurer sur matériel. */
        const val DEFAULT_ROUTE_TIMEOUT_MS: Long = 3_000L

        /**
         * Délai d'attente de confirmation de la coupure SCO avant TTS,
         * à mesurer sur matériel.
         */
        const val DEFAULT_RELEASE_TIMEOUT_MS: Long = 3_000L

        /** Intervalle de relecture pendant l'attente de coupure SCO. */
        private const val RELEASE_POLL_INTERVAL_MS: Long = 50L
    }
}
