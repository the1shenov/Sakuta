package com.the1shenov.sakuta.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class MoneyParserTest {

    @Test
    fun parsesS0AndT02ValidAmounts() {
        assertEquals(AmountParseResult.Valid(1700L), MoneyParser.parsePositiveTyiyn("17,00"))
        assertEquals(AmountParseResult.Valid(1700L), MoneyParser.parsePositiveTyiyn("17"))
        assertEquals(AmountParseResult.Valid(125050L), MoneyParser.parsePositiveTyiyn("1 250,50"))
        assertEquals(AmountParseResult.Valid(125050L), MoneyParser.parsePositiveTyiyn("1\u00A0250,50"))
        assertEquals(AmountParseResult.Valid(125050L), MoneyParser.parsePositiveTyiyn("1\u2009250,50"))
        assertEquals(AmountParseResult.Valid(125050L), MoneyParser.parsePositiveTyiyn("1\u202F250,50"))
        assertEquals(AmountParseResult.Valid(125050L), MoneyParser.parsePositiveTyiyn("1250.5"))
        assertEquals(AmountParseResult.Valid(5L), MoneyParser.parsePositiveTyiyn("0,05"))
        assertEquals(AmountParseResult.Valid(1_000_000_00L), MoneyParser.parsePositiveTyiyn("1 000 000"))
    }

    @Test
    fun rejectsMalformedAndDisallowedInputs() {
        assertEquals(
            AmountParseResult.Invalid(AmountParseError.EMPTY),
            MoneyParser.parsePositiveTyiyn("   "),
        )
        assertEquals(
            AmountParseResult.Invalid(AmountParseError.TOO_MANY_FRACTION_DIGITS),
            MoneyParser.parsePositiveTyiyn("17,001"),
        )
        assertEquals(
            AmountParseResult.Invalid(AmountParseError.INVALID_FORMAT),
            MoneyParser.parsePositiveTyiyn("1 2 3"),
        )
        assertEquals(
            AmountParseResult.Invalid(AmountParseError.INVALID_FORMAT),
            MoneyParser.parsePositiveTyiyn("12 34"),
        )
        assertEquals(
            AmountParseResult.Invalid(AmountParseError.INVALID_FORMAT),
            MoneyParser.parsePositiveTyiyn("-17,00"),
        )
        assertEquals(
            AmountParseResult.Invalid(AmountParseError.INVALID_FORMAT),
            MoneyParser.parsePositiveTyiyn("17,0.0"),
        )
        assertEquals(
            AmountParseResult.Invalid(AmountParseError.INVALID_FORMAT),
            MoneyParser.parsePositiveTyiyn("17,"),
        )
        assertEquals(
            AmountParseResult.Invalid(AmountParseError.INVALID_FORMAT),
            MoneyParser.parsePositiveTyiyn(",50"),
        )
        assertEquals(
            AmountParseResult.Invalid(AmountParseError.ZERO_NOT_ALLOWED),
            MoneyParser.parsePositiveTyiyn("0"),
        )
        assertEquals(
            AmountParseResult.Invalid(AmountParseError.ZERO_NOT_ALLOWED),
            MoneyParser.parsePositiveTyiyn("0,00"),
        )
        assertEquals(
            AmountParseResult.Valid(0L),
            MoneyParser.parseTyiyn("0,00", allowZero = true),
        )
    }

    @Test
    fun handlesBoundaryAndRejectsOverflow() {
        // Long.MAX_VALUE = 9223372036854775807 -> 92233720368547758,07
        assertEquals(
            AmountParseResult.Valid(Long.MAX_VALUE),
            MoneyParser.parsePositiveTyiyn("92233720368547758,07"),
        )
        assertEquals(
            AmountParseResult.Invalid(AmountParseError.OVERFLOW),
            MoneyParser.parsePositiveTyiyn("92233720368547758,08"),
        )
        assertEquals(
            AmountParseResult.Invalid(AmountParseError.OVERFLOW),
            MoneyParser.parsePositiveTyiyn("92233720368547759"),
        )
        assertEquals(
            AmountParseResult.Invalid(AmountParseError.OVERFLOW),
            MoneyParser.parsePositiveTyiyn("99999999999999999999"),
        )
    }

    @Test
    fun formatsKgsWithGroupingAndSign() {
        assertEquals("17,00 сом", MoneyParser.formatKgs(1700L))
        assertEquals("1\u00A0250,50 сом", MoneyParser.formatKgs(125050L))
        assertEquals("−200,00 сом", MoneyParser.formatKgs(-20000L))
        assertEquals("0,00 сом", MoneyParser.formatKgs(0L))
        assertEquals(
            "−92\u00A0233\u00A0720\u00A0368\u00A0547\u00A0758,08 сом",
            MoneyParser.formatKgs(Long.MIN_VALUE),
        )
    }
}
