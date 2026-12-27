package fr.mirdyne.ondelle.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Canal bêta : dernière release GitHub (owner/repo configurables via
 * BuildConfig). Lecture seule, aucun téléchargement ni installation :
 * l'utilisateur confirme toujours dans le navigateur / le store.
 */
class GitHubReleasesUpdateSource(
    private val owner: String,
    private val repo: String,
) : UpdateSource {
    override suspend fun latestRelease(): ReleaseInfo? {
        if (owner.isBlank() || repo.isBlank()) return null
        return withContext(Dispatchers.IO) {
            val conn = URL(
                "https://api.github.com/repos/$owner/$repo/releases/latest",
            ).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 8_000
                conn.readTimeout = 8_000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                if (conn.responseCode != 200) return@withContext null
                GitHubReleaseParser.parse(
                    conn.inputStream.bufferedReader().use { it.readText() },
                )
            } finally {
                conn.disconnect()
            }
        }
    }
}

/** Notification « mise à jour disponible » avec nouveautés, une fois par version. */
class UpdateNotifier(private val context: Context) {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)

    fun notifyIfNew(release: ReleaseInfo) {
        if (!UpdateLogic.shouldNotify(release, prefs.getString(KEY, null))) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Mises à jour", NotificationManager.IMPORTANCE_DEFAULT),
        )
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(release.url))
        val pending = PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notes = release.notes.lineSequence().firstOrNull { it.isNotBlank() }
            ?: "Nouvelle version disponible."
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Ondelle ${release.versionName} disponible")
            .setContentText(notes)
            .setStyle(NotificationCompat.BigTextStyle().bigText(release.notes.take(500)))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        try {
            manager.notify(NOTIFICATION_ID, notification)
            prefs.edit().putString(KEY, release.versionName).apply()
        } catch (_: SecurityException) {
            // Permission notifications refusée : l'info reste visible dans l'app.
        }
    }

    private companion object {
        const val CHANNEL = "updates"
        const val KEY = "last_notified_version"
        const val NOTIFICATION_ID = 42
    }
}
