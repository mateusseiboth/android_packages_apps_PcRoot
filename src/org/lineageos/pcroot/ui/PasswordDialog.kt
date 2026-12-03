package org.lineageos.pcroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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
enum class PasswordMode(val title: Int, val hasConfirm: Boolean) {
    VERIFY(R.string.password_title_verify, false),
    CREATE(R.string.password_title_create, true),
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
        title = { Text(stringResource(mode.title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                message?.let { Text(it) }
                PasswordField(R.string.password_field, password, !isBusy) { password = it; error = null }
                if (mode.hasConfirm) PasswordField(R.string.password_confirm_field, confirm, !isBusy) { confirm = it; error = null }
                error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = ::submit, enabled = !isBusy) { Text(stringResource(R.string.password_ok)) } },
        dismissButton = { TextButton(onClick = onCancel, enabled = !isBusy) { Text(stringResource(R.string.password_cancel)) } },
    )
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
        modifier = Modifier,
    )
}
