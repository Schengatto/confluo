package it.farnararo.beeper.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.farnararo.beeper.data.PushSettings
import it.farnararo.beeper.model.SyncStatus
import it.farnararo.beeper.ui.theme.BeeperBackground
import it.farnararo.beeper.ui.theme.BeeperError
import it.farnararo.beeper.ui.theme.BeeperPrimary
import it.farnararo.beeper.ui.theme.BeeperSuccess
import it.farnararo.beeper.ui.theme.BeeperSurface
import it.farnararo.beeper.ui.theme.BeeperSurfaceElevated
import it.farnararo.beeper.ui.theme.BeeperTextPrimary
import it.farnararo.beeper.ui.theme.BeeperTextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    userId: String?,
    syncStatus: SyncStatus,
    recoveryState: String,
    verificationState: String,
    pushSettings: PushSettings,
    showBridgeBots: Boolean,
    onToggleShowBridgeBots: () -> Unit,
    onRecoverEncryption: (String, (Result<Unit>) -> Unit) -> Unit,
    onSavePushSettings: (enabled: Boolean, ntfyUrl: String) -> Unit,
    onLogout: () -> Unit,
    onBack: () -> Unit,
) {
    var pushEnabled by remember(pushSettings) { mutableStateOf(pushSettings.enabled) }
    var ntfyUrl by remember(pushSettings) { mutableStateOf(pushSettings.ntfyUrl) }
    var recoveryKey by remember { mutableStateOf("") }
    var recoveryFeedback by remember { mutableStateOf<String?>(null) }

    Scaffold(
        containerColor = BeeperBackground,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = BeeperSurface),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Indietro",
                            tint = BeeperTextPrimary,
                        )
                    }
                },
                title = {
                    Text("Impostazioni", color = BeeperTextPrimary, fontWeight = FontWeight.Bold)
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(
                color = BeeperSurfaceElevated,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Account Matrix", color = BeeperTextSecondary, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = userId ?: "Non connesso",
                        color = BeeperTextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                    )
                    Text(
                        text = "Stato sync: ${syncStatus.name}",
                        color = BeeperTextSecondary,
                        fontSize = 12.sp,
                    )
                }
            }

            Surface(
                color = BeeperSurfaceElevated,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Sicurezza E2EE & Backup", color = BeeperTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "Verifica: $verificationState • Backup: $recoveryState",
                        color = BeeperTextSecondary,
                        fontSize = 12.sp,
                    )
                    OutlinedTextField(
                        value = recoveryKey,
                        onValueChange = { recoveryKey = it },
                        label = { Text("Chiave di recupero Matrix") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (recoveryFeedback != null) {
                        Text(
                            text = recoveryFeedback!!,
                            color = if (recoveryFeedback!!.startsWith("Errore")) BeeperError else BeeperSuccess,
                            fontSize = 12.sp,
                        )
                    }
                    Button(
                        onClick = {
                            if (recoveryKey.isNotBlank()) {
                                onRecoverEncryption(recoveryKey) { res ->
                                    recoveryFeedback = res.fold(
                                        onSuccess = { "Backup ripristinato con successo" },
                                        onFailure = { "Errore: ${it.localizedMessage ?: "chiave non valida"}" },
                                    )
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = BeeperPrimary),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Sblocca chiavi")
                    }
                }
            }

            Surface(
                color = BeeperSurfaceElevated,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Mostra bot bridge in Inbox", color = BeeperTextPrimary, fontSize = 15.sp)
                        Text(
                            "Includi @whatsappbot, @metabot ecc. nella lista principale",
                            color = BeeperTextSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    Switch(checked = showBridgeBots, onCheckedChange = { onToggleShowBridgeBots() })
                }
            }

            Surface(
                color = BeeperSurfaceElevated,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Notifiche in background", color = BeeperTextPrimary, fontSize = 15.sp)
                            Text(
                                "Controllo periodico messaggi non letti (WorkManager)",
                                color = BeeperTextSecondary,
                                fontSize = 12.sp,
                            )
                        }
                        Switch(
                            checked = pushEnabled,
                            onCheckedChange = {
                                pushEnabled = it
                                onSavePushSettings(pushEnabled, ntfyUrl)
                            },
                        )
                    }

                    OutlinedTextField(
                        value = ntfyUrl,
                        onValueChange = { ntfyUrl = it },
                        label = { Text("Endpoint UnifiedPush / ntfy (opzionale)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Button(
                        onClick = { onSavePushSettings(pushEnabled, ntfyUrl) },
                        colors = ButtonDefaults.buttonColors(containerColor = BeeperPrimary),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Salva impostazioni notifiche")
                    }
                }
            }

            Button(
                onClick = onLogout,
                colors = ButtonDefaults.buttonColors(containerColor = BeeperError),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text("Disconnetti", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
