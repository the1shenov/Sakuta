package com.the1shenov.sakuta.ui

import com.the1shenov.sakuta.data.HomeSection
import com.the1shenov.sakuta.data.ThemeMode
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.MoneyParser
import com.the1shenov.sakuta.domain.OperationKind
import com.the1shenov.sakuta.domain.ReconciliationStatus
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

object SakutaFormatters {
    private val ruLocale = Locale("ru", "RU")
    private val fullDateFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy", ruLocale)
    private val dayMonthUpperFormatter = DateTimeFormatter.ofPattern("d MMMM", ruLocale)
    private val shortDateFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy", ruLocale)
    private val monthFormatter = DateTimeFormatter.ofPattern("LLLL yyyy", ruLocale)

    const val MASKED_AMOUNT = "••••••"

    fun formatFullDate(date: LocalDate): String = date.format(fullDateFormatter)

    fun formatDateSectionHeader(date: LocalDate): String =
        date.format(dayMonthUpperFormatter).uppercase(ruLocale)

    fun formatShortDate(date: LocalDate): String = date.format(shortDateFormatter)

    fun formatMonth(date: LocalDate): String = formatMonth(YearMonth.from(date))

    fun formatMonth(yearMonth: YearMonth): String =
        yearMonth.format(monthFormatter).replaceFirstChar { it.uppercase(ruLocale) }

    fun formatSignedKgs(signedMinor: Long): String = when {
        signedMinor > 0L -> "+${MoneyParser.formatKgs(signedMinor)}"
        else -> MoneyParser.formatKgs(signedMinor)
    }

    /**
     * Splits formatted KGS into numeric part and currency ("сом") so balance and currency
     * can use distinct typographic weights (31sp SemiBold + 19sp Medium).
     */
    fun formatBalanceNumberOnly(minor: Long): String =
        MoneyParser.formatKgs(minor).removeSuffix(" сом").trim()

    fun formatCompactSigned(signedMinor: Long): String =
        formatSignedKgs(signedMinor).removeSuffix(" сом").trim()

    fun formatCompactUnsigned(minor: Long): String =
        MoneyParser.formatKgs(minor).removeSuffix(" сом").trim()

    fun operationKindLabel(kind: OperationKind): String = when (kind) {
        OperationKind.EXPENSE -> "Расход"
        OperationKind.INCOME -> "Доход"
        OperationKind.TRANSFER -> "Перевод"
        OperationKind.REFUND -> "Возврат"
        OperationKind.FEE -> "Комиссия"
    }

    fun accountKindLabel(kind: AccountKind): String = when (kind) {
        AccountKind.MBANK -> "MBANK"
        AccountKind.CASH -> "Наличные"
        AccountKind.TRANSIT -> "Тулпар / Транспорт"
        AccountKind.CARD -> "Карта"
        AccountKind.OTHER -> "Другой"
    }

    fun reconciliationStatusLabel(status: ReconciliationStatus): String = when (status) {
        ReconciliationStatus.RECONCILED -> "Сверено"
        ReconciliationStatus.DISCREPANCY -> "Расхождение"
        ReconciliationStatus.UNMATCHED_POSTINGS -> "Есть несвязанные движения"
        ReconciliationStatus.INVALID_OPENING -> "Неверный начальный остаток"
        ReconciliationStatus.CONFLICTS_PRESENT -> "Есть конфликты"
        ReconciliationStatus.UNKNOWN_DATE_SEMANTICS -> "Неизвестные даты"
        ReconciliationStatus.ARITHMETIC_MISMATCH -> "Ошибка арифметики выписки"
        ReconciliationStatus.STALE -> "Требует перепроверки"
    }

    fun themeModeLabel(mode: ThemeMode): String = when (mode) {
        ThemeMode.DARK -> "Тёмная"
        ThemeMode.LIGHT -> "Светлая"
        ThemeMode.SYSTEM -> "Системная"
    }

    fun homeSectionLabel(section: HomeSection): String = when (section) {
        HomeSection.BALANCE -> "Баланс (По записям)"
        HomeSection.LAST_STATEMENT -> "Последняя выписка"
        HomeSection.MONTH_SUMMARY -> "Сводка месяца"
        HomeSection.RECENT_OPERATIONS -> "Недавние операции"
    }

    /**
     * TalkBack description for the Hero balance card; never leaks numeric digits when masked.
     */
    fun balanceTalkBackDescription(minor: Long, date: LocalDate, hideBalances: Boolean): String {
        val dateStr = formatShortDate(date)
        return if (hideBalances) {
            "По записям на $dateStr, сумма скрыта"
        } else {
            "По записям на $dateStr, ${MoneyParser.formatKgs(minor)}"
        }
    }

    /**
     * TalkBack description combining type, amount, account, and date in one logical phrase (AGENTS.md §5).
     */
    fun operationTalkBackDescription(row: OperationRowUi, hideBalances: Boolean = false): String {
        val kind = operationKindLabel(row.operation.kind)
        val amount = when {
            hideBalances -> "сумма скрыта"
            row.isNeutralTransfer -> MoneyParser.formatKgs(kotlin.math.abs(row.primaryAmountMinor))
            else -> formatSignedKgs(row.primaryAmountMinor)
        }
        val cat = row.categoryName ?: "Без категории"
        val date = formatShortDate(row.operation.occurredOn)
        val notePart = if (row.operation.note.isNotBlank()) ", ${row.operation.note}" else ""
        val cancelledPart = if (row.operation.cancelled) ", отменена" else ""
        return "$kind, $amount, $cat, счёт ${row.accountLabel}, $date$notePart$cancelledPart"
    }
}
