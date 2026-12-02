package org.lineageos.pcroot

import android.app.Service
import android.content.Intent
import android.os.IBinder

/** Does nothing: starting it makes Android start the process, and the process opens the socket. */
class PromptService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
