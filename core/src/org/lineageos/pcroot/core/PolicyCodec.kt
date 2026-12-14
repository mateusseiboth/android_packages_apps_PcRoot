package org.lineageos.pcroot.core

/**
 * The policy file the daemon reads on every request: one line per uid, `uid<TAB>allow<TAB>package` or
 * `uid<TAB>deny<TAB>package`. The package is the app the decision was given to; the daemon ignores a line whose
 * package no longer owns the uid. A line without it (written before it existed) still parses and still applies.
 * A later line for the same uid wins, so the daemon and this codec agree on a file edited by hand.
 */
object PolicyCodec {
    fun parse(text: String): Map<Int, PolicyEntry> =
        text.lineSequence().mapNotNull(::parseLine).toMap(LinkedHashMap())

    fun serialize(policy: Map<Int, PolicyEntry>): String =
        policy.entries.sortedBy { it.key }.joinToString("") { "${it.key}\t${it.value.grant.word}${suffix(it.value)}\n" }

    private fun suffix(entry: PolicyEntry) = entry.packageName?.let { "\t$it" }.orEmpty()

    private fun parseLine(line: String): Pair<Int, PolicyEntry>? {
        val parts = line.trim().split(Regex("\\s+"))
        val uid = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val grant = parts.getOrNull(1)?.let(::findGrant) ?: return null
        return uid to PolicyEntry(grant, parts.getOrNull(2))
    }
}
