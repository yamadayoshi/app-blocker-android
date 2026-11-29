package com.yamadayoshi.appblocker

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Recovery code shown once when a PIN/pattern is set, used to reset it if
 * forgotten. 12 characters from a 31-symbol alphabet (~59 bits), formatted as
 * XXXX-XXXX-XXXX. Characters that are easy to confuse (0/O, 1/I/L) are left out.
 */
object RecoveryCode {
    private const val ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
    private const val LENGTH = 12
    private val random = SecureRandom()

    fun generate(): String {
        val raw = (1..LENGTH).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
        return raw.chunked(4).joinToString("-")
    }

    /** Uppercases and drops anything that isn't part of the code (spaces, dashes). */
    fun normalize(input: String): String =
        input.uppercase().filter { it.isLetterOrDigit() }

    fun newSalt(): String = ByteArray(16).also(random::nextBytes).toHex()

    fun hash(code: String, salt: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("$salt:${normalize(code)}".toByteArray())
            .toHex()

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
