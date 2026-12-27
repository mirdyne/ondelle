package fr.mirdyne.ondelle

import android.app.Application
import com.meta.wearable.dat.core.Wearables
import fr.mirdyne.ondelle.log.SafeLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Point d'entrée du processus Ondelle.
 *
 * Seule responsabilité : initialiser le SDK de l'appareil connecté une fois,
 * avant toute Activity (contrat : avec `dat/DatGateway.kt`, c'est le seul
 * fichier autorisé à importer `com.meta.wearable.*`).
 *
 * Un échec d'initialisation n'est pas fatal pour le processus : il est
 * exposé via [initError] pour être affiché lisiblement dans l'UI, et
 * `MainActivity` refuse alors toute action vers l'appareil au lieu de
 * planter. Le reste de la démonstration locale (consentements, boucle
 * vocale simulée sans photo) reste utilisable.
 */
class OndelleApp : Application() {

    override fun onCreate() {
        super.onCreate()
        SafeLog.i(SafeLog.Event.APP_START)
        try {
            Wearables.initialize(this).onFailure { error, _ ->
                _initError.value =
                    "L'initialisation de la connexion aux lunettes a échoué. " +
                        "Redémarre l'application, puis réessaie. " +
                        "(détail technique : ${error.description})"
                SafeLog.e(SafeLog.Event.ERROR)
            }
        } catch (e: RuntimeException) {
            // SDK absent ou incompatible : ne jamais planter au démarrage,
            // l'UI affichera l'erreur et bloquera les actions appareil.
            _initError.value =
                "La connexion aux lunettes est indisponible sur cet appareil. " +
                    "La démonstration locale reste utilisable sans photo."
            SafeLog.e(SafeLog.Event.ERROR, e)
        }
    }

    companion object {
        private val _initError = MutableStateFlow<String?>(null)

        /** Erreur d'initialisation du SDK, ou `null` si tout va bien. */
        val initError: StateFlow<String?> = _initError.asStateFlow()
    }
}
