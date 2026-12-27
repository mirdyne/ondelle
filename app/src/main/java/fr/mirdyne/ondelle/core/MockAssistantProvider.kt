package fr.mirdyne.ondelle.core

/**
 * Fournisseur d'assistant simulé, entièrement local.
 *
 * Il ne contacte aucun service, n'analyse ni la question ni la photo, et
 * le dit explicitement dans chaque réponse. [AssistantResponse.simulated]
 * vaut toujours `true`.
 */
class MockAssistantProvider : AssistantProvider {

    override suspend fun ask(request: AssistantRequest): AssistantResponse {
        val question = request.question.trim()
        val photoNote = if (request.photoJpeg != null) {
            " Une photo a bien été jointe, mais ce mode simulé ne peut pas l'analyser."
        } else {
            ""
        }
        val text = if (question.isEmpty()) {
            "Réponse simulée : je n'ai pas reçu de question.$photoNote " +
                "Aucun service d'assistant réel n'a été contacté."
        } else {
            "Réponse simulée : j'ai bien reçu votre question « $question ».$photoNote " +
                "Aucun service d'assistant réel n'a été contacté."
        }
        return AssistantResponse(text = text, simulated = true)
    }
}
