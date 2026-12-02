package org.lineageos.pcroot

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import org.lineageos.pcroot.core.Choice
import org.lineageos.pcroot.ui.AppNames
import org.lineageos.pcroot.ui.PromptDialog
import org.lineageos.pcroot.ui.RootTheme

/** "Allow root access?" for an app that asked with no decision yet. Closing it denies this time. */
class PromptActivity : ComponentActivity() {
    private val requestId by lazy { intent.getIntExtra(EXTRA_ID, 0) }
    private var isAnswered = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uid = intent.getIntExtra(EXTRA_UID, -1)
        val command = intent.getStringExtra(EXTRA_COMMAND).orEmpty()
        if (!PromptBroker.isPending(requestId)) return finish()
        setContent {
            RootTheme {
                PromptDialog(AppNames.find(this, uid), command, ::onChoose)
            }
        }
    }

    private fun onChoose(choice: Choice) {
        isAnswered = true
        PromptBroker.complete(requestId, choice)
        finish()
    }

    override fun onDestroy() {
        if (!isAnswered) PromptBroker.complete(requestId, Choice.DENY_ONCE)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_UID = "uid"
        const val EXTRA_COMMAND = "command"
    }
}
