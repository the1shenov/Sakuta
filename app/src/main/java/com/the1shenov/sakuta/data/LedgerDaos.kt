package com.the1shenov.sakuta.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DatasetDao {
    @Query("SELECT * FROM datasets WHERE id = 1")
    suspend fun get(): DatasetEntity?

    @Query("SELECT * FROM datasets WHERE id = 1")
    fun observe(): Flow<DatasetEntity?>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: DatasetEntity)

    @Update
    suspend fun update(entity: DatasetEntity)
}

@Dao
interface AccountDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: AccountEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(entities: List<AccountEntity>)

    @Update
    suspend fun update(entity: AccountEntity)

    @Query("SELECT * FROM accounts WHERE id = :id")
    suspend fun getById(id: String): AccountEntity?

    @Query("SELECT * FROM accounts ORDER BY sort_order ASC, name ASC")
    suspend fun getAll(): List<AccountEntity>

    @Query("SELECT * FROM accounts ORDER BY sort_order ASC, name ASC")
    fun observeAll(): Flow<List<AccountEntity>>

    @Query("SELECT COUNT(*) FROM postings WHERE account_id = :accountId")
    suspend fun countPostingsForAccount(accountId: String): Int

    @Query("SELECT COUNT(*) FROM import_batches WHERE account_id = :accountId")
    suspend fun countBatchesForAccount(accountId: String): Int

    @Query("SELECT COUNT(*) FROM reconciliations WHERE account_id = :accountId")
    suspend fun countReconciliationsForAccount(accountId: String): Int

    @Query("DELETE FROM accounts WHERE id = :accountId")
    suspend fun deleteById(accountId: String)

    @Query("DELETE FROM accounts")
    suspend fun deleteAll()
}

@Dao
interface CategoryDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: CategoryEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(entities: List<CategoryEntity>)

    @Update
    suspend fun update(entity: CategoryEntity)

    @Query("SELECT * FROM categories WHERE id = :id")
    suspend fun getById(id: String): CategoryEntity?

    @Query("SELECT * FROM categories ORDER BY sort_order ASC, name ASC")
    suspend fun getAll(): List<CategoryEntity>

    @Query("SELECT * FROM categories ORDER BY sort_order ASC, name ASC")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT COUNT(*) FROM operations WHERE category_id = :categoryId")
    suspend fun countOperationsForCategory(categoryId: String): Int

    @Query("DELETE FROM categories WHERE id = :categoryId")
    suspend fun deleteById(categoryId: String)

    @Query("DELETE FROM categories")
    suspend fun deleteAll()
}

@Dao
interface OperationDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: OperationEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(entities: List<OperationEntity>)

    @Update
    suspend fun update(entity: OperationEntity)

    @Query("SELECT * FROM operations WHERE id = :id")
    suspend fun getById(id: String): OperationEntity?

    @Query("SELECT * FROM operations ORDER BY occurred_on DESC, id DESC")
    suspend fun getAll(): List<OperationEntity>

    @Query("SELECT * FROM operations ORDER BY occurred_on DESC, id DESC")
    fun observeAll(): Flow<List<OperationEntity>>

    @Query("SELECT * FROM operations WHERE original_id = :originalId AND cancelled = 0")
    suspend fun getActiveChildren(originalId: String): List<OperationEntity>

    @Query("UPDATE operations SET original_id = NULL WHERE original_id IS NOT NULL")
    suspend fun clearOriginalLinks()

    @Query("DELETE FROM operations")
    suspend fun deleteAll()
}

@Dao
interface PostingDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: PostingEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(entities: List<PostingEntity>)

    @Update
    suspend fun update(entity: PostingEntity)

    @Query("SELECT * FROM postings WHERE id = :id")
    suspend fun getById(id: String): PostingEntity?

    @Query("SELECT * FROM postings WHERE operation_id = :operationId ORDER BY id ASC")
    suspend fun getByOperationId(operationId: String): List<PostingEntity>

    @Query("SELECT * FROM postings WHERE account_id = :accountId ORDER BY posted_on ASC, id ASC")
    suspend fun getByAccountId(accountId: String): List<PostingEntity>

    @Query("SELECT * FROM postings ORDER BY posted_on ASC, id ASC")
    suspend fun getAll(): List<PostingEntity>

    @Query("SELECT * FROM postings ORDER BY posted_on ASC, id ASC")
    fun observeAll(): Flow<List<PostingEntity>>

    @Query("DELETE FROM postings")
    suspend fun deleteAll()
}

@Dao
interface ImportDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBatch(batch: ImportBatchEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBatches(batches: List<ImportBatchEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRows(rows: List<ImportRowEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAllocations(allocations: List<AllocationEntity>)

    @Query("SELECT * FROM import_batches WHERE id = :id")
    suspend fun getBatchById(id: String): ImportBatchEntity?

    @Query("SELECT * FROM import_batches WHERE account_id = :accountId ORDER BY period_end DESC, imported_at_epoch_ms DESC")
    suspend fun getBatchesByAccount(accountId: String): List<ImportBatchEntity>

    @Query("SELECT * FROM import_batches ORDER BY period_end DESC, imported_at_epoch_ms DESC")
    suspend fun getAllBatches(): List<ImportBatchEntity>

    @Query("SELECT * FROM import_rows WHERE batch_id = :batchId ORDER BY section_index ASC, row_number ASC")
    suspend fun getRowsByBatch(batchId: String): List<ImportRowEntity>

    @Query(
        """
        SELECT r.* FROM import_rows r
        INNER JOIN import_batches b ON r.batch_id = b.id
        WHERE b.account_id = :accountId AND r.bank_id = :bankId
        """,
    )
    suspend fun findRowsByAccountAndBankId(accountId: String, bankId: String): List<ImportRowEntity>

    @Query(
        """
        SELECT a.* FROM allocations a
        INNER JOIN import_rows r ON a.row_id = r.id
        WHERE r.batch_id = :batchId
        """,
    )
    suspend fun getAllocationsByBatch(batchId: String): List<AllocationEntity>

    @Query("SELECT * FROM allocations WHERE posting_id = :postingId")
    suspend fun getAllocationsByPosting(postingId: String): List<AllocationEntity>

    @Query("SELECT * FROM allocations WHERE row_id = :rowId")
    suspend fun getAllocationsByRow(rowId: String): List<AllocationEntity>

    @Query("SELECT * FROM import_rows ORDER BY batch_id ASC, section_index ASC, row_number ASC, id ASC")
    suspend fun getAllRows(): List<ImportRowEntity>

    @Query("SELECT * FROM allocations ORDER BY row_id ASC, posting_id ASC, id ASC")
    suspend fun getAllAllocations(): List<AllocationEntity>

    @Query("DELETE FROM allocations")
    suspend fun deleteAllAllocations()

    @Query("DELETE FROM import_rows")
    suspend fun deleteAllRows()

    @Query("DELETE FROM import_batches")
    suspend fun deleteAllBatches()
}

@Dao
interface ReconciliationDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: ReconciliationEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(entities: List<ReconciliationEntity>)

    @Update
    suspend fun update(entity: ReconciliationEntity)

    @Query("SELECT * FROM reconciliations WHERE account_id = :accountId ORDER BY period_end DESC, checked_at_epoch_ms DESC")
    suspend fun getByAccount(accountId: String): List<ReconciliationEntity>

    @Query("SELECT * FROM reconciliations WHERE account_id = :accountId ORDER BY period_end DESC, checked_at_epoch_ms DESC")
    fun observeByAccount(accountId: String): Flow<List<ReconciliationEntity>>

    @Query("SELECT * FROM reconciliations ORDER BY period_end DESC, checked_at_epoch_ms DESC")
    suspend fun getAll(): List<ReconciliationEntity>

    @Query(
        """
        UPDATE reconciliations
        SET status = 'STALE',
            reason_summary = :reason
        WHERE account_id = :accountId
          AND status = 'RECONCILED'
          AND period_end >= :affectedDate
        """,
    )
    suspend fun markStaleFromDate(accountId: String, affectedDate: String, reason: String)

    @Query("DELETE FROM reconciliations")
    suspend fun deleteAll()
}

@Dao
interface SettingsDao {
    @Query("SELECT * FROM settings WHERE id = 1")
    suspend fun get(): SettingsEntity?

    @Query("SELECT * FROM settings WHERE id = 1")
    fun observe(): Flow<SettingsEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SettingsEntity)

    @Query("DELETE FROM settings")
    suspend fun deleteAll()
}

@Dao
interface DraftDao {
    @Query("SELECT * FROM drafts WHERE id = :id")
    suspend fun getById(id: String): DraftEntity?

    @Query("SELECT * FROM drafts WHERE id = :id")
    fun observeById(id: String): Flow<DraftEntity?>

    @Query("SELECT * FROM drafts ORDER BY updated_at_epoch_ms DESC LIMIT 1")
    suspend fun getLatest(): DraftEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DraftEntity)

    @Update
    suspend fun updateExisting(entity: DraftEntity): Int

    @Query("DELETE FROM drafts WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM drafts")
    suspend fun deleteAll()
}

@Dao
interface ReceiptDao {
    @Query("SELECT * FROM receipts WHERE generation = :generation AND command_id = :commandId")
    suspend fun find(generation: Long, commandId: String): ReceiptEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: ReceiptEntity)

    @Query("DELETE FROM receipts")
    suspend fun deleteAll()
}
