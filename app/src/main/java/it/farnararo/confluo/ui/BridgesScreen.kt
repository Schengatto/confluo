package it.farnararo.confluo.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.farnararo.confluo.model.BridgeCategory
import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.BridgeStatus
import it.farnararo.confluo.model.CountryDialCode
import it.farnararo.confluo.model.PhoneCountryCodes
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
        val order = listOf(BridgeCategory.MESSAGING, BridgeCategory.SOCIAL, BridgeCategory.AI)
        order.mapNotNull { cat ->
            val list = filtered
                .filter { it.network.category == cat }
                .sortedWith(
                    compareBy<BridgeStatus> { it.isWorkInProgress }
                        .thenBy { it.isConnected },
                )
            if (list.isEmpty()) null else cat to list
        }
    }
    val connectedCount = remember(bridges) { bridges.count { it.isConnected } }
    val availableCount = remember(bridges) { bridges.count { !it.isConnected && !it.isWorkInProgress } }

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

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusCounterChip(
                    label = "$connectedCount collegati",
                    color = ConfluoSuccess,
                )
                StatusCounterChip(
                    label = "$availableCount non collegati",
                    color = ConfluoPrimary,
                )
            }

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
                        BridgeAccountCard(
                            bridge = bridge,
                            onOpenBotRoom = onOpenBotRoom,
                            onConnectAiBot = onConnectAiBot,
                            onStartWizard = onStartWizard,
                        )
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
private fun StatusCounterChip(label: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.14f),
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f)),
    ) {
        Text(
            text = label,
            color = color,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun BridgeAccountCard(
    bridge: BridgeStatus,
    onOpenBotRoom: (String) -> Unit,
    onConnectAiBot: (botUserId: String, displayName: String) -> Unit,
    onStartWizard: (BridgeStatus) -> Unit,
) {
    val border = when {
        bridge.isConnected -> BorderStroke(1.dp, ConfluoSuccess.copy(alpha = 0.55f))
        !bridge.isWorkInProgress -> BorderStroke(1.dp, ConfluoPrimary.copy(alpha = 0.4f))
        else -> null
    }
    val cardColor = when {
        bridge.isConnected -> ConfluoSuccess.copy(alpha = 0.08f)
        else -> ConfluoSurfaceElevated
    }

    Surface(
        color = cardColor,
        shape = RoundedCornerShape(14.dp),
        border = border,
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (bridge.isWorkInProgress) 0.5f else 1f),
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
                Text(
                    text = bridge.network.displayName,
                    color = ConfluoTextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                )
                Spacer(modifier = Modifier.height(3.dp))
                when {
                    bridge.isConnected -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(ConfluoSuccess.copy(alpha = 0.18f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = ConfluoSuccess,
                                modifier = Modifier.size(12.dp),
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = "Collegato",
                                color = ConfluoSuccess,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                    !bridge.isWorkInProgress -> {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(ConfluoWarning.copy(alpha = 0.16f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "Non collegato",
                                color = ConfluoWarning,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = bridge.summary,
                    color = ConfluoTextSecondary,
                    fontSize = 12.sp,
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            when {
                bridge.isWorkInProgress -> {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(ConfluoWarning.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "In arrivo",
                            color = ConfluoWarning,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                bridge.network.category == BridgeCategory.AI -> {
                    if (bridge.isConnected && bridge.roomId != null) {
                        OutlinedButton(
                            onClick = { onOpenBotRoom(bridge.roomId) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("Apri", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        Button(
                            onClick = { onConnectAiBot(bridge.botUserId, bridge.network.displayName) },
                            colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Text("Collega", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                bridge.isConnected -> {
                    OutlinedButton(
                        onClick = { onStartWizard(bridge) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text("Gestisci", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                else -> {
                    Button(
                        onClick = { onStartWizard(bridge) },
                        colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text("Collega", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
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
                        } else if (network == BridgeNetwork.INSTAGRAM && state.bridge.botUserId.startsWith("@metabot:", ignoreCase = true)) {
                            Button(
                                onClick = { onSendCommand("login instagram") },
                                colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Collega Instagram")
                            }
                            TextButton(
                                onClick = { onSendCommand("login") },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    "Mostra tutti i metodi di accesso",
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
                        val botText = state.botMessage.orEmpty()
                        val pairingCode = remember(botText) { extractPairingCode(botText) }
                        val clipboardManager = LocalClipboardManager.current
                        var copied by remember(pairingCode) { mutableStateOf(false) }

                        if (pairingCode != null) {
                            Surface(
                                color = ConfluoPrimary.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, ConfluoPrimary.copy(alpha = 0.45f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        SelectionContainer {
                                            Text(
                                                text = pairingCode,
                                                color = ConfluoTextPrimary,
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 20.sp,
                                                letterSpacing = 1.5.sp,
                                            )
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                clipboardManager.setText(AnnotatedString(pairingCode))
                                                copied = true
                                            },
                                            shape = RoundedCornerShape(8.dp),
                                        ) {
                                            Icon(
                                                imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                                                contentDescription = "Copia codice",
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(if (copied) "Copiato" else "Copia")
                                        }
                                    }
                                    if (network == BridgeNetwork.WHATSAPP) {
                                        Text(
                                            text = "Apri WhatsApp → Dispositivi collegati → Collega un dispositivo → tocca «Collega con numero di telefono» in basso e incolla il codice.",
                                            color = ConfluoTextSecondary,
                                            fontSize = 12.sp,
                                        )
                                    }
                                }
                            }
                        }

                        Surface(
                            color = ConfluoSurfaceElevated,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = botText,
                                    color = ConfluoTextPrimary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                        val isPhonePrompt = remember(botText) { PhoneCountryCodes.isPhoneNumberPrompt(botText) }
                        val context = LocalContext.current
                        var selectedCountry by remember { mutableStateOf(PhoneCountryCodes.inferDefaultCountry(context)) }
                        var showCountryPicker by remember { mutableStateOf(false) }

                        if (isPhonePrompt) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                OutlinedButton(
                                    onClick = { showCountryPicker = true },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 14.dp),
                                ) {
                                    Text(
                                        text = "${selectedCountry.flag} ${selectedCountry.dialCode}",
                                        fontWeight = FontWeight.SemiBold,
                                        color = ConfluoTextPrimary,
                                    )
                                    Icon(
                                        imageVector = Icons.Default.ArrowDropDown,
                                        contentDescription = "Cambia prefisso",
                                        tint = ConfluoTextSecondary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                OutlinedTextField(
                                    value = inputText,
                                    onValueChange = { inputText = it },
                                    label = { Text("Numero di telefono") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (showCountryPicker) {
                                CountryPickerDialog(
                                    selected = selectedCountry,
                                    onSelect = {
                                        selectedCountry = it
                                        showCountryPicker = false
                                    },
                                    onDismiss = { showCountryPicker = false },
                                )
                            }
                        } else {
                            OutlinedTextField(
                                value = inputText,
                                onValueChange = { inputText = it },
                                label = { Text("Risposta (es. codice, token)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Button(
                            onClick = {
                                val payload = if (isPhonePrompt) {
                                    PhoneCountryCodes.composePhoneNumber(selectedCountry.dialCode, inputText)
                                } else {
                                    inputText.trim()
                                }
                                if (payload.isNotBlank()) {
                                    onSendCommand(payload)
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

private val PAIRING_CODE_HYPHEN_REGEX = Regex("""\b([A-Z0-9]{4}-[A-Z0-9]{4})\b""")
private val PAIRING_CODE_LABEL_REGEX = Regex("""(?i)(?:pairing\s+code|code|codice)\s*(?:is|:)\s*`?([A-Za-z0-9-]{6,16})`?""")
private val BACKTICK_CODE_REGEX = Regex("""`([A-Za-z0-9_-]{6,32})`""")
private val IGNORED_COMMAND_TOKENS = setOf("login", "login-qr", "login_qr", "cancel", "logout", "list-logins")

private fun extractPairingCode(message: String): String? {
    if (message.isBlank()) return null
    PAIRING_CODE_HYPHEN_REGEX.find(message)?.groupValues?.getOrNull(1)?.let { return it }
    PAIRING_CODE_LABEL_REGEX.find(message)?.groupValues?.getOrNull(1)?.let { candidate ->
        if (candidate.lowercase() !in IGNORED_COMMAND_TOKENS) return candidate
    }
    BACKTICK_CODE_REGEX.find(message)?.groupValues?.getOrNull(1)?.let { candidate ->
        if (candidate.lowercase() !in IGNORED_COMMAND_TOKENS && !candidate.startsWith("!")) {
            return candidate
        }
    }
    return null
}

@Composable
private fun CountryPickerDialog(
    selected: CountryDialCode,
    onSelect: (CountryDialCode) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            PhoneCountryCodes.all
        } else {
            PhoneCountryCodes.all.filter {
                it.name.lowercase().contains(q) ||
                    it.iso.lowercase().contains(q) ||
                    it.dialCode.contains(q)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConfluoSurface,
        title = { Text("Seleziona prefisso", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Cerca paese o prefisso (es. Italia, +39)") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(300.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(filtered, key = { it.iso }) { country ->
                        val isSelected = country.iso == selected.iso
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (isSelected) ConfluoPrimary.copy(alpha = 0.16f) else Color.Transparent,
                                )
                                .clickable { onSelect(country) }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = "${country.flag}  ${country.name}",
                                color = ConfluoTextPrimary,
                                fontSize = 14.sp,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = country.dialCode,
                                color = if (isSelected) ConfluoPrimary else ConfluoTextSecondary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Chiudi", color = ConfluoTextSecondary)
            }
        },
    )
}
