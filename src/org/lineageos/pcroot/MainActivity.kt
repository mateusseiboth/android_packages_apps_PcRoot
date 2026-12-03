package org.lineageos.pcroot

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import org.lineageos.pcroot.ui.RootScreen
import org.lineageos.pcroot.ui.RootTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as RootApp
        setContent {
            RootTheme {
                RootScreen(app.store, app.passwords)
            }
        }
    }
}
