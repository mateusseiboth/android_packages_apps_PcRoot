package org.lineageos.pcroot

import java.io.File
import org.lineageos.pcroot.core.Grant
import org.lineageos.pcroot.core.PolicyCodec
import org.lineageos.pcroot.core.RootLog
import org.lineageos.pcroot.core.RootLogEntry

/** The files pc-rootd reads and writes in /data/misc/pcroot (created by pc-rootd.rc, owned by system). */
class RootStore(private val dir: File = File(STATE_DIR)) {
    private val enabledFile get() = File(dir, "enabled")
    private val policyFile get() = File(dir, "policy")
    private val logFile get() = File(dir, "log")

    fun isEnabled(): Boolean = runCatching { enabledFile.readText().trim() == "1" }.getOrDefault(false)

    fun setEnabled(enabled: Boolean) = writeAtomically(enabledFile, if (enabled) "1\n" else "0\n")

    @Synchronized
    fun readPolicy(): Map<Int, Grant> =
        runCatching { PolicyCodec.parse(policyFile.readText()) }.getOrDefault(emptyMap())

    fun findGrant(uid: Int): Grant? = readPolicy()[uid]

    @Synchronized
    fun setGrant(uid: Int, grant: Grant) =
        writeAtomically(policyFile, PolicyCodec.serialize(readPolicy() + (uid to grant)))

    @Synchronized
    fun removeGrant(uid: Int) = writeAtomically(policyFile, PolicyCodec.serialize(readPolicy() - uid))

    fun readLog(): List<RootLogEntry> {
        val older = runCatching { File(dir, "log.1").readText() }.getOrDefault("")
        val newer = runCatching { logFile.readText() }.getOrDefault("")
        return RootLog.parse(older + newer)
    }

    fun clearLog() {
        File(dir, "log.1").delete()
        logFile.writeText("")
    }

    private fun writeAtomically(target: File, text: String) {
        val temp = File(dir, "${target.name}.tmp")
        temp.writeText(text)
        temp.renameTo(target)
    }

    companion object {
        const val STATE_DIR = "/data/misc/pcroot"
    }
}
