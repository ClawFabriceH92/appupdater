package com.fabrice.appupdater

import android.app.Application
import android.content.pm.PackageManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.fabrice.appupdater.update.AutoUpdater
import com.fabrice.appupdater.update.UpdateChecker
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

    private val _apps = MutableStateFlow<List<AppUiState>>(AppCatalog.apps.map { AppUiState(entry = it) })
    val apps: StateFlow<List<AppUiState>> = _apps.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    private val _updating = MutableStateFlow(false)
    val updating: StateFlow<Boolean> = _updating.asStateFlow()

    private val _statusLine = MutableStateFlow("")
    val statusLine: StateFlow<String> = _statusLine.asStateFlow()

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

    /** Télécharge les APK (téléchargement direct, vérifié) puis installe en cascade. */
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
        val dir = File(getApplication<Application>().getExternalFilesDir(null), "updates")
        dir.mkdirs()

        viewModelScope.launch {
            var done = 0
            val total = targets.size
            val results = mutableMapOf<String, Boolean>()
            _statusLine.value = "Téléchargement 0/$total…"
            targets.forEach { state ->
                _apps.value = _apps.value.map {
                    if (it.entry.packageName == state.entry.packageName) it.copy(status = AppStatus.DOWNLOADING) else it
                }
                val safeKey = state.entry.label.lowercase().replace(" ", "-")
                val dest = File(dir, "$safeKey-v${state.latestVersion ?: "?"}.apk")
                val ok = state.apkUrl != null && AutoUpdater.downloadToFile(state.apkUrl, dest)
                results[state.entry.packageName] = ok
                done++
                _statusLine.value = "Téléchargement $done/$total…"
            }
            // Mise à jour des statuts après téléchargements
            _apps.value = _apps.value.map { state ->
                when (results[state.entry.packageName]) {
                    true -> state.copy(status = AppStatus.READY, message = "APK prêt")
                    false -> state.copy(status = AppStatus.ERROR, message = "Téléchargement échoué")
                    else -> state
                }
            }
            val okCount = results.values.count { it }
            if (okCount == 0) {
                _updating.value = false
                _statusLine.value = "❌ Aucun APK téléchargé — vérifie la connexion et réessaie."
                return@launch
            }
            _statusLine.value = "$okCount APK prêts — installation…"
            installNextFromQueue()
        }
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
            _updating.value = false
            _statusLine.value = "Autorise l'installation d'apps inconnues pour continuer."
            return
        }
        val file = pendingFiles().firstOrNull()
        if (file != null) {
            AutoUpdater.install(app, file)
            // Supprimer après le lancement : sinon onResume relance en boucle.
            file.delete()
            _statusLine.value = "Installation : ${file.name} — valide puis reviens pour la suite."
        } else {
            _updating.value = false
            _statusLine.value = "✅ Toutes les mises à jour installées (ou en attente de validation)."
            checkAll()
        }
    }
}
