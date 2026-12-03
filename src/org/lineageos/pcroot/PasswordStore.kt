package org.lineageos.pcroot

import java.io.File
import org.lineageos.pcroot.core.PasswordCodec
import org.lineageos.pcroot.core.PasswordHasher
import org.lineageos.pcroot.core.PasswordRecord

/**
 * The optional password before allowing root. The option is on while the file holds a valid record.
 *
 * It lives in the manager's own private storage, not in /data/misc/pcroot: that directory is shared with
 * pc-rootd and the system group, and only the manager ever needs the hash (the daemon never asks for it).
 */
class PasswordStore(private val file: File) {
    @Synchronized
    fun isRequired(): Boolean = readRecord() != null

    @Synchronized
    fun isMatch(password: String): Boolean {
        val record = readRecord() ?: return false
        val chars = password.toCharArray()
        return try {
            PasswordHasher.isMatch(record, chars)
        } finally {
            chars.fill('\u0000')
        }
    }

    @Synchronized
    fun set(password: String) {
        val chars = password.toCharArray()
        val record = try {
            PasswordHasher.create(chars)
        } finally {
            chars.fill('\u0000')
        }
        writeRecord(record)
    }

    @Synchronized
    fun clear() {
        file.delete()
    }

    private fun readRecord(): PasswordRecord? = runCatching { PasswordCodec.parse(file.readText()) }.getOrNull()

    private fun writeRecord(record: PasswordRecord) {
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(PasswordCodec.serialize(record))
        temp.setReadable(false, false)
        temp.setReadable(true, true)
        temp.renameTo(file)
    }
}
