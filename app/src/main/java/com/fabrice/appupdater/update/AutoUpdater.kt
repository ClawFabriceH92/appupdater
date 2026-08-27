package com.fabrice.appupdater.update

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * Téléchargement (DownloadManager) et installation (FileProvider + ACTION_VIEW)
 * des APK.
 */
object AutoUpdater {

    /** Télécharge l'APK dans files/updates/<appKey>-v<version>.apk. Retourne le download id. */
    fun download(context: Context, appKey: String, url: String, version: String): Long {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val safeKey = appKey.replace(" ", "-").lowercase()
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle("AppUpdater — $appKey v$version")
            .setDescription("Téléchargement de la mise à jour…")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(context, "updates", "$safeKey-v$version.apk")
        return dm.enqueue(request)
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
