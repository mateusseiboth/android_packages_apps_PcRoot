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

    private fun isSystemApp(uid: Int) = uid % USER_RANGE == SYSTEM_APP_ID

    fun build(policy: Map<Int, Grant>, log: List<RootLogEntry>): List<AppRow> {
        val byUid = log.groupBy { it.uid }
        val uids = (policy.keys + byUid.keys).filterNot(::isSystemApp).toSortedSet()
        return uids.map { uid ->
            val entries = byUid[uid].orEmpty()
            AppRow(uid, policy[uid], entries.maxOfOrNull { it.timeMillis }, entries.size)
        }.sortedWith(compareByDescending<AppRow> { it.lastRequestMillis ?: 0L }.thenBy { it.uid })
    }
}
