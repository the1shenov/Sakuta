package com.the1shenov.sakuta.domain

import java.math.BigInteger

class MoneyOverflowException(message: String, cause: Throwable? = null) : ArithmeticException(message) {
    init {
        if (cause != null) initCause(cause)
    }
}

/**
 * Exact 64-bit integer money arithmetic in tyiyn (1 som = 100 tyiyn).
 * Never uses Float/Double and never allows silent Long overflow.
 * [sumExact] uses exact arbitrary-precision integer accumulation and verifies the final sum
 * fits in signed 64-bit [Long], making aggregation order-independent and deterministic.
 */
object CheckedMoneyMath {
    private val LONG_MIN_BIG: BigInteger = BigInteger.valueOf(Long.MIN_VALUE)
    private val LONG_MAX_BIG: BigInteger = BigInteger.valueOf(Long.MAX_VALUE)

    fun addExact(a: Long, b: Long): Long = try {
        Math.addExact(a, b)
    } catch (e: ArithmeticException) {
        throw MoneyOverflowException("Переполнение суммы: $a + $b", e)
    }

    fun subtractExact(a: Long, b: Long): Long = try {
        Math.subtractExact(a, b)
    } catch (e: ArithmeticException) {
        throw MoneyOverflowException("Переполнение разности: $a - $b", e)
    }

    fun negateExact(a: Long): Long = try {
        Math.negateExact(a)
    } catch (e: ArithmeticException) {
        throw MoneyOverflowException("Переполнение смены знака: -$a", e)
    }

    fun sumExact(values: Iterable<Long>): Long {
        var acc = BigInteger.ZERO
        for (v in values) {
            acc = acc.add(BigInteger.valueOf(v))
        }
        return toExactLong(acc)
    }

    fun toExactLong(value: BigInteger): Long {
        if (value < LONG_MIN_BIG || value > LONG_MAX_BIG) {
            throw MoneyOverflowException("Переполнение итоговой суммы Long: $value")
        }
        return value.toLong()
    }
}
