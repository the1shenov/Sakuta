package com.the1shenov.sakuta.ui

import com.the1shenov.sakuta.domain.AmountParseError
import com.the1shenov.sakuta.domain.AmountParseResult
import com.the1shenov.sakuta.domain.MoneyParser

data class AmountInputValue(
    val text: String,
    val selectionStart: Int = text.length,
    val selectionEnd: Int = text.length,
)

/**
 * Pure, testable amount editor supporting cursor placement, selection replacement,
 * in-place middle edits, explicit user paste, and unified [MoneyParser] validation (TD-05).
 *
 * Never silently rounds or alters ambiguous/invalid input.
 */
object AmountInputEditor {

    fun applyKey(current: AmountInputValue, key: String): AmountInputValue {
        val text = current.text
        val start = current.selectionStart.coerceIn(0, text.length)
        val end = current.selectionEnd.coerceIn(0, text.length)
        val minSel = minOf(start, end)
        val maxSel = maxOf(start, end)

        if (key == "⌫") {
            return when {
                minSel < maxSel -> {
                    val next = text.removeRange(minSel, maxSel)
                    AmountInputValue(next, minSel, minSel)
                }
                minSel > 0 -> {
                    val next = text.removeRange(minSel - 1, minSel)
                    val cursor = minSel - 1
                    AmountInputValue(next, cursor, cursor)
                }
                else -> current
            }
        }

        val prefix = text.substring(0, minSel)
        val suffix = text.substring(maxSel)

        if (key == "," || key == ".") {
            if (prefix.any { it == ',' || it == '.' } || suffix.any { it == ',' || it == '.' }) {
                return current
            }
            return if (prefix.isEmpty() && suffix.isEmpty()) {
                AmountInputValue("0,", 2, 2)
            } else if (prefix.isEmpty()) {
                val next = "0,$suffix"
                AmountInputValue(next, 2, 2)
            } else {
                val next = "$prefix,$suffix"
                val cursor = prefix.length + 1
                AmountInputValue(next, cursor, cursor)
            }
        }

        if (key.length == 1 && key[0] in '0'..'9') {
            val sepInPrefix = prefix.indexOfFirst { it == ',' || it == '.' }
            if (sepInPrefix >= 0) {
                val existingFracAfterPrefix = prefix.length - sepInPrefix - 1
                val existingFracInSuffix = suffix.takeWhile { it in '0'..'9' }.length
                if (existingFracAfterPrefix + existingFracInSuffix >= 2) {
                    return current
                }
            }
            val next = "$prefix$key$suffix"
            val cursor = prefix.length + 1
            return AmountInputValue(next, cursor, cursor)
        }

        return current
    }

    /**
     * Applies user-initiated clipboard paste without silently mutating, rounding, or stripping
     * ambiguous separators. Only leading/trailing whitespace/newlines are trimmed.
     */
    fun applyPaste(current: AmountInputValue, rawClipboardText: String): AmountInputValue {
        val pasted = rawClipboardText.trim()
        if (pasted.isEmpty()) return current
        val text = current.text
        val start = current.selectionStart.coerceIn(0, text.length)
        val end = current.selectionEnd.coerceIn(0, text.length)
        val minSel = minOf(start, end)
        val maxSel = maxOf(start, end)
        val next = text.substring(0, minSel) + pasted + text.substring(maxSel)
        val cursor = minSel + pasted.length
        return AmountInputValue(next, cursor, cursor)
    }

    fun validateForSubmit(raw: String, allowZero: Boolean = false): AmountParseResult =
        MoneyParser.parseTyiyn(raw, allowZero = allowZero)

    /**
     * Returns an immediate validation message for clearly invalid/overflowing input while
     * allowing harmless intermediate typing states (like empty or trailing separator "12,").
     */
    fun validateLiveHint(raw: String, allowZero: Boolean = false): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (isIntermediateTrailingSeparator(trimmed)) return null
        return when (val res = MoneyParser.parseTyiyn(trimmed, allowZero = allowZero)) {
            is AmountParseResult.Valid -> null
            is AmountParseResult.Invalid -> {
                // Allow typing "0" or "0,0" as an intermediate prefix before "0,50".
                if (res.reason == AmountParseError.ZERO_NOT_ALLOWED && (trimmed == "0" || trimmed == "0,0" || trimmed == "0.0")) {
                    null
                } else {
                    errorMessage(res.reason, trimmed)
                }
            }
        }
    }

    fun errorMessage(reason: AmountParseError, raw: String = ""): String = when (reason) {
        AmountParseError.EMPTY -> "Введите сумму"
        AmountParseError.TOO_MANY_FRACTION_DIGITS -> "Не более двух знаков после запятой"
        AmountParseError.ZERO_NOT_ALLOWED -> "Сумма должна быть больше нуля"
        AmountParseError.OVERFLOW -> "Слишком большая сумма"
        AmountParseError.INVALID_FORMAT -> {
            val trimmed = raw.trim()
            if (trimmed.endsWith(",") || trimmed.endsWith(".")) {
                "Завершите ввод дробной части или уберите разделитель"
            } else {
                "Некорректный формат суммы"
            }
        }
    }

    private fun isIntermediateTrailingSeparator(trimmed: String): Boolean {
        if (!trimmed.endsWith(",") && !trimmed.endsWith(".")) return false
        val withoutSep = trimmed.dropLast(1)
        if (withoutSep.isEmpty()) return false
        return MoneyParser.parseTyiyn(withoutSep, allowZero = true) is AmountParseResult.Valid
    }
}
