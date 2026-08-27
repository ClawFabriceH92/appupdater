package com.fabrice.appupdater.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Interroge l'API GitHub pour trouver la dernière version publiée d'un repo et
 * son APK. Repos publics requis (téléchargement sans token).
 *
 * Attention au piège des releases « roulantes » : la plupart des repos publient
 * une release retaguée `latest` à chaque push sur main. `tag_name` vaut alors
 * littéralement "latest" et ne contient aucun numéro de version — d'où la
 * résolution en cascade [tag → nom des assets → titre → notes] ci-dessous.
 */
object UpdateChecker {

    data class ReleaseInfo(
        val version: String,   // sans le "v" initial (ex: "1.5.2")
        val apkUrl: String,
    )

    sealed interface Result {
        data class Found(val release: ReleaseInfo) : Result
        /** Aucune release exploitable (pas d'APK, ou aucun numéro de version trouvable). */
        data object NoRelease : Result
        /** Quota de l'API GitHub épuisé (60 requêtes/h sans token). */
        data object RateLimited : Result
        data object NetworkError : Result
    }

    /** "1.2.3", "v1.2.3", "app-v1.12.apk" → 1.12. Deux segments minimum. */
    private val LOOSE_VERSION = Regex("""(?<![\d.])(\d+(?:\.\d+)+)""")

    /** Pour du texte libre (titre, notes) : exige le "v" pour éviter « Android 14.0 ». */
    private val TAGGED_VERSION = Regex("""[vV](\d+(?:\.\d+)+)""")

    /** Dernière version publiée avec un APK, ou la raison de l'échec. */
    suspend fun latestRelease(repo: String): Result = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("https://api.github.com/repos/$repo/releases?per_page=20")
                .openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "AppUpdater")
            }
            when (val code = conn.responseCode) {
                in 200..299 -> {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    pickRelease(body)?.let { Result.Found(it) } ?: Result.NoRelease
                }
                403, 429 -> {
                    // 403 + quota à zéro = rate limit ; 403 sans quota = repo inaccessible.
                    if (conn.getHeaderField("X-RateLimit-Remaining") == "0") Result.RateLimited
                    else Result.NoRelease
                }
                404 -> Result.NoRelease
                else -> if (code >= 500) Result.NetworkError else Result.NoRelease
            }
        } catch (_: Exception) {
            Result.NetworkError
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Choisit la release la plus récente exploitable dans la réponse de
     * `GET /repos/{repo}/releases` (tableau JSON). Les brouillons sont ignorés,
     * les préversions ne servent que de repli.
     */
    fun pickRelease(releasesJson: String): ReleaseInfo? {
        val releases = try {
            JSONArray(releasesJson)
        } catch (_: Exception) {
            return null
        }
        var best: ReleaseInfo? = null
        var bestPrerelease: ReleaseInfo? = null
        for (i in 0 until releases.length()) {
            val release = releases.optJSONObject(i) ?: continue
            if (release.optBoolean("draft")) continue
            val info = releaseInfo(release) ?: continue
            if (release.optBoolean("prerelease")) {
                if (bestPrerelease == null ||
                    compareVersions(info.version, bestPrerelease.version) > 0
                ) bestPrerelease = info
            } else {
                if (best == null || compareVersions(info.version, best.version) > 0) best = info
            }
        }
        return best ?: bestPrerelease
    }

    /** Version + URL de l'APK d'une release, ou null si elle n'est pas exploitable. */
    private fun releaseInfo(release: JSONObject): ReleaseInfo? {
        val assets = release.optJSONArray("assets") ?: return null
        val apks = mutableListOf<Pair<String, String>>()   // nom → URL
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            val url = asset.optString("browser_download_url", "")
            if (name.endsWith(".apk", ignoreCase = true) &&
                !name.contains("debug", ignoreCase = true) &&
                url.isNotEmpty()
            ) apks += name to url
        }
        if (apks.isEmpty()) return null

        val version = extractVersion(release.optString("tag_name"), LOOSE_VERSION)
            ?: apks.firstNotNullOfOrNull { extractVersion(it.first, LOOSE_VERSION) }
            ?: extractVersion(release.optString("name"), TAGGED_VERSION)
            ?: extractVersion(release.optString("body"), TAGGED_VERSION)
            ?: return null

        // Un repo peut publier « app-v1.2.3.apk » ET « app-latest.apk » : on
        // préfère celui qui porte le numéro de version.
        val apk = apks.firstOrNull { it.first.contains(version) } ?: apks.first()
        return ReleaseInfo(version, apk.second)
    }

    private fun extractVersion(text: String?, regex: Regex): String? =
        text?.takeIf { it.isNotBlank() }?.let { regex.find(it)?.groupValues?.get(1) }

    /**
     * 1 si a > b, -1 si a < b, 0 si égal. Comparaison segment par segment ;
     * les suffixes sont ignorés ("1.2.3-beta" == "1.2.3").
     */
    fun compareVersions(a: String, b: String): Int {
        val pa = segments(a)
        val pb = segments(b)
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va > vb) return 1
            if (va < vb) return -1
        }
        return 0
    }

    private fun segments(version: String): List<Int> =
        version.trim().removePrefix("v").removePrefix("V")
            .split(".")
            .map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
}
