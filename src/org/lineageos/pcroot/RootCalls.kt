package org.lineageos.pcroot

import android.content.Context
import android.net.Uri
import android.os.Bundle

/** Calls RootStateProvider, which runs once, in the system user's process, for every user. */
object RootCalls {
    private val URI: Uri = Uri.parse("content://${RootStateProvider.AUTHORITY}")

    fun call(context: Context, method: String, extras: Bundle = Bundle()): Bundle? =
        runCatching { context.contentResolver.call(URI, method, null, extras) }.getOrNull()
}
