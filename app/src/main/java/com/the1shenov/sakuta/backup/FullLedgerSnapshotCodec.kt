package com.the1shenov.sakuta.backup

import com.the1shenov.sakuta.data.AccountEntity
import com.the1shenov.sakuta.data.AllocationEntity
import com.the1shenov.sakuta.data.CategoryEntity
import com.the1shenov.sakuta.data.ImportBatchEntity
import com.the1shenov.sakuta.data.ImportRowEntity
import com.the1shenov.sakuta.data.OperationEntity
import com.the1shenov.sakuta.data.PostingEntity
import com.the1shenov.sakuta.data.ReconciliationEntity
import com.the1shenov.sakuta.data.SettingsEntity
import com.the1shenov.sakuta.data.ThemeMode
import com.the1shenov.sakuta.data.toDomain
import com.the1shenov.sakuta.domain.AccountKind
import com.the1shenov.sakuta.domain.BalanceSource
import com.the1shenov.sakuta.domain.CategoryKind
import com.the1shenov.sakuta.domain.CheckedMoneyMath
import com.the1shenov.sakuta.domain.DateSemantics
import com.the1shenov.sakuta.domain.ImportRowDecision
import com.the1shenov.sakuta.domain.LedgerCalculator
import com.the1shenov.sakuta.domain.LedgerConstants
import com.the1shenov.sakuta.domain.MoneyOverflowException
import com.the1shenov.sakuta.domain.OperationKind
import com.the1shenov.sakuta.domain.PostingRole
import com.the1shenov.sakuta.domain.PostingStatus
import com.the1shenov.sakuta.domain.ReconciliationStatus
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Reader
import java.io.Writer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.time.LocalDate

data class SnapshotCounts(
    val accounts: Int,
    val categories: Int,
    val operations: Int,
    val postings: Int,
    val importBatches: Int,
    val importRows: Int,
    val allocations: Int,
    val reconciliations: Int,
    val hasSettings: Boolean,
)

data class SnapshotTotals(
    val activeAccountsCount: Int,
    val activeOperationsCount: Int,
    val activeAccountsBalanceMinor: Long,
    val allAccountsBalanceMinor: Long,
)

data class FullLedgerSnapshot(
    val snapshotFormatVersion: Int = FullLedgerSnapshotCodec.SNAPSHOT_FORMAT_VERSION,
    val exportedAtEpochMs: Long,
    val currency: String = LedgerConstants.CURRENCY_KGS,
    val counts: SnapshotCounts,
    val totals: SnapshotTotals,
    val accounts: List<AccountEntity>,
    val categories: List<CategoryEntity>,
    val operations: List<OperationEntity>,
    val postings: List<PostingEntity>,
    val importBatches: List<ImportBatchEntity>,
    val importRows: List<ImportRowEntity>,
    val allocations: List<AllocationEntity>,
    val reconciliations: List<ReconciliationEntity>,
    val settings: SettingsEntity?,
)

/**
 * Streaming, strict JSON codec for full Room v2 logical snapshots (format version 2).
 *
 * Guarantees:
 * - Independent [SNAPSHOT_FORMAT_VERSION] (decoupled from APK version and Room schema version).
 * - Rejects unsupported format versions with [BackupErrorCode.UNSUPPORTED_VERSION] immediately.
 * - Strict UTF-8 decoding and strict integer-only number parsing (zero Float/Double coercion,
 *   zero Long/Int overflow, rejects duplicate keys, unknown trailing tokens, and control chars).
 * - Validates currencies (KGS), enums, civil dates, unique IDs, topological order of
 *   self-referencing `operations.original_id`, allocation invariants, counts, and financial totals.
 * - Streams directly to/from [OutputStream]/[InputStream] in O(1) serializer/parser buffer memory
 *   to handle 32 MiB snapshots cleanly on Android.
 */
object FullLedgerSnapshotCodec {
    const val SNAPSHOT_FORMAT_VERSION: Int = 2

    fun computeCounts(
        accounts: List<AccountEntity>,
        categories: List<CategoryEntity>,
        operations: List<OperationEntity>,
        postings: List<PostingEntity>,
        importBatches: List<ImportBatchEntity>,
        importRows: List<ImportRowEntity>,
        allocations: List<AllocationEntity>,
        reconciliations: List<ReconciliationEntity>,
        settings: SettingsEntity?,
    ): SnapshotCounts = SnapshotCounts(
        accounts = accounts.size,
        categories = categories.size,
        operations = operations.size,
        postings = postings.size,
        importBatches = importBatches.size,
        importRows = importRows.size,
        allocations = allocations.size,
        reconciliations = reconciliations.size,
        hasSettings = settings != null,
    )

    fun computeTotals(
        accounts: List<AccountEntity>,
        operations: List<OperationEntity>,
        postings: List<PostingEntity>,
    ): SnapshotTotals {
        val domainAccounts = accounts.map { it.toDomain() }
        val domainOpsById = operations.map { it.toDomain() }.associateBy { it.id }
        val domainPostings = postings.map { it.toDomain() }
        val activeAccounts = domainAccounts.filter { !it.archived }
        val activeBalance = LedgerCalculator.totalBalanceThrough(
            accounts = activeAccounts,
            operationsById = domainOpsById,
            postings = domainPostings,
            throughDate = LocalDate.MAX,
            usePostedDate = false,
        )
        val allBalance = LedgerCalculator.totalBalanceThrough(
            accounts = domainAccounts,
            operationsById = domainOpsById,
            postings = domainPostings,
            throughDate = LocalDate.MAX,
            usePostedDate = false,
        )
        val activeOpsCount = operations.count { !it.cancelled }
        return SnapshotTotals(
            activeAccountsCount = activeAccounts.size,
            activeOperationsCount = activeOpsCount,
            activeAccountsBalanceMinor = activeBalance,
            allAccountsBalanceMinor = allBalance,
        )
    }

    fun encode(
        snapshot: FullLedgerSnapshot,
        output: OutputStream,
        checkCancelled: () -> Unit = {},
    ) {
        val writer = BufferedWriter(OutputStreamWriter(output, StandardCharsets.UTF_8), 64 * 1024)
        val jw = StrictJsonWriter(writer)
        jw.beginObject()
        jw.fieldInt("snapshotFormatVersion", snapshot.snapshotFormatVersion)
        jw.fieldLong("exportedAtEpochMs", snapshot.exportedAtEpochMs)
        jw.fieldString("currency", snapshot.currency)

        jw.name("counts")
        jw.beginObject()
        jw.fieldInt("accounts", snapshot.counts.accounts)
        jw.fieldInt("categories", snapshot.counts.categories)
        jw.fieldInt("operations", snapshot.counts.operations)
        jw.fieldInt("postings", snapshot.counts.postings)
        jw.fieldInt("importBatches", snapshot.counts.importBatches)
        jw.fieldInt("importRows", snapshot.counts.importRows)
        jw.fieldInt("allocations", snapshot.counts.allocations)
        jw.fieldInt("reconciliations", snapshot.counts.reconciliations)
        jw.fieldBoolean("hasSettings", snapshot.counts.hasSettings)
        jw.endObject()

        jw.name("totals")
        jw.beginObject()
        jw.fieldInt("activeAccountsCount", snapshot.totals.activeAccountsCount)
        jw.fieldInt("activeOperationsCount", snapshot.totals.activeOperationsCount)
        jw.fieldLong("activeAccountsBalanceMinor", snapshot.totals.activeAccountsBalanceMinor)
        jw.fieldLong("allAccountsBalanceMinor", snapshot.totals.allAccountsBalanceMinor)
        jw.endObject()

        checkCancelled()
        jw.name("accounts")
        jw.beginArray()
        for (a in snapshot.accounts) {
            jw.beginObject()
            jw.fieldString("id", a.id)
            jw.fieldString("name", a.name)
            jw.fieldString("kind", a.kind)
            jw.fieldString("currency", a.currency)
            jw.fieldLong("openingMinor", a.openingMinor)
            jw.fieldString("openingOn", a.openingOn)
            jw.fieldBoolean("archived", a.archived)
            jw.fieldInt("sortOrder", a.sortOrder)
            jw.fieldBoolean("hiddenOnHome", a.hiddenOnHome)
            jw.fieldBoolean("isPrimary", a.isPrimary)
            jw.endObject()
        }
        jw.endArray()

        checkCancelled()
        jw.name("categories")
        jw.beginArray()
        for (c in snapshot.categories) {
            jw.beginObject()
            jw.fieldString("id", c.id)
            jw.fieldString("name", c.name)
            jw.fieldString("kind", c.kind)
            jw.fieldBoolean("archived", c.archived)
            jw.fieldInt("sortOrder", c.sortOrder)
            jw.endObject()
        }
        jw.endArray()

        checkCancelled()
        jw.name("operations")
        jw.beginArray()
        for ((idx, o) in snapshot.operations.withIndex()) {
            if (idx and 0xFF == 0) checkCancelled()
            jw.beginObject()
            jw.fieldString("id", o.id)
            jw.fieldString("kind", o.kind)
            jw.fieldString("occurredOn", o.occurredOn)
            jw.fieldString("dateSemantics", o.dateSemantics)
            jw.fieldNullableString("categoryId", o.categoryId)
            jw.fieldString("note", o.note)
            jw.fieldNullableString("originalId", o.originalId)
            jw.fieldLong("version", o.version)
            jw.fieldBoolean("cancelled", o.cancelled)
            jw.fieldNullableLong("cancelledAtEpochMs", o.cancelledAtEpochMs)
            jw.endObject()
        }
        jw.endArray()

        checkCancelled()
        jw.name("postings")
        jw.beginArray()
        for ((idx, p) in snapshot.postings.withIndex()) {
            if (idx and 0xFF == 0) checkCancelled()
            jw.beginObject()
            jw.fieldString("id", p.id)
            jw.fieldString("operationId", p.operationId)
            jw.fieldString("accountId", p.accountId)
            jw.fieldLong("signedMinor", p.signedMinor)
            jw.fieldString("role", p.role)
            jw.fieldNullableString("postedOn", p.postedOn)
            jw.fieldString("status", p.status)
            jw.endObject()
        }
        jw.endArray()

        checkCancelled()
        jw.name("importBatches")
        jw.beginArray()
        for (b in snapshot.importBatches) {
            jw.beginObject()
            jw.fieldString("id", b.id)
            jw.fieldString("accountId", b.accountId)
            jw.fieldString("periodStart", b.periodStart)
            jw.fieldString("periodEnd", b.periodEnd)
            jw.fieldString("fileFingerprint", b.fileFingerprint)
            jw.fieldInt("parserVersion", b.parserVersion)
            jw.fieldNullableLong("openingMinor", b.openingMinor)
            jw.fieldNullableLong("closingMinor", b.closingMinor)
            jw.fieldNullableLong("declaredDebitMinor", b.declaredDebitMinor)
            jw.fieldNullableLong("declaredCreditMinor", b.declaredCreditMinor)
            jw.fieldLong("computedDebitMinor", b.computedDebitMinor)
            jw.fieldLong("computedCreditMinor", b.computedCreditMinor)
            jw.fieldInt("rowCount", b.rowCount)
            jw.fieldLong("importedAtEpochMs", b.importedAtEpochMs)
            jw.endObject()
        }
        jw.endArray()

        checkCancelled()
        jw.name("importRows")
        jw.beginArray()
        for ((idx, r) in snapshot.importRows.withIndex()) {
            if (idx and 0xFF == 0) checkCancelled()
            jw.beginObject()
            jw.fieldString("id", r.id)
            jw.fieldString("batchId", r.batchId)
            jw.fieldString("sheetName", r.sheetName)
            jw.fieldInt("sectionIndex", r.sectionIndex)
            jw.fieldInt("rowNumber", r.rowNumber)
            jw.fieldNullableString("occurredOn", r.occurredOn)
            jw.fieldNullableString("postedOn", r.postedOn)
            jw.fieldNullableString("bankId", r.bankId)
            jw.fieldString("currency", r.currency)
            jw.fieldLong("signedMinor", r.signedMinor)
            jw.fieldString("description", r.description)
            jw.fieldString("decision", r.decision)
            jw.endObject()
        }
        jw.endArray()

        checkCancelled()
        jw.name("allocations")
        jw.beginArray()
        for ((idx, al) in snapshot.allocations.withIndex()) {
            if (idx and 0xFF == 0) checkCancelled()
            jw.beginObject()
            jw.fieldString("id", al.id)
            jw.fieldString("rowId", al.rowId)
            jw.fieldString("postingId", al.postingId)
            jw.fieldLong("signedMinor", al.signedMinor)
            jw.endObject()
        }
        jw.endArray()

        checkCancelled()
        jw.name("reconciliations")
        jw.beginArray()
        for (rc in snapshot.reconciliations) {
            jw.beginObject()
            jw.fieldString("id", rc.id)
            jw.fieldString("accountId", rc.accountId)
            jw.fieldString("periodStart", rc.periodStart)
            jw.fieldString("periodEnd", rc.periodEnd)
            jw.fieldString("balanceSource", rc.balanceSource)
            jw.fieldNullableString("batchId", rc.batchId)
            jw.fieldLong("calculatedClosingMinor", rc.calculatedClosingMinor)
            jw.fieldLong("externalClosingMinor", rc.externalClosingMinor)
            jw.fieldLong("discrepancyMinor", rc.discrepancyMinor)
            jw.fieldString("status", rc.status)
            jw.fieldLong("checkedRevision", rc.checkedRevision)
            jw.fieldString("reasonSummary", rc.reasonSummary)
            jw.fieldLong("checkedAtEpochMs", rc.checkedAtEpochMs)
            jw.endObject()
        }
        jw.endArray()

        jw.name("settings")
        val s = snapshot.settings
        if (s == null) {
            jw.writeNull()
        } else {
            jw.beginObject()
            jw.fieldInt("settingsVersion", s.settingsVersion)
            jw.fieldNullableString("primaryAccountId", s.primaryAccountId)
            jw.fieldInt("recentLimit", s.recentLimit)
            jw.fieldString("homeSectionOrderCsv", s.homeSectionOrderCsv)
            jw.fieldString("hiddenAccountIdsCsv", s.hiddenAccountIdsCsv)
            jw.fieldString("themeMode", s.themeMode)
            jw.endObject()
        }

        jw.endObject()
        writer.flush()
    }

    fun decodeAndValidate(
        input: InputStream,
        checkCancelled: () -> Unit = {},
    ): FullLedgerSnapshot {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val reader = BufferedReader(InputStreamReader(input, decoder), 64 * 1024)
        val jr = try {
            StrictJsonReader(reader)
        } catch (e: BackupException) {
            throw e
        } catch (e: Exception) {
            throw BackupException(BackupErrorCode.INVALID_FORMAT, "Некорректная кодировка UTF-8 в снимке", e)
        }

        var snapshotFormatVersion: Int? = null
        var exportedAtEpochMs: Long? = null
        var currency: String? = null
        var counts: SnapshotCounts? = null
        var totals: SnapshotTotals? = null
        var accounts: List<AccountEntity>? = null
        var categories: List<CategoryEntity>? = null
        var operations: List<OperationEntity>? = null
        var postings: List<PostingEntity>? = null
        var importBatches: List<ImportBatchEntity>? = null
        var importRows: List<ImportRowEntity>? = null
        var allocations: List<AllocationEntity>? = null
        var reconciliations: List<ReconciliationEntity>? = null
        var settingsSeen = false
        var settings: SettingsEntity? = null

        try {
            jr.readObject { key ->
                checkCancelled()
                when (key) {
                    "snapshotFormatVersion" -> {
                        val v = jr.readInt("snapshotFormatVersion")
                        if (v != SNAPSHOT_FORMAT_VERSION) {
                            throw BackupException(
                                BackupErrorCode.UNSUPPORTED_VERSION,
                                "Неподдерживаемая версия формата снимка: $v (поддерживается $SNAPSHOT_FORMAT_VERSION)",
                            )
                        }
                        snapshotFormatVersion = v
                    }
                    "exportedAtEpochMs" -> exportedAtEpochMs = jr.readLong("exportedAtEpochMs")
                    "currency" -> currency = jr.readString("currency")
                    "counts" -> counts = readCounts(jr)
                    "totals" -> totals = readTotals(jr)
                    "accounts" -> accounts = jr.readArray { readAccount(jr) }
                    "categories" -> categories = jr.readArray { readCategory(jr) }
                    "operations" -> operations = jr.readArray {
                        checkCancelled()
                        readOperation(jr)
                    }
                    "postings" -> postings = jr.readArray {
                        checkCancelled()
                        readPosting(jr)
                    }
                    "importBatches" -> importBatches = jr.readArray { readImportBatch(jr) }
                    "importRows" -> importRows = jr.readArray {
                        checkCancelled()
                        readImportRow(jr)
                    }
                    "allocations" -> allocations = jr.readArray {
                        checkCancelled()
                        readAllocation(jr)
                    }
                    "reconciliations" -> reconciliations = jr.readArray { readReconciliation(jr) }
                    "settings" -> {
                        settingsSeen = true
                        settings = if (jr.peekNull()) {
                            jr.readNull()
                            null
                        } else {
                            readSettings(jr)
                        }
                    }
                    else -> throw BackupException(
                        BackupErrorCode.INVALID_FORMAT,
                        "Неизвестное поле верхнего уровня в снимке: $key",
                    )
                }
            }
            jr.expectEof()
        } catch (e: BackupException) {
            throw e
        } catch (e: java.nio.charset.CharacterCodingException) {
            throw BackupException(BackupErrorCode.INVALID_FORMAT, "Некорректная кодировка UTF-8 в снимке", e)
        } catch (e: MoneyOverflowException) {
            throw BackupException(BackupErrorCode.INVALID_FORMAT, "Переполнение суммы в снимке: ${e.message}", e)
        }

        val ver = snapshotFormatVersion
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует поле snapshotFormatVersion")
        val exportedAt = exportedAtEpochMs
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует поле exportedAtEpochMs")
        val cur = currency
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует поле currency")
        if (cur != LedgerConstants.CURRENCY_KGS) {
            throw BackupException(
                BackupErrorCode.INVALID_FORMAT,
                "Неподдерживаемая валюта снимка: $cur (ожидается ${LedgerConstants.CURRENCY_KGS})",
            )
        }
        val parsedCounts = counts
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует блок counts")
        val parsedTotals = totals
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует блок totals")
        val parsedAccounts = accounts
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует массив accounts")
        val parsedCategories = categories
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует массив categories")
        val parsedOperations = operations
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует массив operations")
        val parsedPostings = postings
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует массив postings")
        val parsedBatches = importBatches
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует массив importBatches")
        val parsedRows = importRows
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует массив importRows")
        val parsedAllocations = allocations
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует массив allocations")
        val parsedReconciliations = reconciliations
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует массив reconciliations")
        if (!settingsSeen) {
            throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует поле settings")
        }

        val sortedOperations = try {
            validateDomainAndOrder(
                accounts = parsedAccounts,
                categories = parsedCategories,
                operations = parsedOperations,
                postings = parsedPostings,
                importBatches = parsedBatches,
                importRows = parsedRows,
                allocations = parsedAllocations,
                reconciliations = parsedReconciliations,
                settings = settings,
                declaredCounts = parsedCounts,
                declaredTotals = parsedTotals,
            )
        } catch (e: MoneyOverflowException) {
            throw BackupException(BackupErrorCode.INVALID_FORMAT, "Переполнение при расчёте итогов снимка", e)
        }

        return FullLedgerSnapshot(
            snapshotFormatVersion = ver,
            exportedAtEpochMs = exportedAt,
            currency = cur,
            counts = parsedCounts,
            totals = parsedTotals,
            accounts = parsedAccounts,
            categories = parsedCategories,
            operations = sortedOperations,
            postings = parsedPostings,
            importBatches = parsedBatches,
            importRows = parsedRows,
            allocations = parsedAllocations,
            reconciliations = parsedReconciliations,
            settings = settings,
        )
    }

    private fun validateDomainAndOrder(
        accounts: List<AccountEntity>,
        categories: List<CategoryEntity>,
        operations: List<OperationEntity>,
        postings: List<PostingEntity>,
        importBatches: List<ImportBatchEntity>,
        importRows: List<ImportRowEntity>,
        allocations: List<AllocationEntity>,
        reconciliations: List<ReconciliationEntity>,
        settings: SettingsEntity?,
        declaredCounts: SnapshotCounts,
        declaredTotals: SnapshotTotals,
    ): List<OperationEntity> {
        val actualCounts = computeCounts(
            accounts, categories, operations, postings, importBatches,
            importRows, allocations, reconciliations, settings,
        )
        if (actualCounts != declaredCounts) {
            throw BackupException(
                BackupErrorCode.INVALID_FORMAT,
                "Контрольные счётчики снимка не совпадают с фактическим числом записей",
            )
        }

        val accountsById = LinkedHashMap<String, AccountEntity>(accounts.size)
        for (a in accounts) {
            if (a.id.isBlank()) invalid("Пустой id счёта")
            if (a.name.isBlank()) invalid("Пустое имя счёта ${a.id}")
            if (a.currency != LedgerConstants.CURRENCY_KGS) {
                invalid("Неподдерживаемая валюта счёта ${a.id}: ${a.currency}")
            }
            requireEnum<AccountKind>(a.kind, "Account.kind")
            requireLocalDate(a.openingOn, "Account.openingOn")
            if (accountsById.put(a.id, a) != null) invalid("Дублирующийся id счёта: ${a.id}")
        }

        val categoriesById = LinkedHashMap<String, CategoryEntity>(categories.size)
        for (c in categories) {
            if (c.id.isBlank()) invalid("Пустой id категории")
            if (c.name.isBlank()) invalid("Пустое имя категории ${c.id}")
            requireEnum<CategoryKind>(c.kind, "Category.kind")
            if (categoriesById.put(c.id, c) != null) invalid("Дублирующийся id категории: ${c.id}")
        }

        val operationsById = LinkedHashMap<String, OperationEntity>(operations.size)
        for (o in operations) {
            if (o.id.isBlank()) invalid("Пустой id операции")
            requireEnum<OperationKind>(o.kind, "Operation.kind")
            requireLocalDate(o.occurredOn, "Operation.occurredOn")
            requireEnum<DateSemantics>(o.dateSemantics, "Operation.dateSemantics")
            if (o.version < 1L) invalid("Некорректная версия операции ${o.id}: ${o.version}")
            if (o.categoryId != null && !categoriesById.containsKey(o.categoryId)) {
                invalid("Операция ${o.id} ссылается на отсутствующую категорию ${o.categoryId}")
            }
            if (operationsById.put(o.id, o) != null) invalid("Дублирующийся id операции: ${o.id}")
        }

        // Topologically sort operations by originalId so parents are always inserted before children
        // and cycles or broken self-references are rejected before touching any DB.
        val sortedOperations = topologicalSortOperations(operations, operationsById)

        val postingsById = LinkedHashMap<String, PostingEntity>(postings.size)
        for (p in postings) {
            if (p.id.isBlank()) invalid("Пустой id движения")
            if (!operationsById.containsKey(p.operationId)) {
                invalid("Движение ${p.id} ссылается на отсутствующую операцию ${p.operationId}")
            }
            if (!accountsById.containsKey(p.accountId)) {
                invalid("Движение ${p.id} ссылается на отсутствующий счёт ${p.accountId}")
            }
            requireEnum<PostingRole>(p.role, "Posting.role")
            requireEnum<PostingStatus>(p.status, "Posting.status")
            if (p.postedOn != null) requireLocalDate(p.postedOn, "Posting.postedOn")
            if (postingsById.put(p.id, p) != null) invalid("Дублирующийся id движения: ${p.id}")
        }

        val batchesById = LinkedHashMap<String, ImportBatchEntity>(importBatches.size)
        for (b in importBatches) {
            if (b.id.isBlank()) invalid("Пустой id пакета импорта")
            if (!accountsById.containsKey(b.accountId)) {
                invalid("Пакет импорта ${b.id} ссылается на отсутствующий счёт ${b.accountId}")
            }
            val start = requireLocalDate(b.periodStart, "ImportBatch.periodStart")
            val end = requireLocalDate(b.periodEnd, "ImportBatch.periodEnd")
            if (start > end) invalid("Некорректный период пакета импорта ${b.id}")
            if (b.rowCount < 0) invalid("Отрицательный rowCount пакета импорта ${b.id}")
            if (batchesById.put(b.id, b) != null) invalid("Дублирующийся id пакета импорта: ${b.id}")
        }

        // Recompute each batch including unresolved rows, as in commitStatementImport.
        class Turnover(var count: Int = 0, var debit: Long = 0L, var credit: Long = 0L)
        val turnovers = HashMap<String, Turnover>()
        val rowsById = LinkedHashMap<String, ImportRowEntity>(importRows.size)
        for (r in importRows) {
            if (r.id.isBlank()) invalid("Пустой id строки импорта")
            if (!batchesById.containsKey(r.batchId)) {
                invalid("Строка импорта ${r.id} ссылается на отсутствующий пакет ${r.batchId}")
            }
            if (r.currency != LedgerConstants.CURRENCY_KGS) {
                invalid("Неподдерживаемая валюта строки импорта ${r.id}: ${r.currency}")
            }
            if (r.occurredOn != null) requireLocalDate(r.occurredOn, "ImportRow.occurredOn")
            if (r.postedOn != null) requireLocalDate(r.postedOn, "ImportRow.postedOn")
            requireEnum<ImportRowDecision>(r.decision, "ImportRow.decision")
            if (rowsById.put(r.id, r) != null) invalid("Дублирующийся id строки импорта: ${r.id}")
            val turnover = turnovers.getOrPut(r.batchId) { Turnover() }
            turnover.count++
            when {
                r.signedMinor < 0L -> turnover.debit = CheckedMoneyMath.addExact(turnover.debit, absLong(r.signedMinor))
                r.signedMinor > 0L -> turnover.credit = CheckedMoneyMath.addExact(turnover.credit, r.signedMinor)
                else -> invalid("Нулевая сумма в строке выписки")
            }
        }
        for (batch in importBatches) {
            val actual = turnovers[batch.id] ?: Turnover()
            if (actual.count != batch.rowCount || actual.debit != batch.computedDebitMinor ||
                actual.credit != batch.computedCreditMinor
            ) invalid("Количество строк или обороты не совпадают с итогами пакета импорта")
        }

        // Validate Allocation invariants (unique pair, same account, same sign, row totals, batch cap).
        val allocIds = HashSet<String>(allocations.size)
        val allocPairs = HashSet<Pair<String, String>>(allocations.size)
        val allocSumByRow = HashMap<String, Long>()
        val allocSumByBatchPosting = HashMap<Pair<String, String>, Long>()
        for (al in allocations) {
            if (al.id.isBlank()) invalid("Пустой id связи Allocation")
            if (!allocIds.add(al.id)) invalid("Дублирующийся id связи Allocation: ${al.id}")
            if (!allocPairs.add(al.rowId to al.postingId)) {
                invalid("Дублирующаяся пара Allocation (${al.rowId}, ${al.postingId})")
            }
            val row = rowsById[al.rowId]
                ?: invalid("Связь Allocation ${al.id} ссылается на отсутствующую строку ${al.rowId}")
            val batch = batchesById[row.batchId]
                ?: invalid("Пакет ${row.batchId} строки ${row.id} не найден")
            val posting = postingsById[al.postingId]
                ?: invalid("Связь Allocation ${al.id} ссылается на отсутствующее движение ${al.postingId}")
            if (posting.accountId != batch.accountId) {
                invalid("Связь Allocation ${al.id} соединяет разные счета (${posting.accountId} != ${batch.accountId})")
            }
            if (operationsById.getValue(posting.operationId).cancelled || posting.status != PostingStatus.POSTED.name ||
                row.postedOn == null || row.postedOn != posting.postedOn
            ) invalid("Связанное движение отменено или не подтверждено на дату выписки")
            if (al.signedMinor == 0L ||
                signum(al.signedMinor) != signum(row.signedMinor) ||
                signum(al.signedMinor) != signum(posting.signedMinor)
            ) {
                invalid("Несовпадение знака в связи Allocation ${al.id}")
            }
            allocSumByRow[al.rowId] = CheckedMoneyMath.addExact(allocSumByRow[al.rowId] ?: 0L, al.signedMinor)
            val bpKey = row.batchId to al.postingId
            val batchPostingSum = CheckedMoneyMath.addExact(allocSumByBatchPosting[bpKey] ?: 0L, al.signedMinor)
            if (absLong(batchPostingSum) > absLong(posting.signedMinor)) {
                invalid("Движение ${al.postingId} в пакете ${row.batchId} распределено сверх своей суммы")
            }
            allocSumByBatchPosting[bpKey] = batchPostingSum
        }
        // Iterate over rows, including any that lost ALL allocations in transit.
        for (row in importRows) {
            val sum = allocSumByRow[row.id]
            val unresolved = row.decision == ImportRowDecision.SKIPPED.name ||
                row.decision == ImportRowDecision.CONFLICT.name
            if (unresolved && sum != null) invalid("Неразрешённая строка выписки связана с движением")
            if (!unresolved && sum != row.signedMinor) invalid("Нет полного распределения подтверждённой строки выписки")
        }

        val recIds = HashSet<String>(reconciliations.size)
        for (rc in reconciliations) {
            if (rc.id.isBlank()) invalid("Пустой id сверки")
            if (!recIds.add(rc.id)) invalid("Дублирующийся id сверки: ${rc.id}")
            if (!accountsById.containsKey(rc.accountId)) {
                invalid("Сверка ${rc.id} ссылается на отсутствующий счёт ${rc.accountId}")
            }
            if (rc.batchId != null) {
                val batch = batchesById[rc.batchId] ?: invalid("Отсутствует пакет сверки")
                if (batch.accountId != rc.accountId || batch.periodStart != rc.periodStart ||
                    batch.periodEnd != rc.periodEnd
                ) invalid("Счёт или период сверки не совпадает с пакетом выписки")
            }
            val start = requireLocalDate(rc.periodStart, "Reconciliation.periodStart")
            val end = requireLocalDate(rc.periodEnd, "Reconciliation.periodEnd")
            if (start > end) invalid("Некорректный период сверки ${rc.id}")
            requireEnum<BalanceSource>(rc.balanceSource, "Reconciliation.balanceSource")
            requireEnum<ReconciliationStatus>(rc.status, "Reconciliation.status")
        }

        if (settings != null) {
            requireEnum<ThemeMode>(settings.themeMode, "Settings.themeMode")
            if (settings.primaryAccountId != null && !accountsById.containsKey(settings.primaryAccountId)) {
                invalid("Настройки ссылаются на отсутствующий основной счёт ${settings.primaryAccountId}")
            }
        }

        val actualTotals = computeTotals(accounts, sortedOperations, postings)
        if (actualTotals != declaredTotals) {
            throw BackupException(
                BackupErrorCode.INVALID_FORMAT,
                "Финансовые итоги снимка не совпадают с контрольными значениями",
            )
        }

        return sortedOperations
    }

    private fun topologicalSortOperations(
        operations: List<OperationEntity>,
        operationsById: Map<String, OperationEntity>,
    ): List<OperationEntity> {
        // 0 = unvisited, 1 = visiting, 2 = visited
        val state = HashMap<String, Int>(operations.size)
        val result = ArrayList<OperationEntity>(operations.size)

        fun visit(op: OperationEntity) {
            when (state[op.id] ?: 0) {
                2 -> return
                1 -> invalid("Обнаружена циклическая ссылка originalId у операции ${op.id}")
            }
            state[op.id] = 1
            val parentId = op.originalId
            if (parentId != null) {
                val parent = operationsById[parentId]
                    ?: invalid("Операция ${op.id} ссылается на отсутствующую исходную операцию $parentId")
                visit(parent)
            }
            state[op.id] = 2
            result.add(op)
        }

        for (op in operations) {
            visit(op)
        }
        return result
    }

    // ---- Entity readers ----

    private fun readCounts(jr: StrictJsonReader): SnapshotCounts {
        var accounts: Int? = null
        var categories: Int? = null
        var operations: Int? = null
        var postings: Int? = null
        var importBatches: Int? = null
        var importRows: Int? = null
        var allocations: Int? = null
        var reconciliations: Int? = null
        var hasSettings: Boolean? = null
        jr.readObject { key ->
            when (key) {
                "accounts" -> accounts = jr.readInt("counts.accounts")
                "categories" -> categories = jr.readInt("counts.categories")
                "operations" -> operations = jr.readInt("counts.operations")
                "postings" -> postings = jr.readInt("counts.postings")
                "importBatches" -> importBatches = jr.readInt("counts.importBatches")
                "importRows" -> importRows = jr.readInt("counts.importRows")
                "allocations" -> allocations = jr.readInt("counts.allocations")
                "reconciliations" -> reconciliations = jr.readInt("counts.reconciliations")
                "hasSettings" -> hasSettings = jr.readBoolean("counts.hasSettings")
                else -> invalid("Неизвестное поле counts.$key")
            }
        }
        return SnapshotCounts(
            accounts = accounts ?: missing("counts.accounts"),
            categories = categories ?: missing("counts.categories"),
            operations = operations ?: missing("counts.operations"),
            postings = postings ?: missing("counts.postings"),
            importBatches = importBatches ?: missing("counts.importBatches"),
            importRows = importRows ?: missing("counts.importRows"),
            allocations = allocations ?: missing("counts.allocations"),
            reconciliations = reconciliations ?: missing("counts.reconciliations"),
            hasSettings = hasSettings ?: missing("counts.hasSettings"),
        )
    }

    private fun readTotals(jr: StrictJsonReader): SnapshotTotals {
        var activeAccountsCount: Int? = null
        var activeOperationsCount: Int? = null
        var activeAccountsBalanceMinor: Long? = null
        var allAccountsBalanceMinor: Long? = null
        jr.readObject { key ->
            when (key) {
                "activeAccountsCount" -> activeAccountsCount = jr.readInt("totals.activeAccountsCount")
                "activeOperationsCount" -> activeOperationsCount = jr.readInt("totals.activeOperationsCount")
                "activeAccountsBalanceMinor" -> activeAccountsBalanceMinor = jr.readLong("totals.activeAccountsBalanceMinor")
                "allAccountsBalanceMinor" -> allAccountsBalanceMinor = jr.readLong("totals.allAccountsBalanceMinor")
                else -> invalid("Неизвестное поле totals.$key")
            }
        }
        return SnapshotTotals(
            activeAccountsCount = activeAccountsCount ?: missing("totals.activeAccountsCount"),
            activeOperationsCount = activeOperationsCount ?: missing("totals.activeOperationsCount"),
            activeAccountsBalanceMinor = activeAccountsBalanceMinor ?: missing("totals.activeAccountsBalanceMinor"),
            allAccountsBalanceMinor = allAccountsBalanceMinor ?: missing("totals.allAccountsBalanceMinor"),
        )
    }

    private fun readAccount(jr: StrictJsonReader): AccountEntity {
        var id: String? = null
        var name: String? = null
        var kind: String? = null
        var currency: String? = null
        var openingMinor: Long? = null
        var openingOn: String? = null
        var archived: Boolean? = null
        var sortOrder: Int? = null
        var hiddenOnHome: Boolean? = null
        var isPrimary: Boolean? = null
        jr.readObject { key ->
            when (key) {
                "id" -> id = jr.readString("account.id")
                "name" -> name = jr.readString("account.name")
                "kind" -> kind = jr.readString("account.kind")
                "currency" -> currency = jr.readString("account.currency")
                "openingMinor" -> openingMinor = jr.readLong("account.openingMinor")
                "openingOn" -> openingOn = jr.readString("account.openingOn")
                "archived" -> archived = jr.readBoolean("account.archived")
                "sortOrder" -> sortOrder = jr.readInt("account.sortOrder")
                "hiddenOnHome" -> hiddenOnHome = jr.readBoolean("account.hiddenOnHome")
                "isPrimary" -> isPrimary = jr.readBoolean("account.isPrimary")
                else -> invalid("Неизвестное поле account.$key")
            }
        }
        return AccountEntity(
            id = id ?: missing("account.id"),
            name = name ?: missing("account.name"),
            kind = kind ?: missing("account.kind"),
            currency = currency ?: missing("account.currency"),
            openingMinor = openingMinor ?: missing("account.openingMinor"),
            openingOn = openingOn ?: missing("account.openingOn"),
            archived = archived ?: missing("account.archived"),
            sortOrder = sortOrder ?: missing("account.sortOrder"),
            hiddenOnHome = hiddenOnHome ?: missing("account.hiddenOnHome"),
            isPrimary = isPrimary ?: missing("account.isPrimary"),
        )
    }

    private fun readCategory(jr: StrictJsonReader): CategoryEntity {
        var id: String? = null
        var name: String? = null
        var kind: String? = null
        var archived: Boolean? = null
        var sortOrder: Int? = null
        jr.readObject { key ->
            when (key) {
                "id" -> id = jr.readString("category.id")
                "name" -> name = jr.readString("category.name")
                "kind" -> kind = jr.readString("category.kind")
                "archived" -> archived = jr.readBoolean("category.archived")
                "sortOrder" -> sortOrder = jr.readInt("category.sortOrder")
                else -> invalid("Неизвестное поле category.$key")
            }
        }
        return CategoryEntity(
            id = id ?: missing("category.id"),
            name = name ?: missing("category.name"),
            kind = kind ?: missing("category.kind"),
            archived = archived ?: missing("category.archived"),
            sortOrder = sortOrder ?: missing("category.sortOrder"),
        )
    }

    private fun readOperation(jr: StrictJsonReader): OperationEntity {
        var id: String? = null
        var kind: String? = null
        var occurredOn: String? = null
        var dateSemantics: String? = null
        var categoryIdSeen = false
        var categoryId: String? = null
        var note: String? = null
        var originalIdSeen = false
        var originalId: String? = null
        var version: Long? = null
        var cancelled: Boolean? = null
        var cancelledAtSeen = false
        var cancelledAtEpochMs: Long? = null
        jr.readObject { key ->
            when (key) {
                "id" -> id = jr.readString("operation.id")
                "kind" -> kind = jr.readString("operation.kind")
                "occurredOn" -> occurredOn = jr.readString("operation.occurredOn")
                "dateSemantics" -> dateSemantics = jr.readString("operation.dateSemantics")
                "categoryId" -> {
                    categoryIdSeen = true
                    categoryId = jr.readNullableString("operation.categoryId")
                }
                "note" -> note = jr.readString("operation.note")
                "originalId" -> {
                    originalIdSeen = true
                    originalId = jr.readNullableString("operation.originalId")
                }
                "version" -> version = jr.readLong("operation.version")
                "cancelled" -> cancelled = jr.readBoolean("operation.cancelled")
                "cancelledAtEpochMs" -> {
                    cancelledAtSeen = true
                    cancelledAtEpochMs = jr.readNullableLong("operation.cancelledAtEpochMs")
                }
                else -> invalid("Неизвестное поле operation.$key")
            }
        }
        if (!categoryIdSeen) missing("operation.categoryId")
        if (!originalIdSeen) missing("operation.originalId")
        if (!cancelledAtSeen) missing("operation.cancelledAtEpochMs")
        return OperationEntity(
            id = id ?: missing("operation.id"),
            kind = kind ?: missing("operation.kind"),
            occurredOn = occurredOn ?: missing("operation.occurredOn"),
            dateSemantics = dateSemantics ?: missing("operation.dateSemantics"),
            categoryId = categoryId,
            note = note ?: missing("operation.note"),
            originalId = originalId,
            version = version ?: missing("operation.version"),
            cancelled = cancelled ?: missing("operation.cancelled"),
            cancelledAtEpochMs = cancelledAtEpochMs,
        )
    }

    private fun readPosting(jr: StrictJsonReader): PostingEntity {
        var id: String? = null
        var operationId: String? = null
        var accountId: String? = null
        var signedMinor: Long? = null
        var role: String? = null
        var postedOnSeen = false
        var postedOn: String? = null
        var status: String? = null
        jr.readObject { key ->
            when (key) {
                "id" -> id = jr.readString("posting.id")
                "operationId" -> operationId = jr.readString("posting.operationId")
                "accountId" -> accountId = jr.readString("posting.accountId")
                "signedMinor" -> signedMinor = jr.readLong("posting.signedMinor")
                "role" -> role = jr.readString("posting.role")
                "postedOn" -> {
                    postedOnSeen = true
                    postedOn = jr.readNullableString("posting.postedOn")
                }
                "status" -> status = jr.readString("posting.status")
                else -> invalid("Неизвестное поле posting.$key")
            }
        }
        if (!postedOnSeen) missing("posting.postedOn")
        return PostingEntity(
            id = id ?: missing("posting.id"),
            operationId = operationId ?: missing("posting.operationId"),
            accountId = accountId ?: missing("posting.accountId"),
            signedMinor = signedMinor ?: missing("posting.signedMinor"),
            role = role ?: missing("posting.role"),
            postedOn = postedOn,
            status = status ?: missing("posting.status"),
        )
    }

    private fun readImportBatch(jr: StrictJsonReader): ImportBatchEntity {
        var id: String? = null
        var accountId: String? = null
        var periodStart: String? = null
        var periodEnd: String? = null
        var fileFingerprint: String? = null
        var parserVersion: Int? = null
        var openingSeen = false
        var openingMinor: Long? = null
        var closingSeen = false
        var closingMinor: Long? = null
        var declDebitSeen = false
        var declaredDebitMinor: Long? = null
        var declCreditSeen = false
        var declaredCreditMinor: Long? = null
        var computedDebitMinor: Long? = null
        var computedCreditMinor: Long? = null
        var rowCount: Int? = null
        var importedAtEpochMs: Long? = null
        jr.readObject { key ->
            when (key) {
                "id" -> id = jr.readString("importBatch.id")
                "accountId" -> accountId = jr.readString("importBatch.accountId")
                "periodStart" -> periodStart = jr.readString("importBatch.periodStart")
                "periodEnd" -> periodEnd = jr.readString("importBatch.periodEnd")
                "fileFingerprint" -> fileFingerprint = jr.readString("importBatch.fileFingerprint")
                "parserVersion" -> parserVersion = jr.readInt("importBatch.parserVersion")
                "openingMinor" -> {
                    openingSeen = true
                    openingMinor = jr.readNullableLong("importBatch.openingMinor")
                }
                "closingMinor" -> {
                    closingSeen = true
                    closingMinor = jr.readNullableLong("importBatch.closingMinor")
                }
                "declaredDebitMinor" -> {
                    declDebitSeen = true
                    declaredDebitMinor = jr.readNullableLong("importBatch.declaredDebitMinor")
                }
                "declaredCreditMinor" -> {
                    declCreditSeen = true
                    declaredCreditMinor = jr.readNullableLong("importBatch.declaredCreditMinor")
                }
                "computedDebitMinor" -> computedDebitMinor = jr.readLong("importBatch.computedDebitMinor")
                "computedCreditMinor" -> computedCreditMinor = jr.readLong("importBatch.computedCreditMinor")
                "rowCount" -> rowCount = jr.readInt("importBatch.rowCount")
                "importedAtEpochMs" -> importedAtEpochMs = jr.readLong("importBatch.importedAtEpochMs")
                else -> invalid("Неизвестное поле importBatch.$key")
            }
        }
        if (!openingSeen) missing("importBatch.openingMinor")
        if (!closingSeen) missing("importBatch.closingMinor")
        if (!declDebitSeen) missing("importBatch.declaredDebitMinor")
        if (!declCreditSeen) missing("importBatch.declaredCreditMinor")
        return ImportBatchEntity(
            id = id ?: missing("importBatch.id"),
            accountId = accountId ?: missing("importBatch.accountId"),
            periodStart = periodStart ?: missing("importBatch.periodStart"),
            periodEnd = periodEnd ?: missing("importBatch.periodEnd"),
            fileFingerprint = fileFingerprint ?: missing("importBatch.fileFingerprint"),
            parserVersion = parserVersion ?: missing("importBatch.parserVersion"),
            openingMinor = openingMinor,
            closingMinor = closingMinor,
            declaredDebitMinor = declaredDebitMinor,
            declaredCreditMinor = declaredCreditMinor,
            computedDebitMinor = computedDebitMinor ?: missing("importBatch.computedDebitMinor"),
            computedCreditMinor = computedCreditMinor ?: missing("importBatch.computedCreditMinor"),
            rowCount = rowCount ?: missing("importBatch.rowCount"),
            importedAtEpochMs = importedAtEpochMs ?: missing("importBatch.importedAtEpochMs"),
        )
    }

    private fun readImportRow(jr: StrictJsonReader): ImportRowEntity {
        var id: String? = null
        var batchId: String? = null
        var sheetName: String? = null
        var sectionIndex: Int? = null
        var rowNumber: Int? = null
        var occurredSeen = false
        var occurredOn: String? = null
        var postedSeen = false
        var postedOn: String? = null
        var bankIdSeen = false
        var bankId: String? = null
        var currency: String? = null
        var signedMinor: Long? = null
        var description: String? = null
        var decision: String? = null
        jr.readObject { key ->
            when (key) {
                "id" -> id = jr.readString("importRow.id")
                "batchId" -> batchId = jr.readString("importRow.batchId")
                "sheetName" -> sheetName = jr.readString("importRow.sheetName")
                "sectionIndex" -> sectionIndex = jr.readInt("importRow.sectionIndex")
                "rowNumber" -> rowNumber = jr.readInt("importRow.rowNumber")
                "occurredOn" -> {
                    occurredSeen = true
                    occurredOn = jr.readNullableString("importRow.occurredOn")
                }
                "postedOn" -> {
                    postedSeen = true
                    postedOn = jr.readNullableString("importRow.postedOn")
                }
                "bankId" -> {
                    bankIdSeen = true
                    bankId = jr.readNullableString("importRow.bankId")
                }
                "currency" -> currency = jr.readString("importRow.currency")
                "signedMinor" -> signedMinor = jr.readLong("importRow.signedMinor")
                "description" -> description = jr.readString("importRow.description")
                "decision" -> decision = jr.readString("importRow.decision")
                else -> invalid("Неизвестное поле importRow.$key")
            }
        }
        if (!occurredSeen) missing("importRow.occurredOn")
        if (!postedSeen) missing("importRow.postedOn")
        if (!bankIdSeen) missing("importRow.bankId")
        return ImportRowEntity(
            id = id ?: missing("importRow.id"),
            batchId = batchId ?: missing("importRow.batchId"),
            sheetName = sheetName ?: missing("importRow.sheetName"),
            sectionIndex = sectionIndex ?: missing("importRow.sectionIndex"),
            rowNumber = rowNumber ?: missing("importRow.rowNumber"),
            occurredOn = occurredOn,
            postedOn = postedOn,
            bankId = bankId,
            currency = currency ?: missing("importRow.currency"),
            signedMinor = signedMinor ?: missing("importRow.signedMinor"),
            description = description ?: missing("importRow.description"),
            decision = decision ?: missing("importRow.decision"),
        )
    }

    private fun readAllocation(jr: StrictJsonReader): AllocationEntity {
        var id: String? = null
        var rowId: String? = null
        var postingId: String? = null
        var signedMinor: Long? = null
        jr.readObject { key ->
            when (key) {
                "id" -> id = jr.readString("allocation.id")
                "rowId" -> rowId = jr.readString("allocation.rowId")
                "postingId" -> postingId = jr.readString("allocation.postingId")
                "signedMinor" -> signedMinor = jr.readLong("allocation.signedMinor")
                else -> invalid("Неизвестное поле allocation.$key")
            }
        }
        return AllocationEntity(
            id = id ?: missing("allocation.id"),
            rowId = rowId ?: missing("allocation.rowId"),
            postingId = postingId ?: missing("allocation.postingId"),
            signedMinor = signedMinor ?: missing("allocation.signedMinor"),
        )
    }

    private fun readReconciliation(jr: StrictJsonReader): ReconciliationEntity {
        var id: String? = null
        var accountId: String? = null
        var periodStart: String? = null
        var periodEnd: String? = null
        var balanceSource: String? = null
        var batchIdSeen = false
        var batchId: String? = null
        var calculatedClosingMinor: Long? = null
        var externalClosingMinor: Long? = null
        var discrepancyMinor: Long? = null
        var status: String? = null
        var checkedRevision: Long? = null
        var reasonSummary: String? = null
        var checkedAtEpochMs: Long? = null
        jr.readObject { key ->
            when (key) {
                "id" -> id = jr.readString("reconciliation.id")
                "accountId" -> accountId = jr.readString("reconciliation.accountId")
                "periodStart" -> periodStart = jr.readString("reconciliation.periodStart")
                "periodEnd" -> periodEnd = jr.readString("reconciliation.periodEnd")
                "balanceSource" -> balanceSource = jr.readString("reconciliation.balanceSource")
                "batchId" -> {
                    batchIdSeen = true
                    batchId = jr.readNullableString("reconciliation.batchId")
                }
                "calculatedClosingMinor" -> calculatedClosingMinor = jr.readLong("reconciliation.calculatedClosingMinor")
                "externalClosingMinor" -> externalClosingMinor = jr.readLong("reconciliation.externalClosingMinor")
                "discrepancyMinor" -> discrepancyMinor = jr.readLong("reconciliation.discrepancyMinor")
                "status" -> status = jr.readString("reconciliation.status")
                "checkedRevision" -> checkedRevision = jr.readLong("reconciliation.checkedRevision")
                "reasonSummary" -> reasonSummary = jr.readString("reconciliation.reasonSummary")
                "checkedAtEpochMs" -> checkedAtEpochMs = jr.readLong("reconciliation.checkedAtEpochMs")
                else -> invalid("Неизвестное поле reconciliation.$key")
            }
        }
        if (!batchIdSeen) missing("reconciliation.batchId")
        return ReconciliationEntity(
            id = id ?: missing("reconciliation.id"),
            accountId = accountId ?: missing("reconciliation.accountId"),
            periodStart = periodStart ?: missing("reconciliation.periodStart"),
            periodEnd = periodEnd ?: missing("reconciliation.periodEnd"),
            balanceSource = balanceSource ?: missing("reconciliation.balanceSource"),
            batchId = batchId,
            calculatedClosingMinor = calculatedClosingMinor ?: missing("reconciliation.calculatedClosingMinor"),
            externalClosingMinor = externalClosingMinor ?: missing("reconciliation.externalClosingMinor"),
            discrepancyMinor = discrepancyMinor ?: missing("reconciliation.discrepancyMinor"),
            status = status ?: missing("reconciliation.status"),
            checkedRevision = checkedRevision ?: missing("reconciliation.checkedRevision"),
            reasonSummary = reasonSummary ?: missing("reconciliation.reasonSummary"),
            checkedAtEpochMs = checkedAtEpochMs ?: missing("reconciliation.checkedAtEpochMs"),
        )
    }

    private fun readSettings(jr: StrictJsonReader): SettingsEntity {
        var settingsVersion: Int? = null
        var primarySeen = false
        var primaryAccountId: String? = null
        var recentLimit: Int? = null
        var homeSectionOrderCsv: String? = null
        var hiddenAccountIdsCsv: String? = null
        var themeMode: String? = null
        jr.readObject { key ->
            when (key) {
                "settingsVersion" -> settingsVersion = jr.readInt("settings.settingsVersion")
                "primaryAccountId" -> {
                    primarySeen = true
                    primaryAccountId = jr.readNullableString("settings.primaryAccountId")
                }
                "recentLimit" -> recentLimit = jr.readInt("settings.recentLimit")
                "homeSectionOrderCsv" -> homeSectionOrderCsv = jr.readString("settings.homeSectionOrderCsv")
                "hiddenAccountIdsCsv" -> hiddenAccountIdsCsv = jr.readString("settings.hiddenAccountIdsCsv")
                "themeMode" -> themeMode = jr.readString("settings.themeMode")
                else -> invalid("Неизвестное поле settings.$key")
            }
        }
        if (!primarySeen) missing("settings.primaryAccountId")
        return SettingsEntity(
            id = 1,
            settingsVersion = settingsVersion ?: missing("settings.settingsVersion"),
            primaryAccountId = primaryAccountId,
            recentLimit = recentLimit ?: missing("settings.recentLimit"),
            homeSectionOrderCsv = homeSectionOrderCsv ?: missing("settings.homeSectionOrderCsv"),
            hiddenAccountIdsCsv = hiddenAccountIdsCsv ?: missing("settings.hiddenAccountIdsCsv"),
            themeMode = themeMode ?: missing("settings.themeMode"),
        )
    }

    private inline fun <reified T : Enum<T>> requireEnum(value: String, field: String): T =
        try {
            enumValueOf<T>(value)
        } catch (e: IllegalArgumentException) {
            throw BackupException(BackupErrorCode.INVALID_FORMAT, "Некорректное значение $field: $value", e)
        }

    private fun requireLocalDate(value: String, field: String): LocalDate =
        try {
            LocalDate.parse(value)
        } catch (e: Exception) {
            throw BackupException(BackupErrorCode.INVALID_FORMAT, "Некорректная дата $field: $value", e)
        }

    private fun signum(v: Long): Int = when {
        v > 0L -> 1
        v < 0L -> -1
        else -> 0
    }

    private fun absLong(v: Long): Long = if (v < 0L) CheckedMoneyMath.negateExact(v) else v

    private fun missing(field: String): Nothing =
        throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует обязательное поле $field")

    private fun invalid(message: String): Nothing =
        throw BackupException(BackupErrorCode.INVALID_FORMAT, message)

    // ---- Streaming Strict JSON Writer ----

    private class StrictJsonWriter(private val out: Writer) {
        private val needComma = ArrayList<Boolean>()
        private var afterName = false

        fun beginObject() {
            beforeValue()
            out.write('{'.code)
            needComma.add(false)
        }

        fun endObject() {
            needComma.removeAt(needComma.lastIndex)
            out.write('}'.code)
        }

        fun beginArray() {
            beforeValue()
            out.write('['.code)
            needComma.add(false)
        }

        fun endArray() {
            needComma.removeAt(needComma.lastIndex)
            out.write(']'.code)
        }

        fun name(key: String) {
            if (needComma.isNotEmpty()) {
                if (needComma[needComma.lastIndex]) {
                    out.write(','.code)
                } else {
                    needComma[needComma.lastIndex] = true
                }
            }
            writeQuotedString(key)
            out.write(':'.code)
            afterName = true
        }

        fun fieldString(key: String, value: String) {
            name(key)
            writeStringValue(value)
        }

        fun fieldNullableString(key: String, value: String?) {
            name(key)
            if (value == null) writeNull() else writeStringValue(value)
        }

        fun fieldLong(key: String, value: Long) {
            name(key)
            beforeValue()
            out.write(value.toString())
        }

        fun fieldNullableLong(key: String, value: Long?) {
            name(key)
            if (value == null) writeNull() else {
                beforeValue()
                out.write(value.toString())
            }
        }

        fun fieldInt(key: String, value: Int) {
            name(key)
            beforeValue()
            out.write(value.toString())
        }

        fun fieldBoolean(key: String, value: Boolean) {
            name(key)
            beforeValue()
            out.write(if (value) "true" else "false")
        }

        fun writeNull() {
            beforeValue()
            out.write("null")
        }

        private fun writeStringValue(value: String) {
            beforeValue()
            writeQuotedString(value)
        }

        private fun beforeValue() {
            if (afterName) {
                afterName = false
                return
            }
            if (needComma.isNotEmpty()) {
                if (needComma[needComma.lastIndex]) {
                    out.write(','.code)
                } else {
                    needComma[needComma.lastIndex] = true
                }
            }
        }

        private fun writeQuotedString(s: String) {
            out.write('"'.code)
            for (i in s.indices) {
                val ch = s[i]
                when (ch) {
                    '"' -> out.write("\\\"")
                    '\\' -> out.write("\\\\")
                    '\b' -> out.write("\\b")
                    '\u000C' -> out.write("\\f")
                    '\n' -> out.write("\\n")
                    '\r' -> out.write("\\r")
                    '\t' -> out.write("\\t")
                    else -> {
                        if (ch.code < 0x20) {
                            out.write(String.format("\\u%04x", ch.code))
                        } else {
                            out.write(ch.code)
                        }
                    }
                }
            }
            out.write('"'.code)
        }
    }

    // ---- Streaming Strict JSON Reader ----

    private class StrictJsonReader(private val reader: Reader) {
        private var current: Int = reader.read()

        fun expectEof() {
            skipWs()
            if (current != -1) {
                fail("Лишние символы после конца JSON снимка")
            }
        }

        fun peekNull(): Boolean {
            skipWs()
            return current == 'n'.code
        }

        fun readNull() {
            skipWs()
            expectLiteral("null")
        }

        fun readObject(onField: (String) -> Unit) {
            skipWs()
            expect('{')
            skipWs()
            if (current == '}'.code) {
                advance()
                return
            }
            val seenKeys = HashSet<String>()
            while (true) {
                skipWs()
                val key = readRawString()
                if (!seenKeys.add(key)) {
                    fail("Дублирующийся ключ JSON: $key")
                }
                skipWs()
                expect(':')
                onField(key)
                skipWs()
                when (current) {
                    ','.code -> advance()
                    '}'.code -> {
                        advance()
                        return
                    }
                    -1 -> fail("Незакрытый JSON объект")
                    else -> fail("Ожидалась ',' или '}' в JSON объекте")
                }
            }
        }

        fun <T> readArray(readElement: () -> T): List<T> {
            skipWs()
            expect('[')
            skipWs()
            val list = ArrayList<T>()
            if (current == ']'.code) {
                advance()
                return list
            }
            while (true) {
                list.add(readElement())
                skipWs()
                when (current) {
                    ','.code -> advance()
                    ']'.code -> {
                        advance()
                        return list
                    }
                    -1 -> fail("Незакрытый JSON массив")
                    else -> fail("Ожидалась ',' или ']' в JSON массиве")
                }
            }
        }

        fun readString(field: String): String {
            skipWs()
            if (current != '"'.code) fail("Поле $field должно быть строкой")
            return readRawString()
        }

        fun readNullableString(field: String): String? {
            skipWs()
            return if (current == 'n'.code) {
                expectLiteral("null")
                null
            } else {
                readString(field)
            }
        }

        fun readBoolean(field: String): Boolean {
            skipWs()
            return when (current) {
                't'.code -> {
                    expectLiteral("true")
                    true
                }
                'f'.code -> {
                    expectLiteral("false")
                    false
                }
                else -> fail("Поле $field должно быть логическим значением")
            }
        }

        fun readLong(field: String): Long {
            skipWs()
            val token = readStrictIntegerToken(field)
            return token.toLongOrNull()
                ?: fail("Переполнение Long в поле $field: $token")
        }

        fun readNullableLong(field: String): Long? {
            skipWs()
            return if (current == 'n'.code) {
                expectLiteral("null")
                null
            } else {
                readLong(field)
            }
        }

        fun readInt(field: String): Int {
            skipWs()
            val token = readStrictIntegerToken(field)
            return token.toIntOrNull()
                ?: fail("Переполнение Int в поле $field: $token")
        }

        private fun readStrictIntegerToken(field: String): String {
            val sb = StringBuilder(24)
            if (current == '-'.code) {
                sb.append('-')
                advance()
            }
            if (current !in '0'.code..'9'.code) {
                fail("Поле $field должно быть целым числом")
            }
            if (current == '0'.code) {
                sb.append('0')
                advance()
                if (current in '0'.code..'9'.code) {
                    fail("Ведущие нули в числе JSON запрещены ($field)")
                }
            } else {
                while (current in '0'.code..'9'.code) {
                    sb.append(current.toChar())
                    advance()
                }
            }
            if (current == '.'.code || current == 'e'.code || current == 'E'.code) {
                fail("Дробные и экспоненциальные числа в снимке запрещены ($field)")
            }
            return sb.toString()
        }

        private fun readRawString(): String {
            expect('"')
            val sb = StringBuilder()
            while (current != -1) {
                val ch = current.toChar()
                advance()
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (current == -1) fail("Незавершённая escape-последовательность")
                        val esc = current.toChar()
                        advance()
                        when (esc) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                val hex = CharArray(4)
                                for (i in 0 until 4) {
                                    if (current == -1) fail("Некорректный \\u escape")
                                    hex[i] = current.toChar()
                                    advance()
                                }
                                val code = String(hex).toIntOrNull(16)
                                    ?: fail("Некорректный \\u${String(hex)}")
                                sb.append(code.toChar())
                            }
                            else -> fail("Неизвестный escape \\$esc")
                        }
                    }
                    else -> {
                        if (ch.code < 0x20) fail("Недопустимый управляющий символ в строке JSON")
                        sb.append(ch)
                    }
                }
            }
            fail("Незакрытая строка JSON")
        }

        private fun expect(c: Char) {
            if (current != c.code) fail("Ожидался символ '$c' в JSON")
            advance()
        }

        private fun expectLiteral(lit: String) {
            for (ch in lit) {
                if (current != ch.code) fail("Ожидалось '$lit' в JSON")
                advance()
            }
        }

        private fun skipWs() {
            while (current == ' '.code || current == '\t'.code || current == '\n'.code || current == '\r'.code) {
                advance()
            }
        }

        private fun advance() {
            current = reader.read()
        }

        private fun fail(msg: String): Nothing =
            throw BackupException(BackupErrorCode.INVALID_FORMAT, msg)
    }
}
