package fr.mirdyne.ondelle.core

/**
 * Fournisseur de réponses de l'assistant.
 *
 * L'implémentation du MVP est [MockAssistantProvider], entièrement locale
 * et simulée. Toute implémentation future devra respecter le consentement
 * cloud de [ConsentState] avant d'envoyer une question ou une photo.
 */
interface AssistantProvider {

    /**
     * Répond à [request].
     */
    suspend fun ask(request: AssistantRequest): AssistantResponse
}
