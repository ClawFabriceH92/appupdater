package com.fabrice.appupdater.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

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
    private const val MAX_ATTEMPTS = 3

    /**
     * Télécharge l'APK dans [dest] et renvoie true s'il est complet et valide.
     * Écrit d'abord un `.part` : [dest] n'existe que si le fichier est bon, donc
     * jamais d'APK tronqué présenté à l'installateur.
     * 3 tentatives sur 5xx / erreur réseau (le CDN GitHub renvoie des 502/503/504
     * passagers) ; un 404 reste définitif.
     */
    suspend fun downloadToFile(
        url: String,
        dest: File,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
    ): Boolean = withContext(Dispatchers.IO) {
        val part = File(dest.parentFile, dest.name + ".part")
        try {
            dest.parentFile?.mkdirs()
            for (attempt in 1..MAX_ATTEMPTS) {
                part.delete()
                val res = tryDownloadOnce(url, part, onProgress)
                if (res.code == 200 && res.ok) {
                    dest.delete()
                    if (part.renameTo(dest)) return@withContext true
                    part.delete()
                    return@withContext false
                }
                part.delete()
                if (!res.retryable || attempt == MAX_ATTEMPTS) return@withContext false
                delay(1_000L * attempt)
            }
            false
        } catch (_: Exception) {
            part.delete()
            dest.delete()
            false
        }
    }

    private data class DownloadResult(val code: Int, val ok: Boolean, val retryable: Boolean)

    /** Un essai : 200 + fichier complet + en-tête ZIP, sinon le code et si on peut retenter. */
    private fun tryDownloadOnce(
        url: String,
        part: File,
        onProgress: (Long, Long) -> Unit,
    ): DownloadResult {
        var conn: HttpURLConnection? = null
        return try {
            val opened = openFollowingRedirects(url)
            conn = opened.first
            if (conn == null) {
                val code = opened.second
                return DownloadResult(code, false, retryable = code == -1 || code >= 500)
            }
            val announced = conn.contentLengthLong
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
            DownloadResult(200, complete && looksLikeApk(part), retryable = !complete)
        } catch (_: Exception) {
            DownloadResult(-1, false, retryable = true)
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Suit les redirections à la main : GitHub change de domaine, parfois de
     * protocole. Renvoie (connexion, 200) ou (null, code), -1 pour erreur réseau.
     */
    private fun openFollowingRedirects(url: String): Pair<HttpURLConnection?, Int> {
        var current = url
        repeat(MAX_REDIRECTS) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(current).openConnection() as HttpURLConnection).apply {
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
                    if (location.isNullOrBlank()) return null to 404
                    current = URL(URL(current), location).toString()
                    return@repeat
                }
                if (code in 200..299) return conn to 200
                conn.disconnect()
                return null to code
            } catch (_: Exception) {
                conn?.disconnect()
                return null to -1
            }
        }
        return null to 404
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
     * Contrôle l'APK téléchargé avant de lancer l'installateur : bon paquet,
     * empreinte conforme au catalogue. Renvoie null si tout est bon.
     */
    fun validateApk(
        context: Context,
        file: File,
        expectedPackage: String,
        expectedSha256: String,
    ): String? {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val info = pm.getPackageArchiveInfo(file.absolutePath, flags)
            ?: return "APK illisible"
        if (info.packageName != expectedPackage) {
            return "APK inattendu (${info.packageName})"
        }
        // Une version déjà installée avec une autre clé fera échouer l'installateur
        // sur un message obscur (« package en conflit ») : on prévient avant.
        val apkCert = signingCertSha(info)
        val installedCert = try {
            @Suppress("DEPRECATION")
            signingCertSha(pm.getPackageInfo(expectedPackage, flags))
        } catch (_: Exception) {
            null   // pas encore installée
        }
        if (apkCert != null && installedCert != null && apkCert != installedCert) {
            return "Signature différente de la version installée : désinstalle-la puis réinstalle-la"
        }
        if (expectedSha256.isNotBlank() && !sha256(file).equals(expectedSha256, ignoreCase = true)) {
            return "Empreinte différente du catalogue"
        }
        return null
    }

    private fun signingCertSha(info: PackageInfo): String? {
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        }
        val sig = sigs?.firstOrNull() ?: return null
        return MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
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
