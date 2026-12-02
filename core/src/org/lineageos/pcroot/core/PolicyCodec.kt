package org.lineageos.pcroot.core

/**
 * The policy file the daemon reads on every request: one line per uid, `uid<TAB>allow` or `uid<TAB>deny`.
 * A later line for the same uid wins, so the daemon and this codec agree on a file edited by hand.
 */
object PolicyCodec {
    fun parse(text: String): Map<Int, Grant> =
        text.lineSequence().mapNotNull(::parseLine).toMap(LinkedHashMap())

    fun serialize(policy: Map<Int, Grant>): String =
        policy.entries.sortedBy { it.key }.joinToString("") { "${it.key}\t${it.value.word}\n" }

    private fun parseLine(line: String): Pair<Int, Grant>? {
        val parts = line.trim().split(Regex("\\s+"))
        val uid = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val grant = parts.getOrNull(1)?.let(::findGrant) ?: return null
        return uid to grant
    }
}
