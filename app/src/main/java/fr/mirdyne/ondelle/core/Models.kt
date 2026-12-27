package fr.mirdyne.ondelle.core

/**
 * État de la boucle principale d'Ondelle.
 */
enum class LoopState {
    IDLE,
    REGISTERING,
    CONNECTED,
    PREVIEW,
    LISTENING,
    THINKING,
    SPEAKING,
    ERROR,
}

/**
 * Consentements séparés de l'utilisateur.
 *
 * Tous les consentements sont refusés par défaut : chacun doit être
 * accordé explicitement avant l'usage correspondant.
 */
data class ConsentState(
    val camera: Boolean = false,
    val microphone: Boolean = false,
    val cloud: Boolean = false,
)

/**
 * Question posée à l'assistant, éventuellement accompagnée d'une photo JPEG.
 *
 * [equals] et [hashCode] sont personnalisés car un [ByteArray] doit être
 * comparé par son contenu, et non par sa référence.
 */
data class AssistantRequest(
    val question: String,
    val photoJpeg: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AssistantRequest) return false
        if (question != other.question) return false
        return photoJpeg.contentEquals(other.photoJpeg)
    }

    override fun hashCode(): Int {
        var result = question.hashCode()
        result = 31 * result + photoJpeg.contentHashCode()
        return result
    }
}

/**
 * Réponse de l'assistant.
 *
 * [simulated] vaut `true` lorsque la réponse est produite localement par
 * un fournisseur simulé, sans appel à un service d'assistant réel.
 */
data class AssistantResponse(
    val text: String,
    val simulated: Boolean,
)
