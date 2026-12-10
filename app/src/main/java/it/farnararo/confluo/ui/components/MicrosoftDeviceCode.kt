package it.farnararo.confluo.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary
import java.net.URI

internal data class MicrosoftDeviceCode(val verificationUrl: String, val userCode: String)

private val DEVICE_CODE_MESSAGE = Regex("Accesso Microsoft: apri (https://\\S+) e inserisci il codice `([^`]+)`")

internal fun parseMicrosoftDeviceCode(botMessage: String?): MicrosoftDeviceCode? {
    val lastParagraph = botMessage?.substringAfterLast("\n\n") ?: return null
    val match = DEVICE_CODE_MESSAGE.find(lastParagraph) ?: return null
    val verificationUrl = match.groupValues[1]
    if (!isMicrosoftSignInUrl(verificationUrl)) return null
    return MicrosoftDeviceCode(verificationUrl = verificationUrl, userCode = match.groupValues[2])
}

private val MICROSOFT_SIGN_IN_DOMAINS = listOf("microsoft.com", "live.com", "microsoftonline.com")

private fun isMicrosoftSignInUrl(url: String): Boolean {
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    val host = uri.host?.lowercase() ?: return false
    return uri.scheme == "https" &&
        uri.userInfo == null &&
        MICROSOFT_SIGN_IN_DOMAINS.any { domain -> host == domain || host.endsWith(".$domain") }
}

@Composable
internal fun MicrosoftDeviceCodePanel(deviceCode: MicrosoftDeviceCode) {
    val clipboardManager = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    var copied by remember(deviceCode.userCode) { mutableStateOf(false) }
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        SelectionContainer {
            Text(
                text = deviceCode.userCode,
                color = ConfluoTextPrimary,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 24.sp,
                letterSpacing = 2.sp,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    clipboardManager.setText(AnnotatedString(deviceCode.userCode))
                    copied = true
                },
            ) {
                Text(if (copied) "Copiato" else "Copia codice")
            }
            OutlinedButton(onClick = { runCatching { uriHandler.openUri(deviceCode.verificationUrl) } }) {
                Text("Apri pagina di accesso")
            }
        }
        Text(text = "In attesa dell'accesso su Microsoft…", color = ConfluoTextSecondary, fontSize = 12.sp)
    }
}
