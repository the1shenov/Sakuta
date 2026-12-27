package com.the1shenov.sakuta.domain

sealed interface AmountParseResult {
    data class Valid(val minorUnits: Long) : AmountParseResult
    data class Invalid(val reason: AmountParseError) : AmountParseResult
}

enum class AmountParseError {
    EMPTY,
    INVALID_FORMAT,
    TOO_MANY_FRACTION_DIGITS,
    ZERO_NOT_ALLOWED,
    OVERFLOW,
}

/**
 * Pure integer parser for KGS amounts in tyiyn (1 som = 100 tyiyn).
 *
 * Accepts unsigned positive amounts (sign comes from operation kind):
 * - optional thousand grouping by spaces/NBSP/thin spaces (e.g. "1 250,50")
 * - dot or comma as decimal separator, up to 2 fractional digits
 * - rejects malformed grouping ("1 2 3"), >2 fractional digits ("17,001"),
 *   negative/signed strings, non-digit characters, overflow, and zero unless allowed.
 */
object MoneyParser {
    private const val MINOR_PER_MAJOR = 100L
    private const val MAX_MAJOR = Long.MAX_VALUE / MINOR_PER_MAJOR

    fun parsePositiveTyiyn(raw: String): AmountParseResult = parseTyiyn(raw, allowZero = false)

    fun parseTyiyn(raw: String, allowZero: Boolean = false): AmountParseResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return AmountParseResult.Invalid(AmountParseError.EMPTY)
        }

        // Reject signs or multiple decimal separators early.
        var sepIndex = -1
        for (i in trimmed.indices) {
            val ch = trimmed[i]
            if (ch == ',' || ch == '.') {
                if (sepIndex != -1) {
                    return AmountParseResult.Invalid(AmountParseError.INVALID_FORMAT)
                }
                sepIndex = i
            }
        }

        val intPartRaw = if (sepIndex == -1) trimmed else trimmed.substring(0, sepIndex)
        val fracPartRaw = if (sepIndex == -1) "" else trimmed.substring(sepIndex + 1)

        if (intPartRaw.isEmpty()) {
            return AmountParseResult.Invalid(AmountParseError.INVALID_FORMAT)
        }
        if (sepIndex != -1 && fracPartRaw.isEmpty()) {
            return AmountParseResult.Invalid(AmountParseError.INVALID_FORMAT)
        }

        // Fractional part: ASCII digits only, no spaces, 1..2 digits.
        if (fracPartRaw.length > 2) {
            if (fracPartRaw.all { it in '0'..'9' }) {
                return AmountParseResult.Invalid(AmountParseError.TOO_MANY_FRACTION_DIGITS)
            }
            return AmountParseResult.Invalid(AmountParseError.INVALID_FORMAT)
        }
        for (ch in fracPartRaw) {
            if (ch !in '0'..'9') {
                return AmountParseResult.Invalid(AmountParseError.INVALID_FORMAT)
            }
        }

        // Integer part: either pure digits or valid 3-digit space-separated groups.
        val intDigits = extractValidatedIntegerDigits(intPartRaw)
            ?: return AmountParseResult.Invalid(AmountParseError.INVALID_FORMAT)

        val major = parseUnsignedLongChecked(intDigits)
            ?: return AmountParseResult.Invalid(AmountParseError.OVERFLOW)
        if (major > MAX_MAJOR) {
            return AmountParseResult.Invalid(AmountParseError.OVERFLOW)
        }

        val minorFraction: Long = when (fracPartRaw.length) {
            0 -> 0L
            1 -> (fracPartRaw[0] - '0').toLong() * 10L
            2 -> (fracPartRaw[0] - '0').toLong() * 10L + (fracPartRaw[1] - '0').toLong()
            else -> return AmountParseResult.Invalid(AmountParseError.TOO_MANY_FRACTION_DIGITS)
        }

        val majorInMinor = major * MINOR_PER_MAJOR
        if (minorFraction > Long.MAX_VALUE - majorInMinor) {
            return AmountParseResult.Invalid(AmountParseError.OVERFLOW)
        }

        val total = majorInMinor + minorFraction
        if (total == 0L && !allowZero) {
            return AmountParseResult.Invalid(AmountParseError.ZERO_NOT_ALLOWED)
        }
        return AmountParseResult.Valid(total)
    }

    fun formatKgs(minorUnits: Long): String {
        val negative = minorUnits < 0
        val majorAbs: Long
        val fracAbs: Long
        if (minorUnits == Long.MIN_VALUE) {
            // Avoid overflow on -Long.MIN_VALUE
            majorAbs = -(minorUnits / MINOR_PER_MAJOR)
            fracAbs = -(minorUnits % MINOR_PER_MAJOR)
        } else {
            val absVal = if (negative) -minorUnits else minorUnits
            majorAbs = absVal / MINOR_PER_MAJOR
            fracAbs = absVal % MINOR_PER_MAJOR
        }

        val majorGrouped = groupThousands(majorAbs.toString())
        val fracStr = fracAbs.toString().padStart(2, '0')
        val prefix = if (negative) "−" else ""
        return "$prefix$majorGrouped,$fracStr сом"
    }

    private fun isGroupingSpace(ch: Char): Boolean =
        ch == ' ' || ch == '\u00A0' || ch == '\u2009' || ch == '\u202F'

    private fun extractValidatedIntegerDigits(raw: String): String? {
        if (raw.isEmpty()) return null
        val hasSpace = raw.any(::isGroupingSpace)
        if (!hasSpace) {
            return if (raw.all { it in '0'..'9' }) raw else null
        }

        val groups = mutableListOf<String>()
        val current = StringBuilder()
        for (ch in raw) {
            when {
                ch in '0'..'9' -> current.append(ch)
                isGroupingSpace(ch) -> {
                    if (current.isEmpty()) return null
                    groups.add(current.toString())
                    current.setLength(0)
                }
                else -> return null
            }
        }
        if (current.isEmpty()) return null
        groups.add(current.toString())

        if (groups.size < 2) return null
        if (groups[0].length !in 1..3) return null
        for (i in 1 until groups.size) {
            if (groups[i].length != 3) return null
        }
        return groups.joinToString(separator = "")
    }

    private fun parseUnsignedLongChecked(digits: String): Long? {
        var acc = 0L
        for (ch in digits) {
            val digit = (ch - '0').toLong()
            if (acc > (Long.MAX_VALUE - digit) / 10L) {
                return null
            }
            acc = acc * 10L + digit
        }
        return acc
    }

    private fun groupThousands(digits: String): String {
        val n = digits.length
        if (n <= 3) return digits
        val out = StringBuilder(n + (n - 1) / 3)
        val firstLen = n % 3
        var idx = 0
        if (firstLen > 0) {
            out.append(digits, 0, firstLen)
            idx = firstLen
        }
        while (idx < n) {
            if (out.isNotEmpty()) out.append('\u00A0')
            out.append(digits, idx, idx + 3)
            idx += 3
        }
        return out.toString()
    }
}
