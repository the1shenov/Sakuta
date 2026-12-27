package com.the1shenov.sakuta.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "datasets")
data class DatasetEntity(
    @PrimaryKey
    val id: Int = 1,
    val generation: Long,
    val revision: Long,
    @ColumnInfo(name = "updated_at_epoch_ms")
    val updatedAtEpochMs: Long,
)

@Entity(
    tableName = "accounts",
    indices = [
        Index(value = ["archived", "sort_order"]),
    ],
)
data class AccountEntity(
    @PrimaryKey
    val id: String,
    val name: String,
    val kind: String,
    val currency: String,
    @ColumnInfo(name = "opening_minor")
    val openingMinor: Long,
    @ColumnInfo(name = "opening_on")
    val openingOn: String,
    val archived: Boolean,
    @ColumnInfo(name = "sort_order")
    val sortOrder: Int,
    @ColumnInfo(name = "hidden_on_home")
    val hiddenOnHome: Boolean,
    @ColumnInfo(name = "is_primary")
    val isPrimary: Boolean,
)

@Entity(
    tableName = "categories",
    indices = [
        Index(value = ["kind", "archived"]),
    ],
)
data class CategoryEntity(
    @PrimaryKey
    val id: String,
    val name: String,
    val kind: String,
    val archived: Boolean,
    @ColumnInfo(name = "sort_order")
    val sortOrder: Int,
)

@Entity(
    tableName = "operations",
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["category_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = OperationEntity::class,
            parentColumns = ["id"],
            childColumns = ["original_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["occurred_on"]),
        Index(value = ["category_id"]),
        Index(value = ["original_id"]),
        Index(value = ["cancelled", "occurred_on"]),
    ],
)
data class OperationEntity(
    @PrimaryKey
    val id: String,
    val kind: String,
    @ColumnInfo(name = "occurred_on")
    val occurredOn: String,
    @ColumnInfo(name = "date_semantics")
    val dateSemantics: String,
    @ColumnInfo(name = "category_id")
    val categoryId: String?,
    val note: String,
    @ColumnInfo(name = "original_id")
    val originalId: String?,
    val version: Long,
    val cancelled: Boolean,
    @ColumnInfo(name = "cancelled_at_epoch_ms")
    val cancelledAtEpochMs: Long?,
)

@Entity(
    tableName = "postings",
    foreignKeys = [
        ForeignKey(
            entity = OperationEntity::class,
            parentColumns = ["id"],
            childColumns = ["operation_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["account_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["operation_id"]),
        Index(value = ["account_id", "posted_on"]),
        Index(value = ["account_id", "status"]),
    ],
)
data class PostingEntity(
    @PrimaryKey
    val id: String,
    @ColumnInfo(name = "operation_id")
    val operationId: String,
    @ColumnInfo(name = "account_id")
    val accountId: String,
    @ColumnInfo(name = "signed_minor")
    val signedMinor: Long,
    val role: String,
    @ColumnInfo(name = "posted_on")
    val postedOn: String?,
    val status: String,
)

@Entity(
    tableName = "import_batches",
    foreignKeys = [
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["account_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["account_id", "period_start", "period_end"]),
        Index(value = ["file_fingerprint"]),
    ],
)
data class ImportBatchEntity(
    @PrimaryKey
    val id: String,
    @ColumnInfo(name = "account_id")
    val accountId: String,
    @ColumnInfo(name = "period_start")
    val periodStart: String,
    @ColumnInfo(name = "period_end")
    val periodEnd: String,
    @ColumnInfo(name = "file_fingerprint")
    val fileFingerprint: String,
    @ColumnInfo(name = "parser_version")
    val parserVersion: Int,
    @ColumnInfo(name = "opening_minor")
    val openingMinor: Long?,
    @ColumnInfo(name = "closing_minor")
    val closingMinor: Long?,
    @ColumnInfo(name = "declared_debit_minor")
    val declaredDebitMinor: Long?,
    @ColumnInfo(name = "declared_credit_minor")
    val declaredCreditMinor: Long?,
    @ColumnInfo(name = "computed_debit_minor")
    val computedDebitMinor: Long,
    @ColumnInfo(name = "computed_credit_minor")
    val computedCreditMinor: Long,
    @ColumnInfo(name = "row_count")
    val rowCount: Int,
    @ColumnInfo(name = "imported_at_epoch_ms")
    val importedAtEpochMs: Long,
)

@Entity(
    tableName = "import_rows",
    foreignKeys = [
        ForeignKey(
            entity = ImportBatchEntity::class,
            parentColumns = ["id"],
            childColumns = ["batch_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["batch_id"]),
        Index(value = ["bank_id"]),
        Index(value = ["posted_on"]),
    ],
)
data class ImportRowEntity(
    @PrimaryKey
    val id: String,
    @ColumnInfo(name = "batch_id")
    val batchId: String,
    @ColumnInfo(name = "sheet_name")
    val sheetName: String,
    @ColumnInfo(name = "section_index")
    val sectionIndex: Int,
    @ColumnInfo(name = "row_number")
    val rowNumber: Int,
    @ColumnInfo(name = "occurred_on")
    val occurredOn: String?,
    @ColumnInfo(name = "posted_on")
    val postedOn: String?,
    @ColumnInfo(name = "bank_id")
    val bankId: String?,
    val currency: String,
    @ColumnInfo(name = "signed_minor")
    val signedMinor: Long,
    val description: String,
    val decision: String,
)

@Entity(
    tableName = "allocations",
    foreignKeys = [
        ForeignKey(
            entity = ImportRowEntity::class,
            parentColumns = ["id"],
            childColumns = ["row_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = PostingEntity::class,
            parentColumns = ["id"],
            childColumns = ["posting_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["row_id", "posting_id"], unique = true),
        Index(value = ["posting_id"]),
    ],
)
data class AllocationEntity(
    @PrimaryKey
    val id: String,
    @ColumnInfo(name = "row_id")
    val rowId: String,
    @ColumnInfo(name = "posting_id")
    val postingId: String,
    @ColumnInfo(name = "signed_minor")
    val signedMinor: Long,
)

@Entity(
    tableName = "reconciliations",
    foreignKeys = [
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["account_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = ImportBatchEntity::class,
            parentColumns = ["id"],
            childColumns = ["batch_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["account_id", "period_end"]),
        Index(value = ["batch_id"]),
    ],
)
data class ReconciliationEntity(
    @PrimaryKey
    val id: String,
    @ColumnInfo(name = "account_id")
    val accountId: String,
    @ColumnInfo(name = "period_start")
    val periodStart: String,
    @ColumnInfo(name = "period_end")
    val periodEnd: String,
    @ColumnInfo(name = "balance_source")
    val balanceSource: String,
    @ColumnInfo(name = "batch_id")
    val batchId: String?,
    @ColumnInfo(name = "calculated_closing_minor")
    val calculatedClosingMinor: Long,
    @ColumnInfo(name = "external_closing_minor")
    val externalClosingMinor: Long,
    @ColumnInfo(name = "discrepancy_minor")
    val discrepancyMinor: Long,
    val status: String,
    @ColumnInfo(name = "checked_revision")
    val checkedRevision: Long,
    @ColumnInfo(name = "reason_summary")
    val reasonSummary: String,
    @ColumnInfo(name = "checked_at_epoch_ms")
    val checkedAtEpochMs: Long,
)

@Entity(tableName = "settings")
data class SettingsEntity(
    @PrimaryKey
    val id: Int = 1,
    @ColumnInfo(name = "settings_version")
    val settingsVersion: Int,
    @ColumnInfo(name = "primary_account_id")
    val primaryAccountId: String?,
    @ColumnInfo(name = "recent_limit")
    val recentLimit: Int,
    @ColumnInfo(name = "home_section_order_csv")
    val homeSectionOrderCsv: String,
    @ColumnInfo(name = "hidden_account_ids_csv")
    val hiddenAccountIdsCsv: String,
    @ColumnInfo(name = "theme_mode")
    val themeMode: String,
)

@Entity(tableName = "drafts")
data class DraftEntity(
    @PrimaryKey
    val id: String,
    val kind: String,
    @ColumnInfo(name = "amount_raw")
    val amountRaw: String,
    @ColumnInfo(name = "account_id")
    val accountId: String?,
    @ColumnInfo(name = "target_account_id")
    val targetAccountId: String?,
    @ColumnInfo(name = "category_id")
    val categoryId: String?,
    @ColumnInfo(name = "occurred_on")
    val occurredOn: String,
    val note: String,
    @ColumnInfo(name = "fee_raw")
    val feeRaw: String,
    @ColumnInfo(name = "updated_at_epoch_ms")
    val updatedAtEpochMs: Long,
)

@Entity(
    tableName = "receipts",
    primaryKeys = ["generation", "command_id"],
)
data class ReceiptEntity(
    val generation: Long,
    @ColumnInfo(name = "command_id")
    val commandId: String,
    @ColumnInfo(name = "payload_hash")
    val payloadHash: String,
    @ColumnInfo(name = "result_json")
    val resultJson: String,
    @ColumnInfo(name = "resulting_revision")
    val resultingRevision: Long,
    @ColumnInfo(name = "created_at_epoch_ms")
    val createdAtEpochMs: Long,
)
