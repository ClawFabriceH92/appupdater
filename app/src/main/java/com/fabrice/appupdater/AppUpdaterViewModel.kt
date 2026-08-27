package com.fabrice.appupdater

import android.app.Application
import android.content.pm.PackageManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.fabrice.appupdater.update.AutoUpdater
import com.fabrice.appupdater.update.UpdateChecker
import com.fabrice.appupdater.update.UpdateCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class AppStatus { CHECKING, UP_TO_DATE, UPDATE_AVAILABLE, NOT_INSTALLED, DOWNLOADING, READY, ERROR }

data class AppUiState(
    val entry: AppEntry,
    val installedVersion: String? = null,   // null = non installée
    val latestVersion: String? = null,
    val apkUrl: String? = null,
    val status: AppStatus = AppStatus.CHECKING,
    val message: String = "",
)

class AppUpdaterViewModel(app: Application) : AndroidViewModel(app) {

    private val _apps = MutableStateFlow<List<AppUiState>>(AppCatalog.apps.map {
        AppUiState(entry = it)
    })
    val apps: StateFlow<List<AppUiState>> = _apps.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    private val _updating = MutableStateFlow(false)
    val updating: StateFlow<Boolean> = _updating.asStateFlow()

    private val _statusLine = MutableStateFlow("")
    val statusLine: StateFlow<String> = _statusLine.asStateFlow()

    init {
        UpdateCoordinator.addListener(object : UpdateCoordinator.Listener {
            override fun onQueueChanged() {
                refreshDownloadedState()
            }
        })
    }

    /** Version installée d'une app (ou null si absente). */
    private fun installedVersion(pkg: String): String? = try {
        getApplication<Application>().packageManager
            .getPackageInfo(pkg, 0).versionName
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** Vérifie toutes les apps : version installée + dernière version GitHub. */
    fun checkAll() {
        if (_checking.value) return
        _checking.value = true
        _statusLine.value = "Vérification…"
        viewModelScope.launch {
            val updated = _apps.value.map { state ->
                val installed = installedVersion(state.entry.packageName)
                val release = UpdateChecker.latestRelease(state.entry.repo)
                when {
                    release == null -> state.copy(
                        installedVersion = installed,
                        latestVersion = null,
                        status = AppStatus.ERROR,
                        message = "Release introuvable",
                    )
                    installed == null -> state.copy(
                        installedVersion = null,
                        latestVersion = release.version,
                        apkUrl = release.apkUrl,
                        status = AppStatus.NOT_INSTALLED,
                    )
                    UpdateChecker.compareVersions(release.version, installed) > 0 -> state.copy(
                        installedVersion = installed,
                        latestVersion = release.version,
                        apkUrl = release.apkUrl,
                        status = AppStatus.UPDATE_AVAILABLE,
                    )
                    else -> state.copy(
                        installedVersion = installed,
                        latestVersion = release.version,
                        apkUrl = release.apkUrl,
                        status = AppStatus.UP_TO_DATE,
                    )
                }
            }
            _apps.value = updated
            _checking.value = false
            val updates = updated.count { it.status == AppStatus.UPDATE_AVAILABLE || it.status == AppStatus.NOT_INSTALLED }
            _statusLine.value = if (updates == 0) "✅ Tout est à jour"
            else "$updates mise(s) à jour disponible(s) — « Tout mettre à jour »"
        }
    }

    /** Télécharge les APK des apps à mettre à jour (installation en cascade ensuite). */
    fun updateAll() {
        if (_updating.value) return
        if (!AutoUpdater.canRequestInstalls(getApplication())) {
            _statusLine.value = "Autorise d'abord l'installation d'apps inconnues (paramètres)."
            return
        }
        val targets = _apps.value.filter {
            it.status == AppStatus.UPDATE_AVAILABLE || it.status == AppStatus.NOT_INSTALLED
        }
        if (targets.isEmpty()) {
            _statusLine.value = "Rien à mettre à jour."
            return
        }
        _updating.value = true
        _statusLine.value = "Téléchargement de ${targets.size} mise(s) à jour…"
        viewModelScope.launch {
            val updated = _apps.value.map { state ->
                if (targets.any { it.entry.packageName == state.entry.packageName }) {
                    state.copy(status = AppStatus.DOWNLOADING)
                } else state
            }
            _apps.value = updated
            targets.forEach { state ->
                if (state.apkUrl != null) {
                    val id = AutoUpdater.download(
                        getApplication(), state.entry.label, state.apkUrl, state.latestVersion ?: "?",
                    )
                    UpdateCoordinator.registerDownload(id, state.entry.label)
                }
            }
            _statusLine.value = "Téléchargements lancés — installations dès réception."
        }
    }

    /** Rafraîchit l'état des apps dont l'APK est prêt (file d'installation). */
    private fun refreshDownloadedState() {
        val readyFiles = pendingFiles()
        if (readyFiles.isEmpty()) return
        val updated = _apps.value.map { state ->
            if (readyFiles.any { it.name.startsWith(state.entry.label.lowercase().replace(" ", "-")) }) {
                state.copy(status = AppStatus.READY, message = "APK prêt — installation…")
            } else state
        }
        _apps.value = updated
        _statusLine.value = "APK prêts — installation en cours…"
    }

    /** Fichiers APK téléchargés dans le dossier updates. */
    private fun pendingFiles(): List<File> {
        val dir = File(getApplication<Application>().getExternalFilesDir(null), "updates")
        return dir.listFiles { f -> f.name.endsWith(".apk") }?.toList() ?: emptyList()
    }

    /** Installe le prochain APK de la file (appelé au retour de l'installateur). */
    fun installNextFromQueue() {
        val app = getApplication<Application>()
        if (!AutoUpdater.canRequestInstalls(app)) {
            _statusLine.value = "Autorise l'installation d'apps inconnues pour continuer."
            return
        }
        val file = pendingFiles().firstOrNull()
        if (file != null) {
            AutoUpdater.install(app, file)
            // CRUCIAL : supprimer l'APK après le lancement de l'installation,
            // sinon onResume le retrouve et relance l'installation en boucle.
            file.delete()
            _statusLine.value = "Installation : ${file.name} — valide puis reviens pour la suite."
        } else {
            _updating.value = false
            _statusLine.value = "✅ Toutes les mises à jour installées (ou en attente de validation)."
            // Re-vérifier l'état
            checkAll()
        }
    }

    override fun onCleared() {
        super.onCleared()
        // listeners nettoyés par le GC de l'objet, rien de particulier
    }
}
