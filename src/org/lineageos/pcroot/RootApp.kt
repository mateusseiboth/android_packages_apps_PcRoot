package org.lineageos.pcroot

import android.app.Application

/** Persistent: starts with the system and keeps the daemon's question socket open. */
class RootApp : Application() {
    val store = RootStore()

    override fun onCreate() {
        super.onCreate()
        PromptServer(this, store).start()
    }
}
