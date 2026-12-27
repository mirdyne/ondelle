package fr.mirdyne.ondelle

import fr.mirdyne.ondelle.core.AssistantRequest
import fr.mirdyne.ondelle.core.AssistantResponse
import fr.mirdyne.ondelle.core.ConsentState
import fr.mirdyne.ondelle.core.LoopState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests JVM purs des types partagés définis dans CONTRACT.md
 * (core/Models.kt, package fr.mirdyne.ondelle.core).
 */
class ModelsTest {

    // ---- LoopState ----

    @Test
    fun loopState_containsExactlyContractStatesInOrder() {
        assertEquals(
            listOf(
                LoopState.IDLE,
                LoopState.REGISTERING,
                LoopState.CONNECTED,
                LoopState.PREVIEW,
                LoopState.LISTENING,
                LoopState.THINKING,
                LoopState.SPEAKING,
                LoopState.ERROR,
            ),
            LoopState.entries.toList(),
        )
    }

    @Test
    fun loopState_valueOfRoundTrips() {
        for (state in LoopState.entries) {
            assertEquals(state, LoopState.valueOf(state.name))
        }
    }

    // ---- ConsentState ----

    @Test
    fun consentState_defaultsToAllFalse() {
        val consent = ConsentState()
        assertFalse(consent.camera)
        assertFalse(consent.microphone)
        assertFalse(consent.cloud)
    }

    @Test
    fun consentState_consentsAreIndependent() {
        val cameraOnly = ConsentState(camera = true)
        assertTrue(cameraOnly.camera)
        assertFalse(cameraOnly.microphone)
        assertFalse(cameraOnly.cloud)

        val microphoneOnly = ConsentState(microphone = true)
        assertFalse(microphoneOnly.camera)
        assertTrue(microphoneOnly.microphone)
        assertFalse(microphoneOnly.cloud)

        val cloudOnly = ConsentState(cloud = true)
        assertFalse(cloudOnly.camera)
        assertFalse(cloudOnly.microphone)
        assertTrue(cloudOnly.cloud)
    }

    @Test
    fun consentState_copyDoesNotMutateOriginal() {
        val original = ConsentState()
        val granted = original.copy(camera = true, microphone = true)

        assertEquals(ConsentState(), original)
        assertTrue(granted.camera)
        assertTrue(granted.microphone)
        assertFalse(granted.cloud)
    }

    @Test
    fun consentState_equalityAndHashCode() {
        val a = ConsentState(camera = true, cloud = true)
        val b = ConsentState(camera = true, cloud = true)
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, ConsentState(camera = true))
        assertNotEquals(a, ConsentState())
    }

    // ---- AssistantRequest ----

    @Test
    fun assistantRequest_photoDefaultsToNull() {
        val request = AssistantRequest(question = "Que vois-tu ?")
        assertEquals("Que vois-tu ?", request.question)
        assertNull(request.photoJpeg)
    }

    @Test
    fun assistantRequest_equalWhenPhotoContentsAreEqual() {
        // equals/hashCode custom : comparaison par contenu, pas par référence.
        val a = AssistantRequest("Décris la scène", byteArrayOf(1, 2, 3))
        val b = AssistantRequest("Décris la scène", byteArrayOf(1, 2, 3))
        assertEquals(a, b)
        assertEquals(b, a)
        assertEquals(a.hashCode(), b.hashCode())
    }

    @Test
    fun assistantRequest_notEqualWhenPhotoContentsDiffer() {
        val a = AssistantRequest("Décris la scène", byteArrayOf(1, 2, 3))
        val b = AssistantRequest("Décris la scène", byteArrayOf(1, 2, 4))
        assertNotEquals(a, b)
    }

    @Test
    fun assistantRequest_notEqualWhenQuestionDiffers() {
        val photo = byteArrayOf(1, 2, 3)
        assertNotEquals(
            AssistantRequest("Question A", photo),
            AssistantRequest("Question B", photo),
        )
    }

    @Test
    fun assistantRequest_nullPhotoDiffersFromEmptyPhoto() {
        assertNotEquals(
            AssistantRequest("Question", null),
            AssistantRequest("Question", ByteArray(0)),
        )
        assertEquals(
            AssistantRequest("Question", null),
            AssistantRequest("Question", null),
        )
        assertEquals(
            AssistantRequest("Question", ByteArray(0)),
            AssistantRequest("Question", ByteArray(0)),
        )
    }

    @Test
    fun assistantRequest_equalsContract() {
        val request = AssistantRequest("Question", byteArrayOf(7, 8))
        assertEquals(request, request)
        assertNotEquals(request, null)
        assertNotEquals(request, "Question")
    }

    @Test
    fun assistantRequest_copyKeepsPhotoContent() {
        val original = AssistantRequest("Avant", byteArrayOf(5, 6, 7))
        val copy = original.copy(question = "Après")
        assertEquals("Après", copy.question)
        assertTrue(byteArrayOf(5, 6, 7).contentEquals(copy.photoJpeg))
        assertEquals("Avant", original.question)
    }

    // ---- AssistantResponse ----

    @Test
    fun assistantResponse_keepsTextAndSimulatedFlag() {
        val simulated = AssistantResponse(text = "Réponse simulée.", simulated = true)
        assertEquals("Réponse simulée.", simulated.text)
        assertTrue(simulated.simulated)

        val real = AssistantResponse(text = "Réponse réelle.", simulated = false)
        assertFalse(real.simulated)
    }

    @Test
    fun assistantResponse_equalityAndHashCode() {
        val a = AssistantResponse("Texte", simulated = true)
        val b = AssistantResponse("Texte", simulated = true)
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, AssistantResponse("Texte", simulated = false))
        assertNotEquals(a, AssistantResponse("Autre texte", simulated = true))
    }
}
