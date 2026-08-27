package com.fabrice.appupdater.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Téléchargement direct (HttpURLConnection) et installation (FileProvider +
 * ACTION_VIEW) des APK.
 *
 * DownloadManager est VOLONTAIREMENT évité : il échoue sur les redirections
 * GitHub → CDN (objects.githubusercontent.com) et produit des fichiers corrompus
 * (« analyse du package » impossible). Le téléchargement direct suit les
 * redirections et vérifie l'en-tête ZIP de l'APK.
 */
object AutoUpdater {

    /** Télécharge l'APK (en suivant les redirections GitHub) et vérifie qu'il est valide. */
    suspend fun downloadToFile(url: String, dest: File): Boolean = withContext(Dispatchers.IO) {
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "AppUpdater")
            conn.setRequestProperty("Accept", "application/vnd.android.package-archive")
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.connect()
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return@withContext false
            }
            dest.parentFile?.mkdirs()
            val input = conn.inputStream
            try {
                dest.outputStream().use { out -> input.copyTo(out) }
            } finally {
                input.close()
                conn.disconnect()
            }
            // Vérifie que c'est bien un APK/ZIP (pas une page HTML d'erreur)
            val head = dest.readBytes().take(4)
            head.size == 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
        } catch (_: Exception) {
            dest.delete()
            false
        }
    }

    /** Lance l'installation d'un APK téléchargé. */
    fun install(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun canRequestInstalls(context: Context): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else true
}
