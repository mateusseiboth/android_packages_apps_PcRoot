package org.lineageos.pcroot.core

/** What the daemon sends when an app has no decision yet: `uid<TAB>pid<TAB>command<LF>`. */
data class PromptRequest(val uid: Int, val pid: Int, val command: String) {
    companion object {
        fun parse(line: String): PromptRequest? {
            val parts = line.trimEnd('\n').split('\t', limit = 3)
            val uid = parts.getOrNull(0)?.toIntOrNull() ?: return null
            val pid = parts.getOrNull(1)?.toIntOrNull() ?: return null
            return PromptRequest(uid, pid, parts.getOrElse(2) { "" })
        }
    }
}
