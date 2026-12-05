package org.lineageos.pcroot.ui

import android.content.Context

/** The name shown for a uid: its first package's label, or the uid itself. */
object AppNames {
    fun find(context: Context, uid: Int): String {
        val pm = context.packageManager
        val packageName = pm.getPackagesForUid(uid)?.firstOrNull() ?: return "uid $uid"
        return runCatching { pm.getApplicationInfo(packageName, 0).loadLabel(pm).toString() }
            .getOrDefault(packageName)
    }

    /** The uid's first package, for its icon; null for a uid with no package (a shell, a system uid). */
    fun findPackage(context: Context, uid: Int): String? = context.packageManager.getPackagesForUid(uid)?.firstOrNull()

    fun findPackages(context: Context, uid: Int): String =
        context.packageManager.getPackagesForUid(uid)?.joinToString(", ").orEmpty()
}
