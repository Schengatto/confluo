package it.farnararo.confluo.ui.components

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary
import java.util.Calendar

@Composable
fun ScheduleTimeDialog(
    title: String,
    subtitle: String? = null,
    onSelectTimestamp: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current

    fun openCustomPicker() {
        val now = Calendar.getInstance()
        DatePickerDialog(
            context,
            { _, year, month, day ->
                TimePickerDialog(
                    context,
                    { _, hour, minute ->
                        val chosen = Calendar.getInstance().apply {
                            set(year, month, day, hour, minute, 0)
                            set(Calendar.MILLISECOND, 0)
                        }.timeInMillis
                        if (chosen > System.currentTimeMillis()) {
                            onSelectTimestamp(chosen)
                        }
                    },
                    now.get(Calendar.HOUR_OF_DAY),
                    now.get(Calendar.MINUTE),
                    true,
                ).show()
            },
            now.get(Calendar.YEAR),
            now.get(Calendar.MONTH),
            now.get(Calendar.DAY_OF_MONTH),
        ).apply {
            datePicker.minDate = System.currentTimeMillis() - 1000L
        }.show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConfluoSurface,
        titleContentColor = ConfluoTextPrimary,
        textContentColor = ConfluoTextPrimary,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        color = ConfluoTextSecondary,
                        fontSize = 13.sp,
                    )
                }
                OutlinedButton(
                    onClick = { onSelectTimestamp(System.currentTimeMillis() + 15 * 60_000L) },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Tra 15 minuti", color = ConfluoTextPrimary)
                }
                OutlinedButton(
                    onClick = { onSelectTimestamp(System.currentTimeMillis() + 60 * 60_000L) },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Tra 1 ora", color = ConfluoTextPrimary)
                }
                OutlinedButton(
                    onClick = {
                        val cal = Calendar.getInstance().apply {
                            add(Calendar.DAY_OF_YEAR, 1)
                            set(Calendar.HOUR_OF_DAY, 9)
                            set(Calendar.MINUTE, 0)
                            set(Calendar.SECOND, 0)
                            set(Calendar.MILLISECOND, 0)
                        }
                        onSelectTimestamp(cal.timeInMillis)
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Domani alle 09:00", color = ConfluoTextPrimary)
                }
                OutlinedButton(
                    onClick = { openCustomPicker() },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ConfluoPrimary),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Scegli data e ora…", color = ConfluoPrimary, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Annulla", color = ConfluoTextSecondary)
            }
        },
    )
}
