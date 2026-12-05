package org.lineageos.pcroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.lineageos.pcroot.R
import org.lineageos.pcroot.core.Choice

/** The question: who asks, for what, and three answers. */
@Composable
fun PromptDialog(appName: String, packageName: String?, command: String, onChoose: (Choice) -> Unit) {
    AlertDialog(
        onDismissRequest = { onChoose(Choice.DENY_ONCE) },
        icon = {
            IconBadge(
                Icons.Filled.AdminPanelSettings,
                size = 56.dp,
                shape = RoundedCornerShape(18.dp),
                container = MaterialTheme.colorScheme.errorContainer,
                content = MaterialTheme.colorScheme.onErrorContainer,
            )
        },
        title = {
            Text(
                stringResource(R.string.prompt_title, appName),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                AppCard(appName, packageName)
                Text(stringResource(R.string.prompt_message), style = MaterialTheme.typography.bodyMedium)
                CommandBox(command)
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

/** Who is asking: the app's icon, its name and its package. */
@Composable
private fun AppCard(appName: String, packageName: String?) {
    Surface(shape = RowShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(packageName, appName, size = 44.dp)
            Spacer(Modifier.width(14.dp))
            Column {
                Text(appName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                packageName?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** The command, in monospace on an inverse tonal box; long commands scroll. */
@Composable
private fun CommandBox(command: String) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Icon(Icons.Outlined.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                command,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
            )
        }
    }
}
