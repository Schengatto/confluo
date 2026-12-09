package it.farnararo.confluo.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.farnararo.confluo.R
import it.farnararo.confluo.model.InitialSyncState
import it.farnararo.confluo.model.SyncStatus
import it.farnararo.confluo.ui.theme.ConfluoBackground
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSuccess
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoSurfaceElevated
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnboardingScreen(
    syncStatus: SyncStatus,
    initialSyncState: InitialSyncState,
    connectedBridgesCount: Int,
    hasNotificationsPermission: Boolean,
    hasPushDistributor: Boolean,
    alwaysConnected: Boolean = false,
    hasContactsPermission: Boolean,
    onRequestNotificationsPermission: () -> Unit,
    onEnableAlwaysConnected: () -> Unit = {},
    onRequestContactsPermission: () -> Unit,
    onOpenBridges: () -> Unit,
    onFinish: () -> Unit,
) {
    Scaffold(
        containerColor = ConfluoBackground,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ConfluoSurface),
                title = {
                    Text(
                        text = "Configurazione guidata",
                        color = ConfluoTextPrimary,
                        fontWeight = FontWeight.Bold,
                    )
                },
                actions = {
                    TextButton(onClick = onFinish) {
                        Text("Salta", color = ConfluoTextSecondary)
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(
                color = ConfluoSurfaceElevated,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(
                            painter = painterResource(id = R.drawable.confluo_logo),
                            contentDescription = "Logo Confluo",
                            modifier = Modifier.size(44.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Benvenuto in Confluo",
                                color = ConfluoTextPrimary,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "Prepariamo la tua inbox unificata in pochi secondi.",
                                color = ConfluoTextSecondary,
                                fontSize = 13.sp,
                            )
                        }
                    }

                    SyncStatusPill(syncStatus = syncStatus, initialSyncState = initialSyncState)
                }
            }

            OnboardingStepCard(
                icon = Icons.Default.NotificationsActive,
                title = "1. Notifiche messaggi",
                description = if (hasPushDistributor) {
                    "Ricevi avvisi immediati quando arriva un nuovo messaggio."
                } else {
                    "Ricevi avvisi quando arriva un messaggio. Senza server push esterni puoi attivare la modalità sempre connessa per ricevere notifiche istantanee direttamente dal tuo PC."
                },
                completed = hasNotificationsPermission && (hasPushDistributor || alwaysConnected),
                completedLabel = if (alwaysConnected && !hasPushDistributor) "Sempre connesso" else "Notifiche attive",
                actionLabel = if (!hasNotificationsPermission) "Attiva notifiche" else "Attiva sempre connessa",
                onAction = {
                    if (!hasNotificationsPermission) {
                        onRequestNotificationsPermission()
                    } else {
                        onEnableAlwaysConnected()
                    }
                },
            )

            OnboardingStepCard(
                icon = Icons.Default.Contacts,
                title = "2. Rubrica contatti",
                description = "Associa i nomi reali ai numeri di telefono su WhatsApp, Signal e SMS. La rubrica resta solo sul tuo telefono.",
                completed = hasContactsPermission,
                completedLabel = "Rubrica attiva",
                actionLabel = "Consenti rubrica",
                onAction = onRequestContactsPermission,
            )

            OnboardingStepCard(
                icon = Icons.Default.Hub,
                title = "3. Collega i tuoi canali",
                description = if (connectedBridgesCount > 0) {
                    "Hai già $connectedBridgesCount canali collegati. Puoi aggiungerne altri o gestire quelli attivi in qualsiasi momento."
                } else {
                    "Collega WhatsApp, Telegram, Instagram, marketplace (Subito, Vinted, eBay) o i tuoi assistenti AI."
                },
                completed = connectedBridgesCount > 0,
                completedLabel = "$connectedBridgesCount collegati",
                actionLabel = "Collega un account",
                onAction = onOpenBridges,
            )

            Spacer(modifier = Modifier.height(4.dp))

            Button(
                onClick = if (connectedBridgesCount > 0) onFinish else onOpenBridges,
                colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) {
                Text(
                    text = if (connectedBridgesCount > 0) "Vai alla Inbox" else "Collega il primo account",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                )
            }

            if (connectedBridgesCount == 0) {
                OutlinedButton(
                    onClick = onFinish,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(
                        text = "Esplora prima la Inbox",
                        color = ConfluoTextPrimary,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun SyncStatusPill(
    syncStatus: SyncStatus,
    initialSyncState: InitialSyncState,
) {
    val isSyncing = initialSyncState.isActive || syncStatus == SyncStatus.CONNECTING
    val label = when {
        initialSyncState.isAutoJoining ->
            "Accettazione chat (${initialSyncState.autoJoinCompleted}/${initialSyncState.autoJoinTotal})..."
        isSyncing -> "Sincronizzazione iniziale in corso in background..."
        syncStatus == SyncStatus.RUNNING -> "Server connesso e sincronizzato"
        syncStatus == SyncStatus.ERROR -> "Errore temporaneo di connessione"
        else -> "Connessione al server..."
    }
    val dotColor = when {
        isSyncing -> ConfluoPrimary
        syncStatus == SyncStatus.RUNNING -> ConfluoSuccess
        else -> ConfluoTextSecondary
    }

    Surface(
        color = ConfluoSurface,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isSyncing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = ConfluoPrimary,
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = label,
                color = ConfluoTextSecondary,
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun OnboardingStepCard(
    icon: ImageVector,
    title: String,
    description: String,
    completed: Boolean,
    completedLabel: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Surface(
        color = ConfluoSurfaceElevated,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            if (completed) ConfluoSuccess.copy(alpha = 0.16f)
                            else ConfluoPrimary.copy(alpha = 0.16f),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (completed) ConfluoSuccess else ConfluoPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = title,
                    color = ConfluoTextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    modifier = Modifier.weight(1f),
                )
                if (completed) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = ConfluoSuccess,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = completedLabel,
                            color = ConfluoSuccess,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            Text(
                text = description,
                color = ConfluoTextSecondary,
                fontSize = 13.sp,
            )

            if (!completed) {
                OutlinedButton(
                    onClick = onAction,
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(
                        text = actionLabel,
                        color = Color.White,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}
