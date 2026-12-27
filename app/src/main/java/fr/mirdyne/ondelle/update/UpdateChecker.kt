package fr.mirdyne.ondelle.update

/** Informations d'une version publiée (nouvelle fonction = nouvelle version). */
data class ReleaseInfo(
    val versionName: String,
    val notes: String,
    val url: String,
)

sealed interface UpdateStatus {
    data object Idle : UpdateStatus
    data object Checking : UpdateStatus
    data object UpToDate : UpdateStatus
    data class Available(val release: ReleaseInfo) : UpdateStatus
    data class Failed(val message: String) : UpdateStatus
}

/**
 * Source de mises à jour abstraite.
 * Implémentations prévues : Play In-App Updates (production Play Store)
 * et GitHub Releases (canal bêta, [GitHubReleasesUpdateSource]).
 * Aucune implémentation ne doit installer sans confirmation utilisateur.
 */
interface UpdateSource {
    /** Dernière version publiée, ou null si aucune / canal non configuré. */
    suspend fun latestRelease(): ReleaseInfo?
}

/** Comparaison sémantique simple "1.2.3" (préfixe v toléré). */
object VersionCompare {
    fun parse(version: String): List<Int> =
        version.trim().removePrefix("v").removePrefix("V")
            .substringBefore('-').split('.')
            .map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }

    fun isNewer(candidate: String, current: String): Boolean {
        val a = parse(candidate); val b = parse(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}

object UpdateLogic {
    fun statusFor(currentVersion: String, latest: ReleaseInfo?): UpdateStatus =
        when {
            latest == null -> UpdateStatus.UpToDate
            VersionCompare.isNewer(latest.versionName, currentVersion) ->
                UpdateStatus.Available(latest)
            else -> UpdateStatus.UpToDate
        }

    /** Notifier une seule fois par version publiée. */
    fun shouldNotify(release: ReleaseInfo, lastNotifiedVersion: String?): Boolean =
        release.versionName != lastNotifiedVersion
}

/** Analyse minimale (sans dépendance JSON) d'une release GitHub. */
object GitHubReleaseParser {
    fun parse(json: String): ReleaseInfo? {
        val tag = field(json, "tag_name") ?: return null
        val url = field(json, "html_url") ?: return null
        val notes = field(json, "body")?.take(2_000).orEmpty()
        return ReleaseInfo(
            versionName = tag.removePrefix("v").removePrefix("V"),
            notes = notes,
            url = url,
        )
    }

    private fun field(json: String, name: String): String? {
        val match = Regex(
            "\"" + Regex.escape(name) + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"",
        ).find(json) ?: return null
        return unescape(match.groupValues[1]).takeIf { it.isNotBlank() }
    }

    private fun unescape(s: String): String = buildString {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'n' -> append('\n'); 'r' -> append('\r'); 't' -> append('\t')
                    '"', '\\', '/' -> append(n)
                    'u' -> {
                        val hex = s.substring(i + 2, minOf(i + 6, s.length))
                        hex.toIntOrNull(16)?.let { append(it.toChar()) }
                        i += 4
                    }
                    else -> append(n)
                }
                i += 2
            } else { append(c); i++ }
        }
    }
}
