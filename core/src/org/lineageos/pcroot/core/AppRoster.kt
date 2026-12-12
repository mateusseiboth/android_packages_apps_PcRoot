package org.lineageos.pcroot.core

/** One app (one uid) in the manager's list. */
data class AppRow(
    val uid: Int,
    val grant: Grant?,
    val lastRequestMillis: Long?,
    val requestCount: Int,
)

/**
 * Builds the list of apps that asked for root, from the stored decisions and the daemon's log. The system app id
 * (the manager itself, in any user) is not an app that asks: the manager's own requests, such as the Shizuku
 * start, stay in the log but never become a row.
 */
object AppRoster {
    private const val USER_RANGE = 100_000
    private const val SYSTEM_APP_ID = 1000

    private const val FIRST_APP_ID = 10_000

    private fun isSystemApp(uid: Int) = uid % USER_RANGE == SYSTEM_APP_ID

    private fun isInstalledApp(uid: Int, hasPackages: (Int) -> Boolean) =
        uid % USER_RANGE < FIRST_APP_ID || hasPackages(uid)

    /** The uids of apps (any user) whose package is gone: their decision has nothing left to apply to. */
    fun findGone(policy: Map<Int, Grant>, hasPackages: (Int) -> Boolean): List<Int> =
        policy.keys.filterNot { isInstalledApp(it, hasPackages) }

    /** [hasPackages] tells whether any package still has the uid; a row of an uninstalled app is not listed. */
    fun build(policy: Map<Int, Grant>, log: List<RootLogEntry>, hasPackages: (Int) -> Boolean): List<AppRow> {
        val byUid = log.groupBy { it.uid }
        val uids = (policy.keys + byUid.keys).filterNot(::isSystemApp)
            .filter { isInstalledApp(it, hasPackages) }.toSortedSet()
        return uids.map { uid ->
            val entries = byUid[uid].orEmpty()
            AppRow(uid, policy[uid], entries.maxOfOrNull { it.timeMillis }, entries.size)
        }.sortedWith(compareByDescending<AppRow> { it.lastRequestMillis ?: 0L }.thenBy { it.uid })
    }
}
