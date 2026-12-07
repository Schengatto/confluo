package it.farnararo.confluo.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.farnararo.confluo.model.BridgeCategory
import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.BridgeStatus
import it.farnararo.confluo.ui.theme.ConfluoBackground
import it.farnararo.confluo.ui.theme.ConfluoError
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSuccess
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoSurfaceElevated
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary
import it.farnararo.confluo.ui.theme.ConfluoWarning

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BridgesScreen(
    bridges: List<BridgeStatus>,
    wizardState: BridgeWizardState?,
    onBack: () -> Unit,
    onOpenBotRoom: (String) -> Unit,
    onConnectAiBot: (botUserId: String, displayName: String) -> Unit,
    onStartWizard: (BridgeStatus) -> Unit,
    onSendWizardCommand: (String) -> Unit,
    onCloseWizard: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(bridges, query) {
        if (query.isBlank()) bridges
        else bridges.filter {
            it.network.displayName.contains(query, ignoreCase = true) ||
                it.botUserId.contains(query, ignoreCase = true)
        }
    }
    val grouped = remember(filtered) {
        val order = listOf(BridgeCategory.AI, BridgeCategory.MESSAGING, BridgeCategory.SOCIAL)
        order.mapNotNull { cat ->
            val list = filtered
                .filter { it.network.category == cat }
                .sortedBy { it.isWorkInProgress }
            if (list.isEmpty()) null else cat to list
        }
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
                    Text("Collega i tuoi account", color = ConfluoTextPrimary, fontWeight = FontWeight.Bold)
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Cerca app o assistente AI...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                grouped.forEach { (category, itemsInCategory) ->
                    item(key = "header_${category.name}") {
                        Text(
                            text = category.label,
                            color = ConfluoTextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                        )
                    }
                    items(itemsInCategory, key = { it.network.name }) { bridge ->
                        Surface(
                            color = ConfluoSurfaceElevated,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .alpha(if (bridge.isWorkInProgress) 0.65f else 1f),
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(42.dp)
                                        .clip(CircleShape)
                                        .background(bridge.network.badgeColor),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = bridge.network.shortLabel,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                    )
                                }

                                Spacer(modifier = Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = bridge.network.displayName,
                                            color = ConfluoTextPrimary,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 15.sp,
                                        )
                                        if (!bridge.isWorkInProgress) {
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (bridge.isConnected) ConfluoSuccess else ConfluoTextSecondary,
                                                    ),
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = bridge.summary,
                                        color = ConfluoTextSecondary,
                                        fontSize = 12.sp,
                                    )
                                }

                                when {
                                    bridge.isWorkInProgress -> {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(ConfluoWarning.copy(alpha = 0.16f))
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                        ) {
                                            Text(
                                                text = "Work in progress",
                                                color = ConfluoWarning,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                    bridge.network.category == BridgeCategory.AI -> {
                                        TextButton(
                                            onClick = {
                                                if (bridge.roomId != null) {
                                                    onOpenBotRoom(bridge.roomId)
                                                } else {
                                                    onConnectAiBot(bridge.botUserId, bridge.network.displayName)
                                                }
                                            },
                                        ) {
                                            Text(
                                                text = if (bridge.roomId != null) "Apri" else "Connetti",
                                                color = ConfluoPrimary,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                    else -> {
                                        TextButton(onClick = { onStartWizard(bridge) }) {
                                            Text(
                                                text = if (bridge.isConnected) "Configura" else "Connetti",
                                                color = ConfluoPrimary,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (wizardState != null) {
        BridgeWizardDialog(
            state = wizardState,
            onSendCommand = onSendWizardCommand,
            onOpenBotChat = { roomId ->
                onCloseWizard()
                onOpenBotRoom(roomId)
            },
            onDismiss = onCloseWizard,
        )
    }
}

@Composable
private fun BridgeWizardDialog(
    state: BridgeWizardState,
    onSendCommand: (String) -> Unit,
    onOpenBotChat: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var inputText by remember(state.step, state.botMessage) { mutableStateOf("") }
    val network = state.bridge.network
    val supportsQrAndPhone = network in setOf(
        BridgeNetwork.WHATSAPP,
        BridgeNetwork.TELEGRAM,
        BridgeNetwork.SIGNAL,
        BridgeNetwork.GOOGLE_MESSAGES,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConfluoSurface,
        titleContentColor = ConfluoTextPrimary,
        textContentColor = ConfluoTextPrimary,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(network.badgeColor),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(network.shortLabel, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                }
                Spacer(modifier = Modifier.width(10.dp))
                Text("Collega ${network.displayName}", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth(),
            ) {
                when (state.step) {
                    WizardStep.CHOOSING_METHOD -> {
                        Text(
                            text = "Scegli come collegare il tuo account ${network.displayName}:",
                            color = ConfluoTextSecondary,
                            fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (supportsQrAndPhone) {
                            Button(
                                onClick = { onSendCommand("login phone") },
                                colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Default.Phone, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Collega con numero di telefono")
                            }
                            TextButton(
                                onClick = { onSendCommand("login qr") },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Default.QrCode2, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    "Hai un secondo dispositivo? Usa QR",
                                    color = ConfluoTextSecondary,
                                    fontSize = 12.sp,
                                )
                            }
                        } else {
                            Button(
                                onClick = { onSendCommand("login") },
                                colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Avvia collegamento guidato")
                            }
                        }
                    }

                    WizardStep.CONNECTING_ROOM, WizardStep.WAITING_BOT -> {
                        CircularProgressIndicator(color = ConfluoPrimary)
                        Text(
                            text = if (state.step == WizardStep.CONNECTING_ROOM) {
                                "Apertura collegamento..."
                            } else {
                                "In attesa di risposta..."
                            },
                            color = ConfluoTextSecondary,
                            fontSize = 13.sp,
                        )
                    }

                    WizardStep.SHOWING_QR -> {
                        val bitmap = remember(state.qrImageBytes) {
                            state.qrImageBytes?.let {
                                BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap()
                            }
                        }
                        if (bitmap != null) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color.White)
                                    .padding(12.dp),
                            ) {
                                Image(
                                    bitmap = bitmap,
                                    contentDescription = "QR Code",
                                    modifier = Modifier.size(220.dp),
                                )
                            }
                        }
                        Text(
                            text = state.botMessage ?: "Inquadra il QR code con ${network.displayName}",
                            color = ConfluoTextSecondary,
                            fontSize = 13.sp,
                        )
                        OutlinedButton(
                            onClick = { onSendCommand("login qr") },
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text("Rigenera QR")
                        }
                    }

                    WizardStep.BOT_PROMPT -> {
                        Surface(
                            color = ConfluoSurfaceElevated,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = state.botMessage ?: "",
                                color = ConfluoTextPrimary,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            label = { Text("Risposta (es. +39..., codice, token)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                if (inputText.isNotBlank()) {
                                    onSendCommand(inputText.trim())
                                    inputText = ""
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Invia")
                        }
                    }

                    WizardStep.SUCCESS -> {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = ConfluoSuccess,
                            modifier = Modifier.size(48.dp),
                        )
                        Text(
                            text = "${network.displayName} collegato!",
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                        )
                        if (!state.botMessage.isNullOrBlank()) {
                            Text(
                                text = state.botMessage,
                                color = ConfluoTextSecondary,
                                fontSize = 12.sp,
                            )
                        }
                    }

                    WizardStep.ERROR -> {
                        Text(
                            text = state.errorMessage ?: "Errore durante il collegamento",
                            color = ConfluoError,
                            fontSize = 13.sp,
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (state.step == WizardStep.SUCCESS) {
                TextButton(onClick = onDismiss) {
                    Text("Fatto", color = ConfluoPrimary, fontWeight = FontWeight.Bold)
                }
            } else if (state.step == WizardStep.ERROR && state.roomId != null) {
                TextButton(onClick = { onOpenBotChat(state.roomId) }) {
                    Text("Supporto manuale", color = ConfluoTextSecondary)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Chiudi", color = ConfluoTextSecondary)
            }
        },
    )
}
