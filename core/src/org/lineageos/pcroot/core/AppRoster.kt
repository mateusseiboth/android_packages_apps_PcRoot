package org.lineageos.pcroot.core

/** One app (one uid) in the manager's list. */
data class AppRow(
    val uid: Int,
    val grant: Grant?,
    val lastRequestMillis: Long?,
    val requestCount: Int,
)

/** Builds the list of apps that asked for root, from the stored decisions and the daemon's log. */
object AppRoster {
    fun build(policy: Map<Int, Grant>, log: List<RootLogEntry>): List<AppRow> {
        val byUid = log.groupBy { it.uid }
        val uids = (policy.keys + byUid.keys).toSortedSet()
        return uids.map { uid ->
            val entries = byUid[uid].orEmpty()
            AppRow(uid, policy[uid], entries.maxOfOrNull { it.timeMillis }, entries.size)
        }.sortedWith(compareByDescending<AppRow> { it.lastRequestMillis ?: 0L }.thenBy { it.uid })
    }
}
