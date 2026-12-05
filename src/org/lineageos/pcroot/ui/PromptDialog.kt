package org.lineageos.pcroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import org.lineageos.pcroot.R
import org.lineageos.pcroot.core.Choice

/** The question: who asks, for what, and three answers. */
@Composable
fun PromptDialog(appName: String, command: String, onChoose: (Choice) -> Unit) {
    AlertDialog(
        onDismissRequest = { onChoose(Choice.DENY_ONCE) },
        icon = { Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(stringResource(R.string.prompt_title, appName), style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.prompt_message))
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                    Text(
                        command,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ onChoose(Choice.ALLOW_ONCE) }) { Text(stringResource(R.string.prompt_allow_once)) }
                Button({ onChoose(Choice.ALLOW_ALWAYS) }) { Text(stringResource(R.string.prompt_allow_always)) }
            }
        },
        dismissButton = {
            TextButton({ onChoose(Choice.DENY_ALWAYS) }) { Text(stringResource(R.string.prompt_deny)) }
        },
    )
}
