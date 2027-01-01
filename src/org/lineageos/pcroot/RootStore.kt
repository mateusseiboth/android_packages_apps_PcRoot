package org.lineageos.pcroot

import android.content.Context
import android.os.Bundle
import android.system.Os
import java.io.File
import org.lineageos.pcroot.core.Grant
import org.lineageos.pcroot.core.PolicyEntry
import org.lineageos.pcroot.core.PolicyCodec
import org.lineageos.pcroot.core.RootLog
import org.lineageos.pcroot.core.RootLogEntry

/** Root's state: the on/off switch, the decision per uid and the log of root use. */
interface RootStore {
    fun isEnabled(): Boolean

    fun setEnabled(enabled: Boolean)

    fun readPolicy(): Map<Int, PolicyEntry>

    fun findGrant(uid: Int): Grant? = readPolicy()[uid]?.grant

    fun setGrant(uid: Int, grant: Grant, packageName: String?)

    fun removeGrant(uid: Int)

    fun readLog(): List<RootLogEntry>

    fun clearLog()
}

/** The files pc-rootd reads and writes in /data/misc/pcroot (created by pc-rootd.rc, owned by system). */
class FileRootStore(private val dir: File = File(STATE_DIR)) : RootStore {
    private val enabledFile get() = File(dir, "enabled")
    private val policyFile get() = File(dir, "policy")
    private val logFile get() = File(dir, "log")

    override fun isEnabled(): Boolean = runCatching { enabledFile.readText().trim() == "1" }.getOrDefault(false)

    override fun setEnabled(enabled: Boolean) = writeAtomically(enabledFile, if (enabled) "1\n" else "0\n")

    @Synchronized
    override fun readPolicy(): Map<Int, PolicyEntry> =
        runCatching { PolicyCodec.parse(policyFile.readText()) }.getOrDefault(emptyMap())

    @Synchronized
    override fun setGrant(uid: Int, grant: Grant, packageName: String?) =
        writeAtomically(policyFile, PolicyCodec.serialize(readPolicy() + (uid to PolicyEntry(grant, packageName))))

    @Synchronized
    override fun removeGrant(uid: Int) = writeAtomically(policyFile, PolicyCodec.serialize(readPolicy() - uid))

    override fun readLog(): List<RootLogEntry> = RootLog.parse(readLogText())

    /** Both log files, oldest first, as pc-rootd writes them. */
    fun readLogText(): String {
        val older = runCatching { File(dir, "log.1").readText() }.getOrDefault("")
        val newer = runCatching { logFile.readText() }.getOrDefault("")
        return older + newer
    }

    /** The user whose Shizuku pc-rootd starts after boot (file `shizuku-boot`), or null for none. */
    fun readShizukuBootUser(): Int? =
        runCatching { File(dir, "shizuku-boot").readText().trim().toInt() }.getOrNull()

    fun setShizukuBootUser(user: Int?) {
        if (user == null) File(dir, "shizuku-boot").delete()
        else writeAtomically(File(dir, "shizuku-boot"), "$user\n")
    }

    override fun clearLog() {
        File(dir, "log.1").delete()
        logFile.writeText("")
    }

    // A temp file left by another user's process (before the provider) is not ours to write: remove it first.
    // pc-rootd reads these files as root in group system, and SELinux refuses it CAP_DAC_OVERRIDE: the app's default
    // mode 0600 kept it from the switch and the decisions, so the file gets 0640 before it takes the name.
    private fun writeAtomically(target: File, text: String) {
        val temp = File(dir, "${target.name}.tmp")
        temp.delete()
        temp.writeText(text)
        runCatching { Os.chmod(temp.path, SHARED_MODE) }
        temp.renameTo(target)
    }

    companion object {
        const val STATE_DIR = "/data/misc/pcroot"
        private const val SHARED_MODE = 416 // 0640
    }
}

/**
 * The same state for a user other than the system user: its process runs as that user's system uid (for
 * example 1010000), which cannot read /data/misc/pcroot, so it asks RootStateProvider in the system user's
 * process.
 */
class RemoteRootStore(private val context: Context) : RootStore {
    override fun isEnabled(): Boolean =
        RootCalls.call(context, RootStateProvider.METHOD_GET_STATE)?.getBoolean(RootStateProvider.KEY_ENABLED) ?: false

    override fun setEnabled(enabled: Boolean) {
        RootCalls.call(context, RootStateProvider.METHOD_SET_ENABLED, Bundle().apply {
            putBoolean(RootStateProvider.KEY_ENABLED, enabled)
        })
    }

    override fun readPolicy(): Map<Int, PolicyEntry> =
        readText(RootStateProvider.METHOD_GET_POLICY)?.let(PolicyCodec::parse) ?: emptyMap()

    override fun setGrant(uid: Int, grant: Grant, packageName: String?) {
        RootCalls.call(context, RootStateProvider.METHOD_SET_GRANT, Bundle().apply {
            putInt(RootStateProvider.KEY_UID, uid)
            putString(RootStateProvider.KEY_PACKAGE, packageName)
            putString(RootStateProvider.KEY_GRANT, grant.word)
        })
    }

    override fun removeGrant(uid: Int) {
        RootCalls.call(context, RootStateProvider.METHOD_REMOVE_GRANT, Bundle().apply {
            putInt(RootStateProvider.KEY_UID, uid)
        })
    }

    override fun readLog(): List<RootLogEntry> = RootLog.parse(readText(RootStateProvider.METHOD_GET_LOG).orEmpty())

    override fun clearLog() {
        RootCalls.call(context, RootStateProvider.METHOD_CLEAR_LOG)
    }

    private fun readText(method: String): String? =
        RootCalls.call(context, method)?.getString(RootStateProvider.KEY_TEXT)
}
