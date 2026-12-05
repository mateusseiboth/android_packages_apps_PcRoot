package org.lineageos.pcroot.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lineageos.pcroot.R
import org.lineageos.pcroot.core.PasswordProblem
import org.lineageos.pcroot.core.PasswordRules

/** Ask for the password that exists (VERIFY) or for a new one, typed twice (CREATE). */
enum class PasswordMode(val title: Int, val hasConfirm: Boolean, val icon: ImageVector) {
    VERIFY(R.string.password_title_verify, false, Icons.Outlined.Lock),
    CREATE(R.string.password_title_create, true, Icons.Outlined.Password),
}

private val PROBLEM_TEXTS = mapOf(
    PasswordProblem.TOO_SHORT to R.string.password_too_short,
    PasswordProblem.MISMATCH to R.string.password_mismatch,
)

/**
 * [onSubmit] runs off the main thread (the hash is slow on purpose) and says whether the password was accepted.
 * [onResult] gets true when it was. When it was not, the dialog shows "Wrong password." and stays open if
 * [isRetryAllowed], else it reports false at once. [onCancel] is the person closing the dialog.
 */
@Composable
fun PasswordDialog(
    mode: PasswordMode,
    message: String?,
    isRetryAllowed: Boolean,
    onSubmit: (String) -> Boolean,
    onResult: (Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<Int?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun submit() {
        val problem = if (mode.hasConfirm) PasswordRules.findProblem(password, confirm) else null
        error = problem?.let(PROBLEM_TEXTS::getValue)
        if (problem != null) return
        isBusy = true
        scope.launch {
            val isAccepted = withContext(Dispatchers.IO) { onSubmit(password) }
            isBusy = false
            if (isAccepted || !isRetryAllowed) return@launch onResult(isAccepted)
            error = R.string.password_wrong
            password = ""
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onCancel() },
        icon = {
            IconBadge(
                mode.icon,
                size = 56.dp,
                shape = RoundedCornerShape(18.dp),
                container = MaterialTheme.colorScheme.primaryContainer,
                content = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        },
        title = { Text(stringResource(mode.title), fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.animateContentSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                PasswordField(R.string.password_field, password, !isBusy) { password = it; error = null }
                if (mode.hasConfirm) PasswordField(R.string.password_confirm_field, confirm, !isBusy) { confirm = it; error = null }
                error?.let { ErrorLine(it) }
            }
        },
        confirmButton = {
            Button(onClick = ::submit, enabled = !isBusy) {
                if (isBusy) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.password_ok))
            }
        },
        dismissButton = { TextButton(onClick = onCancel, enabled = !isBusy) { Text(stringResource(R.string.password_cancel)) } },
    )
}

/** What is wrong with the password, in the error color with an icon. */
@Composable
private fun ErrorLine(text: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun PasswordField(label: Int, value: String, isEnabled: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(label)) },
        singleLine = true,
        enabled = isEnabled,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        shape = RowShape,
        modifier = Modifier.fillMaxWidth(),
    )
}
