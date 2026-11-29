package com.yamadayoshi.appblocker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryCodeTest {

    @Test fun formatIsThreeGroupsOfFour() {
        repeat(100) {
            val code = RecoveryCode.generate()
            assertTrue(code, Regex("[2-9A-HJKMNP-Z]{4}-[2-9A-HJKMNP-Z]{4}-[2-9A-HJKMNP-Z]{4}").matches(code))
        }
    }

    @Test fun codesAreNotRepeated() {
        val codes = (1..1000).map { RecoveryCode.generate() }.toSet()
        assertEquals(1000, codes.size)
    }

    @Test fun typingVariationsMatchTheSameHash() {
        val salt = RecoveryCode.newSalt()
        val expected = RecoveryCode.hash("K7QM-2XPA-9DHT", salt)
        for (typed in listOf("k7qm-2xpa-9dht", "K7QM2XPA9DHT", " k7qm 2xpa 9dht ")) {
            assertEquals(typed, expected, RecoveryCode.hash(typed, salt))
        }
    }

    @Test fun wrongCodeOrSaltDoesNotMatch() {
        val salt = RecoveryCode.newSalt()
        val expected = RecoveryCode.hash("K7QM-2XPA-9DHT", salt)
        assertNotEquals(expected, RecoveryCode.hash("K7QM-2XPA-9DHU", salt))
        assertNotEquals(expected, RecoveryCode.hash("K7QM-2XPA-9DHT", RecoveryCode.newSalt()))
    }
}
