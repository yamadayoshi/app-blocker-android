package com.yamadayoshi.appblocker

/**
 * Rejects PINs that are easy to guess: they're the first ones anyone tries,
 * and with a handful of free attempts they'd be found quickly.
 */
object PinRules {

    /** Returns true if [pin] (digits only) is too easy to guess. */
    fun isWeak(pin: String): Boolean {
        val digits = pin.map { it - '0' }
        return digits.toSet().size <= 2 ||   // 000000, 121212, 110011
            isSequence(digits) ||            // 123456, 654321, 890123
            isRepeatedBlock(pin) ||          // 123123, 12341234
            isDoubledDigits(pin) ||          // 112233, 445566
            pin in COMMON ||                 // 147258, 159753, 696969...
            looksLikeDateOrYear(pin)         // 150390, 19900315, 1987xx
    }

    private fun isSequence(d: List<Int>): Boolean {
        val steps = d.zipWithNext { a, b -> (b - a + 10) % 10 }.toSet()
        return steps.size == 1 && (steps.first() == 1 || steps.first() == 9)
    }

    private fun isRepeatedBlock(pin: String): Boolean =
        (2..pin.length / 2).any { size ->
            pin.length % size == 0 && pin == pin.take(size).repeat(pin.length / size)
        }

    private fun isDoubledDigits(pin: String): Boolean =
        pin.length % 2 == 0 && pin.chunked(2).all { it[0] == it[1] }

    private fun looksLikeDateOrYear(pin: String): Boolean {
        val n = pin.length
        // Starts or ends with a year a person would pick (birth year, current year)
        if (n >= 4 && (isLikelyYear(pin.take(4)) || isLikelyYear(pin.takeLast(4)))) return true
        fun two(s: String, i: Int) = s.substring(i, i + 2).toInt()
        return when (n) {
            // DDMMYY, MMDDYY, YYMMDD
            6 -> isDate(two(pin, 0), two(pin, 2)) ||
                isDate(two(pin, 2), two(pin, 0)) ||
                isDate(two(pin, 4), two(pin, 2))
            // DDMMYYYY, MMDDYYYY, YYYYMMDD
            8 -> {
                val headYear = pin.take(4).toInt() in 1900..2099
                val tailYear = pin.takeLast(4).toInt() in 1900..2099
                (tailYear && (isDate(two(pin, 0), two(pin, 2)) || isDate(two(pin, 2), two(pin, 0)))) ||
                    (headYear && isDate(two(pin, 6), two(pin, 4)))
            }
            else -> false
        }
    }

    private fun isLikelyYear(s: String) = s.toInt() in 1950..2030
    private fun isDate(day: Int, month: Int) = day in 1..31 && month in 1..12

    private val COMMON = setOf(
        // Keypad shapes (columns, diagonals, crosses)
        "147258", "258369", "369258", "741852", "852963", "963852",
        "159753", "951357", "357951", "753159", "159357", "753951",
        "147369", "369147", "789456", "456789", "456123", "321654",
        "147852", "258456", "102030", "123654", "123321", "654456",
        // Popular picks
        "112358", "696969", "131313", "520520", "142536", "987654",
        "246810", "135791", "1478963", "12345678",
    )
}
