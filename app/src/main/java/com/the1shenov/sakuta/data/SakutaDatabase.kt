package com.the1shenov.sakuta.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ProbeEntryEntity::class,
        DatasetEntity::class,
        AccountEntity::class,
        CategoryEntity::class,
        OperationEntity::class,
        PostingEntity::class,
        ImportBatchEntity::class,
        ImportRowEntity::class,
        AllocationEntity::class,
        ReconciliationEntity::class,
        SettingsEntity::class,
        DraftEntity::class,
        ReceiptEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class SakutaDatabase : RoomDatabase() {
    abstract fun probeEntryDao(): ProbeEntryDao
    abstract fun datasetDao(): DatasetDao
    abstract fun accountDao(): AccountDao
    abstract fun categoryDao(): CategoryDao
    abstract fun operationDao(): OperationDao
    abstract fun postingDao(): PostingDao
    abstract fun importDao(): ImportDao
    abstract fun reconciliationDao(): ReconciliationDao
    abstract fun settingsDao(): SettingsDao
    abstract fun draftDao(): DraftDao
    abstract fun receiptDao(): ReceiptDao

    companion object {
        const val DB_NAME = "sakuta.db"

        /**
         * Explicit non-destructive migration from S0 schema v1 (s0_probe_entries only)
         * to S2 full ledger schema v2. Preserves all v1 data and creates all FKs & indices.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `datasets` (
                        `id` INTEGER NOT NULL,
                        `generation` INTEGER NOT NULL,
                        `revision` INTEGER NOT NULL,
                        `updated_at_epoch_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `accounts` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `currency` TEXT NOT NULL,
                        `opening_minor` INTEGER NOT NULL,
                        `opening_on` TEXT NOT NULL,
                        `archived` INTEGER NOT NULL,
                        `sort_order` INTEGER NOT NULL,
                        `hidden_on_home` INTEGER NOT NULL,
                        `is_primary` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_accounts_archived_sort_order` ON `accounts` (`archived`, `sort_order`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `categories` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `archived` INTEGER NOT NULL,
                        `sort_order` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_categories_kind_archived` ON `categories` (`kind`, `archived`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `operations` (
                        `id` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `occurred_on` TEXT NOT NULL,
                        `date_semantics` TEXT NOT NULL,
                        `category_id` TEXT,
                        `note` TEXT NOT NULL,
                        `original_id` TEXT,
                        `version` INTEGER NOT NULL,
                        `cancelled` INTEGER NOT NULL,
                        `cancelled_at_epoch_ms` INTEGER,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`category_id`) REFERENCES `categories`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                        FOREIGN KEY(`original_id`) REFERENCES `operations`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_operations_occurred_on` ON `operations` (`occurred_on`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_operations_category_id` ON `operations` (`category_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_operations_original_id` ON `operations` (`original_id`)")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_operations_cancelled_occurred_on` ON `operations` (`cancelled`, `occurred_on`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `postings` (
                        `id` TEXT NOT NULL,
                        `operation_id` TEXT NOT NULL,
                        `account_id` TEXT NOT NULL,
                        `signed_minor` INTEGER NOT NULL,
                        `role` TEXT NOT NULL,
                        `posted_on` TEXT,
                        `status` TEXT NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`operation_id`) REFERENCES `operations`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                        FOREIGN KEY(`account_id`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_postings_operation_id` ON `postings` (`operation_id`)")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_postings_account_id_posted_on` ON `postings` (`account_id`, `posted_on`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_postings_account_id_status` ON `postings` (`account_id`, `status`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `import_batches` (
                        `id` TEXT NOT NULL,
                        `account_id` TEXT NOT NULL,
                        `period_start` TEXT NOT NULL,
                        `period_end` TEXT NOT NULL,
                        `file_fingerprint` TEXT NOT NULL,
                        `parser_version` INTEGER NOT NULL,
                        `opening_minor` INTEGER,
                        `closing_minor` INTEGER,
                        `declared_debit_minor` INTEGER,
                        `declared_credit_minor` INTEGER,
                        `computed_debit_minor` INTEGER NOT NULL,
                        `computed_credit_minor` INTEGER NOT NULL,
                        `row_count` INTEGER NOT NULL,
                        `imported_at_epoch_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`account_id`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_import_batches_account_id_period_start_period_end` ON `import_batches` (`account_id`, `period_start`, `period_end`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_import_batches_file_fingerprint` ON `import_batches` (`file_fingerprint`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `import_rows` (
                        `id` TEXT NOT NULL,
                        `batch_id` TEXT NOT NULL,
                        `sheet_name` TEXT NOT NULL,
                        `section_index` INTEGER NOT NULL,
                        `row_number` INTEGER NOT NULL,
                        `occurred_on` TEXT,
                        `posted_on` TEXT,
                        `bank_id` TEXT,
                        `currency` TEXT NOT NULL,
                        `signed_minor` INTEGER NOT NULL,
                        `description` TEXT NOT NULL,
                        `decision` TEXT NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`batch_id`) REFERENCES `import_batches`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_import_rows_batch_id` ON `import_rows` (`batch_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_import_rows_bank_id` ON `import_rows` (`bank_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_import_rows_posted_on` ON `import_rows` (`posted_on`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `allocations` (
                        `id` TEXT NOT NULL,
                        `row_id` TEXT NOT NULL,
                        `posting_id` TEXT NOT NULL,
                        `signed_minor` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`row_id`) REFERENCES `import_rows`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                        FOREIGN KEY(`posting_id`) REFERENCES `postings`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_allocations_row_id_posting_id` ON `allocations` (`row_id`, `posting_id`)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_allocations_posting_id` ON `allocations` (`posting_id`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `reconciliations` (
                        `id` TEXT NOT NULL,
                        `account_id` TEXT NOT NULL,
                        `period_start` TEXT NOT NULL,
                        `period_end` TEXT NOT NULL,
                        `balance_source` TEXT NOT NULL,
                        `batch_id` TEXT,
                        `calculated_closing_minor` INTEGER NOT NULL,
                        `external_closing_minor` INTEGER NOT NULL,
                        `discrepancy_minor` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `checked_revision` INTEGER NOT NULL,
                        `reason_summary` TEXT NOT NULL,
                        `checked_at_epoch_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`account_id`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                        FOREIGN KEY(`batch_id`) REFERENCES `import_batches`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_reconciliations_account_id_period_end` ON `reconciliations` (`account_id`, `period_end`)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_reconciliations_batch_id` ON `reconciliations` (`batch_id`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `settings` (
                        `id` INTEGER NOT NULL,
                        `settings_version` INTEGER NOT NULL,
                        `primary_account_id` TEXT,
                        `recent_limit` INTEGER NOT NULL,
                        `home_section_order_csv` TEXT NOT NULL,
                        `hidden_account_ids_csv` TEXT NOT NULL,
                        `theme_mode` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `drafts` (
                        `id` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `amount_raw` TEXT NOT NULL,
                        `account_id` TEXT,
                        `target_account_id` TEXT,
                        `category_id` TEXT,
                        `occurred_on` TEXT NOT NULL,
                        `note` TEXT NOT NULL,
                        `fee_raw` TEXT NOT NULL,
                        `updated_at_epoch_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `receipts` (
                        `generation` INTEGER NOT NULL,
                        `command_id` TEXT NOT NULL,
                        `payload_hash` TEXT NOT NULL,
                        `result_json` TEXT NOT NULL,
                        `resulting_revision` INTEGER NOT NULL,
                        `created_at_epoch_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`generation`, `command_id`)
                    )
                    """.trimIndent(),
                )
            }
        }

        fun create(context: Context): SakutaDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                SakutaDatabase::class.java,
                DB_NAME,
            )
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}
