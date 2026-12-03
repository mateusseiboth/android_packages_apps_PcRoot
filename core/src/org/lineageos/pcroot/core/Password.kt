package org.lineageos.pcroot.core

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** What is kept of the password: how it was stretched, the random salt and the derived key. Never the password. */
class PasswordRecord(val iterations: Int, val salt: ByteArray, val hash: ByteArray)

/** PBKDF2 with HMAC-SHA256, a random salt per password and a high iteration count. */
object PasswordHasher {
    const val ITERATIONS = 310_000
    const val SALT_BYTES = 16
    const val KEY_BITS = 256
    private const val ALGORITHM = "PBKDF2WithHmacSHA256"

    fun create(password: CharArray, random: SecureRandom = SecureRandom()): PasswordRecord {
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        return PasswordRecord(ITERATIONS, salt, derive(password, salt, ITERATIONS))
    }

    fun isMatch(record: PasswordRecord, password: CharArray): Boolean =
        MessageDigest.isEqual(record.hash, derive(password, record.salt, record.iterations))

    private fun derive(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}

/** The line stored in the manager's private file: `v1<TAB>iterations<TAB>salt<TAB>hash` (salt and hash in Base64). */
object PasswordCodec {
    private const val VERSION = "v1"
    private const val FIELDS = 4
    private val ITERATION_RANGE = 10_000..5_000_000

    fun serialize(record: PasswordRecord): String {
        val encoder = Base64.getEncoder()
        return listOf(VERSION, record.iterations, encoder.encodeToString(record.salt), encoder.encodeToString(record.hash))
            .joinToString("\t") + "\n"
    }

    /** The record, or null when the text is not one (a damaged file counts as no password set). */
    fun parse(text: String): PasswordRecord? = runCatching { decode(text.trim().split("\t")) }.getOrNull()

    private fun decode(parts: List<String>): PasswordRecord? {
        if (parts.size != FIELDS || parts[0] != VERSION) return null
        val iterations = parts[1].toInt()
        if (iterations !in ITERATION_RANGE) return null
        val decoder = Base64.getDecoder()
        return PasswordRecord(iterations, decoder.decode(parts[2]), decoder.decode(parts[3]))
    }
}

/** Why a new password is refused. */
enum class PasswordProblem { TOO_SHORT, MISMATCH }

object PasswordRules {
    const val MIN_LENGTH = 4

    private val RULES: List<Pair<PasswordProblem, (String, String) -> Boolean>> = listOf(
        PasswordProblem.TOO_SHORT to { password, _ -> password.length < MIN_LENGTH },
        PasswordProblem.MISMATCH to { password, confirm -> password != confirm },
    )

    fun findProblem(password: String, confirm: String): PasswordProblem? =
        RULES.firstOrNull { (_, isBroken) -> isBroken(password, confirm) }?.first
}
