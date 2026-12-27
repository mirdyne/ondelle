package fr.mirdyne.ondelle.core

import android.content.Context
import android.content.SharedPreferences

/**
 * Persistance locale des consentements, séparés par usage.
 *
 * Contrat (CONTRACT.md) : [load] / [save], défaut tout `false`.
 * Aucun consentement n'est jamais présumé : une clé absente, un premier
 * lancement ou des préférences effacées donnent [ConsentState] tout à
 * `false`. L'appelant doit donc obtenir un accord explicite de
 * l'utilisateur avant tout usage caméra / micro / cloud.
 *
 * Le constructeur principal prend un [SharedPreferences] (interface) afin
 * d'être testable en JVM pur avec un faux ; le constructeur secondaire
 * [Context] est celui utilisé par l'application.
 */
class ConsentStore(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    /** Lit l'état courant ; chaque consentement absent vaut `false`. */
    fun load(): ConsentState = ConsentState(
        camera = prefs.getBoolean(KEY_CAMERA, false),
        microphone = prefs.getBoolean(KEY_MICROPHONE, false),
        cloud = prefs.getBoolean(KEY_CLOUD, false),
    )

    /**
     * Écrit l'état complet (les trois consentements, jamais un seul en
     * laissant d'anciens traîner). Écriture synchrone ([SharedPreferences.Editor.commit])
     * pour qu'une révocation soit durable avant tout nouvel usage.
     *
     * @return `true` si l'écriture a réussi.
     */
    fun save(state: ConsentState): Boolean = prefs.edit()
        .putBoolean(KEY_CAMERA, state.camera)
        .putBoolean(KEY_MICROPHONE, state.microphone)
        .putBoolean(KEY_CLOUD, state.cloud)
        .commit()

    /** Révoque tout : retour à l'état par défaut, tout `false`. */
    fun clear(): Boolean = save(ConsentState())

    companion object {
        const val PREFS_NAME: String = "ondelle_consent"
        const val KEY_CAMERA: String = "consent_camera"
        const val KEY_MICROPHONE: String = "consent_microphone"
        const val KEY_CLOUD: String = "consent_cloud"
    }
}
