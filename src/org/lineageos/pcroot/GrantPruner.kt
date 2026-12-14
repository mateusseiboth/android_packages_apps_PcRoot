package org.lineageos.pcroot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import org.lineageos.pcroot.core.AppRoster

/**
 * Drops the decision of an app that is gone. The broadcast arrives once per user with the uid of that user
 * (1010153 is app id 10153 in user 10), so the grant of user 10's copy is not the grant of user 0's. An update
 * is not a removal: it sends no PACKAGE_FULLY_REMOVED (EXTRA_REPLACING is checked anyway), and a uid that
 * another package still shares keeps its decision. A uid left with only a resource overlay is gone, and a
 * decision whose package no longer owns the uid is dropped (Android reuses uids). Removals missed while the app was not running are caught
 * by [prune] at start.
 */
class GrantPruner(private val context: Context, private val store: RootStore) {
    fun start() {
        Thread(::prune, "pcroot-prune").start()
        val filter = IntentFilter(Intent.ACTION_PACKAGE_FULLY_REMOVED).apply { addDataScheme("package") }
        context.registerReceiverForAllUsers(onRemoved, filter, null, null)
    }

    fun prune() {
        val policy = store.readPolicy()
        AppRoster.findGone(policy, ::findPackages).forEach(store::removeGrant)
        // A decision from before the policy kept the package is stamped with its owner now, never trusted blindly later.
        AppRoster.findUnstamped(policy, ::findPackages).forEach { (uid, packageName) ->
            policy[uid]?.let { store.setGrant(uid, it.grant, packageName) }
        }
    }

    private val onRemoved = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
            val uid = intent.getIntExtra(Intent.EXTRA_UID, -1)
            if (uid < 0 || hasPackages(uid)) return
            val pending = goAsync()
            Thread {
                runCatching { store.removeGrant(uid) }
                pending.finish()
            }.start()
        }
    }

    private fun hasPackages(uid: Int): Boolean = findPackages(uid).isNotEmpty()

    private fun findPackages(uid: Int): List<String> = CallerPackages.find(context, uid)
}
