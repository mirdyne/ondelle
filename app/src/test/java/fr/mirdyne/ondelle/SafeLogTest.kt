package fr.mirdyne.ondelle

import fr.mirdyne.ondelle.core.LoopState
import fr.mirdyne.ondelle.log.SafeLog
import java.lang.reflect.Modifier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Tests JVM purs de SafeLog (CONTRACT.md : log/, object, liste blanche,
 * jamais photo/transcription/secret).
 *
 * SafeLog est testable sans Android : le `sink` remplaçable intercepte
 * les messages déjà filtrés, donc `android.util.Log` n'est jamais appelé.
 * Le sink d'origine est restauré après chaque test.
 */
class SafeLogTest {

    private data class Entry(
        val level: SafeLog.Level,
        val tag: String,
        val message: String,
    )

    private val entries = mutableListOf<Entry>()
    private lateinit var originalSink: (SafeLog.Level, String, String) -> Unit

    @Before
    fun setUp() {
        entries.clear()
        originalSink = SafeLog.sink
        SafeLog.sink = { level, tag, message ->
            entries += Entry(level, tag, message)
        }
    }

    @After
    fun tearDown() {
        SafeLog.sink = originalSink
    }

    // ---- Liste blanche des tags ----

    @Test
    fun isAllowedTag_acceptsWhitelistedTagsOnly() {
        assertTrue(SafeLog.isAllowedTag("Ondelle"))
        for (tag in SafeLog.ALLOWED_TAGS) {
            assertTrue(tag, SafeLog.isAllowedTag(tag))
        }
        assertFalse(SafeLog.isAllowedTag("Inconnu"))
        assertFalse(SafeLog.isAllowedTag(""))
        // Comparaison exacte : la casse compte.
        assertFalse(SafeLog.isAllowedTag("ondelle"))
        assertFalse(SafeLog.isAllowedTag("Ondelle "))
    }

    @Test
    fun freeMessage_withDisallowedTag_isDropped() {
        assertFalse(SafeLog.i("Inconnu", "message quelconque"))
        assertFalse(SafeLog.e("Autre", "message quelconque"))
        assertTrue(entries.isEmpty())
    }

    @Test
    fun freeMessage_withAllowedTag_isEmitted() {
        assertTrue(SafeLog.i("Ondelle", "aperçu démarré"))
        assertEquals(
            listOf(Entry(SafeLog.Level.INFO, "Ondelle", "aperçu démarré")),
            entries,
        )
    }

    @Test
    fun logMessage_usesDefaultTag() {
        assertTrue(SafeLog.log("démarrage"))
        assertEquals(1, entries.size)
        assertEquals(SafeLog.Level.INFO, entries[0].level)
        assertEquals("démarrage", entries[0].message)
        assertTrue(SafeLog.isAllowedTag(entries[0].tag))
    }

    // ---- Événements en liste blanche, sans donnée libre ----

    @Test
    fun event_isEmittedByNameOnly() {
        assertTrue(SafeLog.log(SafeLog.Event.PHOTO_CAPTURED))
        assertEquals(1, entries.size)
        assertEquals(SafeLog.Level.INFO, entries[0].level)
        assertEquals("PHOTO_CAPTURED", entries[0].message)
    }

    @Test
    fun event_levelsAreRespected() {
        SafeLog.d(SafeLog.Event.APP_START)
        SafeLog.i(SafeLog.Event.SESSION_STARTED)
        SafeLog.w(SafeLog.Event.PERMISSION_DENIED)
        SafeLog.e(SafeLog.Event.ERROR)
        assertEquals(
            listOf(
                SafeLog.Level.DEBUG,
                SafeLog.Level.INFO,
                SafeLog.Level.WARN,
                SafeLog.Level.ERROR,
            ),
            entries.map { it.level },
        )
        assertEquals(
            listOf("APP_START", "SESSION_STARTED", "PERMISSION_DENIED", "ERROR"),
            entries.map { it.message },
        )
    }

    @Test
    fun eventNames_arePlainUpperSnakeCase() {
        // Aucun champ libre dans un nom d'événement : rien à fuiter.
        val plainName = Regex("[A-Z][A-Z_]*")
        assertTrue(SafeLog.Event.entries.isNotEmpty())
        for (event in SafeLog.Event.entries) {
            assertTrue(event.name, plainName.matches(event.name))
        }
    }

    @Test
    fun state_isEmittedAsEnumName() {
        assertTrue(SafeLog.state(LoopState.PREVIEW))
        assertEquals(listOf("state=PREVIEW"), entries.map { it.message })
    }

    @Test
    fun throwable_onlyClassNameIsLoggedNeverItsMessage() {
        val secret = "jeton-ultra-secret-12345"
        assertTrue(
            SafeLog.e(
                SafeLog.Event.ASSISTANT_FAILED,
                RuntimeException("échec avec $secret"),
            ),
        )
        assertEquals(1, entries.size)
        assertEquals(SafeLog.Level.ERROR, entries[0].level)
        assertTrue(entries[0].message.contains("ASSISTANT_FAILED"))
        assertTrue(entries[0].message.contains("RuntimeException"))
        assertFalse(entries[0].message.contains(secret))
    }

    @Test
    fun throwable_nullIsAccepted() {
        assertTrue(SafeLog.e(SafeLog.Event.ERROR, null))
        assertEquals(listOf("ERROR"), entries.map { it.message })
    }

    // ---- Redaction des messages libres ----

    @Test
    fun redact_keepsInnocuousMessageUnchanged() {
        assertEquals("aperçu démarré", SafeLog.redact("aperçu démarré"))
    }

    @Test
    fun redact_removesBearerToken() {
        val out = SafeLog.redact("Authorization: Bearer abc123secret456")
        assertFalse(out.contains("abc123secret456"))
        assertTrue(out.contains("redacted"))
    }

    @Test
    fun redact_removesSensitiveKeyValues() {
        for (message in listOf(
            "token=valeursecrete",
            "password: valeursecrete",
            "api_key=valeursecrete",
            "transcription=valeursecrete",
            "photo=valeursecrete",
        )) {
            val out = SafeLog.redact(message)
            assertFalse(message, out.contains("valeursecrete"))
            assertTrue(message, out.contains("[redacted]"))
        }
    }

    @Test
    fun redact_removesEmailAddress() {
        val out = SafeLog.redact("contact prenom.nom@exemple.fr merci")
        assertFalse(out.contains("prenom.nom@exemple.fr"))
        assertTrue(out.contains("[redacted]"))
    }

    @Test
    fun redact_removesInlineBase64Data() {
        val payload = "aGVsbG9Xb3JsZFRoaXNJc0FQaG90bw=="
        val out = SafeLog.redact("image data:image/jpeg;base64,$payload fin")
        assertFalse(out.contains(payload))
        assertTrue(out.contains("[redacted]"))
    }

    @Test
    fun redact_removesLongTokenAndLongNumber() {
        val longToken = "a".repeat(64)
        assertFalse(SafeLog.redact("empreinte $longToken").contains(longToken))
        assertFalse(SafeLog.redact("appel 0612345678").contains("0612345678"))
    }

    @Test
    fun redact_removesUrlQueryParameters() {
        val out = SafeLog.redact("GET https://exemple.fr/chemin?cle=valeursecrete")
        assertFalse(out.contains("valeursecrete"))
    }

    @Test
    fun redact_flattensNewlines() {
        val out = SafeLog.redact("ligne1\nligne2\r\nligne3")
        assertFalse(out.contains("\n"))
        assertFalse(out.contains("\r"))
        assertTrue(out.contains("ligne1"))
        assertTrue(out.contains("ligne3"))
    }

    @Test
    fun redact_truncatesLongMessages() {
        val out = SafeLog.redact("mot ".repeat(200))
        assertTrue("longueur=${out.length}", out.length <= 201)
        assertTrue(out.endsWith("…"))
    }

    @Test
    fun freeMessage_secretIsRedactedBeforeEmission() {
        assertTrue(SafeLog.w("Assistant", "échec token=valeursecrete"))
        assertEquals(1, entries.size)
        assertFalse(entries[0].message.contains("valeursecrete"))
    }

    // ---- Garde structurelle : aucune photo ne peut entrer ----

    @Test
    fun safeLog_noPublicMethodAcceptsAPhoto() {
        val photoTypes = setOf(
            ByteArray::class.java.name,
            "android.graphics.Bitmap",
        )
        val offenders = SafeLog::class.java.declaredMethods
            .filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }
            .filter { method ->
                method.parameterTypes.any { it.name in photoTypes }
            }
            .map { it.name }
        assertTrue(
            "SafeLog ne doit accepter aucune photo, méthodes fautives : $offenders",
            offenders.isEmpty(),
        )
    }
}
