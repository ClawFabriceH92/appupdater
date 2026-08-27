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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppUpdaterScreen(viewModel: AppUpdaterViewModel) {
    val apps by viewModel.apps.collectAsState()
    val checking by viewModel.checking.collectAsState()
    val updating by viewModel.updating.collectAsState()
    val statusLine by viewModel.statusLine.collectAsState()
    val installRequest by viewModel.installRequest.collectAsState()
    val context = LocalContext.current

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
                        if (canInstall) {
                            viewModel.updateAll()
                        } else {
                            openInstallSettings(context)
                        }
                    },
                    enabled = !checking && !updating,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Tout mettre à jour")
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
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                items(apps, key = { it.entry.packageName }) { state ->
                    AppRow(state)
                }
            }
        }
    }
}

@Composable
private fun AppRow(state: AppUiState) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(state.entry.label, fontWeight = FontWeight.Bold)
                Text(versionLine(state), style = MaterialTheme.typography.bodySmall)
                if (state.message.isNotEmpty()) {
                    Text(state.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            StatusBadge(state.status)
        }
    }
}

private fun versionLine(state: AppUiState): String = when {
    state.installedVersion == null && state.latestVersion == null -> "Non installée"
    state.installedVersion == null -> "Non installée — dispo v${state.latestVersion}"
    state.latestVersion == null -> "Installée v${state.installedVersion}"
    state.status == AppStatus.UPDATE_AVAILABLE ->
        "Installée v${state.installedVersion} → dispo v${state.latestVersion}"
    else -> "Installée v${state.installedVersion}"
}

@Composable
private fun StatusBadge(status: AppStatus) {
    val (color, text) = when (status) {
        AppStatus.CHECKING -> Color(0xFFFF9800) to "…"
        AppStatus.UP_TO_DATE -> Color(0xFF2E7D32) to "À jour"
        AppStatus.UPDATE_AVAILABLE -> Color(0xFF1565C0) to "MAJ dispo"
        AppStatus.NOT_INSTALLED -> Color(0xFF6A1B9A) to "À installer"
        AppStatus.DOWNLOADING -> Color(0xFFFF9800) to "Téléchargement…"
        AppStatus.READY -> Color(0xFF00838F) to "Prêt"
        AppStatus.INSTALLING -> Color(0xFF00838F) to "Installation…"
        AppStatus.ERROR -> Color(0xFFC62828) to "Erreur"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = when (status) {
                AppStatus.UP_TO_DATE -> Icons.Default.CheckCircle
                AppStatus.ERROR -> Icons.Default.Error
                else -> Icons.Default.SystemUpdate
            },
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(text, color = color, style = MaterialTheme.typography.bodySmall)
    }
}

private fun openInstallSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        Uri.parse("package:${context.packageName}"),
    )
    context.startActivity(intent)
}
