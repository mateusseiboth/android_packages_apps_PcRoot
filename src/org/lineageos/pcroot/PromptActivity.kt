package org.lineageos.pcroot

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.lineageos.pcroot.core.Choice
import org.lineageos.pcroot.ui.AppNames
import org.lineageos.pcroot.ui.PasswordDialog
import org.lineageos.pcroot.ui.PasswordMode
import org.lineageos.pcroot.ui.PromptDialog
import org.lineageos.pcroot.ui.RootTheme

/**
 * "Allow root access?" for an app that asked with no decision yet. Closing it denies this time. It runs in the
 * user on screen, while PromptBroker waits in the system user's process: the answer goes through
 * RootStateProvider. While the password option is on, Allow once and Always allow first ask for it: a wrong
 * password or a cancel denies.
 */
class PromptActivity : ComponentActivity() {
    private val requestId by lazy { intent.getIntExtra(EXTRA_ID, 0) }
    private var isAnswered = false
    private var choiceToConfirm by mutableStateOf<Choice?>(null)
    private val passwords by lazy { (application as RootApp).passwords }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uid = intent.getIntExtra(EXTRA_UID, -1)
        val command = intent.getStringExtra(EXTRA_COMMAND).orEmpty()
        setContent {
            RootTheme {
                LaunchedEffect(Unit) { finishWhenBrokerGivesUp() }
                val appName = AppNames.find(this@PromptActivity, uid)
                val packageName = AppNames.findPackage(this@PromptActivity, uid)
                val choice = choiceToConfirm
                if (choice == null) PromptDialog(appName, packageName, command, ::onChoose) else PasswordDialog(
                    mode = PasswordMode.VERIFY,
                    message = stringResource(R.string.password_message_prompt, appName),
                    isRetryAllowed = false,
                    onSubmit = passwords::isMatch,
                    onResult = { isAccepted -> answer(if (isAccepted) choice else Choice.DENY_ONCE) },
                    onCancel = { answer(Choice.DENY_ONCE) },
                )
            }
        }
    }

    private fun onChoose(choice: Choice) {
        val isPasswordNeeded = choice.isAllow && passwords.isRequired()
        if (isPasswordNeeded) choiceToConfirm = choice else answer(choice)
    }

    /**
     * The broker stops waiting after its timeout (no answer is a denial), and a prompt opened after that has
     * nothing to answer: the prompt must not outlive it.
     */
    private suspend fun finishWhenBrokerGivesUp() {
        while (withContext(Dispatchers.IO) { isPending() }) delay(POLL_MILLIS)
        finish()
    }

    private fun answer(choice: Choice) {
        isAnswered = true
        sendAnswer(choice)
        finish()
    }

    override fun onDestroy() {
        if (!isAnswered) sendAnswer(Choice.DENY_ONCE)
        super.onDestroy()
    }

    private fun isPending(): Boolean =
        RootCalls.call(this, RootStateProvider.METHOD_IS_PENDING, Bundle().apply {
            putInt(RootStateProvider.KEY_ID, requestId)
        })?.getBoolean(RootStateProvider.KEY_PENDING) ?: false

    private fun sendAnswer(choice: Choice) {
        RootCalls.call(this, RootStateProvider.METHOD_ANSWER, Bundle().apply {
            putInt(RootStateProvider.KEY_ID, requestId)
            putString(RootStateProvider.KEY_CHOICE, choice.name)
        })
    }

    companion object {
        private const val POLL_MILLIS = 1000L
        const val EXTRA_ID = "id"
        const val EXTRA_UID = "uid"
        const val EXTRA_COMMAND = "command"
    }
}
