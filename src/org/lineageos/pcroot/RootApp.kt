package org.lineageos.pcroot

import android.app.Application
import android.os.Process
import java.io.File

/**
 * Persistent in the system user: starts with the system and keeps the daemon's question socket open. In other
 * users (the person's, with a headless system user) the app only shows the manager and the prompt, and reaches
 * the state through RootStateProvider. The root password is the user's own: the prompt and the manager of the
 * user on screen check it.
 */
class RootApp : Application() {
    val store: RootStore by lazy { if (isSystemUser()) FileRootStore() else RemoteRootStore(this) }
    val passwords by lazy { PasswordStore(File(filesDir, "password")) }

    override fun onCreate() {
        super.onCreate()
        if (!isSystemUser()) return
        PromptServer(this, store).start()
        GrantPruner(this, store).start()
    }

    private fun isSystemUser(): Boolean = Process.myUserHandle().isSystem
}
