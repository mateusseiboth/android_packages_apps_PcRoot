package org.lineageos.pcroot.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The control request pc-rootd takes from the manager (daemon/src/proto.h, pc_root_control): magic, operation
 * and user, three native-endian 32 bit words. It names no path and no command; the daemon resolves the starter.
 */
object ShizukuControl {
    private const val MAGIC = 0x50435332
    const val OP_STATUS = 1
    const val OP_START = 2

    fun buildRequest(op: Int, user: Int): ByteArray =
        ByteBuffer.allocate(12).order(ByteOrder.nativeOrder()).putInt(MAGIC).putInt(op).putInt(user).array()

    /** The daemon's answer: `A` or `D` and a short word. Anything else, or nothing, is a failure. */
    fun parseReply(bytes: ByteArray): ControlReply {
        val text = String(bytes, Charsets.UTF_8)
        return ControlReply(text.firstOrNull() == 'A', text.drop(1))
    }
}

data class ControlReply(val isAccepted: Boolean, val word: String)

/** What the manager shows about Shizuku for one user. */
data class ShizukuState(val isInstalled: Boolean, val isRunning: Boolean, val isStartAtBoot: Boolean) {
    companion object {
        val ABSENT = ShizukuState(false, false, false)
    }
}
