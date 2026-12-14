package org.lineageos.pcroot

import android.content.Context
import android.content.pm.PackageInfo
import android.os.UserHandle

/**
 * The packages that own a uid and can be a caller. A runtime resource overlay has no process and Android gives
 * it any uid an uninstalled app left free, so it must never stand for that uid: a uid with only overlays is a
 * uid with no app (the decision stored for it is stale, issue #329).
 */
object CallerPackages {
    fun find(context: Context, uid: Int): List<String> {
        val pm = context.packageManager
        return pm.getPackagesForUid(uid).orEmpty().filterNot { isOverlay(context, it, uid) }
    }

    // A package that cannot be read is kept: better a stale row than a lost grant.
    private fun isOverlay(context: Context, packageName: String, uid: Int): Boolean =
        runCatching { readInfo(context, packageName, uid).overlayTarget != null }.getOrDefault(false)

    private fun readInfo(context: Context, packageName: String, uid: Int): PackageInfo =
        context.packageManager.getPackageInfoAsUser(packageName, 0, UserHandle.getUserId(uid))
}
