package com.fabrice.appupdater.update

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File

/**
 * Reçoit la fin des téléchargements DownloadManager et ajoute l'APK à la file
 * d'installation (coordonnateur global).
 */
class UpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (id == -1L) return
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val query = DownloadManager.Query().setFilterById(id)
        dm.query(query).use { cursor ->
            if (cursor != null && cursor.moveToFirst()) {
                val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                if (status == DownloadManager.STATUS_SUCCESSFUL) {
                    val uri = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
                    val file = File(android.net.Uri.parse(uri).path.orEmpty())
                    if (file.exists()) {
                        UpdateCoordinator.onDownloaded(id, file)
                    }
                } else if (status == DownloadManager.STATUS_FAILED) {
                    UpdateCoordinator.onDownloadFailed(id)
                }
            }
        }
    }
}
