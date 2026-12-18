package com.fabrice.appupdater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.fabrice.appupdater.update.AutoUpdater

class MainActivity : ComponentActivity() {

    private val viewModel: AppUpdaterViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                AppUpdaterScreen(viewModel)
            }
        }
    }
}

private enum class Filtre(val libelle: String) {
    TOUTES("Toutes"),
    A_INSTALLER("À installer"),
    MISES_A_JOUR("MAJ"),
    INSTALLEES("Installées"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppUpdaterScreen(viewModel: AppUpdaterViewModel) {
    val apps by viewModel.apps.collectAsState()
    val checking by viewModel.checking.collectAsState()
    val updating by viewModel.updating.collectAsState()
    val statusLine by viewModel.statusLine.collectAsState()
    val installRequest by viewModel.installRequest.collectAsState()
    val context = LocalContext.current

    var recherche by rememberSaveable { mutableStateOf("") }
    var filtre by rememberSaveable { mutableStateOf(Filtre.TOUTES.name) }

    // L'autorisation « sources inconnues » se donne dans les Paramètres : on la
    // relit à chaque retour dans l'app pour que l'avertissement disparaisse.
    var canInstall by remember { mutableStateOf(AutoUpdater.canRequestInstalls(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canInstall = AutoUpdater.canRequestInstalls(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val installLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        // Le code de retour de l'installateur n'est pas fiable : le ViewModel
        // conclut en relisant la version réellement installée.
        viewModel.onInstallerClosed()
    }

    LaunchedEffect(installRequest) {
        val request = installRequest ?: return@LaunchedEffect
        try {
            installLauncher.launch(AutoUpdater.installIntent(context, request.file))
            viewModel.onInstallerLaunched()
        } catch (e: Exception) {
            viewModel.onInstallerLaunched()
            viewModel.onInstallerFailed(e.message ?: "installateur introuvable")
        }
    }

    LaunchedEffect(Unit) {
        viewModel.checkAll()
    }

    val aInstaller = apps.count { it.status == AppStatus.NOT_INSTALLED }
    val majDispo = apps.count { it.status == AppStatus.UPDATE_AVAILABLE }
    val installees = apps.count { it.installedVersion != null }
    val aFaire = aInstaller + majDispo
    val filtreActif = Filtre.valueOf(filtre)

    val visibles = remember(apps, recherche, filtre) {
        val requete = recherche.trim().lowercase()
        apps.filter { etat ->
            val okFiltre = when (filtreActif) {
                Filtre.TOUTES -> true
                Filtre.A_INSTALLER -> etat.status == AppStatus.NOT_INSTALLED
                Filtre.MISES_A_JOUR -> etat.status == AppStatus.UPDATE_AVAILABLE
                Filtre.INSTALLEES -> etat.installedVersion != null
            }
            val okRecherche = requete.isEmpty() ||
                etat.entry.label.lowercase().contains(requete) ||
                etat.entry.repo.lowercase().contains(requete) ||
                etat.entry.packageName.lowercase().contains(requete)
            okFiltre && okRecherche
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("AppUpdater") })
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = { viewModel.checkAll() },
                    enabled = !checking && !updating,
                    modifier = Modifier.weight(1f),
                ) {
                    if (checking) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("Vérifier")
                }
                Button(
                    onClick = {
                        if (canInstall) viewModel.installAll() else openInstallSettings(context)
                    },
                    enabled = !checking && !updating && aFaire > 0,
                    modifier = Modifier.weight(1.3f),
                ) {
                    Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Tout installer ($aFaire)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (!canInstall) {
                Text(
                    "⚠️ Autorise « installer des apps inconnues » pour AppUpdater (Paramètres → AppUpdater).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Text(
                statusLine,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            if (updating) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
            }

            if (apps.isNotEmpty()) {
                OutlinedTextField(
                    value = recherche,
                    onValueChange = { recherche = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Rechercher une app") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (recherche.isNotEmpty()) {
                            IconButton(onClick = { recherche = "" }) {
                                Icon(Icons.Default.Clear, contentDescription = "Effacer")
                            }
                        }
                    },
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Filtre.entries.forEach { f ->
                        val compte = when (f) {
                            Filtre.TOUTES -> apps.size
                            Filtre.A_INSTALLER -> aInstaller
                            Filtre.MISES_A_JOUR -> majDispo
                            Filtre.INSTALLEES -> installees
                        }
                        FilterChip(
                            selected = filtreActif == f,
                            onClick = { filtre = f.name },
                            label = { Text("${f.libelle} ($compte)") },
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
            }

            if (apps.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    if (checking) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(12.dp))
                            Text("Chargement des apps…")
                        }
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(statusLine, style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(onClick = { viewModel.checkAll() }) { Text("Réessayer") }
                        }
                    }
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    if (visibles.isEmpty()) {
                        item {
                            Text(
                                "Aucune app ne correspond à ce filtre.",
                                modifier = Modifier.padding(vertical = 24.dp),
                            )
                        }
                    }
                    items(visibles, key = { it.entry.packageName }) { state ->
                        AppRow(
                            state = state,
                            actif = !checking && !updating,
                            onInstall = {
                                if (canInstall) viewModel.installOne(state.entry.packageName)
                                else openInstallSettings(context)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AppRow(
    state: AppUiState,
    actif: Boolean,
    onInstall: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(state.entry.label, fontWeight = FontWeight.Bold)
                    Text(
                        detailLine(state),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.message.isNotEmpty()) {
                        Text(
                            state.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.status == AppStatus.ERROR) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                StatusAction(state, actif, onInstall)
            }
            if (state.status == AppStatus.DOWNLOADING && state.progress >= 0) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { state.progress.coerceIn(0, 100) / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun StatusAction(state: AppUiState, actif: Boolean, onInstall: () -> Unit) {
    when (state.status) {
        AppStatus.CHECKING -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        AppStatus.UP_TO_DATE -> Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.CheckCircle,
                contentDescription = null,
                tint = Color(0xFF2E7D32),
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text("À jour", color = Color(0xFF2E7D32), style = MaterialTheme.typography.bodySmall)
        }
        AppStatus.NOT_INSTALLED, AppStatus.UPDATE_AVAILABLE, AppStatus.ERROR -> Button(
            onClick = onInstall,
            enabled = actif,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                when (state.status) {
                    AppStatus.NOT_INSTALLED -> "Installer"
                    AppStatus.UPDATE_AVAILABLE -> "Mettre à jour"
                    else -> "Réessayer"
                },
                maxLines = 1,
            )
        }
        AppStatus.DOWNLOADING -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(
                progress = { (state.progress.coerceIn(0, 100)) / 100f },
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
            )
            Spacer(Modifier.width(6.dp))
            Text("${state.progress.coerceAtLeast(0)} %", style = MaterialTheme.typography.bodySmall)
        }
        AppStatus.INSTALLING -> Text(
            "À valider…",
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.bodySmall,
        )
        AppStatus.READY -> Text("Prêt", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
    }
}

private fun detailLine(state: AppUiState): String {
    val e = state.entry
    val taille = formatTaille(e.sizeBytes)
    val installed = state.installedVersion
    return when {
        installed == null -> "Non installée · v${e.version} · $taille"
        state.status == AppStatus.UPDATE_AVAILABLE -> "v$installed → v${e.version} · $taille"
        else -> "v$installed · $taille"
    }
}

private fun formatTaille(bytes: Long): String {
    if (bytes <= 0) return ""
    val mo = bytes / 1_048_576.0
    return if (mo >= 10) "%.0f Mo".format(mo) else "%.1f Mo".format(mo)
}

private fun openInstallSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        Uri.parse("package:${context.packageName}"),
    )
    context.startActivity(intent)
}
