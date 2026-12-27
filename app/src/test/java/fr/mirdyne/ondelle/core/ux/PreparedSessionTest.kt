package fr.mirdyne.ondelle.core.ux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreparedSessionTest {

    private fun readySession(): PreparedSession =
        PreparedSession().prepare(nowMs = 0).markReady(nowMs = 30_000)

    @Test
    fun preparationAtThirtySecondsIsReadyButNeverSendsWhileWaiting() {
        val preparing = PreparedSession().prepare(nowMs = 0)
        assertTrue(preparing.isWaiting)
        assertFalse(preparing.mayCaptureOrSendMedia)

        val ready = preparing.markReady(nowMs = 30_000)
        assertEquals(PreparedSessionState.READY, ready.state)
        assertTrue(ready.isWaiting)
        assertFalse(ready.mayCaptureOrSendMedia)
    }

    @Test
    fun preparationAfterThirtySecondsExpires() {
        val late = PreparedSession().prepare(nowMs = 0).markReady(nowMs = 30_001)
        assertEquals(PreparedSessionState.EXPIRED, late.state)
        assertFalse(late.mayCaptureOrSendMedia)

        val ticked = PreparedSession().prepare(nowMs = 0).tick(nowMs = 30_001)
        assertEquals(PreparedSessionState.EXPIRED, ticked.state)
    }

    @Test
    fun lingerAllowsResumeForSixtySecondsWithoutSendingWhileWaiting() {
        val inCall = readySession().startCall(nowMs = 31_000)
        assertEquals(PreparedSessionState.IN_CALL, inCall.state)
        assertTrue(inCall.mayCaptureOrSendMedia)

        val lingering = inCall.hangUp(nowMs = 40_000)
        assertEquals(PreparedSessionState.LINGERING_OPEN, lingering.state)
        assertTrue(lingering.isWaiting)
        assertFalse(lingering.mayCaptureOrSendMedia)
        assertTrue(lingering.isLingerOpenAt(nowMs = 100_000))
        assertEquals(
            PreparedSessionState.IN_CALL,
            lingering.startCall(nowMs = 100_000).state,
        )
    }

    @Test
    fun lingerExpiresAfterSixtySeconds() {
        val lingering = readySession().startCall(nowMs = 31_000).hangUp(nowMs = 40_000)
        assertFalse(lingering.isLingerOpenAt(nowMs = 100_001))
        assertEquals(PreparedSessionState.EXPIRED, lingering.tick(nowMs = 100_001).state)
        assertEquals(PreparedSessionState.EXPIRED, lingering.startCall(nowMs = 100_001).state)
    }

    @Test
    fun explicitPhotoAndQuestionAreDispatchedTogetherInCall() {
        val session = readySession().startCall(nowMs = 31_000)
        val decision = PhotoIntentClassifier.classify("Prends une photo de ce panneau")
        val dispatch = TurnDispatchPolicy.decide(
            session = session,
            decision = decision,
            photoConfirmed = false,
            cameraConsent = true,
            cloudConsent = false,
            providerRequiresCloud = false,
        )
        assertTrue(dispatch.sendQuestion)
        assertTrue(dispatch.sendPhotoWithQuestion)
        assertEquals(ToneCue.PHOTO_DELIVERED, dispatch.tonePlan?.cue)
    }

    @Test
    fun waitingSessionDispatchesNothing() {
        val decision = PhotoIntentClassifier.classify("Prends une photo")
        for (session in listOf(PreparedSession().prepare(0), readySession())) {
            val dispatch = TurnDispatchPolicy.decide(
                session, decision,
                photoConfirmed = true,
                cameraConsent = true,
                cloudConsent = true,
                providerRequiresCloud = true,
            )
            assertFalse(dispatch.sendQuestion)
            assertFalse(dispatch.sendPhotoWithQuestion)
        }
    }

    @Test
    fun uncertainPhotoNeedsConfirmationAndCameraConsent() {
        val session = readySession().startCall(nowMs = 31_000)
        val decision = PhotoIntentClassifier.classify("C'est quoi ça ?")

        val unconfirmed = TurnDispatchPolicy.decide(session, decision, false, true, false, false)
        assertTrue(unconfirmed.sendQuestion)
        assertFalse(unconfirmed.sendPhotoWithQuestion)

        val confirmed = TurnDispatchPolicy.decide(session, decision, true, true, false, false)
        assertTrue(confirmed.sendPhotoWithQuestion)

        val noConsent = TurnDispatchPolicy.decide(session, decision, true, false, false, false)
        assertTrue(noConsent.sendQuestion)
        assertFalse(noConsent.sendPhotoWithQuestion)
    }

    @Test
    fun cloudProviderWithoutConsentDispatchesNothing() {
        val session = readySession().startCall(nowMs = 31_000)
        val decision = PhotoIntentClassifier.classify("Quelle heure est-il ?")
        val dispatch = TurnDispatchPolicy.decide(session, decision, false, true, false, true)
        assertFalse(dispatch.sendQuestion)
        assertFalse(dispatch.sendPhotoWithQuestion)
        assertEquals("cloud_consent_missing", dispatch.reasonCode)
    }
}
