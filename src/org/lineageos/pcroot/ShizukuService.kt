package org.lineageos.pcroot

import android.content.Context
import android.content.pm.PackageManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import org.lineageos.pcroot.core.ControlReply
import org.lineageos.pcroot.core.ShizukuControl
import org.lineageos.pcroot.core.ShizukuState

/**
 * Shizuku for one user, from the system user's process (RootStateProvider): is it installed, is its server
 * running, and the start. The start is a control request to pc-rootd; nothing here names the starter.
 */
class ShizukuService(private val context: Context, private val store: FileRootStore) {
    fun readState(user: Int): ShizukuState {
        if (!isInstalled(user)) return ShizukuState.ABSENT
        val isRunning = send(ShizukuControl.OP_STATUS, user).word == STATUS_RUNNING
        return ShizukuState(true, isRunning, store.readShizukuBootUser() == user)
    }

    /** True when the server is up (or already was). */
    fun start(user: Int): Boolean = isInstalled(user) && send(ShizukuControl.OP_START, user).isAccepted

    fun setStartAtBoot(user: Int, isOn: Boolean) {
        if (isOn) store.setShizukuBootUser(user)
        else if (store.readShizukuBootUser() == user) store.setShizukuBootUser(null)
    }

    // Installed for the user and signed by the official certificate: anything else is not shown and not started.
    private fun isInstalled(user: Int): Boolean = runCatching {
        val info = context.packageManager.getPackageInfoAsUser(PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES, user)
        val signers = info.signingInfo?.apkContentsSigners.orEmpty()
        signers.isNotEmpty() && signers.all { ShizukuControl.isOfficialCertificate(it.toByteArray()) }
    }.getOrDefault(false)

    private fun send(op: Int, user: Int): ControlReply = runCatching {
        LocalSocket().use { socket ->
            socket.connect(LocalSocketAddress(SOCKET, LocalSocketAddress.Namespace.RESERVED))
            socket.soTimeout = TIMEOUT_MILLIS
            socket.outputStream.write(ShizukuControl.buildRequest(op, user))
            ShizukuControl.parseReply(socket.inputStream.readBytes())
        }
    }.getOrDefault(ControlReply(false, ""))

    companion object {
        const val PACKAGE = "moe.shizuku.privileged.api"
        private const val SOCKET = "pc_rootd"
        private const val STATUS_RUNNING = "running"
        private const val TIMEOUT_MILLIS = 40_000
    }
}
