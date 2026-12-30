package com.the1shenov.sakuta.data

import androidx.room.withTransaction
import com.the1shenov.sakuta.domain.*
import com.the1shenov.sakuta.importing.*
import java.io.InputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

class ImportProblem(message: String) : Exception(message)

data class ImportChoice(
    val label: String,
    val decision: ImportRowDecision,
    val kind: OperationKind? = null,
    val allocations: List<Pair<String, Long>> = emptyList(),
    val target: String? = null,
    val sourceIndex: Int? = null,
)

data class PreviewLine(
    val row: MbankStatementRow,
    val defaultChoice: ImportChoice?,
    val options: List<ImportChoice>,
    val problem: String? = null,
    val warning: String? = null,
)

data class ImportSummary(
    val created: Int,
    val linked: Int,
    val duplicates: Int,
    val unresolved: Int,
    val errors: Int,
    val deltaMinor: Long,
    val problem: String?,
)

class ImportPreview internal constructor(
    val account: Account,
    val statement: MbankStatement,
    val rows: List<PreviewLine>,
    val needsDateConfirmation: Boolean,
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    val expectedOpeningMinor: Long?,
    val accountSuffix: String?,
    internal val meta: DatasetMeta = DatasetMeta(0, 0, 0),
    internal val fingerprint: String = "",
    internal val replay: Reconciliation? = null,
    internal val token: String = UUID.randomUUID().toString(),
) {
    fun summary(choices: Map<Int, ImportChoice>): ImportSummary {
        var created = 0
        var linked = 0
        var duplicates = 0
        var unresolved = 0
        var errors = 0
        var problem: String? = when {
            statement.discrepancyMinor?.let { it != 0L } == true ->
                "Остатки расходятся. Проверьте выписку и выберите исправленный файл."
            statement.arithmeticValid == false -> "Проверьте обороты и остатки в файле"
            statement.closingBalanceMinor == null -> "Нужна выписка с конечным остатком"
            choices.keys.any { it !in rows.indices } -> "Проверьте выбор строк"
            else -> null
        }
        val used = HashSet<String>()
        val changes = ArrayList<Long>()
        for ((index, line) in rows.withIndex()) {
            if (line.problem != null) {
                errors++
                continue
            }
            val choice = choices[index] ?: line.defaultChoice
            if (choice == null || choice !in line.options) {
                unresolved++
                continue
            }
            if (choice.allocations.any { !used.add(it.first) }) {
                problem = "Одно движение выбрано дважды. Проверьте связи"
            }
            choice.sourceIndex?.let { source ->
                val origin = choices[source] ?: rows[source].defaultChoice
                val expected = if (choice.kind == OperationKind.FEE) OperationKind.TRANSFER else OperationKind.EXPENSE
                if (origin?.kind != expected || origin.decision != ImportRowDecision.NEW) {
                    problem = "Проверьте исходную операцию для строки ${line.row.rowNumber1Based}"
                }
            }
            when (choice.decision) {
                ImportRowDecision.NEW -> {
                    created++
                    changes += line.row.signedMinor
                }
                ImportRowDecision.LINKED -> linked++
                ImportRowDecision.DUPLICATE -> duplicates++
                else -> unresolved++
            }
        }
        val delta = try {
            CheckedMoneyMath.sumExact(changes)
        } catch (_: ArithmeticException) {
            problem = "Сумма изменений вне допустимого диапазона"
            0L
        }
        return ImportSummary(created, linked, duplicates, unresolved, errors, delta, problem)
    }
}

/** The only durable state is committed by LedgerRepository. Never retain a URI or a file in a draft. */
class MbankImportService(private val db: SakutaDatabase) {
    private suspend fun read(open: () -> InputStream): ByteArray {
        val context = currentCoroutineContext()
        context.ensureActive()
        return open().use { FormatDetector.readBounded(it, ImportLimits().maxFileBytes) { !context.isActive } }
    }

    suspend fun preview(accountId: String, open: () -> InputStream): ImportPreview = withContext(Dispatchers.IO) {
        val bytes = read(open)
        val context = currentCoroutineContext()
        val statement = MbankStatementParser.parse(bytes, isCancelled = { !context.isActive })
        val hash = digest(bytes)
        val hint = statement.accountHint?.trim()?.uppercase()?.filterNot { it.isWhitespace() }?.takeIf { it.isNotEmpty() }
        val binding = hint?.let { digest(it.toByteArray()) } ?: "-"
        val snapshot = db.withTransaction {
            val meta = db.datasetDao().get()?.toDomain() ?: throw ImportProblem("Сначала создайте счёт MBANK")
            val accounts = db.accountDao().getAll().map { it.toDomain() }
            val account = accounts.singleOrNull { it.id == accountId && it.kind == AccountKind.MBANK && !it.archived && it.currency == "KGS" }
                ?: throw ImportProblem("Выберите активный счёт MBANK в сомах")
            val batches = db.importDao().getAllBatches()
            for (batch in batches) {
                val key = batch.fileFingerprint
                if (!key.startsWith("mb2:")) continue
                val prior = key.substringAfterLast(':')
                if ((key.startsWith("mb2:$hash:") || (binding != "-" && prior == binding)) && batch.accountId != accountId) {
                    throw ImportProblem("Эта выписка относится к другому счёту")
                }
                if (batch.accountId == accountId && prior != "-" && prior != binding) {
                    throw ImportProblem("Реквизиты отличаются от ранее подтверждённого счёта")
                }
            }
            val fingerprint = "mb2:$hash:$binding"
            val previous = batches.firstOrNull { it.accountId == accountId && it.fileFingerprint == fingerprint }
            val priorCheck = previous?.let { batch ->
                db.reconciliationDao().getByAccount(accountId).firstOrNull { it.batchId == batch.id }?.toDomain()
                    ?: throw ImportProblem("Для ранее загруженного файла отсутствует сверка")
            }
            val ids = batches.filter { it.accountId == accountId }.mapTo(HashSet()) { it.id }
            val imported = db.importDao().getAllRows().filter { it.batchId in ids }
            ImportSnapshot(
                account, accounts, meta, fingerprint, previous?.id, priorCheck,
                db.operationDao().getAll().associate { it.id to it.toDomain() },
                db.postingDao().getByAccountId(accountId).map { it.toDomain() }, imported,
                db.importDao().getAllAllocations().groupBy { it.rowId },
            )
        }
        snapshot.build(statement, hint)
    }

    suspend fun confirm(
        preview: ImportPreview,
        choices: Map<Int, ImportChoice>,
        accountConfirmed: Boolean,
        datesConfirmed: Boolean,
        open: () -> InputStream,
    ): StatementImportOutcome = withContext(Dispatchers.IO) {
        if (!accountConfirmed || (preview.needsDateConfirmation && !datesConfirmed)) {
            throw ImportProblem("Подтвердите счёт и назначение дат")
        }
        val selected = choices.toMap()
        val summary = preview.summary(selected)
        if (summary.errors + summary.unresolved > 0 || summary.problem != null) {
            throw ImportProblem(summary.problem ?: "Проверьте все строки выписки")
        }
        if (!preview.fingerprint.startsWith("mb2:${digest(read(open))}:")) throw ImportProblem("Файл изменился. Выберите его заново")
        currentCoroutineContext().ensureActive()
        // The report date is not evidence of posting by itself. This point is reached
        // only after the owner explicitly verifies every ambiguous date.
        val meta = preview.meta
        val token = preview.token
        val replay = preview.replay
        if (replay != null) {
            return@withContext db.withTransaction {
                if (db.datasetDao().get()?.toDomain() != meta) throw ImportProblem("Данные изменились. Повторите анализ")
                StatementImportOutcome(
                    CommandOutcome(replay.id, meta.generation, meta.revision, true),
                    ReconciliationResult(replay.status, replay.calculatedClosingMinor, replay.externalClosingMinor,
                        replay.discrepancyMinor, emptyList(), emptyList(), listOf(replay.reasonSummary)), 0,
                )
            }
        }
        val rows = preview.rows.mapIndexed { i, line ->
            val choice = checkNotNull(selected[i] ?: line.defaultChoice)
            val row = line.row
            ImportRowSpec(
                rowId = "$token-r$i", sheetName = row.sheetName, sectionIndex = row.section,
                rowNumber = row.rowNumber1Based, occurredOn = if (row.usedPostingDate) null else row.date,
                postedOn = row.postedOn ?: row.date, bankId = row.reliableBankId,
                currency = row.currency, signedMinor = row.signedMinor,
                description = listOfNotNull(row.time?.toString(), row.counterparty, row.operationText).filter { it.isNotBlank() }.joinToString(" · "),
                decision = choice.decision, existingAllocations = choice.allocations,
                newOperationId = "$token-o$i", newPostingId = "$token-p$i", newOperationKind = choice.kind,
                relatedId = choice.sourceIndex?.let { "$token-o$it" } ?: choice.target,
            )
        }
        val s = preview.statement
        try {
            LedgerRepository(db).commitStatementImport(
                StatementImportCommand(
                    token, token, "$token-check", preview.account.id, preview.periodStart, preview.periodEnd,
                    preview.fingerprint, 2, s.openingBalanceMinor, checkNotNull(s.closingBalanceMinor),
                    s.declaredDebitMinor, s.declaredCreditMinor,
                    if (preview.needsDateConfirmation) DateSemantics.POSTED_FALLBACK else DateSemantics.OCCURRED,
                    rows, meta.generation, meta.revision,
                ),
            )
        } catch (_: StaleRevisionException) {
            throw ImportProblem("Данные изменились. Повторите анализ")
        } catch (_: GenerationMismatchException) {
            throw ImportProblem("База восстановлена. Повторите анализ")
        } catch (_: LedgerDomainException) {
            throw ImportProblem("Не удалось применить выбранные связи. Проверьте суммы и даты")
        }
    }

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
