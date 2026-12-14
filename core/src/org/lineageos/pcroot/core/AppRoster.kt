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

    /**
     * Whether the uid still belongs to what the decision or the log line was about. [findPackages] gives the
     * packages that own the uid now, overlays left out (an overlay has no process and takes a freed uid). A
     * [packageName] that is no longer among them means the uid went to another app.
     */
    private fun isInstalledApp(uid: Int, packageName: String?, findPackages: (Int) -> List<String>): Boolean {
        if (uid % USER_RANGE < FIRST_APP_ID) return true
        val packages = findPackages(uid)
        return packages.isNotEmpty() && (packageName == null || packageName in packages)
    }

    /** The uids of apps (any user) whose package is gone or replaced: their decision has nothing left to apply to. */
    fun findGone(policy: Map<Int, PolicyEntry>, findPackages: (Int) -> List<String>): List<Int> =
        policy.filterNot { isInstalledApp(it.key, it.value.packageName, findPackages) }.keys.toList()

    /**
     * Decisions stored before the policy kept the package, with the package that owns the uid now. They are
     * stamped with it on first sight, so from then on a reused uid does not inherit them.
     */
    fun findUnstamped(policy: Map<Int, PolicyEntry>, findPackages: (Int) -> List<String>): Map<Int, String> =
        policy.filter { it.value.packageName == null && it.key % USER_RANGE >= FIRST_APP_ID }
            .mapNotNull { (uid, _) -> findPackages(uid).firstOrNull()?.let { uid to it } }.toMap()

    /** A row of an uninstalled app is not listed, and a log line of another package that had the uid is not counted. */
    fun build(policy: Map<Int, PolicyEntry>, log: List<RootLogEntry>, findPackages: (Int) -> List<String>): List<AppRow> {
        val byUid = log.groupBy { it.uid }
        val uids = (policy.keys + byUid.keys).filterNot(::isSystemApp)
            .filter { isInstalledApp(it, policy[it]?.packageName, findPackages) }.toSortedSet()
        return uids.map { uid ->
            val entries = byUid[uid].orEmpty().filter { isOfCurrentOwner(it, uid, findPackages) }
            AppRow(uid, policy[uid]?.grant, entries.maxOfOrNull { it.timeMillis }, entries.size)
        }.filter { it.grant != null || it.requestCount > 0 }
            .sortedWith(compareByDescending<AppRow> { it.lastRequestMillis ?: 0L }.thenBy { it.uid })
    }

    private fun isOfCurrentOwner(entry: RootLogEntry, uid: Int, findPackages: (Int) -> List<String>) =
        entry.packageName == null || uid % USER_RANGE < FIRST_APP_ID || entry.packageName in findPackages(uid)
}
