package fr.mirdyne.ondelle.core.ux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantSelectionTest {

    private val cloudProvider = ProviderChoice(
        id = "provider-cloud",
        displayName = "Fournisseur cloud",
        simulated = false,
        requiresCloudConsent = true,
    )
    private val cloudConversation = ConversationChoice(
        id = "conv-1",
        title = "Conversation choisie",
        providerId = cloudProvider.id,
    )

    @Test
    fun defaultSelectionIsLocalMock() {
        val selection = AssistantSelectionPolicy.defaultSelection
        assertTrue(selection.provider.simulated)
        assertFalse(selection.provider.requiresCloudConsent)
        assertEquals("mock-local:mock-default", selection.resumeContextKey)
    }

    @Test
    fun chosenConversationResumesWithItsProvider() {
        val result = AssistantSelectionPolicy.select(
            providers = listOf(AssistantSelectionPolicy.mockProvider, cloudProvider),
            conversations = listOf(AssistantSelectionPolicy.mockConversation, cloudConversation),
            providerId = cloudProvider.id,
            conversationId = cloudConversation.id,
            cloudConsent = true,
        )
        val selected = (result as SelectionResult.Selected).selection
        assertEquals("provider-cloud:conv-1", selected.resumeContextKey)
    }

    @Test
    fun cloudSelectionRequiresConsent() {
        val result = AssistantSelectionPolicy.select(
            providers = listOf(cloudProvider),
            conversations = listOf(cloudConversation),
            providerId = cloudProvider.id,
            conversationId = cloudConversation.id,
            cloudConsent = false,
        )
        assertEquals(SelectionResult.Rejected("cloud_consent_missing"), result)
    }

    @Test
    fun unknownOrMismatchedSelectionIsRejected() {
        val unknown = AssistantSelectionPolicy.select(
            providers = listOf(cloudProvider),
            conversations = listOf(cloudConversation),
            providerId = "absent",
            conversationId = cloudConversation.id,
            cloudConsent = true,
        )
        assertEquals(SelectionResult.Rejected("unknown_provider"), unknown)

        val mismatch = AssistantSelectionPolicy.select(
            providers = listOf(AssistantSelectionPolicy.mockProvider, cloudProvider),
            conversations = listOf(cloudConversation),
            providerId = AssistantSelectionPolicy.mockProvider.id,
            conversationId = cloudConversation.id,
            cloudConsent = true,
        )
        assertEquals(SelectionResult.Rejected("conversation_provider_mismatch"), mismatch)
    }

    @Test
    fun unverifiedGesturesAreTargetsOnlyAndFallbackStaysActive() {
        val bindings = GesturePolicy.bindings()
        assertEquals(listOf(2, 1, 3), bindings.map { it.targetTaps })
        assertTrue(bindings.none { it.mayBePromisedToUser })
        assertTrue(bindings.all { it.activeRoute.startsWith("fallback_") })
    }

    @Test
    fun verifiedGesturesMayBePromised() {
        val bindings = GesturePolicy.bindings(GestureSupport.VERIFIED_ON_DEVICE)
        assertTrue(bindings.all { it.mayBePromisedToUser })
        assertTrue(bindings.all { it.activeRoute == "glasses_gesture" })
    }

    @Test
    fun musicConflictPausesFirstAndKeepsMicrophoneMutedWhileWaiting() {
        val pause = MusicConflictPolicy.onTripleTapWhileMusicPlaying()
        assertEquals(MusicConflictState.PAUSE_REQUESTED, pause.state)
        assertTrue(pause.microphoneMuted)
        assertEquals("pause_music_with_one_tap_first", pause.instructionCode)

        val waiting = MusicConflictPolicy.onMusicPaused()
        assertEquals(MusicConflictState.PAUSED_WAITING, waiting.state)
        assertTrue(waiting.microphoneMuted)
        assertEquals(ToneCue.MUSIC_PAUSED, waiting.tonePlan?.cue)

        val resume = MusicConflictPolicy.onTripleTapWhilePaused()
        assertEquals(MusicConflictState.RESUME_REQUESTED, resume.state)
        assertTrue(resume.microphoneMuted)
        assertEquals(ToneCue.READY_BEFORE_SPEECH, resume.tonePlan?.cue)
    }
}
