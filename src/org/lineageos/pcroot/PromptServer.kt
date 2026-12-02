package org.lineageos.pcroot

import android.content.Context
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Process
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import org.lineageos.pcroot.core.Choice
import org.lineageos.pcroot.core.PromptRequest

/**
 * Listens on the abstract socket pc-rootd connects to. Only root may ask: any other uid is closed without
 * an answer (an app cannot make the manager show a prompt or store a decision).
 */
class PromptServer(private val context: Context, private val store: RootStore) {
    fun start() {
        Thread(::acceptForever, "pcroot-prompt").apply { isDaemon = true }.start()
    }

    private fun acceptForever() {
        val server = runCatching { LocalServerSocket(SOCKET_NAME) }.getOrElse {
            Log.e(TAG, "cannot listen", it)
            return
        }
        while (true) {
            val client = runCatching { server.accept() }.getOrNull() ?: continue
            Thread({ serve(client) }, "pcroot-ask").start()
        }
    }

    private fun serve(client: LocalSocket) = client.use {
        if (it.peerCredentials.uid != Process.ROOT_UID) return
        val line = BufferedReader(InputStreamReader(it.inputStream)).readLine() ?: return
        val request = PromptRequest.parse(line) ?: return
        val choice = runCatching { PromptBroker.ask(context, store, request) }.getOrDefault(Choice.DENY_ONCE)
        it.outputStream.write("${choice.reply}\n".toByteArray())
    }

    companion object {
        const val SOCKET_NAME = "pcroot-prompt"
        private const val TAG = "PcRoot"
    }
}
