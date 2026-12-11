package it.farnararo.confluo.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.farnararo.confluo.BuildConfig
import it.farnararo.confluo.data.AppLockSettings
import it.farnararo.confluo.data.AppLockTimeout
import it.farnararo.confluo.data.IncognitoSettings
import it.farnararo.confluo.data.PushSettings
import it.farnararo.confluo.data.SttSettings
import it.farnararo.confluo.data.ThemeMode
import it.farnararo.confluo.model.AutoArchiveRule
import it.farnararo.confluo.model.SyncStatus
import it.farnararo.confluo.ui.theme.ConfluoBackground
import it.farnararo.confluo.ui.theme.ConfluoError
import it.farnararo.confluo.ui.theme.ConfluoOnPrimary
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSuccess
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoSurfaceElevated
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary
import java.net.URLEncoder

internal enum class FeedbackCategory(
    val labelIt: String,
    val githubLabel: String,
    val titlePrefix: String,
    val defaultTitle: String,
) {
    BUG("Bug / Problema", "bug", "[Bug] ", "Segnalazione da Confluo"),
    IDEA("Idea / Proposta", "enhancement", "[Idea] ", "Suggerimento per Confluo"),
}

internal fun buildFeedbackBody(
    description: String,
    includeDeviceInfo: Boolean,
    appVersion: String = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
    androidInfo: String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
    deviceInfo: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
): String {
    val cleanDesc = description.trim()
    val sb = StringBuilder()
    if (cleanDesc.isNotEmpty()) {
        sb.append(cleanDesc)
    } else {
        sb.append("<!-- Descrivi qui il problema o il suggerimento -->")
    }
    if (includeDeviceInfo) {
        sb.append("\n\n---\n")
        sb.append("- **App**: Confluo ").append(appVersion).append('\n')
        sb.append("- **OS**: ").append(androidInfo).append('\n')
        sb.append("- **Dispositivo**: ").append(deviceInfo)
    }
    return sb.toString()
}

internal fun buildGitHubIssueUrl(
    category: FeedbackCategory,
    title: String,
    body: String,
    repoUrl: String = "https://github.com/baldarn/confluo",
): String {
    val cleanTitle = title.trim().ifEmpty { category.defaultTitle }
    val fullTitle = if (cleanTitle.startsWith("[")) cleanTitle else "${category.titlePrefix}$cleanTitle"
    val encTitle = URLEncoder.encode(fullTitle, "UTF-8")
    val encBody = URLEncoder.encode(body, "UTF-8")
    val encLabel = URLEncoder.encode(category.githubLabel, "UTF-8")
    return "$repoUrl/issues/new?title=$encTitle&body=$encBody&labels=$encLabel"
}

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
    incognitoSettings: IncognitoSettings = IncognitoSettings(),
    onToggleGlobalIncognito: (Boolean) -> Unit = {},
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
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    onSelectThemeMode: (ThemeMode) -> Unit = {},
    sttSettings: SttSettings = SttSettings(),
    onSaveSttSettings: (autoTranscribe: Boolean, baseUrl: String) -> Unit = { _, _ -> },
    onRecoverEncryption: (String, (Result<Unit>) -> Unit) -> Unit,
    onSavePushSettings: (enabled: Boolean, gatewayUrl: String) -> Unit,
    onClearCacheAndResync: ((Result<Unit>) -> Unit) -> Unit = {},
    onOpenOnboarding: () -> Unit = {},
    onLogout: () -> Unit,
    onBack: () -> Unit,
) {
    var pushEnabled by remember(pushSettings) { mutableStateOf(pushSettings.enabled) }
    var gatewayUrl by remember(pushSettings) { mutableStateOf(pushSettings.gatewayUrl) }
    var sttAutoTranscribe by remember(sttSettings) { mutableStateOf(sttSettings.autoTranscribe) }
    var sttBaseUrl by remember(sttSettings) { mutableStateOf(sttSettings.baseUrl) }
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
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Tema", color = ConfluoTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Scegli il tema dell'app o segui quello di sistema",
                        color = ConfluoTextSecondary,
                        fontSize = 12.sp,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ThemeMode.entries.forEach { mode ->
                            val selected = mode == themeMode
                            FilterChip(
                                selected = selected,
                                onClick = { onSelectThemeMode(mode) },
                                label = { Text(mode.label, fontSize = 13.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = ConfluoPrimary,
                                    selectedLabelColor = ConfluoOnPrimary,
                                    containerColor = ConfluoSurface,
                                    labelColor = ConfluoTextPrimary,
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
                        Text("Notifiche messaggi", color = ConfluoTextPrimary, fontSize = 15.sp)
                        Text(
                            when {
                                !pushEnabled -> "Disattivate"
                                hasPushDistributor -> "Notifiche push istantanee attive"
                                else -> "Controllo periodico in background attivo"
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Modalità Incognito", color = ConfluoTextPrimary, fontSize = 15.sp)
                        Text(
                            text = if (incognitoSettings.globalEnabled) {
                                "Attiva su tutte le chat: nessuna conferma di lettura né stato di scrittura"
                            } else if (incognitoSettings.incognitoRoomIds.isNotEmpty()) {
                                "Leggi senza inviare conferme di lettura né stato di scrittura (attiva su ${incognitoSettings.incognitoRoomIds.size} chat)"
                            } else {
                                "Leggi senza inviare conferme di lettura né stato di scrittura"
                            },
                            color = ConfluoTextSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    Switch(
                        checked = incognitoSettings.globalEnabled,
                        onCheckedChange = onToggleGlobalIncognito,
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
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        "Trascrizione vocali (STT)",
                        color = ConfluoTextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Trascrivi automaticamente", color = ConfluoTextPrimary, fontSize = 14.sp)
                            Text(
                                "Usa il servizio STT del backend Confluo per i messaggi vocali",
                                color = ConfluoTextSecondary,
                                fontSize = 12.sp,
                            )
                        }
                        Switch(
                            checked = sttAutoTranscribe,
                            onCheckedChange = { checked ->
                                sttAutoTranscribe = checked
                                onSaveSttSettings(checked, sttBaseUrl)
                            },
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = sttBaseUrl,
                        onValueChange = { sttBaseUrl = it },
                        label = { Text("URL server STT (opzionale)") },
                        placeholder = { Text("Vuoto = /_confluo/stt sul tuo server") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { onSaveSttSettings(sttAutoTranscribe, sttBaseUrl) },
                    ) {
                        Text("Salva impostazioni STT")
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

            var showFeedbackDialog by remember { mutableStateOf(false) }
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
                        Text("Feedback e segnalazioni", color = ConfluoTextPrimary, fontSize = 15.sp)
                        Text(
                            "Segnala un problema o proponi un'idea su GitHub",
                            color = ConfluoTextSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    TextButton(onClick = { showFeedbackDialog = true }) {
                        Text(
                            text = "Scrivi",
                            color = ConfluoPrimary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            if (showFeedbackDialog) {
                FeedbackDialog(onDismiss = { showFeedbackDialog = false })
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
                        Text("Push avanzato (Sygnal)", color = ConfluoTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        if (pushEnabled) {
                            val status = when {
                                !hasPushDistributor -> "Push istantaneo non disponibile: attivo il controllo periodico"
                                pushSettings.endpoint.isBlank() -> "Push: in attesa del token FCM"
                                pushSettings.registeredGateway.isBlank() -> "Push: token ricevuto, gateway non registrato"
                                else -> "Push attivo tramite ${pushSettings.registeredGateway}"
                            }
                            Text(status, color = ConfluoTextSecondary, fontSize = 12.sp)
                        }

                        OutlinedTextField(
                            value = gatewayUrl,
                            onValueChange = { gatewayUrl = it },
                            label = { Text("Gateway push Sygnal (opzionale)") },
                            placeholder = { Text("https://push.getconfluo.it") },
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

@Composable
private fun FeedbackDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var category by remember { mutableStateOf(FeedbackCategory.BUG) }
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var includeDeviceInfo by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConfluoSurfaceElevated,
        title = {
            Text(
                text = "Feedback e segnalazioni",
                color = ConfluoTextPrimary,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FeedbackCategory.entries.forEach { cat ->
                        FilterChip(
                            selected = category == cat,
                            onClick = { category = cat },
                            label = { Text(cat.labelIt, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ConfluoPrimary.copy(alpha = 0.22f),
                                selectedLabelColor = ConfluoPrimary,
                            ),
                        )
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Titolo breve") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Descrivi il problema o l'idea") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Checkbox(
                        checked = includeDeviceInfo,
                        onCheckedChange = { includeDeviceInfo = it },
                    )
                    Text(
                        text = "Includi versione app e modello Android",
                        color = ConfluoTextSecondary,
                        fontSize = 12.sp,
                    )
                }
                TextButton(
                    onClick = {
                        val body = buildFeedbackBody(description, includeDeviceInfo)
                        val subject = title.trim().ifEmpty { category.defaultTitle }
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "${category.titlePrefix}$subject")
                            putExtra(Intent.EXTRA_TEXT, body)
                        }
                        runCatching {
                            context.startActivity(Intent.createChooser(shareIntent, "Invia feedback"))
                        }
                        onDismiss()
                    },
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text(
                        text = "Non hai GitHub? Condividi testo",
                        color = ConfluoTextSecondary,
                        fontSize = 12.sp,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val body = buildFeedbackBody(description, includeDeviceInfo)
                    val url = buildGitHubIssueUrl(category, title, body)
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text("Apri issue su GitHub")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Annulla", color = ConfluoTextSecondary)
            }
        },
    )
}
