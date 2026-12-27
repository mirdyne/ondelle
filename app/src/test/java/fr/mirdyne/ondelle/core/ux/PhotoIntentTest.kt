package fr.mirdyne.ondelle.core.ux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoIntentTest {

    @Test
    fun explicitPhotoRequestsCaptureImmediately() {
        for (text in listOf(
            "Prends une photo de ce panneau",
            "Que vois-tu devant moi ?",
            "Décris ce que tu vois en détail",
            "Lis ce panneau, réponds par texte",
        )) {
            val decision = PhotoIntentClassifier.classify(text)
            assertEquals(text, PhotoIntent.EXPLICIT, decision.intent)
            assertTrue(decision.mayCaptureImmediately)
            assertFalse(decision.requiresConfirmation)
            assertNull(decision.tonePlan)
        }
    }

    @Test
    fun detailAndTextOnlyChoicesAreParsed() {
        val detailed = PhotoIntentClassifier.classify("Regarde ça en détail")
        assertEquals(PhotoDetailMode.DETAIL, detailed.detailMode)
        assertEquals(ResponseMode.AUDIO, detailed.responseMode)

        val fastText = PhotoIntentClassifier.classify("Prends une photo, réponds par texte")
        assertEquals(PhotoDetailMode.SPEED, fastText.detailMode)
        assertEquals(ResponseMode.TEXT_ONLY, fastText.responseMode)
    }

    @Test
    fun ambiguousVisualReferenceRequiresThreeTonesAndSevenSeconds() {
        val decision = PhotoIntentClassifier.classify("C'est quoi ça devant moi ?")
        assertEquals(PhotoIntent.UNCERTAIN, decision.intent)
        assertFalse(decision.mayCaptureImmediately)
        assertTrue(decision.requiresConfirmation)
        assertEquals(7_000L, decision.confirmationWindowMs)
        assertEquals(ToneCue.PHOTO_CONFIRMATION_REQUEST, decision.tonePlan?.cue)
        assertEquals(3, decision.tonePlan?.pulses)
    }

    @Test
    fun noVisualRequestMeansNoPhoto() {
        for (text in listOf("", "Quelle heure est-il ?", "Parle-moi de la photographie", "Raconte une histoire")) {
            val decision = PhotoIntentClassifier.classify(text)
            assertEquals(text, PhotoIntent.NONE, decision.intent)
            assertFalse(decision.mayCaptureImmediately)
            assertFalse(decision.requiresConfirmation)
        }
    }

    @Test
    fun negationAlwaysWins() {
        val decision = PhotoIntentClassifier.classify("Sans photo, que vois-tu ?")
        assertEquals(PhotoIntent.NONE, decision.intent)
        assertEquals("explicit_negation", decision.reasonCode)
    }

    @Test
    fun confirmationWindowIsInclusiveAndRequiresExplicitYes() {
        val confirmation = PhotoConfirmation(requestedAtMs = 1_000)
        assertTrue(confirmation.resolve(nowMs = 8_000, userConfirmed = true))
        assertFalse(confirmation.resolve(nowMs = 8_001, userConfirmed = true))
        assertFalse(confirmation.resolve(nowMs = 2_000, userConfirmed = false))
        assertFalse(confirmation.resolve(nowMs = 999, userConfirmed = true))
    }

    @Test
    fun tonePlansMatchContract() {
        assertEquals(1, TonePlans.forCue(ToneCue.READY_BEFORE_SPEECH).pulses)
        assertEquals(3, TonePlans.forCue(ToneCue.PHOTO_CONFIRMATION_REQUEST).pulses)
        assertEquals(2, TonePlans.forCue(ToneCue.PHOTO_DELIVERED).pulses)
    }
}
