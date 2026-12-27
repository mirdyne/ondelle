package fr.mirdyne.ondelle.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Phase vocale en cours, exposée pour piloter la boucle sans polling
 * ni estimation de durée : la fin d'écoute et la fin de lecture sont
 * signalées par les transitions de [SpeechController.phase] (et par
 * [SpeechController.stopListeningAndAwaitResult] /
 * [SpeechController.speakAndAwait]).
 */
enum class SpeechPhase {
    /** Ni écoute ni lecture en cours. */
    IDLE,

    /** Micro ouvert, reconnaissance en cours. */
    LISTENING,

    /** Micro fermé, résultat final de reconnaissance en attente. */
    AWAITING_RESULT,

    /** Lecture TTS en cours ou en attente d'initialisation du moteur. */
    SPEAKING,
}

/**
 * Boucle vocale push-to-talk, entièrement séquentielle :
 *
 * écouter (micro ouvert) → fermer le micro → parler (TTS).
 *
 * Le micro et la synthèse ne sont jamais actifs en même temps : [speak]
 * annule systématiquement l'écoute en cours avant de lancer la TTS, et
 * [startListening] arrête systématiquement la TTS avant d'ouvrir le micro.
 * Cela évite à la fois le retour acoustique (la TTS ré-entendue par le
 * micro) et, avec des lunettes Bluetooth, la chute de la sortie audio en
 * qualité « appel » tant que le lien micro (HFP/SCO) reste ouvert.
 *
 * Reconnaissance et synthèse sont forcées en français de France (fr-FR) :
 * aucune bascule silencieuse vers une autre langue ou un autre accent.
 * Toutes les erreurs exposées sont des messages français lisibles.
 *
 * [SpeechRecognizer] exige le thread principal : chaque méthode publique
 * y est ramenée si besoin. La transcription n'est jamais journalisée.
 */
class SpeechController(context: Context) {

    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _transcript = MutableStateFlow("")
    val transcript: StateFlow<String> = _transcript.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _phase = MutableStateFlow(SpeechPhase.IDLE)

    /** Phase vocale courante ; transitions émises sur le thread principal. */
    val phase: StateFlow<SpeechPhase> = _phase.asStateFlow()

    private val _isListening = MutableStateFlow(false)

    /**
     * Vrai pendant une session d'écoute, y compris l'attente du résultat
     * final ([SpeechPhase.AWAITING_RESULT], micro déjà fermé).
     */
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)

    /** Vrai pendant une lecture TTS, y compris en attente d'initialisation. */
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    /** État interne de l'écoute ; les callbacks hors session sont ignorés. */
    private enum class ListeningState { IDLE, LISTENING, AWAITING_RESULT }

    private var listeningState = ListeningState.IDLE
    private var recognizer: SpeechRecognizer? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsFailed = false

    /** Dernier texte demandé pendant l'initialisation asynchrone de la TTS. */
    private var pendingSpeech: String? = null
    private var pendingSpeechWaiter: CompletableDeferred<Boolean>? = null

    // Confinés au thread principal : les callbacks TTS (thread binder)
    // sont ramenés par runOnMain avant de les lire ou les modifier.
    private var currentUtteranceId: String? = null
    private var currentSpeechWaiter: CompletableDeferred<Boolean>? = null
    private var utteranceCounter = 0

    /** Attentes de fin d'écoute, confinées au thread principal. */
    private val listeningWaiters = mutableListOf<CompletableDeferred<String?>>()

    /** Génération de la session en attente de résultat (anti-runnable périmé). */
    private var awaitingGeneration = 0
    private var awaitingTimeoutRunnable: Runnable? = null

    @Volatile
    private var released = false

    init {
        // L'initialisation TTS est asynchrone : on la lance dès la création
        // pour qu'elle soit prête quand la première réponse arrive.
        runOnMain { initTts() }
    }

    // -- État exposé, thread principal uniquement. ------------------------

    private fun refreshPhase() {
        _isListening.value = listeningState != ListeningState.IDLE
        _isSpeaking.value = pendingSpeech != null || currentUtteranceId != null
        _phase.value = when (listeningState) {
            ListeningState.LISTENING -> SpeechPhase.LISTENING
            ListeningState.AWAITING_RESULT -> SpeechPhase.AWAITING_RESULT
            ListeningState.IDLE ->
                if (_isSpeaking.value) SpeechPhase.SPEAKING else SpeechPhase.IDLE
        }
    }

    private fun setListeningState(state: ListeningState) {
        listeningState = state
        refreshPhase()
    }

    private fun completeListeningWaiters(result: String?) {
        if (listeningWaiters.isEmpty()) return
        val waiters = listeningWaiters.toList()
        listeningWaiters.clear()
        waiters.forEach { it.complete(result) }
    }

    // ------------------------------------------------------------------ STT

    /**
     * Démarre l'écoute push-to-talk en fr-FR. Arrête d'abord toute TTS en
     * cours. Sans effet si une écoute est déjà active.
     */
    fun startListening() {
        runOnMain {
            if (released) {
                _error.value = ERROR_RELEASED
                return@runOnMain
            }
            if (listeningState != ListeningState.IDLE) return@runOnMain

            // Séquence : la voix se tait avant que le micro s'ouvre.
            stopSpeakingInternal()

            if (appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                _error.value =
                    "Permission microphone refusée : autorise le micro pour poser une question."
                return@runOnMain
            }
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                _error.value =
                    "Reconnaissance vocale indisponible sur cet appareil."
                return@runOnMain
            }

            val speechRecognizer = recognizer ?: try {
                SpeechRecognizer.createSpeechRecognizer(appContext).also {
                    it.setRecognitionListener(recognitionListener)
                    recognizer = it
                }
            } catch (e: RuntimeException) {
                _error.value = "Impossible de démarrer la reconnaissance vocale."
                return@runOnMain
            }

            _error.value = null
            _transcript.value = ""
            setListeningState(ListeningState.LISTENING)
            try {
                speechRecognizer.startListening(recognitionIntent())
            } catch (e: SecurityException) {
                setListeningState(ListeningState.IDLE)
                _error.value =
                    "Permission microphone refusée : autorise le micro pour poser une question."
            } catch (e: RuntimeException) {
                setListeningState(ListeningState.IDLE)
                _error.value = "Impossible de démarrer l'écoute. Réessaie."
            }
        }
    }

    /**
     * Fin du push-to-talk : ferme le micro et demande le résultat final.
     * La transcription (ou une erreur française) arrive via [transcript]
     * et [error], la fin de session via [phase] ; préférer
     * [stopListeningAndAwaitResult] pour attendre le résultat sans
     * polling. Sans effet si aucune écoute n'est active. Si le service
     * ne rappelle ni résultat ni erreur sous
     * [AWAITING_RESULT_TIMEOUT_MS], la session est annulée avec une
     * erreur française au lieu de bloquer les écoutes suivantes.
     */
    fun stopListening() {
        runOnMain {
            if (released || listeningState != ListeningState.LISTENING) return@runOnMain
            stopListeningInternal()
        }
    }

    /** Thread principal, écoute active supposée. */
    private fun stopListeningInternal() {
        setListeningState(ListeningState.AWAITING_RESULT)
        scheduleAwaitingResultTimeout()
        try {
            recognizer?.stopListening()
        } catch (e: RuntimeException) {
            cancelAwaitingResultTimeout()
            setListeningState(ListeningState.IDLE)
            _error.value = "L'écoute s'est arrêtée avant la fin de la question."
            completeListeningWaiters(null)
        }
    }

    /**
     * Annule immédiatement l'écoute ou l'attente de résultat : micro
     * fermé, résultat en attente abandonné, retour à [SpeechPhase.IDLE]
     * sans écrire d'erreur (annulation volontaire : timeout appelant,
     * arrêt global, révocation du consentement micro). Les attentes
     * [stopListeningAndAwaitResult] en cours se terminent sur `null`.
     * Sans effet si aucune session d'écoute n'est active.
     */
    fun cancelListening() {
        runOnMain {
            if (released) return@runOnMain
            closeMicrophone()
        }
    }

    /**
     * Ferme le micro (comme [stopListening]) et attend le résultat final
     * sans polling : retourne la transcription, ou `null` en cas
     * d'erreur (détaillée dans [error]), d'annulation de la session
     * ([cancelListening], [speak], [release]) ou d'expiration de
     * [timeoutMs]. L'attente est de toute façon bornée par le timeout
     * interne [AWAITING_RESULT_TIMEOUT_MS] ; si [timeoutMs] est plus
     * court, la session continue jusqu'à son résultat ou ce timeout
     * interne. Si aucune écoute n'est active, retourne `null`
     * immédiatement sans renvoyer une ancienne transcription.
     * L'annulation de la coroutine retire l'attente et est propagée,
     * sans annuler la session d'écoute elle-même.
     */
    suspend fun stopListeningAndAwaitResult(
        timeoutMs: Long = AWAITING_RESULT_TIMEOUT_MS,
    ): String? {
        val waiter = CompletableDeferred<String?>()
        runOnMain {
            when {
                released -> {
                    _error.value = ERROR_RELEASED
                    waiter.complete(null)
                }
                listeningState == ListeningState.LISTENING -> {
                    listeningWaiters += waiter
                    stopListeningInternal()
                }
                listeningState == ListeningState.AWAITING_RESULT ->
                    listeningWaiters += waiter
                else -> waiter.complete(null)
            }
        }
        return try {
            withTimeoutOrNull(timeoutMs) { waiter.await() }
        } catch (cancelled: CancellationException) {
            runOnMain { listeningWaiters.remove(waiter) }
            throw cancelled
        }.also {
            // Timeout appelant expiré avant le résultat : ne pas laisser
            // un waiter orphelin dans la liste.
            if (!waiter.isCompleted) {
                runOnMain { listeningWaiters.remove(waiter) }
            }
        }
    }

    private fun scheduleAwaitingResultTimeout() {
        cancelAwaitingResultTimeout()
        val generation = ++awaitingGeneration
        val runnable = Runnable {
            if (released || generation != awaitingGeneration ||
                listeningState != ListeningState.AWAITING_RESULT
            ) {
                return@Runnable
            }
            awaitingTimeoutRunnable = null
            setListeningState(ListeningState.IDLE)
            try {
                recognizer?.cancel()
            } catch (e: RuntimeException) {
                // Déjà arrêté : la session est close de notre côté.
            }
            _error.value =
                "La reconnaissance vocale n'a pas renvoyé de résultat. Réessaie."
            completeListeningWaiters(null)
        }
        awaitingTimeoutRunnable = runnable
        mainHandler.postDelayed(runnable, AWAITING_RESULT_TIMEOUT_MS)
    }

    private fun cancelAwaitingResultTimeout() {
        awaitingTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        awaitingTimeoutRunnable = null
        // Invalider aussi un runnable déjà en cours d'exécution.
        awaitingGeneration++
    }

    private fun recognitionIntent(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            // fr-FR strict, y compris pour les résultats partiels.
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, LOCALE_FR_FR.toLanguageTag())
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE,
                LOCALE_FR_FR.toLanguageTag(),
            )
            // Préférence hors-ligne : le fournisseur peut l'ignorer, ce
            // n'est pas une garantie, mais on ne demande jamais le cloud.
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
        }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onPartialResults(partialResults: Bundle?) {
            runOnMain {
                if (released || listeningState == ListeningState.IDLE) {
                    return@runOnMain
                }
                firstResult(partialResults)?.let { _transcript.value = it }
            }
        }

        override fun onResults(results: Bundle?) {
            runOnMain {
                if (released || listeningState == ListeningState.IDLE) {
                    return@runOnMain
                }
                cancelAwaitingResultTimeout()
                setListeningState(ListeningState.IDLE)
                val text = firstResult(results)
                if (text.isNullOrBlank()) {
                    // Ne pas garder un partiel périmé à côté de l'erreur.
                    _transcript.value = ""
                    _error.value =
                        "Je n'ai rien entendu. Réessaie en parlant plus près du micro."
                    completeListeningWaiters(null)
                } else {
                    _transcript.value = text
                    _error.value = null
                    completeListeningWaiters(text)
                }
            }
        }

        override fun onError(errorCode: Int) {
            runOnMain {
                // Erreur d'une session déjà annulée (ex. micro fermé pour
                // parler) : elle ne concerne plus l'utilisateur, on l'ignore.
                if (released || listeningState == ListeningState.IDLE) {
                    return@runOnMain
                }
                cancelAwaitingResultTimeout()
                setListeningState(ListeningState.IDLE)
                _error.value = recognitionErrorMessage(errorCode)
                completeListeningWaiters(null)
            }
        }
    }

    private fun firstResult(bundle: Bundle?): String? =
        bundle
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull { it.isNotBlank() }
            ?.trim()

    private fun recognitionErrorMessage(errorCode: Int): String = when (errorCode) {
        SpeechRecognizer.ERROR_AUDIO ->
            "Problème d'enregistrement audio. Vérifie le micro puis réessaie."
        SpeechRecognizer.ERROR_CLIENT ->
            "L'écoute a été interrompue. Réessaie."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            "Permission microphone refusée : autorise le micro pour poser une question."
        SpeechRecognizer.ERROR_NETWORK ->
            "Erreur réseau pendant la reconnaissance vocale. Vérifie la connexion puis réessaie."
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
            "La reconnaissance vocale a mis trop de temps à répondre. Réessaie."
        SpeechRecognizer.ERROR_NO_MATCH ->
            "Je n'ai pas compris. Réessaie en articulant bien."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
            "La reconnaissance vocale est déjà occupée. Attends un instant puis réessaie."
        SpeechRecognizer.ERROR_SERVER ->
            "Le service de reconnaissance vocale a renvoyé une erreur. Réessaie plus tard."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
            "Je n'ai rien entendu. Réessaie en parlant dès l'ouverture du micro."
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS ->
            "Trop de demandes de reconnaissance vocale. Attends un instant puis réessaie."
        // Constantes ajoutées après l'API 31 : ce sont des entiers inlinés,
        // la comparaison reste sûre sur les versions plus anciennes.
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED ->
            "Le service de reconnaissance vocale s'est déconnecté. Réessaie."
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ->
            "Le français n'est pas pris en charge par la reconnaissance vocale de cet appareil."
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
            "Le pack de reconnaissance vocale française n'est pas installé sur cet appareil."
        else ->
            "La reconnaissance vocale a échoué (code $errorCode). Réessaie."
    }

    // ------------------------------------------------------------------ TTS

    /**
     * Lit [text] à voix haute en fr-FR.
     *
     * Séquence obligatoire : le micro est fermé (écoute annulée, résultat
     * en attente abandonné) AVANT le premier mot synthétisé. Si la TTS est
     * encore en cours d'initialisation, le texte est mis en attente et lu
     * dès qu'elle est prête ; un nouvel appel remplace le texte en attente.
     * La fin de lecture est signalée par [phase]/[isSpeaking] ; préférer
     * [speakAndAwait] pour l'attendre sans estimation de durée.
     */
    fun speak(text: String) {
        runOnMain { speakInternal(text, waiter = null) }
    }

    /**
     * Lit [text] comme [speak] et attend la vraie fin de lecture
     * (callback `onDone` du moteur) au lieu d'une durée estimée.
     * Retourne `true` si la lecture est allée jusqu'au bout, `false` si
     * elle a échoué (détail dans [error]), a été interrompue ou remplacée
     * ([stopSpeaking], [startListening], nouveau [speak]/[speakAndAwait],
     * [release]) ou si [timeoutMs] (si fourni) a expiré — dans ce dernier
     * cas la lecture continue, à l'appelant de l'arrêter si besoin.
     * L'annulation de la coroutine est propagée sans arrêter la lecture.
     */
    suspend fun speakAndAwait(text: String, timeoutMs: Long? = null): Boolean {
        val waiter = CompletableDeferred<Boolean>()
        runOnMain { speakInternal(text, waiter) }
        return if (timeoutMs == null) {
            waiter.await()
        } else {
            withTimeoutOrNull(timeoutMs) { waiter.await() } ?: false
        }
    }

    /** Thread principal. [waiter] reçoit le sort de cette lecture. */
    private fun speakInternal(
        text: String,
        waiter: CompletableDeferred<Boolean>?,
    ) {
        if (released) {
            _error.value = ERROR_RELEASED
            waiter?.complete(false)
            return
        }
        val toSpeak = text.trim()
        if (toSpeak.isEmpty()) {
            _error.value = "Aucun texte à lire à voix haute."
            waiter?.complete(false)
            return
        }

        // 1. Fermer le micro avant de parler, toujours.
        closeMicrophone()

        // 2. Parler, ou attendre la fin de l'initialisation TTS.
        when {
            ttsReady -> speakNow(toSpeak, waiter)
            ttsFailed -> {
                _error.value = ERROR_TTS_UNAVAILABLE
                waiter?.complete(false)
            }
            else -> {
                // Texte en attente remplacé : son attente se termine
                // en échec, pas en silence.
                pendingSpeechWaiter?.complete(false)
                pendingSpeech = toSpeak
                pendingSpeechWaiter = waiter
                refreshPhase()
            }
        }
    }

    /** Arrête immédiatement la lecture en cours et vide l'attente. */
    fun stopSpeaking() {
        runOnMain {
            if (released) return@runOnMain
            stopSpeakingInternal()
        }
    }

    private fun speakNow(
        text: String,
        waiter: CompletableDeferred<Boolean>?,
    ) {
        val engine = tts
        if (engine == null || !ttsReady) {
            _error.value = ERROR_TTS_UNAVAILABLE
            waiter?.complete(false)
            refreshPhase()
            return
        }
        // QUEUE_FLUSH remplace la lecture en cours : terminer son
        // attente en échec avant de poser la nouvelle utterance.
        currentSpeechWaiter?.complete(false)
        val utteranceId = "ondelle-${++utteranceCounter}"
        currentUtteranceId = utteranceId
        currentSpeechWaiter = waiter
        refreshPhase()
        val result = try {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        } catch (e: RuntimeException) {
            TextToSpeech.ERROR
        }
        if (result == TextToSpeech.SUCCESS) {
            _error.value = null
        } else {
            currentUtteranceId = null
            currentSpeechWaiter = null
            _error.value = "Impossible de lire la réponse à voix haute."
            waiter?.complete(false)
            refreshPhase()
        }
    }

    private fun stopSpeakingInternal() {
        pendingSpeech = null
        pendingSpeechWaiter?.complete(false)
        pendingSpeechWaiter = null
        // Invalider l'utterance avant stop() pour ignorer ses callbacks.
        currentUtteranceId = null
        currentSpeechWaiter?.complete(false)
        currentSpeechWaiter = null
        try {
            tts?.stop()
        } catch (e: RuntimeException) {
            // Moteur déjà arrêté ou libéré : rien à signaler.
        }
        refreshPhase()
    }

    private fun initTts() {
        if (released || tts != null) return
        val engine = try {
            TextToSpeech(appContext) { status -> onTtsInit(status) }
        } catch (e: RuntimeException) {
            ttsFailed = true
            pendingSpeech = null
            pendingSpeechWaiter?.complete(false)
            pendingSpeechWaiter = null
            _error.value = ERROR_TTS_UNAVAILABLE
            refreshPhase()
            return
        }
        tts = engine
    }

    private fun onTtsInit(status: Int) {
        runOnMain {
            if (released) return@runOnMain
            val engine = tts
            if (status != TextToSpeech.SUCCESS || engine == null) {
                ttsFailed = true
                pendingSpeech = null
                pendingSpeechWaiter?.complete(false)
                pendingSpeechWaiter = null
                _error.value = ERROR_TTS_UNAVAILABLE
                refreshPhase()
                return@runOnMain
            }

            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            engine.setSpeechRate(SPEECH_RATE)
            engine.setPitch(1.0f)
            engine.setOnUtteranceProgressListener(utteranceListener)

            if (!selectFrenchVoice(engine)) {
                ttsFailed = true
                pendingSpeech = null
                pendingSpeechWaiter?.complete(false)
                pendingSpeechWaiter = null
                _error.value =
                    "Aucune voix française (fr-FR) n'est installée sur cet appareil : " +
                        "installe la voix française dans les réglages de synthèse vocale."
                refreshPhase()
                return@runOnMain
            }

            ttsReady = true
            // Un texte demandé pendant l'initialisation part maintenant ;
            // le micro a déjà été fermé par speak().
            pendingSpeech?.let { queued ->
                val waiter = pendingSpeechWaiter
                pendingSpeech = null
                pendingSpeechWaiter = null
                speakNow(queued, waiter)
            }
        }
    }

    /**
     * Choisit la meilleure voix fr-FR installée (qualité, puis hors-ligne,
     * puis latence). À défaut de voix énumérable, retombe sur
     * [TextToSpeech.setLanguage] en vérifiant que le français est bien
     * disponible. Retourne false si aucun français utilisable : on préfère
     * une erreur claire plutôt qu'une lecture dans une autre langue.
     */
    private fun selectFrenchVoice(engine: TextToSpeech): Boolean {
        val voice = try {
            engine.voices
                ?.filter { it.locale.language == LOCALE_FR_FR.language }
                ?.filter { it.locale.country == LOCALE_FR_FR.country }
                ?.filter {
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features
                }
                ?.sortedWith(
                    compareByDescending<Voice> { it.quality }
                        .thenBy { it.isNetworkConnectionRequired }
                        .thenBy { it.latency },
                )
                ?.firstOrNull()
        } catch (e: RuntimeException) {
            null
        }

        if (voice != null) {
            // Ne plus appeler setLanguage après setVoice : cela
            // resélectionnerait la voix par défaut du moteur.
            if (engine.setVoice(voice) == TextToSpeech.SUCCESS) return true
        }

        return when (engine.setLanguage(LOCALE_FR_FR)) {
            TextToSpeech.LANG_AVAILABLE,
            TextToSpeech.LANG_COUNTRY_AVAILABLE,
            TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE,
            -> true
            else -> false // LANG_MISSING_DATA / LANG_NOT_SUPPORTED
        }
    }

    // Ces callbacks arrivent sur un thread binder : tout accès à
    // currentUtteranceId/currentSpeechWaiter est ramené sur le thread
    // principal, où speakNow()/stopSpeakingInternal() les modifient.
    private val utteranceListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            runOnMain {
                if (utteranceId != null && utteranceId == currentUtteranceId) {
                    refreshPhase()
                }
            }
        }

        override fun onDone(utteranceId: String?) {
            runOnMain {
                if (utteranceId == null || utteranceId != currentUtteranceId) {
                    return@runOnMain
                }
                currentUtteranceId = null
                val waiter = currentSpeechWaiter
                currentSpeechWaiter = null
                refreshPhase()
                waiter?.complete(true)
            }
        }

        override fun onError(utteranceId: String?) {
            onUtteranceError(utteranceId)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            onUtteranceError(utteranceId)
        }

        private fun onUtteranceError(utteranceId: String?) {
            runOnMain {
                // Ignorer les erreurs d'une lecture déjà arrêtée/remplacée.
                if (utteranceId == null || utteranceId != currentUtteranceId) {
                    return@runOnMain
                }
                currentUtteranceId = null
                val waiter = currentSpeechWaiter
                currentSpeechWaiter = null
                if (!released) {
                    _error.value = "La lecture de la réponse a échoué."
                }
                refreshPhase()
                waiter?.complete(false)
            }
        }
    }

    // ------------------------------------------------------------- Fermeture

    /**
     * Ferme le micro immédiatement : écoute annulée et résultat en attente
     * abandonné. Étape préalable obligatoire à toute synthèse vocale.
     */
    private fun closeMicrophone() {
        cancelAwaitingResultTimeout()
        if (listeningState == ListeningState.IDLE) {
            // Aucune session, mais ne pas laisser d'attente orpheline.
            completeListeningWaiters(null)
            return
        }
        setListeningState(ListeningState.IDLE)
        try {
            recognizer?.cancel()
        } catch (e: RuntimeException) {
            // Déjà arrêté : le micro est considéré fermé.
        }
        completeListeningWaiters(null)
    }

    /**
     * Libère définitivement reconnaissance et synthèse vocale.
     * Idempotent ; après [release], [startListening] et [speak] signalent
     * une erreur française au lieu de redémarrer les moteurs.
     */
    fun release() {
        if (released) return
        released = true
        runOnMain {
            closeMicrophone()
            recognizer?.destroy()
            recognizer = null

            stopSpeakingInternal()
            tts?.shutdown()
            tts = null
            ttsReady = false
            pendingSpeech = null
            pendingSpeechWaiter = null
            refreshPhase()
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post { block() }
        }
    }

    companion object {
        /**
         * Délai maximal d'attente du résultat final après
         * [stopListening] : passé ce délai sans callback du service, la
         * session est annulée au lieu de bloquer les écoutes suivantes.
         */
        const val AWAITING_RESULT_TIMEOUT_MS: Long = 10_000L

        private val LOCALE_FR_FR: Locale = Locale.FRANCE // fr-FR

        /** Débit de départ, cible ~160 mots/minute, pitch inchangé. */
        private const val SPEECH_RATE = 1.08f

        private const val ERROR_RELEASED = "Le contrôleur vocal a été libéré."
        private const val ERROR_TTS_UNAVAILABLE =
            "Synthèse vocale indisponible sur cet appareil."
    }
}
