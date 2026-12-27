package fr.mirdyne.ondelle

import fr.mirdyne.ondelle.core.AssistantProvider
import fr.mirdyne.ondelle.core.AssistantRequest
import fr.mirdyne.ondelle.core.MockAssistantProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests JVM purs de MockAssistantProvider (CONTRACT.md) :
 * réponse FR simulée explicite, simulated = true, jamais prétendre Muse.
 * Classe sans argument dans fr.mirdyne.ondelle.core.
 */
class MockAssistantProviderTest {

    private val provider: AssistantProvider = MockAssistantProvider()

    @Test
    fun ask_returnsSimulatedResponse() = runBlocking {
        val response = provider.ask(AssistantRequest(question = "Que vois-tu ?"))
        assertTrue(response.simulated)
        assertTrue(response.text.isNotBlank())
    }

    @Test
    fun ask_explicitlyStatesItIsSimulated() = runBlocking {
        val response = provider.ask(AssistantRequest(question = "Bonjour"))
        assertTrue(
            "La réponse mock doit annoncer explicitement la simulation : ${response.text}",
            response.text.contains("simul", ignoreCase = true),
        )
    }

    @Test
    fun ask_neverClaimsToBeABrand() = runBlocking {
        // Le mock peut ré-échoer la question : on ne lui soumet donc
        // aucune marque, et on vérifie qu'il n'en introduit aucune.
        val brand = Regex("""(?i)\b(Muse|Meta|Ray-Ban|Dot)\b""")
        val questions = listOf(
            "Qui es-tu ?",
            "Présente-toi",
            "Que vois-tu ?",
        )
        for (question in questions) {
            val response = provider.ask(AssistantRequest(question = question))
            assertFalse(
                "La réponse mock ne doit nommer aucune marque : ${response.text}",
                brand.containsMatchIn(response.text),
            )
        }
    }

    @Test
    fun ask_withPhoto_stillReturnsSimulatedResponse() = runBlocking {
        val response = provider.ask(
            AssistantRequest(
                question = "Décris cette photo",
                photoJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
            ),
        )
        assertTrue(response.simulated)
        assertTrue(response.text.isNotBlank())
        assertTrue(response.text.contains("simul", ignoreCase = true))
    }

    @Test
    fun ask_withBlankQuestion_doesNotCrashAndStaysSimulated() = runBlocking {
        for (question in listOf("", "   ", "\n")) {
            val response = provider.ask(AssistantRequest(question = question))
            assertTrue(response.simulated)
            assertTrue(response.text.isNotBlank())
        }
    }

    @Test
    fun ask_withLongUnicodeQuestion_doesNotCrash() = runBlocking {
        val question = "Où est le café ☕ le plus proche ? ".repeat(50)
        val response = provider.ask(AssistantRequest(question = question))
        assertTrue(response.simulated)
        assertTrue(response.text.isNotBlank())
    }

    @Test
    fun ask_isDeterministicForSameRequest() = runBlocking {
        val request = AssistantRequest(
            question = "Quelle heure est-il ?",
            photoJpeg = byteArrayOf(1, 2, 3),
        )
        val first = provider.ask(request)
        val second = provider.ask(request)
        assertEquals(first, second)
    }

    @Test
    fun ask_separateInstancesBehaveTheSame() = runBlocking {
        val request = AssistantRequest(question = "Bonjour")
        assertEquals(
            MockAssistantProvider().ask(request),
            MockAssistantProvider().ask(request),
        )
    }
}
