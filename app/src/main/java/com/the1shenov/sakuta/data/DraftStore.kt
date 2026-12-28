package com.the1shenov.sakuta.data

import androidx.room.withTransaction
import com.the1shenov.sakuta.domain.LedgerConstants
import com.the1shenov.sakuta.domain.OperationKind
import java.time.LocalDate
import java.util.UUID

/**
 * Local draft storage outside the financial ledger (AGENTS.md §3 & §5, T11).
 *
 * - Each draft gets a unique UUID; deterministic commandId/operationId are derived from it.
 * - [saveDraft] uses [DraftDao.updateExisting] inside a transaction with a generation check,
 *   so late autosaves after commit/discard or after a backup restore never resurrect a draft.
 */
class DraftStore(
    private val db: SakutaDatabase,
    private val clockEpochMs: () -> Long = System::currentTimeMillis,
) {

    suspend fun createDraft(
        expectedGeneration: Long,
        defaultAccountId: String?,
        occurredOn: LocalDate = LocalDate.now(LedgerConstants.BISHKEK_ZONE),
        kind: OperationKind = OperationKind.EXPENSE,
    ): DraftEntity = db.withTransaction {
        val dataset = db.datasetDao().get()
        if (dataset != null && dataset.generation != expectedGeneration) {
            throw com.the1shenov.sakuta.domain.GenerationMismatchException(expectedGeneration, dataset.generation)
        }
        val draft = DraftEntity(
            id = UUID.randomUUID().toString(),
            kind = kind.name,
            amountRaw = "",
            accountId = defaultAccountId,
            targetAccountId = null,
            categoryId = null,
            occurredOn = occurredOn.toString(),
            note = "",
            feeRaw = "",
            updatedAtEpochMs = clockEpochMs(),
        )
        db.draftDao().upsert(draft)
        draft
    }

    suspend fun loadDraft(draftId: String): DraftEntity? = db.draftDao().getById(draftId)

    suspend fun findLatestDraft(): DraftEntity? = db.draftDao().getLatest()

    /**
     * Updates an existing draft only if the dataset generation still matches and the draft
     * has not been deleted/committed. Returns true if updated, false if ignored.
     */
    suspend fun saveDraft(draft: DraftEntity, expectedGeneration: Long): Boolean = db.withTransaction {
        val dataset = db.datasetDao().get()
        if (dataset != null && dataset.generation != expectedGeneration) {
            return@withTransaction false
        }
        val updated = db.draftDao().updateExisting(
            draft.copy(updatedAtEpochMs = clockEpochMs()),
        )
        updated > 0
    }

    suspend fun discardDraft(draftId: String) {
        db.draftDao().deleteById(draftId)
    }

    companion object {
        fun commandIdFor(draftId: String): String = "draft_cmd_$draftId"
        fun operationIdFor(draftId: String): String = "op_draft_$draftId"
        fun postingIdFor(draftId: String): String = "post_draft_${draftId}_1"
        fun transferOutPostingIdFor(draftId: String): String = "post_draft_${draftId}_out"
        fun transferInPostingIdFor(draftId: String): String = "post_draft_${draftId}_in"
        fun feeOperationIdFor(draftId: String): String = "op_draft_${draftId}_fee"
        fun feePostingIdFor(draftId: String): String = "post_draft_${draftId}_fee"
    }
}
