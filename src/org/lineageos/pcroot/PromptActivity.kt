package org.lineageos.pcroot

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lineageos.pcroot.core.Choice
import org.lineageos.pcroot.ui.AppNames
import org.lineageos.pcroot.ui.PromptDialog
import org.lineageos.pcroot.ui.RootTheme

/**
 * "Allow root access?" for an app that asked with no decision yet. Closing it denies this time. It runs in the
 * user on screen, while PromptBroker waits in the system user's process: the answer goes through
 * RootStateProvider.
 */
class PromptActivity : ComponentActivity() {
    private val requestId by lazy { intent.getIntExtra(EXTRA_ID, 0) }
    private var isAnswered = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uid = intent.getIntExtra(EXTRA_UID, -1)
        val command = intent.getStringExtra(EXTRA_COMMAND).orEmpty()
        setContent {
            RootTheme {
                // A prompt opened after the broker gave up (no answer in time) has nothing to answer.
                LaunchedEffect(Unit) { if (!withContext(Dispatchers.IO) { isPending() }) finish() }
                PromptDialog(AppNames.find(this@PromptActivity, uid), command, ::onChoose)
            }
        }
    }

    private fun onChoose(choice: Choice) {
        isAnswered = true
        answer(choice)
        finish()
    }

    override fun onDestroy() {
        if (!isAnswered) answer(Choice.DENY_ONCE)
        super.onDestroy()
    }

    private fun isPending(): Boolean =
        RootCalls.call(this, RootStateProvider.METHOD_IS_PENDING, Bundle().apply {
            putInt(RootStateProvider.KEY_ID, requestId)
        })?.getBoolean(RootStateProvider.KEY_PENDING) ?: false

    private fun answer(choice: Choice) {
        RootCalls.call(this, RootStateProvider.METHOD_ANSWER, Bundle().apply {
            putInt(RootStateProvider.KEY_ID, requestId)
            putString(RootStateProvider.KEY_CHOICE, choice.name)
        })
    }

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_UID = "uid"
        const val EXTRA_COMMAND = "command"
    }
}
