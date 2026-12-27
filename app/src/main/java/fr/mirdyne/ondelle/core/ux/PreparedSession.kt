package fr.mirdyne.ondelle.core.ux

enum class PreparedSessionState {
    IDLE,
    PREPARING,
    READY,
    IN_CALL,
    LINGERING_OPEN,
    EXPIRED,
    CLOSED,
}

/**
 * Session pré-préparée, logique pure à horloge injectée.
 *
 * - préparation bornée à 30 s ;
 * - après raccrochage, reprise possible pendant 60 s ;
 * - pendant toute attente (PREPARING/READY/LINGERING_OPEN), aucun audio
 *   et aucune photo ne peuvent être capturés ni envoyés.
 */
data class PreparedSession(
    val state: PreparedSessionState = PreparedSessionState.IDLE,
    val preparationStartedAtMs: Long? = null,
    val readyAtMs: Long? = null,
    val callEndedAtMs: Long? = null,
) {
    val isWaiting: Boolean
        get() = state in setOf(
            PreparedSessionState.PREPARING,
            PreparedSessionState.READY,
            PreparedSessionState.LINGERING_OPEN,
        )

    /** Garde centrale : l'attente n'envoie jamais rien. */
    val mayCaptureOrSendMedia: Boolean
        get() = state == PreparedSessionState.IN_CALL

    fun prepare(nowMs: Long): PreparedSession =
        if (state == PreparedSessionState.IDLE || state == PreparedSessionState.EXPIRED ||
            state == PreparedSessionState.CLOSED
        ) {
            PreparedSession(PreparedSessionState.PREPARING, preparationStartedAtMs = nowMs)
        } else {
            this
        }

    fun markReady(nowMs: Long): PreparedSession {
        val started = preparationStartedAtMs ?: return this
        if (state != PreparedSessionState.PREPARING || nowMs < started) return this
        return if (nowMs - started <= PREPARATION_LIMIT_MS) {
            copy(state = PreparedSessionState.READY, readyAtMs = nowMs)
        } else {
            copy(state = PreparedSessionState.EXPIRED)
        }
    }

    fun startCall(nowMs: Long): PreparedSession = when (state) {
        PreparedSessionState.READY -> copy(state = PreparedSessionState.IN_CALL)
        PreparedSessionState.LINGERING_OPEN ->
            if (isLingerOpenAt(nowMs)) {
                copy(state = PreparedSessionState.IN_CALL, callEndedAtMs = null)
            } else {
                copy(state = PreparedSessionState.EXPIRED)
            }
        else -> this
    }

    fun hangUp(nowMs: Long): PreparedSession =
        if (state == PreparedSessionState.IN_CALL) {
            copy(state = PreparedSessionState.LINGERING_OPEN, callEndedAtMs = nowMs)
        } else {
            this
        }

    /** À appeler par un minuteur/UI ; ne produit aucun envoi. */
    fun tick(nowMs: Long): PreparedSession = when (state) {
        PreparedSessionState.PREPARING -> {
            val started = preparationStartedAtMs
            if (started != null && nowMs - started > PREPARATION_LIMIT_MS) {
                copy(state = PreparedSessionState.EXPIRED)
            } else {
                this
            }
        }
        PreparedSessionState.LINGERING_OPEN ->
            if (isLingerOpenAt(nowMs)) this else copy(state = PreparedSessionState.EXPIRED)
        else -> this
    }

    fun close(): PreparedSession = PreparedSession(PreparedSessionState.CLOSED)

    fun isLingerOpenAt(nowMs: Long): Boolean {
        val ended = callEndedAtMs ?: return false
        return state == PreparedSessionState.LINGERING_OPEN &&
            nowMs >= ended && nowMs - ended <= LINGER_LIMIT_MS
    }

    companion object {
        const val PREPARATION_LIMIT_MS: Long = 30_000
        const val LINGER_LIMIT_MS: Long = 60_000
    }
}

/**
 * Décision d'envoi d'un tour. Image et question partent ensemble, ou pas du tout.
 * Le bouton caméra hors appel ne passe jamais par ce chemin.
 */
data class TurnDispatch(
    val sendQuestion: Boolean,
    val sendPhotoWithQuestion: Boolean,
    val tonePlan: TonePlan?,
    val reasonCode: String,
)

object TurnDispatchPolicy {
    fun decide(
        session: PreparedSession,
        decision: PhotoIntentDecision,
        photoConfirmed: Boolean,
        cameraConsent: Boolean,
        cloudConsent: Boolean,
        providerRequiresCloud: Boolean,
    ): TurnDispatch {
        if (!session.mayCaptureOrSendMedia) {
            return TurnDispatch(false, false, null, "session_not_in_call_no_send")
        }
        if (providerRequiresCloud && !cloudConsent) {
            return TurnDispatch(false, false, null, "cloud_consent_missing")
        }
        val photoAllowed = cameraConsent && when (decision.intent) {
            PhotoIntent.EXPLICIT -> true
            PhotoIntent.UNCERTAIN -> photoConfirmed
            PhotoIntent.NONE -> false
        }
        return TurnDispatch(
            sendQuestion = true,
            sendPhotoWithQuestion = photoAllowed,
            tonePlan = if (photoAllowed) TonePlans.forCue(ToneCue.PHOTO_DELIVERED) else null,
            reasonCode = when {
                photoAllowed -> "question_and_photo_same_turn"
                decision.intent != PhotoIntent.NONE && !cameraConsent -> "camera_consent_missing_text_only"
                decision.intent == PhotoIntent.UNCERTAIN -> "photo_not_confirmed_text_only"
                else -> "text_only"
            },
        )
    }
}
