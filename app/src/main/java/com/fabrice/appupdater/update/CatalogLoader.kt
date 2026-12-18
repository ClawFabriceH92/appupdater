package com.fabrice.appupdater.update

import android.content.Context
import com.fabrice.appupdater.AppEntry
import com.fabrice.appupdater.CatalogParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Charge le catalogue des apps depuis raw.githubusercontent.com.
 * Un seul appel HTTP (pas de quota de l'API GitHub), avec repli sur la
 * dernière copie enregistrée localement si le réseau échoue.
 */
object CatalogLoader {

    const val CATALOG_URL =
        "https://raw.githubusercontent.com/ClawFabriceH92/appupdater/main/catalog.json"

    data class Result(
        val apps: List<AppEntry>,
        val warning: String? = null,
        val generatedAt: String = "",
    )

    suspend fun load(context: Context): Result = withContext(Dispatchers.IO) {
        val cache = File(context.filesDir, "catalog-cache.json")
        val body = fetchWithRetry(CATALOG_URL)
        if (body != null) {
            val apps = CatalogParser.parse(body)
            if (apps.isNotEmpty()) {
                runCatching { cache.writeText(body) }
                return@withContext Result(apps, generatedAt = generatedAt(body))
            }
        }
        if (cache.exists()) {
            val cached = runCatching { CatalogParser.parse(cache.readText()) }.getOrDefault(emptyList())
            if (cached.isNotEmpty()) {
                return@withContext Result(
                    apps = cached,
                    warning = "Catalogue hors ligne : dernière liste enregistrée",
                    generatedAt = cachedGeneratedAt(cache),
                )
            }
        }
        Result(emptyList(), warning = "Impossible de charger le catalogue — vérifie la connexion")
    }

    private fun generatedAt(body: String): String =
        runCatching { org.json.JSONObject(body).optString("generatedAt") }.getOrDefault("")

    private fun cachedGeneratedAt(cache: File): String =
        runCatching { generatedAt(cache.readText()) }.getOrDefault("")

    /** 3 essais sur erreur réseau ou 5xx ; 404/403 restent définitifs. */
    private suspend fun fetchWithRetry(url: String): String? {
        repeat(MAX_ATTEMPTS) { attempt ->
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    setRequestProperty("User-Agent", "AppUpdater")
                    setRequestProperty("Accept", "application/json")
                }
                val code = conn.responseCode
                if (code in 200..299) {
                    return conn.inputStream.bufferedReader().use { it.readText() }
                }
                if (code !in 500..599) return null
            } catch (_: Exception) {
                // erreur réseau : on retente
            } finally {
                conn?.disconnect()
            }
            if (attempt < MAX_ATTEMPTS - 1) delay(1_000L * (attempt + 1))
        }
        return null
    }

    private const val MAX_ATTEMPTS = 3
}
