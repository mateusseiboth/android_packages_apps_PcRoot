package org.lineageos.pcroot.ui

import android.content.Context
import org.lineageos.pcroot.CallerPackages

/** The name shown for a uid: its first package's label (an overlay never counts), or the uid itself. */
object AppNames {
    fun find(context: Context, uid: Int): String {
        val packageName = CallerPackages.find(context, uid).firstOrNull() ?: return "uid $uid"
        return findLabel(context, packageName)
    }

    /** The label of a package, or its name when it is not installed any more. */
    fun findLabel(context: Context, packageName: String): String {
        val pm = context.packageManager
        return runCatching { pm.getApplicationInfo(packageName, 0).loadLabel(pm).toString() }
            .getOrDefault(packageName)
    }

    /** The uid's first package, for its icon; null for a uid with no package (a shell, a system uid). */
    fun findPackage(context: Context, uid: Int): String? = CallerPackages.find(context, uid).firstOrNull()

    fun findPackages(context: Context, uid: Int): String =
        CallerPackages.find(context, uid).joinToString(", ")
}
