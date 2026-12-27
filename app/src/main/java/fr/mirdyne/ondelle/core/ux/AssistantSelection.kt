package fr.mirdyne.ondelle.core.ux

/** Fournisseur abstrait choisi dans l'app ; aucun nom de marque imposé ici. */
data class ProviderChoice(
    val id: String,
    val displayName: String,
    val simulated: Boolean,
    val requiresCloudConsent: Boolean,
) {
    init {
        require(id.isNotBlank())
        require(displayName.isNotBlank())
    }
}

data class ConversationChoice(
    val id: String,
    val title: String,
    val providerId: String,
) {
    init {
        require(id.isNotBlank())
        require(title.isNotBlank())
        require(providerId.isNotBlank())
    }
}

data class AssistantSelection(
    val provider: ProviderChoice,
    val conversation: ConversationChoice,
) {
    init { require(conversation.providerId == provider.id) }

    /** Contexte repris en marchant : identifiants choisis, aucun contenu copié ici. */
    val resumeContextKey: String get() = "${provider.id}:${conversation.id}"
}

sealed interface SelectionResult {
    data class Selected(val selection: AssistantSelection) : SelectionResult
    data class Rejected(val reasonCode: String) : SelectionResult
}

/**
 * Choix fait une fois dans l'app, modifiable seulement par un nouveau choix
 * explicite. Un provider cloud exige le consentement cloud séparé.
 */
object AssistantSelectionPolicy {
    val mockProvider = ProviderChoice(
        id = "mock-local",
        displayName = "Assistant simulé local",
        simulated = true,
        requiresCloudConsent = false,
    )
    val mockConversation = ConversationChoice(
        id = "mock-default",
        title = "Conversation simulée",
        providerId = mockProvider.id,
    )
    val defaultSelection = AssistantSelection(mockProvider, mockConversation)

    fun select(
        providers: List<ProviderChoice>,
        conversations: List<ConversationChoice>,
        providerId: String,
        conversationId: String,
        cloudConsent: Boolean,
    ): SelectionResult {
        val provider = providers.firstOrNull { it.id == providerId }
            ?: return SelectionResult.Rejected("unknown_provider")
        val conversation = conversations.firstOrNull { it.id == conversationId }
            ?: return SelectionResult.Rejected("unknown_conversation")
        if (conversation.providerId != provider.id) {
            return SelectionResult.Rejected("conversation_provider_mismatch")
        }
        if (provider.requiresCloudConsent && !cloudConsent) {
            return SelectionResult.Rejected("cloud_consent_missing")
        }
        return SelectionResult.Selected(AssistantSelection(provider, conversation))
    }
}

/** État de preuve des gestes branche ; par défaut, rien n'est promis. */
enum class GestureSupport { UNVERIFIED, VERIFIED_ON_DEVICE }

enum class GestureAction { CALL, HANG_UP, PAUSE_RESUME_HANDS_FREE }

enum class GestureFallback { PHONE_BUTTON, NOTIFICATION }

data class GestureBinding(
    val action: GestureAction,
    val targetTaps: Int,
    val support: GestureSupport,
    val fallback: GestureFallback,
) {
    /** Vrai seulement après preuve sur matériel réel. */
    val mayBePromisedToUser: Boolean get() = support == GestureSupport.VERIFIED_ON_DEVICE
    val activeRoute: String
        get() = if (mayBePromisedToUser) "glasses_gesture" else "fallback_${fallback.name.lowercase()}"
}

object GesturePolicy {
    /**
     * Cibles issues du retour d'usage (2/1/3 taps), mais support DAT Android
     * non vérifié : le fallback téléphone/notification reste la route active.
     */
    fun bindings(support: GestureSupport = GestureSupport.UNVERIFIED): List<GestureBinding> = listOf(
        GestureBinding(GestureAction.CALL, targetTaps = 2, support, GestureFallback.PHONE_BUTTON),
        GestureBinding(GestureAction.HANG_UP, targetTaps = 1, support, GestureFallback.NOTIFICATION),
        GestureBinding(GestureAction.PAUSE_RESUME_HANDS_FREE, targetTaps = 3, support, GestureFallback.NOTIFICATION),
    )
}

enum class MusicConflictState { MUSIC_PLAYING, PAUSE_REQUESTED, PAUSED_WAITING, RESUME_REQUESTED }

data class MusicConflictStep(
    val state: MusicConflictState,
    val microphoneMuted: Boolean,
    val tonePlan: TonePlan?,
    val instructionCode: String,
)

/**
 * Conflit musique/3 taps : pause d'abord (1 tap), tonalité, attente micro
 * coupé, puis reprise (3 taps). Aucune écoute pendant l'attente.
 */
object MusicConflictPolicy {
    fun onTripleTapWhileMusicPlaying(): MusicConflictStep = MusicConflictStep(
        state = MusicConflictState.PAUSE_REQUESTED,
        microphoneMuted = true,
        tonePlan = null,
        instructionCode = "pause_music_with_one_tap_first",
    )

    fun onMusicPaused(): MusicConflictStep = MusicConflictStep(
        state = MusicConflictState.PAUSED_WAITING,
        microphoneMuted = true,
        tonePlan = TonePlans.forCue(ToneCue.MUSIC_PAUSED),
        instructionCode = "waiting_mic_muted_then_triple_tap_to_resume",
    )

    fun onTripleTapWhilePaused(): MusicConflictStep = MusicConflictStep(
        state = MusicConflictState.RESUME_REQUESTED,
        microphoneMuted = true,
        tonePlan = TonePlans.forCue(ToneCue.READY_BEFORE_SPEECH),
        instructionCode = "resume_hands_free_after_tone",
    )
}
