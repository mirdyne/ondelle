package fr.mirdyne.ondelle.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Service de premier plan de la session Ondelle (lot 11/18).
 *
 * Rôle unique : maintenir le processus au premier plan pendant une session
 * avec un appareil externe connecté en Bluetooth (type `connectedDevice`),
 * avec une notification visible et une action « Arrêter ».
 *
 * Ce service n'enregistre rien : ni audio, ni vidéo, ni photo, aucun fichier,
 * aucun wake lock. Il ne détient pas la session de l'appareil (c'est le rôle
 * de `DatGateway`) et n'importe aucune API du SDK de l'appareil.
 *
 * Déclaration attendue dans le manifest (lot 2, ne pas déclarer ici) :
 * ```xml
 * <service
 *     android:name=".service.SessionService"
 *     android:exported="false"
 *     android:foregroundServiceType="connectedDevice" />
 * ```
 * avec les permissions `FOREGROUND_SERVICE`,
 * `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `BLUETOOTH_CONNECT` (accordée avant
 * le démarrage, prérequis du type `connectedDevice` sur Android 14+) et
 * `POST_NOTIFICATIONS` pour que la notification soit visible.
 *
 * Démarrage uniquement sur geste explicite de l'utilisateur, app visible :
 * démarrer un service de premier plan depuis l'arrière-plan est interdit
 * depuis Android 12.
 */
class SessionService : Service() {

    /** Vrai une fois [startForeground] réussi ; rend les redémarrages idempotents. */
    private var isForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startInForeground()
            // ACTION_STOP (action de la notification), action inconnue ou
            // intent null (redémarrage système) : rien à reprendre, ce
            // service ne conserve aucun état de session. On s'arrête
            // proprement plutôt que d'afficher une session fantôme.
            else -> stopSession()
        }
        // Pas de START_STICKY : si le système tue le processus, la session
        // appareil est perdue de toute façon ; la reprise se fait par un
        // nouveau geste de l'utilisateur, jamais en silence.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isForeground = false
        super.onDestroy()
    }

    /**
     * Filet de sécurité Android 15+ : le type `connectedDevice` n'a pas de
     * plafond de durée, mais si un type plafonné était ajouté un jour, le
     * système appelle ceci et le service doit s'arrêter aussitôt.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSession()
    }

    private fun startInForeground() {
        if (isForeground) return
        createNotificationChannel()
        try {
            // Immédiatement, avant tout travail : startForegroundService()
            // impose startForeground() sous quelques secondes.
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
            isForeground = true
        } catch (e: SecurityException) {
            // Prérequis du type non rempli (ex. BLUETOOTH_CONNECT refusée sur
            // Android 14+) : ne pas rester en zombie, l'UI relèvera l'état
            // d'erreur de la session par ses propres canaux.
            stopSelf()
        } catch (e: IllegalStateException) {
            stopSelf()
        }
    }

    private fun stopSession() {
        if (isForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            isForeground = false
        }
        stopSelf()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Session Ondelle",
            // Basse importance : visible et honnête, sans son ni heads-up.
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Indique qu'une session Ondelle est en cours."
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java)
            ?.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val stopIntent = PendingIntent.getService(
            this,
            REQUEST_CODE_STOP,
            Intent(this, SessionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            // Icône système : aucune dépendance aux ressources de l'app,
            // à remplacer par l'icône de notification Ondelle si un lot
            // ressources en fournit une monochrome.
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Ondelle — session en cours")
            .setContentText("Session maintenue au premier plan. Aucun enregistrement.")
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Arrêter", stopIntent)

        // Un tap sur la notification rouvre l'app, sans référencer
        // directement la classe de l'Activity principale.
        packageManager.getLaunchIntentForPackage(packageName)?.let { launchIntent ->
            val contentIntent = PendingIntent.getActivity(
                this,
                REQUEST_CODE_OPEN,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.setContentIntent(contentIntent)
        }

        return builder.build()
    }

    companion object {
        const val ACTION_START = "fr.mirdyne.ondelle.service.action.START"
        const val ACTION_STOP = "fr.mirdyne.ondelle.service.action.STOP"

        private const val CHANNEL_ID = "ondelle_session"
        private const val NOTIFICATION_ID = 1001
        private const val REQUEST_CODE_OPEN = 1002
        private const val REQUEST_CODE_STOP = 1003

        /**
         * Démarre le service de premier plan. À appeler uniquement app
         * visible, sur geste explicite de l'utilisateur, permissions déjà
         * accordées. Idempotent si le service tourne déjà.
         *
         * @return `false` si le système refuse le démarrage (ex. appel
         * depuis l'arrière-plan) ; l'appelant doit alors afficher une
         * erreur lisible plutôt que prétendre que la session tourne.
         */
        @JvmStatic
        fun start(context: Context): Boolean {
            val intent = Intent(context, SessionService::class.java)
                .setAction(ACTION_START)
            return try {
                ContextCompat.startForegroundService(context.applicationContext, intent)
                true
            } catch (e: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException (Android 12+).
                false
            } catch (e: SecurityException) {
                false
            }
        }

        /**
         * Arrête le service et retire sa notification. Idempotent.
         *
         * @return `true` si un service en cours a été arrêté.
         */
        @JvmStatic
        fun stop(context: Context): Boolean {
            val intent = Intent(context, SessionService::class.java)
            return context.applicationContext.stopService(intent)
        }
    }
}
