package com.fabrice.appupdater.update

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordonnateur global de l'état des téléchargements et des installations :
 * le receiver et l'UI partagent ce singleton sans couplage direct.
 */
object UpdateCoordinator {

    private val pendingInstalls = ArrayDeque<File>()
    private val downloadNames = ConcurrentHashMap<Long, String>()

    /** downloadId -> nom d'app attendu (pour affichage). */
    fun registerDownload(id: Long, appLabel: String) {
        downloadNames[id] = appLabel
    }

    fun labelFor(id: Long): String = downloadNames[id] ?: "?"

    fun onDownloaded(id: Long, file: File) {
        downloadNames.remove(id)
        synchronized(pendingInstalls) {
            if (!pendingInstalls.contains(file)) pendingInstalls.addLast(file)
        }
        listeners.forEach { it.onQueueChanged() }
    }

    fun onDownloadFailed(id: Long) {
        downloadNames.remove(id)
        listeners.forEach { it.onQueueChanged() }
    }

    fun hasPendingInstalls(): Boolean = synchronized(pendingInstalls) { pendingInstalls.isNotEmpty() }

    fun nextPendingInstall(): File? = synchronized(pendingInstalls) { pendingInstalls.removeFirstOrNull() }

    interface Listener {
        fun onQueueChanged()
    }

    private val listeners = mutableListOf<Listener>()

    fun addListener(l: Listener) {
        listeners.add(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    /** Réinitialise (test / nouvelle passe). */
    fun clear() {
        synchronized(pendingInstalls) { pendingInstalls.clear() }
    }
}
