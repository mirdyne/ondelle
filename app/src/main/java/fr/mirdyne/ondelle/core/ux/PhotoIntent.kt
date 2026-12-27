package fr.mirdyne.ondelle.core.ux

import java.text.Normalizer

/** Intention photo détectée localement, avant tout envoi. */
enum class PhotoIntent { EXPLICIT, UNCERTAIN, NONE }

enum class PhotoDetailMode { SPEED, DETAIL }

enum class ResponseMode { AUDIO, TEXT_ONLY }

/** Tonalités décrites comme données pures ; leur rendu audio est hors de ce module. */
enum class ToneCue {
    READY_BEFORE_SPEECH,
    PHOTO_CONFIRMATION_REQUEST,
    PHOTO_DELIVERED,
    MUSIC_PAUSED,
    CALL_ENDED,
}

data class TonePlan(
    val cue: ToneCue,
    val pulses: Int,
    val pulseDurationMs: Long,
    val gapDurationMs: Long,
) {
    init {
        require(pulses > 0)
        require(pulseDurationMs > 0)
        require(gapDurationMs >= 0)
    }
}

object TonePlans {
    fun forCue(cue: ToneCue): TonePlan = when (cue) {
        ToneCue.READY_BEFORE_SPEECH -> TonePlan(cue, pulses = 1, pulseDurationMs = 90, gapDurationMs = 0)
        // Contrat fil X : incertain = exactement 3 tonalités.
        ToneCue.PHOTO_CONFIRMATION_REQUEST -> TonePlan(cue, pulses = 3, pulseDurationMs = 90, gapDurationMs = 90)
        ToneCue.PHOTO_DELIVERED -> TonePlan(cue, pulses = 2, pulseDurationMs = 80, gapDurationMs = 80)
        ToneCue.MUSIC_PAUSED -> TonePlan(cue, pulses = 1, pulseDurationMs = 140, gapDurationMs = 0)
        ToneCue.CALL_ENDED -> TonePlan(cue, pulses = 2, pulseDurationMs = 120, gapDurationMs = 100)
    }
}

data class PhotoIntentDecision(
    val intent: PhotoIntent,
    val detailMode: PhotoDetailMode,
    val responseMode: ResponseMode,
    val confirmationWindowMs: Long,
    val tonePlan: TonePlan?,
    val reasonCode: String,
) {
    val mayCaptureImmediately: Boolean get() = intent == PhotoIntent.EXPLICIT
    val requiresConfirmation: Boolean get() = intent == PhotoIntent.UNCERTAIN
}

/**
 * Classifieur local, déterministe et sans réseau.
 *
 * Prudence voulue : une référence visuelle vague (« ça », « devant moi »)
 * n'autorise jamais une photo immédiate ; elle demande confirmation.
 * Une négation explicite gagne toujours.
 */
object PhotoIntentClassifier {
    const val CONFIRMATION_WINDOW_MS: Long = 7_000

    private val negationPatterns = listOf(
        "sans photo", "pas de photo", "ne prends pas", "ne prend pas",
        "n envoie pas de photo", "sans image", "pas d image", "ne regarde pas",
    )

    private val explicitPatterns = listOf(
        "prends une photo", "prend une photo", "prends la photo", "photo de ce",
        "photo de cette", "photo de ca", "fais une photo", "capture une photo",
        "envoie une photo", "envoie la photo", "montre ce que tu vois",
        "que vois tu", "qu est ce que tu vois", "decris ce que tu vois",
        "decris la scene", "regarde devant", "regarde ca", "regarde ceci",
        "regarde cet", "regarde cette", "regarde ce", "lis ce panneau",
        "lis cette affiche", "lis ce texte", "lis l etiquette",
        "analyse cette image", "analyse la photo",
    )

    private val uncertainPatterns = listOf(
        "devant moi", "cet objet", "cette chose", "ce truc", "ce machin",
        "qu est ce que c est", "c est quoi ca", "c est quoi ceci",
        "ca veut dire quoi", "celui la", "celle la", "la bas",
    )

    fun classify(rawText: String): PhotoIntentDecision {
        val text = normalize(rawText)
        val detail = when {
            containsAny(text, listOf("en detail", "precisement", "detaille", "tous les details")) ->
                PhotoDetailMode.DETAIL
            else -> PhotoDetailMode.SPEED
        }
        val response = if (containsAny(text, listOf("reponds par texte", "texte seulement", "sans parler", "en silence"))) {
            ResponseMode.TEXT_ONLY
        } else {
            ResponseMode.AUDIO
        }

        if (text.isBlank()) return decision(PhotoIntent.NONE, detail, response, "blank")
        if (containsAny(text, negationPatterns)) {
            return decision(PhotoIntent.NONE, detail, response, "explicit_negation")
        }
        if (containsAny(text, explicitPatterns)) {
            return decision(PhotoIntent.EXPLICIT, detail, response, "explicit_visual_request")
        }
        // « ça » isolé comme objet d'une question est visuel mais ambigu.
        if (containsAny(text, uncertainPatterns) || Regex("(^| )ca( |$)").containsMatchIn(text)) {
            return decision(PhotoIntent.UNCERTAIN, detail, response, "ambiguous_visual_reference")
        }
        return decision(PhotoIntent.NONE, detail, response, "no_visual_request")
    }

    private fun decision(
        intent: PhotoIntent,
        detail: PhotoDetailMode,
        response: ResponseMode,
        reason: String,
    ): PhotoIntentDecision = PhotoIntentDecision(
        intent = intent,
        detailMode = detail,
        responseMode = response,
        confirmationWindowMs = if (intent == PhotoIntent.UNCERTAIN) CONFIRMATION_WINDOW_MS else 0,
        tonePlan = if (intent == PhotoIntent.UNCERTAIN) {
            TonePlans.forCue(ToneCue.PHOTO_CONFIRMATION_REQUEST)
        } else {
            null
        },
        reasonCode = reason,
    )

    private fun containsAny(text: String, patterns: List<String>): Boolean =
        patterns.any { pattern -> text.contains(pattern) }

    private fun normalize(raw: String): String {
        val withoutAccents = Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
        return withoutAccents
            .replace('’', ' ')
            .replace('\'', ' ')
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
            .replace(Regex(" +"), " ")
    }
}

/** Fenêtre de confirmation d'une intention incertaine : 7 s, bornes incluses. */
data class PhotoConfirmation(
    val requestedAtMs: Long,
    val windowMs: Long = PhotoIntentClassifier.CONFIRMATION_WINDOW_MS,
) {
    init { require(windowMs > 0) }

    fun isOpenAt(nowMs: Long): Boolean =
        nowMs >= requestedAtMs && nowMs - requestedAtMs <= windowMs

    /** Seul un oui explicite dans la fenêtre autorise la capture. */
    fun resolve(nowMs: Long, userConfirmed: Boolean): Boolean =
        userConfirmed && isOpenAt(nowMs)
}
