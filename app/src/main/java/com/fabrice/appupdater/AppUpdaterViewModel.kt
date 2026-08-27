package com.fabrice.appupdater

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.fabrice.appupdater.update.AutoUpdater
import com.fabrice.appupdater.update.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class AppStatus { CHECKING, UP_TO_DATE, UPDATE_AVAILABLE, NOT_INSTALLED, DOWNLOADING, READY, INSTALLING, ERROR }

data class AppUiState(
    val entry: AppEntry,
    val installedVersion: String? = null,   // null = non installée
    val latestVersion: String? = null,
    val apkUrl: String? = null,
    val status: AppStatus = AppStatus.CHECKING,
    val message: String = "",
)

/** Un APK téléchargé, en attente de passage devant l'installateur système. */
data class PendingInstall(
    val packageName: String,
    val label: String,
    val version: String?,
    val file: File,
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

    /**
     * APK que l'UI doit présenter à l'installateur. L'Activity le consomme via
     * [onInstallerLaunched] : une demande n'est donc jamais rejouée si la
     * composition est recréée pendant l'installation.
     */
    private val _installRequest = MutableStateFlow<PendingInstall?>(null)
    val installRequest: StateFlow<PendingInstall?> = _installRequest.asStateFlow()

    private val queue = ArrayDeque<PendingInstall>()
    private var current: PendingInstall? = null
    private var installedCount = 0
    private var skippedCount = 0

    private fun updatesDir(): File =
        File(getApplication<Application>().getExternalFilesDir(null), "updates").apply { mkdirs() }

    /** Version installée d'une app (ou null si absente). */
    private fun installedVersion(pkg: String): String? = try {
        getApplication<Application>().packageManager.getPackageInfo(pkg, 0).versionName
    } catch (_: Exception) {
        null
    }

    private fun setState(pkg: String, transform: (AppUiState) -> AppUiState) {
        _apps.update { list -> list.map { if (it.entry.packageName == pkg) transform(it) else it } }
    }

    // ---------------------------------------------------------------- check

    /** Vérifie toutes les apps : version installée + dernière version GitHub. */
    fun checkAll() {
        if (_checking.value || _updating.value) return
        _checking.value = true
        _statusLine.value = "Vérification…"
        _apps.update { list -> list.map { it.copy(status = AppStatus.CHECKING, message = "") } }
        viewModelScope.launch {
            try {
                coroutineScope {
                    _apps.value.map { state ->
                        async(Dispatchers.IO) {
                            val installed = installedVersion(state.entry.packageName)
                            val result = UpdateChecker.latestRelease(state.entry.repo)
                            setState(state.entry.packageName) { resolve(it, installed, result) }
                        }
                    }.awaitAll()
                }
                val list = _apps.value
                val pending = list.count {
                    it.status == AppStatus.UPDATE_AVAILABLE || it.status == AppStatus.NOT_INSTALLED
                }
                val failed = list.count { it.status == AppStatus.ERROR }
                _statusLine.value = when {
                    pending > 0 -> "$pending mise(s) à jour disponible(s) — « Tout mettre à jour »"
                    failed > 0 -> "À jour, mais $failed app(s) non vérifiée(s)."
                    else -> "✅ Tout est à jour"
                }
            } catch (e: Exception) {
                _statusLine.value = "Vérification interrompue : ${e.message ?: "erreur inconnue"}"
            } finally {
                _checking.value = false
            }
        }
    }

    private fun resolve(
        state: AppUiState,
        installed: String?,
        result: UpdateChecker.Result,
    ): AppUiState = when (result) {
        is UpdateChecker.Result.Found -> {
            val release = result.release
            val base = state.copy(
                installedVersion = installed,
                latestVersion = release.version,
                apkUrl = release.apkUrl,
                message = "",
            )
            when {
                installed == null -> base.copy(status = AppStatus.NOT_INSTALLED)
                UpdateChecker.compareVersions(release.version, installed) > 0 ->
                    base.copy(status = AppStatus.UPDATE_AVAILABLE)
                else -> base.copy(status = AppStatus.UP_TO_DATE)
            }
        }

        UpdateChecker.Result.NoRelease -> state.copy(
            installedVersion = installed,
            latestVersion = null,
            apkUrl = null,
            status = AppStatus.ERROR,
            message = "Aucune release avec APK",
        )

        UpdateChecker.Result.RateLimited -> state.copy(
            installedVersion = installed,
            status = AppStatus.ERROR,
            message = "Quota GitHub atteint — réessaie dans une heure",
        )

        UpdateChecker.Result.NetworkError -> state.copy(
            installedVersion = installed,
            status = AppStatus.ERROR,
            message = "Réseau indisponible",
        )
    }

    // ------------------------------------------------------------- download

    /** Télécharge les APK (téléchargement direct, vérifié) puis installe en cascade. */
    fun updateAll() {
        if (_updating.value || _checking.value) return
        if (!AutoUpdater.canRequestInstalls(getApplication())) {
            _statusLine.value = "Autorise d'abord l'installation d'apps inconnues (paramètres)."
            return
        }
        val targets = _apps.value.filter {
            (it.status == AppStatus.UPDATE_AVAILABLE || it.status == AppStatus.NOT_INSTALLED) &&
                it.apkUrl != null
        }
        if (targets.isEmpty()) {
            _statusLine.value = "Rien à mettre à jour."
            return
        }
        _updating.value = true
        queue.clear()
        current = null
        installedCount = 0
        skippedCount = 0

        viewModelScope.launch {
            try {
                val dir = updatesDir()
                // Ménage : APK laissés par une session précédente.
                dir.listFiles()?.forEach { it.delete() }

                val total = targets.size
                var done = 0
                _statusLine.value = "Téléchargement 0/$total…"
                targets.forEach { state ->
                    val url = state.apkUrl ?: return@forEach
                    setState(state.entry.packageName) {
                        it.copy(status = AppStatus.DOWNLOADING, message = "")
                    }
                    val dest = File(dir, "${safeName(state.entry.label)}-v${state.latestVersion ?: "0"}.apk")
                    var lastPercent = -1
                    val position = done + 1
                    val ok = AutoUpdater.downloadToFile(url, dest) { downloaded, size ->
                        if (size > 0) {
                            val percent = (downloaded * 100 / size).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                _statusLine.value =
                                    "Téléchargement $position/$total — ${state.entry.label} $percent %"
                            }
                        }
                    }
                    if (ok) {
                        queue.addLast(
                            PendingInstall(
                                packageName = state.entry.packageName,
                                label = state.entry.label,
                                version = state.latestVersion,
                                file = dest,
                            )
                        )
                        setState(state.entry.packageName) {
                            it.copy(status = AppStatus.READY, message = "APK prêt")
                        }
                    } else {
                        setState(state.entry.packageName) {
                            it.copy(status = AppStatus.ERROR, message = "Téléchargement échoué")
                        }
                    }
                    done++
                    _statusLine.value = "Téléchargement $done/$total…"
                }

                if (queue.isEmpty()) {
                    finishBatch("❌ Aucun APK téléchargé — vérifie la connexion et réessaie.")
                    return@launch
                }
                _statusLine.value = "${queue.size} APK prêt(s) — installation…"
                installNext()
            } catch (e: Exception) {
                finishBatch("Téléchargement interrompu : ${e.message ?: "erreur inconnue"}")
            }
        }
    }

    private fun safeName(label: String): String =
        label.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "app" }

    // -------------------------------------------------------------- install

    /** Passe l'APK suivant à l'installateur système, ou clôt la campagne. */
    private fun installNext() {
        if (!AutoUpdater.canRequestInstalls(getApplication())) {
            finishBatch("Autorise l'installation d'apps inconnues pour continuer.")
            return
        }
        val next = queue.removeFirstOrNull()
        if (next == null) {
            finishBatch(null)
            return
        }
        current = next
        setState(next.packageName) { it.copy(status = AppStatus.INSTALLING, message = "À valider…") }
        _statusLine.value = "Installation de ${next.label} — valide dans la fenêtre Android."
        _installRequest.value = next
    }

    /** L'Activity a lancé l'installateur : la demande est consommée. */
    fun onInstallerLaunched() {
        _installRequest.value = null
    }

    /** L'installateur système s'est refermé (validé, refusé ou annulé). */
    fun onInstallerClosed() {
        val finished = current ?: return
        current = null
        viewModelScope.launch {
            // Le système finit d'écrire le paquet après la fermeture de la
            // fenêtre : on lui laisse un court délai avant de conclure.
            var installed = installedVersion(finished.packageName)
            var waited = 0L
            while (waited < INSTALL_CONFIRM_TIMEOUT_MS && !isUpToDate(installed, finished.version)) {
                delay(INSTALL_POLL_MS)
                waited += INSTALL_POLL_MS
                installed = installedVersion(finished.packageName)
            }
            // Suppression APRÈS le passage devant l'installateur — jamais avant,
            // sinon le paquet disparaît pendant qu'Android le lit.
            finished.file.delete()

            if (isUpToDate(installed, finished.version)) {
                installedCount++
                setState(finished.packageName) {
                    it.copy(
                        installedVersion = installed,
                        status = AppStatus.UP_TO_DATE,
                        message = "Installée ✓",
                    )
                }
            } else {
                skippedCount++
                setState(finished.packageName) {
                    it.copy(
                        installedVersion = installed,
                        status = if (installed == null) AppStatus.NOT_INSTALLED else AppStatus.UPDATE_AVAILABLE,
                        message = "Installation non confirmée",
                    )
                }
            }
            installNext()
        }
    }

    /** L'installateur n'a pas pu être ouvert. */
    fun onInstallerFailed(reason: String) {
        val failed = current
        current = null
        if (failed != null) {
            failed.file.delete()
            skippedCount++
            setState(failed.packageName) {
                it.copy(status = AppStatus.ERROR, message = "Installation impossible : $reason")
            }
        }
        installNext()
    }

    private fun isUpToDate(installed: String?, target: String?): Boolean =
        installed != null && (target == null || UpdateChecker.compareVersions(installed, target) >= 0)

    private fun finishBatch(error: String?) {
        current = null
        queue.clear()
        _installRequest.value = null
        _updating.value = false
        updatesDir().listFiles()?.forEach { it.delete() }
        _statusLine.value = error ?: buildString {
            append(if (installedCount > 0) "✅ $installedCount app(s) installée(s)" else "Aucune app installée")
            if (skippedCount > 0) append(" — $skippedCount non confirmée(s)")
        }
    }

    private companion object {
        const val INSTALL_CONFIRM_TIMEOUT_MS = 2_000L
        const val INSTALL_POLL_MS = 250L
    }
}
