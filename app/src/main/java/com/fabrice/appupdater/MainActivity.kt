package com.fabrice.appupdater

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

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

    override fun onResume() {
        super.onResume()
        // Retour de l'installateur Android : enchaîne l'installation suivante.
        viewModel.installNextFromQueue()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppUpdaterScreen(viewModel: AppUpdaterViewModel) {
    val apps by viewModel.apps.collectAsState()
    val checking by viewModel.checking.collectAsState()
    val updating by viewModel.updating.collectAsState()
    val statusLine by viewModel.statusLine.collectAsState()
    val context = LocalContext.current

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
                        if (canInstall(context)) {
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
            if (!canInstall(context)) {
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
                when {
                    state.installedVersion == null -> Text("Non installée", style = MaterialTheme.typography.bodySmall)
                    state.latestVersion != null -> Text(
                        "Installée v${state.installedVersion} → dispo v${state.latestVersion}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    else -> Text("Installée v${state.installedVersion}", style = MaterialTheme.typography.bodySmall)
                }
                if (state.message.isNotEmpty()) {
                    Text(state.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            StatusBadge(state.status)
        }
    }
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

private fun canInstall(context: android.content.Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.packageManager.canRequestPackageInstalls()
    } else true

private fun openInstallSettings(context: android.content.Context) {
    val intent = Intent(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        Uri.parse("package:${context.packageName}"),
    )
    context.startActivity(intent)
}
