package fr.mirdyne.ondelle.log

import android.util.Log
import fr.mirdyne.ondelle.core.LoopState

/**
 * Journalisation sûre, par liste blanche.
 *
 * Règles (CONTRACT.md) : jamais de photo, jamais de transcription,
 * jamais de secret dans les logs.
 *
 * Deux voies, et deux seulement :
 * 1. [Event] : événements prédéfinis, sans aucune donnée libre. C'est la
 *    voie à privilégier — rien de personnel ne peut y entrer.
 * 2. Tag + message libre : le tag doit appartenir à [ALLOWED_TAGS]
 *    (sinon le message est abandonné) et le message passe par [redact]
 *    avant émission.
 *
 * Une exception n'est journalisée que par son nom de classe : son message
 * peut contenir une URL, un identifiant ou un secret.
 */
object SafeLog {

    enum class Level { DEBUG, INFO, WARN, ERROR }

    /** Événements autorisés : aucun champ libre, donc aucune fuite possible. */
    enum class Event {
        APP_START,
        CONSENT_CHANGED,
        CONSENT_REVOKED,
        REGISTRATION_STARTED,
        REGISTRATION_SUCCEEDED,
        REGISTRATION_FAILED,
        SESSION_STARTED,
        SESSION_STOPPED,
        PREVIEW_STARTED,
        PREVIEW_STOPPED,
        PHOTO_CAPTURED,
        PHOTO_FAILED,
        LISTENING_STARTED,
        LISTENING_STOPPED,
        SPEAKING_STARTED,
        SPEAKING_STOPPED,
        ASSISTANT_REQUESTED,
        ASSISTANT_RESPONDED,
        ASSISTANT_FAILED,
        PERMISSION_GRANTED,
        PERMISSION_DENIED,
        ERROR,
    }

    /** Seuls tags acceptés pour les messages libres. Comparaison exacte. */
    val ALLOWED_TAGS: Set<String> = setOf(
        "Ondelle",
        "App",
        "Consent",
        "Dat",
        "Speech",
        "Assistant",
        "Ui",
    )

    private const val DEFAULT_TAG = "Ondelle"
    private const val MAX_MESSAGE_LENGTH = 200
    private const val REDACTED = "[redacted]"

    /**
     * Destination des messages déjà filtrés. Remplaçable en test JVM pur
     * (où `android.util.Log` n'est pas mocké) ; en production, Logcat.
     */
    @Volatile
    var sink: (level: Level, tag: String, message: String) -> Unit = { level, tag, message ->
        try {
            when (level) {
                Level.DEBUG -> Log.d(tag, message)
                Level.INFO -> Log.i(tag, message)
                Level.WARN -> Log.w(tag, message)
                Level.ERROR -> Log.e(tag, message)
            }
        } catch (_: RuntimeException) {
            // Log non disponible (test JVM sans mock) : ne jamais planter
            // l'application pour un log.
        }
    }

    fun isAllowedTag(tag: String): Boolean = tag in ALLOWED_TAGS

    // --- Voie 1 : événements en liste blanche, sans donnée libre. ---

    fun log(event: Event): Boolean = emit(Level.INFO, DEFAULT_TAG, event.name)

    fun d(event: Event): Boolean = emit(Level.DEBUG, DEFAULT_TAG, event.name)

    fun i(event: Event): Boolean = emit(Level.INFO, DEFAULT_TAG, event.name)

    fun w(event: Event): Boolean = emit(Level.WARN, DEFAULT_TAG, event.name)

    fun e(event: Event): Boolean = emit(Level.ERROR, DEFAULT_TAG, event.name)

    /** État de la boucle : énumération fermée, sûre par construction. */
    fun state(state: LoopState): Boolean =
        emit(Level.INFO, DEFAULT_TAG, "state=${state.name}")

    /** Erreur : nom de classe seulement, jamais le message de l'exception. */
    fun e(event: Event, throwable: Throwable?): Boolean {
        val suffix = throwable?.let { " exception=${it.javaClass.simpleName}" } ?: ""
        return emit(Level.ERROR, DEFAULT_TAG, event.name + suffix)
    }

    // --- Voie 2 : message libre, tag en liste blanche + redaction. ---

    fun log(message: String): Boolean = i(DEFAULT_TAG, message)

    fun d(tag: String, message: String): Boolean = emit(Level.DEBUG, tag, redact(message))

    fun i(tag: String, message: String): Boolean = emit(Level.INFO, tag, redact(message))

    fun w(tag: String, message: String): Boolean = emit(Level.WARN, tag, redact(message))

    fun e(tag: String, message: String): Boolean = emit(Level.ERROR, tag, redact(message))

    /** @return `false` si le tag n'est pas en liste blanche (rien émis). */
    private fun emit(level: Level, tag: String, message: String): Boolean {
        if (!isAllowedTag(tag)) return false
        sink(level, tag, message)
        return true
    }

    /**
     * Nettoie un message libre avant émission. Supprime notamment :
     * secrets et paires clé=valeur sensibles, en-têtes d'autorisation,
     * adresses e-mail, paramètres d'URL, longues suites base64/hex
     * (photo encodée, jeton, empreinte) et longs numéros (téléphone,
     * identifiant). Tronque et aplatit les sauts de ligne.
     *
     * Ce filtre est un filet de sécurité, pas une autorisation de
     * journaliser du contenu : transcription et photo ne doivent
     * simplement jamais être passées ici.
     */
    fun redact(input: String): String {
        var out = input

        // Données encodées inline (image, audio...) : data:...;base64,...
        out = DATA_URI.replace(out, REDACTED)
        // Authorization: Bearer/Basic <valeur>, et Bearer <valeur> seul.
        out = AUTHORIZATION.replace(out, "authorization=$REDACTED")
        out = BEARER.replace(out, "Bearer $REDACTED")
        // Paires clé=valeur / clé: valeur sensibles.
        out = SENSITIVE_PAIR.replace(out) { match ->
            "${match.groupValues[1]}=$REDACTED"
        }
        // Adresses e-mail.
        out = EMAIL.replace(out, REDACTED)
        // Paramètres de requête d'URL (peuvent porter un jeton).
        out = URL_QUERY.replace(out, "?$REDACTED")
        // Longues suites base64 / hexadécimales : photo, jeton, empreinte.
        out = LONG_TOKEN.replace(out, REDACTED)
        // Longs numéros : téléphone, identifiant de compte/appareil.
        out = LONG_NUMBER.replace(out, REDACTED)
        // Caractères de contrôle et sauts de ligne (injection de log).
        out = CONTROL_CHARS.replace(out, " ")

        out = out.trim()
        return if (out.length > MAX_MESSAGE_LENGTH) {
            out.substring(0, MAX_MESSAGE_LENGTH) + "…"
        } else {
            out
        }
    }

    private val DATA_URI = Regex("""data:[^\s;]+;base64,[A-Za-z0-9+/=]+""")
    private val AUTHORIZATION =
        Regex("""(?i)authorization\s*[:=]\s*\S+(?:\s+\S+)?""")
    private val BEARER = Regex("""(?i)\bbearer\s+\S+""")
    private val SENSITIVE_PAIR = Regex(
        """(?i)\b(token|secret|password|passwd|pwd|api[_-]?key|client[_-]?token|""" +
            """access[_-]?key|private[_-]?key|photo|image|transcript|transcription|""" +
            """question|answer|response)\s*[:=]\s*\S+""",
    )
    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val URL_QUERY = Regex("""\?[^\s]*""")
    private val LONG_TOKEN = Regex("""[A-Za-z0-9+/=_-]{32,}""")
    private val LONG_NUMBER = Regex("""\b\d{9,}\b""")
    private val CONTROL_CHARS = Regex("""[\p{Cntrl}]+""")
}
