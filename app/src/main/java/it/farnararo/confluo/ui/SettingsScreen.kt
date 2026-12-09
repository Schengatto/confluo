package it.farnararo.confluo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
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
import it.farnararo.confluo.data.AppLockSettings
import it.farnararo.confluo.data.AppLockTimeout
import it.farnararo.confluo.data.PushSettings
import it.farnararo.confluo.model.AutoArchiveRule
import it.farnararo.confluo.model.SyncStatus
import it.farnararo.confluo.ui.theme.ConfluoBackground
import it.farnararo.confluo.ui.theme.ConfluoError
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSuccess
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoSurfaceElevated
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    userId: String?,
    syncStatus: SyncStatus,
    recoveryState: String,
    verificationState: String,
    pushSettings: PushSettings,
    appLockSettings: AppLockSettings = AppLockSettings(),
    onToggleAppLock: (Boolean) -> Unit = {},
    onSelectAppLockTimeout: (AppLockTimeout) -> Unit = {},
    hasPushDistributor: Boolean,
    hasContactsPermission: Boolean = true,
    onRequestContactsPermission: () -> Unit = {},
    onRefreshContacts: () -> Unit = {},
    showBridgeBots: Boolean,
    onToggleShowBridgeBots: () -> Unit,
    autoMergeEnabled: Boolean = true,
    onToggleAutoMerge: (Boolean) -> Unit = {},
    autoArchiveRule: AutoArchiveRule = AutoArchiveRule.OFF,
    onSelectAutoArchiveRule: (AutoArchiveRule) -> Unit = {},
    onRecoverEncryption: (String, (Result<Unit>) -> Unit) -> Unit,
    onSavePushSettings: (enabled: Boolean, gatewayUrl: String) -> Unit,
    onToggleAlwaysConnected: (Boolean) -> Unit = {},
    onClearCacheAndResync: ((Result<Unit>) -> Unit) -> Unit = {},
    onOpenOnboarding: () -> Unit = {},
    onLogout: () -> Unit,
    onBack: () -> Unit,
) {
    var pushEnabled by remember(pushSettings) { mutableStateOf(pushSettings.enabled) }
    var gatewayUrl by remember(pushSettings) { mutableStateOf(pushSettings.gatewayUrl) }
    var recoveryKey by remember { mutableStateOf("") }
    var recoveryFeedback by remember { mutableStateOf<String?>(null) }
    var showAdvanced by remember { mutableStateOf(false) }
    var cacheResetBusy by remember { mutableStateOf(false) }
    var cacheResetStatus by remember { mutableStateOf<String?>(null) }

    val humanSyncStatus = when (syncStatus) {
        SyncStatus.RUNNING -> "Connesso"
        SyncStatus.CONNECTING -> "Connessione in corso..."
        SyncStatus.OFFLINE -> "Offline"
        SyncStatus.ERROR -> "Errore di connessione"
        SyncStatus.DISCONNECTED -> "Disconnesso"
    }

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
                    Text("Account", color = ConfluoTextSecondary, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = userId ?: "Non connesso",
                        color = ConfluoTextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                    )
                    Text(
                        text = humanSyncStatus,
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Notifiche messaggi", color = ConfluoTextPrimary, fontSize = 15.sp)
                        Text(
                            if (hasPushDistributor) {
                                "Notifiche istantanee attive"
                            } else {
                                "Controllo in background attivo. Per avvisi istantanei senza Google, installa ntfy (UnifiedPush)."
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
                        Text("Modalità sempre connessa", color = ConfluoTextPrimary, fontSize = 15.sp)
                        Text(
                            "Notifiche istantanee senza server esterni (mostra una notifica discreta di stato)",
                            color = ConfluoTextSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    Switch(
                        checked = pushSettings.alwaysConnected,
                        onCheckedChange = onToggleAlwaysConnected,
                    )
                }
            }

            Surface(
                color = ConfluoSurfaceElevated,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Blocco app", color = ConfluoTextPrimary, fontSize = 15.sp)
                            Text(
                                "Richiedi impronta, volto o PIN del dispositivo per aprire Confluo",
                                color = ConfluoTextSecondary,
                                fontSize = 12.sp,
                            )
                        }
                        Switch(
                            checked = appLockSettings.enabled,
                            onCheckedChange = onToggleAppLock,
                        )
                    }
                    if (appLockSettings.enabled) {
                        Text(
                            "Richiedi blocco dopo",
                            color = ConfluoTextSecondary,
                            fontSize = 12.sp,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            AppLockTimeout.entries.forEach { option ->
                                FilterChip(
                                    selected = appLockSettings.timeout == option,
                                    onClick = { onSelectAppLockTimeout(option) },
                                    label = { Text(option.label, fontSize = 12.sp) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = ConfluoPrimary.copy(alpha = 0.2f),
                                        selectedLabelColor = ConfluoPrimary,
                                        labelColor = ConfluoTextSecondary,
                                    ),
                                )
                            }
                        }
                    }
                }
            }

            Surface(
                color = ConfluoSurfaceElevated,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Archiviazione automatica", color = ConfluoTextPrimary, fontSize = 15.sp)
                    Text(
                        "Archivia automaticamente le chat lette o inattive (escluse quelle fissate)",
                        color = ConfluoTextSecondary,
                        fontSize = 12.sp,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AutoArchiveRule.entries.forEach { rule ->
                            FilterChip(
                                selected = autoArchiveRule == rule,
                                onClick = { onSelectAutoArchiveRule(rule) },
                                label = { Text(rule.label, fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = ConfluoPrimary.copy(alpha = 0.2f),
                                    selectedLabelColor = ConfluoPrimary,
                                    labelColor = ConfluoTextSecondary,
                                ),
                            )
                        }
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
                        Text("Rubrica contatti", color = ConfluoTextPrimary, fontSize = 15.sp)
                        Text(
                            if (hasContactsPermission) {
                                "Nomi dalla rubrica attivi"
                            } else {
                                "Consenti l'accesso per mostrare i nomi invece dei numeri"
                            },
                            color = ConfluoTextSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    androidx.compose.material3.TextButton(
                        onClick = if (hasContactsPermission) onRefreshContacts else onRequestContactsPermission,
                    ) {
                        Text(
                            text = if (hasContactsPermission) "Ricarica" else "Attiva",
                            color = ConfluoPrimary,
                            fontWeight = FontWeight.SemiBold,
                        )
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
                        Text("Configurazione guidata", color = ConfluoTextPrimary, fontSize = 15.sp)
                        Text(
                            "Rivedi permessi, notifiche e collegamento dei canali",
                            color = ConfluoTextSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    androidx.compose.material3.TextButton(onClick = onOpenOnboarding) {
                        Text(
                            text = "Apri",
                            color = ConfluoPrimary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            androidx.compose.material3.TextButton(
                onClick = { showAdvanced = !showAdvanced },
                modifier = Modifier.align(Alignment.Start),
            ) {
                Text(
                    text = if (showAdvanced) "Nascondi opzioni avanzate" else "Opzioni avanzate",
                    color = ConfluoTextSecondary,
                    fontSize = 13.sp,
                )
            }

            if (showAdvanced) {
                Surface(
                    color = ConfluoSurfaceElevated,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Sicurezza & Backup", color = ConfluoTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "${WhiteGloveCopy.humanizeVerificationState(verificationState)} • ${WhiteGloveCopy.humanizeRecoveryState(recoveryState)}",
                            color = ConfluoTextSecondary,
                            fontSize = 12.sp,
                        )
                        OutlinedTextField(
                            value = recoveryKey,
                            onValueChange = { recoveryKey = it },
                            label = { Text("Chiave di recupero") },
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
                            Text("Sblocca backup")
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
                            Text("Mostra chat di servizio", color = ConfluoTextPrimary, fontSize = 15.sp)
                            Text(
                                "Mostra le chat tecniche dei bot nella lista principale",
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
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-merge contatti", color = ConfluoTextPrimary, fontSize = 15.sp)
                            Text(
                                "Unisci automaticamente le chat 1-a-1 di reti diverse con lo stesso numero di telefono o nome completo",
                                color = ConfluoTextSecondary,
                                fontSize = 12.sp,
                            )
                        }
                        Switch(checked = autoMergeEnabled, onCheckedChange = onToggleAutoMerge)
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
                        Text("Push avanzato (UnifiedPush / ntfy)", color = ConfluoTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        if (pushEnabled) {
                            val status = when {
                                !hasPushDistributor -> "UnifiedPush: nessun distributore installato"
                                pushSettings.endpoint.isBlank() -> "UnifiedPush: in attesa dell'endpoint"
                                pushSettings.registeredGateway.isBlank() -> "UnifiedPush: endpoint ricevuto, gateway non registrato"
                                else -> "UnifiedPush attivo tramite ${pushSettings.registeredGateway}"
                            }
                            Text(status, color = ConfluoTextSecondary, fontSize = 12.sp)
                        }

                        OutlinedTextField(
                            value = gatewayUrl,
                            onValueChange = { gatewayUrl = it },
                            label = { Text("Gateway push (opzionale)") },
                            placeholder = { Text("https://ntfy.example.com") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Button(
                            onClick = { onSavePushSettings(pushEnabled, gatewayUrl) },
                            colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text("Salva gateway")
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "Cache locale Matrix",
                            color = ConfluoTextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "Svuota la cache locale e forza una risincronizzazione completa dal server senza uscire dall'account.",
                            color = ConfluoTextSecondary,
                            fontSize = 12.sp,
                        )
                        OutlinedButton(
                            enabled = !cacheResetBusy,
                            onClick = {
                                cacheResetBusy = true
                                cacheResetStatus = null
                                onClearCacheAndResync { res ->
                                    cacheResetBusy = false
                                    cacheResetStatus = res.fold(
                                        onSuccess = { "Cache svuotata, risincronizzazione avviata." },
                                        onFailure = { err -> err.message ?: "Errore durante il reset cache" },
                                    )
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            if (cacheResetBusy) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                            }
                            Text("Svuota cache e risincronizza")
                        }
                        cacheResetStatus?.let { msg ->
                            Text(msg, color = ConfluoTextSecondary, fontSize = 12.sp)
                        }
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
                Text("Esci", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
