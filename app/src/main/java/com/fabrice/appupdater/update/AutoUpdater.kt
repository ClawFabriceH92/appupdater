package com.fabrice.appupdater.update

import android.content.Context
import android.content.Intent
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
 * GitHub vers le CDN (objects.githubusercontent.com) et produit des fichiers
 * corrompus (« analyse du package » impossible). Le téléchargement direct suit
 * les redirections lui-même — `instanceFollowRedirects` ne les suit pas quand le
 * protocole change — puis vérifie l'en-tête ZIP de l'APK.
 */
object AutoUpdater {

    private const val MAX_REDIRECTS = 6

    /**
     * Télécharge l'APK dans [dest] et renvoie true s'il est complet et valide.
     * Écrit d'abord un `.part` : [dest] n'existe que si le fichier est bon, donc
     * jamais d'APK tronqué présenté à l'installateur.
     */
    suspend fun downloadToFile(
        url: String,
        dest: File,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
    ): Boolean = withContext(Dispatchers.IO) {
        val part = File(dest.parentFile, dest.name + ".part")
        var conn: HttpURLConnection? = null
        try {
            dest.parentFile?.mkdirs()
            part.delete()
            conn = openFollowingRedirects(url) ?: return@withContext false

            val announced = conn.contentLengthLong
            // Content-Length décrit le flux compressé : la comparaison finale
            // n'a de sens que si le serveur n'a rien compressé.
            val encoded = !conn.getHeaderField("Content-Encoding").isNullOrBlank()
            var downloaded = 0L
            conn.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        onProgress(downloaded, announced)
                    }
                    output.flush()
                }
            }

            val complete = downloaded > 0L && (encoded || announced <= 0L || downloaded == announced)
            if (!complete || !looksLikeApk(part)) {
                part.delete()
                return@withContext false
            }
            dest.delete()
            if (!part.renameTo(dest)) {
                part.delete()
                return@withContext false
            }
            true
        } catch (_: Exception) {
            part.delete()
            dest.delete()
            false
        } finally {
            conn?.disconnect()
        }
    }

    /** Suit les redirections à la main : GitHub change de domaine, parfois de protocole. */
    private fun openFollowingRedirects(url: String): HttpURLConnection? {
        var current = url
        repeat(MAX_REDIRECTS) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "AppUpdater")
                setRequestProperty("Accept", "*/*")
                // Pas de gzip : le Content-Length reste comparable aux octets écrits.
                setRequestProperty("Accept-Encoding", "identity")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) return null
                current = URL(URL(current), location).toString()
                return@repeat
            }
            if (code in 200..299) return conn
            conn.disconnect()
            return null
        }
        return null
    }

    /** En-tête ZIP « PK », lu sans charger l'APK entier en mémoire. */
    private fun looksLikeApk(file: File): Boolean = try {
        file.inputStream().use { input ->
            val head = ByteArray(4)
            var offset = 0
            while (offset < head.size) {
                val read = input.read(head, offset, head.size - offset)
                if (read <= 0) break
                offset += read
            }
            offset == head.size &&
                head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
                head[2] == 0x03.toByte() && head[3] == 0x04.toByte()
        }
    } catch (_: Exception) {
        false
    }

    /**
     * Intent d'installation d'un APK téléchargé. À lancer depuis une Activity
     * via un ActivityResultLauncher : sans FLAG_ACTIVITY_NEW_TASK, le retour de
     * l'installateur est notifié, ce qui permet d'enchaîner proprement.
     */
    fun installIntent(context: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun canRequestInstalls(context: Context): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else true
}
