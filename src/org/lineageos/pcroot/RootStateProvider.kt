package org.lineageos.pcroot

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

/**
 * The Root access switch for Settings (same system uid; anyone else gets nothing).
 *   call("get_state")                       -> { enabled: Boolean }
 *   call("set_enabled", extras enabled)     -> { enabled: Boolean }
 */
class RootStateProvider : ContentProvider() {
    private val store get() = (context!!.applicationContext as RootApp).store

    private val methods: Map<String, (Bundle?) -> Bundle> = mapOf(
        METHOD_GET_STATE to { _ -> buildState() },
        METHOD_SET_ENABLED to { extras ->
            store.setEnabled(extras?.getBoolean(KEY_ENABLED) ?: false)
            buildState()
        },
    )

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (Binder.getCallingUid() != Process.SYSTEM_UID) return null
        return methods[method]?.invoke(extras)
    }

    private fun buildState() = Bundle().apply { putBoolean(KEY_ENABLED, store.isEnabled()) }

    override fun onCreate() = true
    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0

    companion object {
        const val METHOD_GET_STATE = "get_state"
        const val METHOD_SET_ENABLED = "set_enabled"
        const val KEY_ENABLED = "enabled"
    }
}
