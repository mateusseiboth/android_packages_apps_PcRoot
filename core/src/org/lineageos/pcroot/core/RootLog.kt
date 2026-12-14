package org.lineageos.pcroot.core

/**
 * One line of the daemon's log: `epochMillis<TAB>uid<TAB>outcome<TAB>command<TAB>package`. The package is the
 * caller as the daemon saw it; it is null on a line written before the log kept it.
 */
data class RootLogEntry(
    val timeMillis: Long,
    val uid: Int,
    val outcome: Outcome,
    val command: String,
    val packageName: String? = null,
)

/** What the daemon wrote as the outcome of a request. */
enum class Outcome(val word: String, val isAllowed: Boolean) {
    ALLOWED("allowed", true),
    DENIED("denied", false),
    OFF("off", false),
    NO_ANSWER("no answer", false),
    NO_MANAGER("no manager", false),
}

private val OUTCOMES_BY_WORD = Outcome.values().associateBy { it.word }

object RootLog {
    /** Newest first. Lines that do not parse are skipped. */
    fun parse(text: String): List<RootLogEntry> =
        text.lineSequence().mapNotNull(::parseLine).toList().asReversed()

    private fun parseLine(line: String): RootLogEntry? {
        val parts = line.split('\t', limit = 5)
        val time = parts.getOrNull(0)?.toLongOrNull() ?: return null
        val uid = parts.getOrNull(1)?.toIntOrNull() ?: return null
        val outcome = OUTCOMES_BY_WORD[parts.getOrNull(2)] ?: return null
        return RootLogEntry(time, uid, outcome, parts.getOrElse(3) { "" }, parts.getOrNull(4)?.ifEmpty { null })
    }
}
