package com.fabrice.appupdater

import org.json.JSONObject

/** Une app Android publiée en release GitHub, telle que décrite par catalog.json. */
data class AppEntry(
    val packageName: String,
    val repo: String,
    val label: String,
    val version: String,
    val apkUrl: String,
    val sizeBytes: Long,
    val sha256: String,
)

/**
 * Lit le catalogue JSON généré par tools/gen_catalog.py
 * (liste de toutes les apps publiées en release GitHub).
 */
object CatalogParser {

    fun parse(json: String): List<AppEntry> = try {
        val apps = JSONObject(json).optJSONArray("apps") ?: return emptyList()
        buildList {
            for (i in 0 until apps.length()) {
                val o = apps.optJSONObject(i) ?: continue
                val pkg = o.optString("packageName")
                val url = o.optString("apkUrl")
                val label = o.optString("label")
                val version = o.optString("version")
                if (pkg.isBlank() || url.isBlank() || label.isBlank() || version.isBlank()) continue
                add(
                    AppEntry(
                        packageName = pkg,
                        repo = o.optString("repo"),
                        label = label,
                        version = version.removePrefix("v"),
                        apkUrl = url,
                        sizeBytes = o.optLong("sizeBytes", 0L),
                        sha256 = o.optString("sha256"),
                    )
                )
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    /** Clé stable d'une entrée : le package (unique par app installée). */
    fun keyOf(entry: AppEntry): String = entry.packageName
}
