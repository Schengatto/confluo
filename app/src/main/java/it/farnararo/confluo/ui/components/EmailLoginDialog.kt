package it.farnararo.confluo.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.farnararo.confluo.ui.theme.ConfluoError
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary

@Stable
internal class EmailLoginFormState {
    var email by mutableStateOf("")
    var password by mutableStateOf("")
    var imapHost by mutableStateOf("")
    var smtpHost by mutableStateOf("")
    var smtpPort by mutableStateOf<Int?>(null)
    var advancedExpanded by mutableStateOf(false)

    val isValid: Boolean get() = isEmailLoginInputValid(email, password)

    fun toLoginCommand(): String = buildEmailLoginCommand(email, password, imapHost, smtpHost, smtpPort)
}

@Composable
internal fun EmailLoginDialog(
    form: EmailLoginFormState,
    errorMessage: String?,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConfluoSurface,
        titleContentColor = ConfluoTextPrimary,
        textContentColor = ConfluoTextPrimary,
        title = { Text("Collega Email") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Usa una password per le app (Gmail, iCloud, Yahoo). Outlook e Microsoft 365 non sono supportati.",
                    color = ConfluoTextSecondary,
                    fontSize = 12.sp,
                )
                if (!errorMessage.isNullOrBlank()) {
                    Text(text = errorMessage, color = ConfluoError, fontSize = 12.sp)
                }
                OutlinedTextField(
                    value = form.email,
                    onValueChange = { form.email = it },
                    label = { Text("Indirizzo email") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = form.password,
                    onValueChange = { form.password = it },
                    label = { Text("Password per le app") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { form.advancedExpanded = !form.advancedExpanded }) {
                    Text(if (form.advancedExpanded) "Nascondi server avanzati" else "Server avanzati")
                }
                if (form.advancedExpanded) {
                    EmailAdvancedServerFields(form)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(form.toLoginCommand()) },
                enabled = form.isValid,
                colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
            ) {
                Text("Collega")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Annulla", color = ConfluoTextSecondary)
            }
        },
    )
}

@Composable
private fun EmailAdvancedServerFields(form: EmailLoginFormState) {
    OutlinedTextField(
        value = form.imapHost,
        onValueChange = { form.imapHost = it },
        label = { Text("Server IMAP (es. imap.gmail.com)") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = form.smtpHost,
        onValueChange = { form.smtpHost = it },
        label = { Text("Server SMTP (es. smtp.gmail.com)") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
    Text(text = "Porta SMTP", color = ConfluoTextSecondary, fontSize = 12.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        EMAIL_SMTP_PORTS.forEach { port ->
            FilterChip(
                selected = form.smtpPort == port,
                onClick = { form.smtpPort = if (form.smtpPort == port) null else port },
                label = { Text(port.toString()) },
            )
        }
    }
}
