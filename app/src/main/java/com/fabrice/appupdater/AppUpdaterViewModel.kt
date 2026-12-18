package com.fabrice.appupdater

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.fabrice.appupdater.update.AutoUpdater
import com.fabrice.appupdater.update.CatalogLoader
import com.fabrice.appupdater.update.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class AppStatus { CHECKING, UP_TO_DATE, UPDATE_AVAILABLE, NOT_INSTALLED, DOWNLOADING, READY, INSTALLING, ERROR }

data class AppUiState(
    val entry: AppEntry,
    val installedVersion: String? = null,   // null = non installée
    val latestVersion: String? = null,
    val apkUrl: String? = null,
    val status: AppStatus = AppStatus.CHECKING,
    val message: String = "",
    val progress: Int = -1,                 // 0..100 pendant le téléchargement, -1 sinon
)

/** Un APK téléchargé, en attente de passage devant l'installateur système. */
data class PendingInstall(
    val packageName: String,
    val label: String,
    val version: String?,
    val file: File,
)

class AppUpdaterViewModel(app: Application) : AndroidViewModel(app) {

    private val _apps = MutableStateFlow<List<AppUiState>>(emptyList())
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
    private val targetQueue = ArrayDeque<AppUiState>()
    private var current: PendingInstall? = null
    private var totalTargets = 0
    private var completedTargets = 0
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

    private fun isActionable(status: AppStatus): Boolean =
        status == AppStatus.UPDATE_AVAILABLE || status == AppStatus.NOT_INSTALLED || status == AppStatus.ERROR

    // ---------------------------------------------------------------- check

    /** Charge le catalogue (réseau, repli cache) puis compare aux versions installées. */
    fun checkAll() {
        if (_checking.value || _updating.value) return
        _checking.value = true
        _statusLine.value = "Chargement du catalogue…"
        viewModelScope.launch {
            try {
                val result = CatalogLoader.load(getApplication())
                if (result.apps.isEmpty()) {
                    _statusLine.value = "⚠️ ${result.warning ?: "Catalogue indisponible"}"
                    return@launch
                }
                val states = withContext(Dispatchers.IO) {
                    result.apps.map { resolve(it) }
                }
                _apps.value = sortStates(states)
                val pending = states.count { it.status == AppStatus.UPDATE_AVAILABLE || it.status == AppStatus.NOT_INSTALLED }
                _statusLine.value = when {
                    pending > 0 -> "${states.size} apps · $pending à installer ou mettre à jour"
                    else -> "✅ ${states.size} apps · tout est installé et à jour"
                }
                if (result.warning != null && pending == 0) {
                    _statusLine.value = "✅ ${states.size} apps à jour · ${result.warning}"
                }
            } catch (e: Exception) {
                _statusLine.value = "Vérification interrompue : ${e.message ?: "erreur inconnue"}"
            } finally {
                _checking.value = false
            }
        }
    }

    private fun resolve(entry: AppEntry): AppUiState {
        val installed = installedVersion(entry.packageName)
        val base = AppUiState(
            entry = entry,
            installedVersion = installed,
            latestVersion = entry.version,
            apkUrl = entry.apkUrl,
        )
        return when {
            installed == null -> base.copy(status = AppStatus.NOT_INSTALLED)
            UpdateChecker.compareVersions(entry.version, installed) > 0 -> base.copy(status = AppStatus.UPDATE_AVAILABLE)
            else -> base.copy(status = AppStatus.UP_TO_DATE)
        }
    }

    /** À installer / à mettre à jour d'abord ; AppUpdater (qui se met à jour en dernier) à la fin. */
    private fun sortStates(list: List<AppUiState>): List<AppUiState> {
        val self = getApplication<Application>().packageName
        return list.sortedWith(
            compareBy(
                { if (isActionable(it.status)) 0 else 1 },
                { if (it.entry.packageName == self) 1 else 0 },
                { it.entry.label.lowercase() },
            )
        )
    }

    // ------------------------------------------------------------- install

    /** Installe ou met à jour une seule app. */
    fun installOne(packageName: String) {
        if (_updating.value || _checking.value) return
        val state = _apps.value.firstOrNull { it.entry.packageName == packageName } ?: return
        if (!isActionable(state.status)) return
        startBatch(listOf(state))
    }

    /** Installe toutes les apps non installées et toutes les mises à jour disponibles. */
    fun installAll() {
        if (_updating.value || _checking.value) return
        val targets = _apps.value.filter {
            it.status == AppStatus.NOT_INSTALLED || it.status == AppStatus.UPDATE_AVAILABLE
        }
        if (targets.isEmpty()) {
            _statusLine.value = "Rien à installer — tout est à jour."
            return
        }
        startBatch(targets)
    }

    private fun startBatch(targets: List<AppUiState>) {
        if (!AutoUpdater.canRequestInstalls(getApplication())) {
            _statusLine.value = "Autorise d'abord l'installation d'apps inconnues (paramètres)."
            return
        }
        _updating.value = true
        queue.clear()
        current = null
        installedCount = 0
        skippedCount = 0
        targetQueue.clear()
        targetQueue.addAll(targets)
        totalTargets = targets.size
        completedTargets = 0

        viewModelScope.launch {
            try {
                // Ménage : APK laissés par une session précédente.
                updatesDir().listFiles()?.forEach { it.delete() }
                downloadNextTarget()
            } catch (e: Exception) {
                finishBatch("Téléchargement interrompu : ${e.message ?: "erreur inconnue"}")
            }
        }
    }

    /** Télécharge la prochaine cible, vérifie l'APK, puis le passe à l'installateur. */
    private suspend fun downloadNextTarget() {
        val next = targetQueue.removeFirstOrNull()
        if (next == null) {
            finishBatch(null)
            return
        }
        if (!AutoUpdater.canRequestInstalls(getApplication())) {
            finishBatch("Autorise l'installation d'apps inconnues pour continuer.")
            return
        }
        val entry = next.entry
        val position = completedTargets + 1
        setState(entry.packageName) {
            it.copy(status = AppStatus.DOWNLOADING, message = "", progress = 0)
        }
        _statusLine.value = "Téléchargement $position/$totalTargets — ${entry.label}"

        val dest = File(updatesDir(), "${safeName(entry.label)}-v${entry.version}.apk")
        var lastPercent = -1
        val ok = AutoUpdater.downloadToFile(entry.apkUrl, dest) { downloaded, announced ->
            val size = if (announced > 0) announced else entry.sizeBytes
            if (size > 0) {
                val percent = (downloaded * 100 / size).toInt().coerceIn(0, 100)
                if (percent != lastPercent) {
                    lastPercent = percent
                    setState(entry.packageName) { it.copy(progress = percent) }
                }
            }
        }
        if (!ok) {
            completedTargets++
            skippedCount++
            setState(entry.packageName) {
                it.copy(status = AppStatus.ERROR, message = "Téléchargement échoué", progress = -1)
            }
            downloadNextTarget()
            return
        }

        val error = withContext(Dispatchers.IO) {
            AutoUpdater.validateApk(getApplication(), dest, entry.packageName, entry.sha256)
        }
        if (error != null) {
            dest.delete()
            completedTargets++
            skippedCount++
            setState(entry.packageName) {
                it.copy(status = AppStatus.ERROR, message = error, progress = -1)
            }
            downloadNextTarget()
            return
        }

        val pending = PendingInstall(
            packageName = entry.packageName,
            label = entry.label,
            version = entry.version,
            file = dest,
        )
        queue.addLast(pending)
        current = pending
        setState(entry.packageName) {
            it.copy(status = AppStatus.INSTALLING, message = "À valider…", progress = -1)
        }
        _statusLine.value = "Installation $position/$totalTargets — ${entry.label} : valide dans la fenêtre Android."
        _installRequest.value = pending
    }

    private fun safeName(label: String): String =
        label.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "app" }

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
            completedTargets++
            downloadNextTarget()
        }
    }

    /** L'installateur n'a pas pu être ouvert. */
    fun onInstallerFailed(reason: String) {
        val failed = current ?: return
        current = null
        failed.file.delete()
        skippedCount++
        setState(failed.packageName) {
            it.copy(status = AppStatus.ERROR, message = "Installation impossible : $reason")
        }
        completedTargets++
        viewModelScope.launch { downloadNextTarget() }
    }

    private fun isUpToDate(installed: String?, target: String?): Boolean =
        installed != null && (target == null || UpdateChecker.compareVersions(installed, target) >= 0)

    private fun finishBatch(error: String?) {
        current = null
        queue.clear()
        targetQueue.clear()
        _installRequest.value = null
        _updating.value = false
        updatesDir().listFiles()?.forEach { it.delete() }
        _statusLine.value = error ?: buildString {
            append(if (installedCount > 0) "✅ $installedCount app(s) installée(s)" else "Terminé")
            if (skippedCount > 0) append(" — $skippedCount échec(s) ou non confirmée(s)")
        }
    }

    private companion object {
        const val INSTALL_CONFIRM_TIMEOUT_MS = 2_000L
        const val INSTALL_POLL_MS = 250L
    }
}
