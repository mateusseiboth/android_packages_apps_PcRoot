package org.lineageos.pcroot

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import org.lineageos.pcroot.core.Choice
import org.lineageos.pcroot.core.PolicyCodec
import org.lineageos.pcroot.core.findGrant

/**
 * Root's state for Settings and for the manager and prompt of every user. It runs once, in the system user's
 * process (singleUser), the only one that can read /data/misc/pcroot; the system app of any user may call it
 * (Settings in user 10 calls as uid 1010000), anyone else gets nothing.
 *   call("get_state")                            -> { enabled: Boolean }
 *   call("set_enabled", extras enabled)          -> { enabled: Boolean }
 *   call("get_policy") / call("get_log")         -> { text: String } (PolicyCodec / RootLog format)
 *   call("set_grant", extras uid, grant, package)        -> {}
 *   call("remove_grant", extras uid)             -> {}
 *   call("clear_log")                            -> {}
 *   call("is_pending", extras id)                -> { pending: Boolean }  (a prompt still waits)
 *   call("answer", extras id, choice)            -> {}                    (the person's choice)
 *   call("get_shizuku")                          -> { installed, running, boot: Boolean }  (for the caller's user)
 *   call("start_shizuku")                        -> { started: Boolean }  (pc-rootd runs it as root)
 *   call("set_shizuku_boot", extras boot)        -> {}                    (start it after every boot)
 */
class RootStateProvider : ContentProvider() {
    private val store get() = (context!!.applicationContext as RootApp).store as FileRootStore

    private val shizuku by lazy { ShizukuService(context!!, store) }

    private val methods: Map<String, (Bundle) -> Bundle> = mapOf(
        METHOD_GET_STATE to { _ -> buildState() },
        METHOD_SET_ENABLED to { extras ->
            store.setEnabled(extras.getBoolean(KEY_ENABLED))
            buildState()
        },
        METHOD_GET_POLICY to { _ -> buildText(PolicyCodec.serialize(store.readPolicy())) },
        METHOD_GET_LOG to { _ -> buildText(store.readLogText()) },
        METHOD_SET_GRANT to { extras ->
            findGrant(extras.getString(KEY_GRANT).orEmpty())?.let {
                store.setGrant(extras.getInt(KEY_UID), it, extras.getString(KEY_PACKAGE))
            }
            Bundle()
        },
        METHOD_REMOVE_GRANT to { extras ->
            store.removeGrant(extras.getInt(KEY_UID))
            Bundle()
        },
        METHOD_CLEAR_LOG to { _ ->
            store.clearLog()
            Bundle()
        },
        METHOD_IS_PENDING to { extras ->
            Bundle().apply { putBoolean(KEY_PENDING, PromptBroker.isPending(extras.getInt(KEY_ID))) }
        },
        METHOD_GET_SHIZUKU to { extras ->
            val state = shizuku.readState(extras.getInt(KEY_USER))
            Bundle().apply {
                putBoolean(KEY_INSTALLED, state.isInstalled)
                putBoolean(KEY_RUNNING, state.isRunning)
                putBoolean(KEY_BOOT, state.isStartAtBoot)
            }
        },
        METHOD_START_SHIZUKU to { extras ->
            Bundle().apply { putBoolean(KEY_STARTED, shizuku.start(extras.getInt(KEY_USER))) }
        },
        METHOD_SET_SHIZUKU_BOOT to { extras ->
            shizuku.setStartAtBoot(extras.getInt(KEY_USER), extras.getBoolean(KEY_BOOT))
            Bundle()
        },
        METHOD_ANSWER to { extras ->
            findChoice(extras.getString(KEY_CHOICE))?.let { PromptBroker.complete(extras.getInt(KEY_ID), it) }
            Bundle()
        },
    )

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (UserHandle.getAppId(Binder.getCallingUid()) != Process.SYSTEM_UID) return null
        // Shizuku is the caller's own: its user comes from the call, never from the extras.
        val own = Bundle(extras ?: Bundle()).apply { putInt(KEY_USER, UserHandle.getUserId(Binder.getCallingUid())) }
        return methods[method]?.invoke(own)
    }

    private fun buildState() = Bundle().apply { putBoolean(KEY_ENABLED, store.isEnabled()) }

    private fun buildText(text: String) = Bundle().apply { putString(KEY_TEXT, text) }

    private fun findChoice(name: String?): Choice? = Choice.values().firstOrNull { it.name == name }

    override fun onCreate() = true
    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0

    companion object {
        const val AUTHORITY = "org.lineageos.pcroot.state"
        const val METHOD_GET_STATE = "get_state"
        const val METHOD_SET_ENABLED = "set_enabled"
        const val METHOD_GET_POLICY = "get_policy"
        const val METHOD_GET_LOG = "get_log"
        const val METHOD_SET_GRANT = "set_grant"
        const val METHOD_REMOVE_GRANT = "remove_grant"
        const val METHOD_CLEAR_LOG = "clear_log"
        const val METHOD_IS_PENDING = "is_pending"
        const val METHOD_ANSWER = "answer"
        const val METHOD_GET_SHIZUKU = "get_shizuku"
        const val METHOD_START_SHIZUKU = "start_shizuku"
        const val METHOD_SET_SHIZUKU_BOOT = "set_shizuku_boot"
        const val KEY_USER = "user"
        const val KEY_INSTALLED = "installed"
        const val KEY_RUNNING = "running"
        const val KEY_STARTED = "started"
        const val KEY_BOOT = "boot"
        const val KEY_ENABLED = "enabled"
        const val KEY_TEXT = "text"
        const val KEY_UID = "uid"
        const val KEY_PACKAGE = "package"
        const val KEY_GRANT = "grant"
        const val KEY_ID = "id"
        const val KEY_PENDING = "pending"
        const val KEY_CHOICE = "choice"
    }
}
