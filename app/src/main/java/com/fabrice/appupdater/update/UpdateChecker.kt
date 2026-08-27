package com.fabrice.appupdater.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Interroge l'API GitHub pour trouver la dernière release d'un repo et son APK.
 * Repos publics requis (téléchargement sans token).
 */
object UpdateChecker {

    data class ReleaseInfo(
        val version: String,   // sans le "v" initial (ex: "1.5.2")
        val apkUrl: String,
    )

    /** Dernière release publiée avec asset .apk, ou null si aucune / erreur. */
    suspend fun latestRelease(repo: String): ReleaseInfo? = withContext(Dispatchers.IO) {
        try {
            val conn = URL("https://api.github.com/repos/$repo/releases/latest")
                .openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "AppUpdater")
            if (conn.responseCode != 200) return@withContext null
            val body = conn.inputStream.bufferedReader().readText()
            val json = JSONObject(body)
            if (json.optBoolean("draft")) return@withContext null
            val tag = json.optString("tag_name", "").removePrefix("v")
            if (tag.isBlank()) return@withContext null
            val assets = json.optJSONArray("assets") ?: org.json.JSONArray()
            var apkUrl: String? = null
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                if (asset.optString("name", "").endsWith(".apk") &&
                    !asset.optString("name", "").contains("debug")
                ) {
                    apkUrl = asset.optString("browser_download_url")
                    break
                }
            }
            if (apkUrl == null) return@withContext null
            ReleaseInfo(tag, apkUrl)
        } catch (_: Exception) {
            null
        }
    }

    /** 1 si a > b, -1 si a < b, 0 si égal. Comparaison segment par segment. */
    fun compareVersions(a: String, b: String): Int {
        val pa = a.split(".").map { it.toIntOrNull() ?: 0 }
        val pb = b.split(".").map { it.toIntOrNull() ?: 0 }
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va > vb) return 1
            if (va < vb) return -1
        }
        return 0
    }
}
