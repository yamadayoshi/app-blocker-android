package com.yamadayoshi.appblocker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinRulesTest {

    private fun weak(vararg pins: String) = pins.forEach { assertTrue("$it should be weak", PinRules.isWeak(it)) }
    private fun ok(vararg pins: String) = pins.forEach { assertFalse("$it should be accepted", PinRules.isWeak(it)) }

    @Test fun repeatedDigits() = weak("000000", "111111", "999999", "121212", "110011", "00000000")

    @Test fun sequences() = weak("123456", "654321", "012345", "890123", "987654", "12345678", "3456789")

    @Test fun repeatedBlocks() = weak("123123", "456456", "12341234", "907907")

    @Test fun doubledDigits() = weak("112233", "445566", "998877", "113355")

    @Test fun keypadAndPopular() = weak("147258", "159753", "258369", "696969", "112358", "102030")

    @Test fun datesAndYears() = weak(
        "150390",   // DDMMYY
        "031590",   // MMDDYY
        "900315",   // YYMMDD
        "199004",   // starts with a year
        "041987",   // ends with a year
        "15031990", // DDMMYYYY
        "19900315", // YYYYMMDD
        "20241225",
    )

    @Test fun acceptsRandomLookingPins() = ok("839271", "604918", "472953", "985163", "73920481", "5829471")
}
