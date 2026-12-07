package it.farnararo.confluo.ui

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
import it.farnararo.confluo.data.PushSettings
import it.farnararo.confluo.model.SyncStatus
import it.farnararo.confluo.ui.theme.ConfluoBackground
import it.farnararo.confluo.ui.theme.ConfluoError
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSuccess
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoSurfaceElevated
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    userId: String?,
    syncStatus: SyncStatus,
    recoveryState: String,
    verificationState: String,
    pushSettings: PushSettings,
    hasPushDistributor: Boolean,
    showBridgeBots: Boolean,
    onToggleShowBridgeBots: () -> Unit,
    onRecoverEncryption: (String, (Result<Unit>) -> Unit) -> Unit,
    onSavePushSettings: (enabled: Boolean, gatewayUrl: String) -> Unit,
    onLogout: () -> Unit,
    onBack: () -> Unit,
) {
    var pushEnabled by remember(pushSettings) { mutableStateOf(pushSettings.enabled) }
    var gatewayUrl by remember(pushSettings) { mutableStateOf(pushSettings.gatewayUrl) }
    var recoveryKey by remember { mutableStateOf("") }
    var recoveryFeedback by remember { mutableStateOf<String?>(null) }

    Scaffold(
        containerColor = ConfluoBackground,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ConfluoSurface),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Indietro",
                            tint = ConfluoTextPrimary,
                        )
                    }
                },
                title = {
                    Text("Impostazioni", color = ConfluoTextPrimary, fontWeight = FontWeight.Bold)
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
                color = ConfluoSurfaceElevated,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Account Matrix", color = ConfluoTextSecondary, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = userId ?: "Non connesso",
                        color = ConfluoTextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                    )
                    Text(
                        text = "Stato sync: ${syncStatus.name}",
                        color = ConfluoTextSecondary,
                        fontSize = 12.sp,
                    )
                }
            }

            Surface(
                color = ConfluoSurfaceElevated,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Sicurezza E2EE & Backup", color = ConfluoTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "Verifica: $verificationState • Backup: $recoveryState",
                        color = ConfluoTextSecondary,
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
                            color = if (recoveryFeedback!!.startsWith("Errore")) ConfluoError else ConfluoSuccess,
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
                        colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Sblocca chiavi")
                    }
                }
            }

            Surface(
                color = ConfluoSurfaceElevated,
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
                        Text("Mostra bot bridge in Inbox", color = ConfluoTextPrimary, fontSize = 15.sp)
                        Text(
                            "Includi @whatsappbot, @metabot ecc. nella lista principale",
                            color = ConfluoTextSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    Switch(checked = showBridgeBots, onCheckedChange = { onToggleShowBridgeBots() })
                }
            }

            Surface(
                color = ConfluoSurfaceElevated,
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
                            Text("Notifiche in background", color = ConfluoTextPrimary, fontSize = 15.sp)
                            Text(
                                if (hasPushDistributor) {
                                    "Istantanee via UnifiedPush, più un controllo ogni 15 minuti"
                                } else {
                                    "Controllo ogni 15 minuti. Per le notifiche istantanee installa ntfy (UnifiedPush)"
                                },
                                color = ConfluoTextSecondary,
                                fontSize = 12.sp,
                            )
                        }
                        Switch(
                            checked = pushEnabled,
                            onCheckedChange = {
                                pushEnabled = it
                                onSavePushSettings(pushEnabled, gatewayUrl)
                            },
                        )
                    }

                    if (pushEnabled) {
                        val status = when {
                            !hasPushDistributor -> "UnifiedPush: nessun distributore installato"
                            pushSettings.endpoint.isBlank() -> "UnifiedPush: in attesa dell'endpoint dal distributore"
                            pushSettings.registeredGateway.isBlank() -> "UnifiedPush: endpoint ricevuto, pusher non registrato sul server"
                            else -> "UnifiedPush attivo tramite ${pushSettings.registeredGateway}"
                        }
                        Text(status, color = ConfluoTextSecondary, fontSize = 12.sp)
                    }

                    OutlinedTextField(
                        value = gatewayUrl,
                        onValueChange = { gatewayUrl = it },
                        label = { Text("Gateway push Matrix (opzionale)") },
                        placeholder = { Text("https://ntfy.example.com") },
                        supportingText = { Text("Vuoto = stesso server dell'endpoint UnifiedPush") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Button(
                        onClick = { onSavePushSettings(pushEnabled, gatewayUrl) },
                        colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Salva impostazioni notifiche")
                    }
                }
            }

            Button(
                onClick = onLogout,
                colors = ButtonDefaults.buttonColors(containerColor = ConfluoError),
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
