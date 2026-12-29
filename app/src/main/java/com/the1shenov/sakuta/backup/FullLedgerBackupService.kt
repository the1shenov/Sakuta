package com.the1shenov.sakuta.backup

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.the1shenov.sakuta.data.DatasetEntity
import com.the1shenov.sakuta.data.SakutaDatabase
import com.the1shenov.sakuta.domain.CheckedMoneyMath
import com.the1shenov.sakuta.domain.GenerationMismatchException
import com.the1shenov.sakuta.domain.LedgerConstants
import com.the1shenov.sakuta.domain.StaleRevisionException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Arrays
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.suspendCoroutine

enum class BackupProgressPhase {
    READING_DATABASE,
    SERIALIZING,
    ENCRYPTING,
    DECRYPTING,
    PARSING,
    VERIFYING_TEMP_DB,
    CREATING_SAFETY_BACKUP,
    VERIFYING_SAFETY_BACKUP,
    CANCELLING_RESTORE,
    APPLYING_RESTORE,
    COMPLETED,
    ;

    val isCancellable: Boolean
        get() = this != CANCELLING_RESTORE && this != APPLYING_RESTORE && this != COMPLETED
}

data class BackupProgress(
    val phase: BackupProgressPhase,
    val bytesProcessed: Long = 0L,
    val totalBytes: Long = 0L,
)

data class BackupExportResult(
    val exportedAtEpochMs: Long,
    val plaintextBytes: Long,
    val encryptedBytes: Long,
    val counts: SnapshotCounts,
    val totals: SnapshotTotals,
)

data class LedgerSummaryStats(
    val accountsCount: Int,
    val activeAccountsCount: Int,
    val categoriesCount: Int,
    val operationsCount: Int,
    val activeOperationsCount: Int,
    val importBatchesCount: Int,
    val reconciliationsCount: Int,
    val activeAccountsBalanceMinor: Long,
    val allAccountsBalanceMinor: Long,
)

data class RestoreDiff(
    val current: LedgerSummaryStats,
    val backup: LedgerSummaryStats,
    val differences: List<String>,
)

data class RestorePreview(
    val exportedAtEpochMs: Long,
    val currency: String,
    val snapshotFormatVersion: Int,
    val capturedGeneration: Long,
    val capturedRevision: Long,
    val backupCounts: SnapshotCounts,
    val backupTotals: SnapshotTotals,
    val diff: RestoreDiff,
    internal val snapshot: FullLedgerSnapshot,
)

enum class SafetyBackupPromotionStatus {
    PROMOTED,
    PENDING_PROMOTION,
    UNAVAILABLE,
}

data class SafetyBackupInfo(
    val file: File,
    val createdAtEpochMs: Long,
    val counts: SnapshotCounts,
    val totals: SnapshotTotals,
    val isPendingPromotion: Boolean = false,
    val metadataVerified: Boolean = true,
)

data class RestoreResult(
    val newGeneration: Long,
    val newRevision: Long,
    val restoredAtEpochMs: Long,
    val counts: SnapshotCounts,
    val totals: SnapshotTotals,
    val safetyBackup: SafetyBackupInfo? = null,
    val safetyBackupStatus: SafetyBackupPromotionStatus = SafetyBackupPromotionStatus.PROMOTED,
    val safetyBackupWarning: String? = null,
)

class SafetyBackupFailedException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * S4.1 full encrypted backup & two-phase restore service for Room v2.
 *
 * Guarantees (AGENTS.md §6, T10, T14):
 * - Portable SKTB v1 container via [BackupContainer] (PBKDF2-HMAC-SHA256 + chunked AES-256-GCM,
 *   64 KiB chunks, 32 MiB limit, no Android Keystore / Google / APK signing key dependency).
 * - Consistent logical snapshot of all 9 working Room v2 tables read in a SINGLE Room transaction
 *   (excludes `drafts`, `receipts`, active commands, and `s0_probe_entries`; never copies `.db`
 *   separately from WAL).
 * - Phase 1 ([prepareRestorePreview]): decrypts into private [cacheDir] temp file (deleted in
 *   `finally`), parses strictly via [FullLedgerSnapshotCodec], loads into a temporary Room v2 DB
 *   to verify `PRAGMA integrity_check`, `PRAGMA foreign_key_check`, counts, and balances, computes
 *   structured diff, and captures `generation` + `revision`.
 * - Phase 2 ([confirmRestore]): verifies `generation` + `revision` match preview, creates AND
 *   verifies an encrypted safety backup of current live data using the restore password into
 *   persistent private storage (`filesDir/safety_backups/latest-safety-backup.sktb` + metadata
 *   without passwords or operation details), aborting on any failure BEFORE mutating live DB,
 *   then replaces all working tables, clears `drafts` + `receipts`, and increments local
 *   `generation` (`currentGeneration + 1`, `revision = 1`) in ONE non-cancellable atomic Room
 *   transaction.
 * - Never logs passwords or financial data; never leaves plaintext in public directories.
 */
class FullLedgerBackupService(
    private val context: Context,
    private val db: SakutaDatabase,
    private val cacheDir: File = context.cacheDir,
    private val safetyBackupDir: File = File(context.filesDir, SAFETY_BACKUP_DIR_NAME),
    private val clockEpochMs: () -> Long = System::currentTimeMillis,
    private val freeSpaceProvider: FreeSpaceProvider = FreeSpaceProvider { dir -> dir.usableSpace },
    internal val fileMover: (File, File) -> Unit = Companion::defaultMoveAtomicallyOrReplace,
    internal val onSafetyHashChunk: (() -> Unit)? = null,
    internal val beforeRestoreDecision: (() -> Unit)? = null,
    internal val afterRestoreDecision: (() -> Unit)? = null,
    internal val beforeApplyRestoreHook: (() -> Unit)? = null,
) {

    fun defaultBackupFileName(epochMs: Long = clockEpochMs()): String =
        Companion.defaultBackupFileName(epochMs)

    fun cleanupOrphanedTempFiles(): Boolean =
        Companion.cleanupOrphanedTempFiles(cacheDir)

    /**
     * Completes any interrupted `pending-safety-* -> latest-safety-backup.*` promotion after a
     * committed Room restore, or removes uncommitted `pending-safety-*` files if the process died
     * before Room commit. Never deletes a potentially sole surviving safety backup.
     *
     * Returns `false` if skipped because another backup/restore operation is currently active,
     * and marks deferred recovery so it will re-run automatically when the active operation exits.
     */
    fun recoverPendingSafetyBackups(): Boolean {
        return synchronized(tempOpsLock) {
            if (activeTempOps > 0 || restoreInProgress) {
                deferredRecovery = { recoverPendingSafetyBackups() }
                return@synchronized false
            }
            deferredRecovery = null
            recoverPendingSafetyBackupsLocked()
            true
        }
    }

    fun getLatestSafetyBackup(): SafetyBackupInfo? {
        return synchronized(tempOpsLock) {
            if (activeTempOps == 0 && !restoreInProgress) {
                deferredRecovery = null
                runCatching { recoverPendingSafetyBackupsLocked() }
            }
            val currentGeneration = runCatching { readCurrentGenerationSync() }.getOrNull()
            resolveLatestSafetyBackupLocked(currentGeneration)
        }
    }

    fun deleteLatestSafetyBackup(): Boolean {
        return synchronized(tempOpsLock) {
            if (activeTempOps > 0 || restoreInProgress) {
                return@synchronized false
            }
            // Keep metadata if its encrypted file could not be removed. A
            // partially deleted set must not produce a successful UI result.
            val files = safetyBackupDir.listFiles()?.filter {
                it.name == SAFETY_BACKUP_FILE_NAME || it.name == SAFETY_BACKUP_META_FILE_NAME ||
                    it.name.startsWith(PENDING_SAFETY_PREFIX)
            } ?: return@synchronized false
            if (files.isEmpty() || files.any { !it.isFile }) return@synchronized false
            files.sortedByDescending { it.name.endsWith(".sktb") }.all { it.delete() }
        }
    }

    suspend fun exportSafetyBackupToStream(
        outputStream: OutputStream,
        sourceFile: File? = null,
        isCancelled: () -> Boolean = { false },
    ): Long = withContext(Dispatchers.IO) {
        withActiveTempOp {
            val checkCancel = cancelChecker(isCancelled)
            checkCancel()
            val sktbFile = sourceFile
                ?: getLatestSafetyBackup()?.file
                ?: File(safetyBackupDir, SAFETY_BACKUP_FILE_NAME)
            if (!sktbFile.isFile || sktbFile.length() <= 0L) {
                throw BackupException(BackupErrorCode.INVALID_FORMAT, "Страховочная копия не найдена")
            }
            var copied = 0L
            sktbFile.inputStream().buffered(64 * 1024).use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    checkCancel()
                    val n = input.read(buf)
                    if (n < 0) break
                    outputStream.write(buf, 0, n)
                    copied += n.toLong()
                }
                outputStream.flush()
            }
            copied
        }
    }

    suspend fun exportToFile(
        destinationFile: File,
        password: CharArray,
        limits: BackupLimits = BackupLimits(),
        onProgress: (BackupProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): BackupExportResult = withContext(Dispatchers.IO) {
        validateExportInputs(password, limits)
        withActiveTempOp {
            val checkCancel = cancelChecker(isCancelled)
            checkCancel()

            onProgress(BackupProgress(BackupProgressPhase.READING_DATABASE))
            val snapshot = readSnapshotInSingleTransaction()
            checkCancel()

            ensureDirExists(cacheDir)
            val destParent = destinationFile.parentFile ?: File(".")
            ensureDirExists(destParent)

            val plainTemp = File.createTempFile("sakuta-export-plain-", ".tmp", cacheDir)
            val encTemp = File.createTempFile("sakuta-export-enc-", ".tmp", destParent)
            try {
                val plaintextBytes = serializeSnapshotToTempFile(
                    snapshot = snapshot,
                    tempFile = plainTemp,
                    limits = limits,
                    onProgress = onProgress,
                    checkCancel = checkCancel,
                )

                checkFreeSpace(destParent, plaintextBytes + BackupContainer.HEADER_BYTES + limits.freeSpaceSafetyMarginBytes)

                val encryptedBytes = encryptTempFileToFile(
                    plainTemp = plainTemp,
                    plaintextBytes = plaintextBytes,
                    encTemp = encTemp,
                    password = password,
                    limits = limits,
                    onProgress = onProgress,
                    checkCancel = checkCancel,
                )

                checkCancel()
                moveAtomicallyOrReplace(encTemp, destinationFile)
                onProgress(BackupProgress(BackupProgressPhase.COMPLETED, encryptedBytes, encryptedBytes))

                BackupExportResult(
                    exportedAtEpochMs = snapshot.exportedAtEpochMs,
                    plaintextBytes = plaintextBytes,
                    encryptedBytes = encryptedBytes,
                    counts = snapshot.counts,
                    totals = snapshot.totals,
                )
            } catch (t: Throwable) {
                encTemp.delete()
                throw t
            } finally {
                plainTemp.delete()
            }
        }
    }

    suspend fun exportToStream(
        outputStream: OutputStream,
        password: CharArray,
        limits: BackupLimits = BackupLimits(),
        onProgress: (BackupProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): BackupExportResult = withContext(Dispatchers.IO) {
        validateExportInputs(password, limits)
        withActiveTempOp {
            val checkCancel = cancelChecker(isCancelled)
            checkCancel()

            onProgress(BackupProgress(BackupProgressPhase.READING_DATABASE))
            val snapshot = readSnapshotInSingleTransaction()
            checkCancel()

            ensureDirExists(cacheDir)
            val plainTemp = File.createTempFile("sakuta-export-plain-", ".tmp", cacheDir)
            val encTemp = File.createTempFile("sakuta-export-enc-", ".tmp", cacheDir)
            try {
                val plaintextBytes = serializeSnapshotToTempFile(
                    snapshot = snapshot,
                    tempFile = plainTemp,
                    limits = limits,
                    onProgress = onProgress,
                    checkCancel = checkCancel,
                )

                checkFreeSpace(cacheDir, plaintextBytes + BackupContainer.HEADER_BYTES + limits.freeSpaceSafetyMarginBytes)

                val encryptedBytes = encryptTempFileToFile(
                    plainTemp = plainTemp,
                    plaintextBytes = plaintextBytes,
                    encTemp = encTemp,
                    password = password,
                    limits = limits,
                    onProgress = onProgress,
                    checkCancel = checkCancel,
                )

                // Only stream to destination SAF OutputStream after the full encrypted .sktb is built.
                checkCancel()
                encTemp.inputStream().buffered(64 * 1024).use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        checkCancel()
                        val n = input.read(buf)
                        if (n < 0) break
                        outputStream.write(buf, 0, n)
                    }
                    outputStream.flush()
                }

                onProgress(BackupProgress(BackupProgressPhase.COMPLETED, encryptedBytes, encryptedBytes))
                BackupExportResult(
                    exportedAtEpochMs = snapshot.exportedAtEpochMs,
                    plaintextBytes = plaintextBytes,
                    encryptedBytes = encryptedBytes,
                    counts = snapshot.counts,
                    totals = snapshot.totals,
                )
            } finally {
                plainTemp.delete()
                encTemp.delete()
            }
        }
    }

    suspend fun prepareRestorePreview(
        sourceFile: File,
        password: CharArray,
        limits: BackupLimits = BackupLimits(),
        onProgress: (BackupProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): RestorePreview = withContext(Dispatchers.IO) {
        sourceFile.inputStream().buffered(64 * 1024).use { input ->
            prepareRestorePreviewInternal(
                inputStream = input,
                password = password,
                limits = limits,
                onProgress = onProgress,
                isCancelled = isCancelled,
            )
        }
    }

    suspend fun prepareRestorePreview(
        inputStream: InputStream,
        password: CharArray,
        limits: BackupLimits = BackupLimits(),
        onProgress: (BackupProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): RestorePreview = withContext(Dispatchers.IO) {
        prepareRestorePreviewInternal(
            inputStream = inputStream,
            password = password,
            limits = limits,
            onProgress = onProgress,
            isCancelled = isCancelled,
        )
    }

    private suspend fun prepareRestorePreviewInternal(
        inputStream: InputStream,
        password: CharArray,
        limits: BackupLimits,
        onProgress: (BackupProgress) -> Unit,
        isCancelled: () -> Boolean,
    ): RestorePreview {
        if (password.isEmpty()) {
            throw BackupException(BackupErrorCode.EMPTY_PASSWORD, "Пароль не может быть пустым")
        }
        return withActiveTempOp {
            val checkCancel = cancelChecker(isCancelled)
            checkCancel()

            ensureDirExists(cacheDir)
            val decryptedTemp = File.createTempFile("sakuta-restore-dec-", ".tmp", cacheDir)
            try {
                onProgress(BackupProgress(BackupProgressPhase.DECRYPTING))
                val decryptedBytes = decryptedTemp.outputStream().buffered(64 * 1024).use { rawOut ->
                    val trackedOut = ProgressCancelOutputStream(
                        delegate = rawOut,
                        maxBytes = limits.maxPayloadBytes,
                        checkCancel = checkCancel,
                        onBytes = { processed ->
                            onProgress(BackupProgress(BackupProgressPhase.DECRYPTING, processed, 0L))
                        },
                    )
                    val cancelIn = CancelCheckingInputStream(inputStream, checkCancel)
                    BackupContainer.decrypt(
                        input = cancelIn,
                        output = trackedOut,
                        password = password,
                        limits = limits,
                        targetDirectoryForSpaceCheck = cacheDir,
                        freeSpaceProvider = freeSpaceProvider,
                    )
                }

                checkCancel()
                onProgress(BackupProgress(BackupProgressPhase.PARSING, 0L, decryptedBytes))
                val snapshot = decryptedTemp.inputStream().buffered(64 * 1024).use { plainIn ->
                    FullLedgerSnapshotCodec.decodeAndValidate(
                        input = plainIn,
                        checkCancelled = checkCancel,
                    )
                }

                checkCancel()
                onProgress(BackupProgress(BackupProgressPhase.VERIFYING_TEMP_DB))
                verifySnapshotInTemporaryRoomDb(snapshot, limits, checkCancel)

                checkCancel()
                val (currentDataset, currentSnapshot) = readLiveStateForPreview()
                val diff = computeDiff(currentSnapshot, snapshot)

                onProgress(BackupProgress(BackupProgressPhase.COMPLETED))
                RestorePreview(
                    exportedAtEpochMs = snapshot.exportedAtEpochMs,
                    currency = snapshot.currency,
                    snapshotFormatVersion = snapshot.snapshotFormatVersion,
                    capturedGeneration = currentDataset.generation,
                    capturedRevision = currentDataset.revision,
                    backupCounts = snapshot.counts,
                    backupTotals = snapshot.totals,
                    diff = diff,
                    snapshot = snapshot,
                )
            } finally {
                decryptedTemp.delete()
            }
        }
    }

    suspend fun confirmRestore(
        preview: RestorePreview,
        safetyBackupPassword: CharArray,
        limits: BackupLimits = BackupLimits(),
        onProgress: (BackupProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
        tryBeginApply: () -> Boolean = { true },
    ): RestoreResult {
        if (safetyBackupPassword.isEmpty()) {
            throw SafetyBackupFailedException("Пароль страховочной копии не может быть пустым")
        }

        // Acquire a single continuous protection scope covering BOTH Phase 1 (staging pending safety)
        // AND Phase 2 (integrity verification, atomic Room commit, and promotion) with ZERO gap
        // across dispatcher hops, while also rejecting concurrent second confirmRestore calls.
        var protectionAcquired = false

        // Block 1 (cancellable): pre-flight checks + create & verify pending-safety-* WITHOUT
        // touching existing latest-safety-backup.sktb.
        var stagedSafety: PendingSafetyBackup? = null
        val pendingSafety: PendingSafetyBackup = try {
            withContext(Dispatchers.IO) {
                acquireRestoreProtection()
                protectionAcquired = true
                val checkCancel = cancelChecker(isCancelled)
                checkCancel()

                val (preDataset, currentLiveSnapshot) = readLiveStateForPreview()
                ensurePreviewMatchesLive(preview, preDataset)
                checkCancel()

                onProgress(BackupProgress(BackupProgressPhase.CREATING_SAFETY_BACKUP))
                val expectedTargetGeneration = CheckedMoneyMath.addExact(preDataset.generation, 1L)
                val staged = createVerifyAndStagePendingSafetyBackup(
                    liveSnapshot = currentLiveSnapshot,
                    safetyBackupPassword = safetyBackupPassword,
                    expectedTargetGeneration = expectedTargetGeneration,
                    limits = limits,
                    checkCancel = checkCancel,
                )
                stagedSafety = staged
                checkCancel()
                staged
            }
        } catch (t: Throwable) {
            if (protectionAcquired) withContext(NonCancellable + Dispatchers.IO) {
                try {
                    stagedSafety?.deleteQuietly()
                } finally {
                    releaseTempOp(restore = true)
                }
            }
            throw t
        }

        // The worker must deliver the real commit outcome even after caller Job.cancel().
        // Until tryBeginApply wins, poll the ORIGINAL caller's Job as well as the UI flag.
        val checkCaller = cancelChecker(isCancelled)
        return suspendCoroutine { cont ->
            CoroutineScope(Dispatchers.IO + NonCancellable).launch {
                val outcome = try {
                    runCatching {
                        val committed = try {
                            checkCaller()
                            onProgress(BackupProgress(BackupProgressPhase.VERIFYING_SAFETY_BACKUP))
                            beforeApplyRestoreHook?.invoke()
                            verifyPendingSafetyBeforeApply(pendingSafety, checkCaller)
                            checkCaller()
                            beforeRestoreDecision?.invoke()
                            checkCaller()
                            if (!tryBeginApply()) throw CancellationException("Восстановление отменено")
                            onProgress(BackupProgress(BackupProgressPhase.APPLYING_RESTORE))
                            afterRestoreDecision?.invoke()

                            db.withTransaction {
                                val existingDataset = db.datasetDao().get()
                                val liveDataset = existingDataset ?: DatasetEntity(
                                    id = 1,
                                    generation = 1L,
                                    revision = 0L,
                                    updatedAtEpochMs = clockEpochMs(),
                                ).also { db.datasetDao().insert(it) }

                                // Re-verify generation & revision INSIDE the write transaction to prevent TOCTOU races.
                                ensurePreviewMatchesLive(preview, liveDataset)

                                // 1. Clear all working tables + drafts + receipts in FK-safe order (s0_probe_entries untouched).
                                db.importDao().deleteAllAllocations()
                                db.reconciliationDao().deleteAll()
                                db.importDao().deleteAllRows()
                                db.importDao().deleteAllBatches()
                                db.postingDao().deleteAll()
                                db.operationDao().clearOriginalLinks()
                                db.operationDao().deleteAll()
                                db.categoryDao().deleteAll()
                                db.accountDao().deleteAll()
                                db.settingsDao().deleteAll()
                                db.draftDao().deleteAll()
                                db.receiptDao().deleteAll()

                                // 2. Insert all validated working tables in FK-safe order.
                                val snap = preview.snapshot
                                if (snap.accounts.isNotEmpty()) db.accountDao().insertAll(snap.accounts)
                                if (snap.categories.isNotEmpty()) db.categoryDao().insertAll(snap.categories)
                                if (snap.operations.isNotEmpty()) db.operationDao().insertAll(snap.operations)
                                if (snap.postings.isNotEmpty()) db.postingDao().insertAll(snap.postings)
                                if (snap.importBatches.isNotEmpty()) db.importDao().insertBatches(snap.importBatches)
                                if (snap.importRows.isNotEmpty()) db.importDao().insertRows(snap.importRows)
                                if (snap.allocations.isNotEmpty()) db.importDao().insertAllocations(snap.allocations)
                                if (snap.reconciliations.isNotEmpty()) db.reconciliationDao().insertAll(snap.reconciliations)
                                if (snap.settings != null) db.settingsDao().upsert(snap.settings.copy(id = 1))

                                // 3. Increment LOCAL generation (+1), reset revision to 1 (never copy generation from file).
                                val nextGeneration = CheckedMoneyMath.addExact(liveDataset.generation, 1L)
                                val now = clockEpochMs()
                                db.datasetDao().update(
                                    liveDataset.copy(
                                        generation = nextGeneration,
                                        revision = 1L,
                                        updatedAtEpochMs = now,
                                    ),
                                )

                                RestoreResult(
                                    newGeneration = nextGeneration,
                                    newRevision = 1L,
                                    restoredAtEpochMs = now,
                                    counts = snap.counts,
                                    totals = snap.totals,
                                )
                            }
                        } catch (t: Throwable) {
                            // Transaction failed/rolled back: delete ONLY pending-safety-*, preserving latest-safety-backup!
                            pendingSafety.deleteQuietly()
                            throw t
                        }

                        // Promote pending-safety-* -> latest-safety-backup.* ONLY after successful commit.
                        val promotionOutcome = promotePendingSafetyBackup(
                            pendingSafety = pendingSafety,
                            committedGeneration = committed.newGeneration,
                        )

                        val finalResult = committed.copy(
                            safetyBackup = promotionOutcome.safetyBackup,
                            safetyBackupStatus = promotionOutcome.status,
                            safetyBackupWarning = promotionOutcome.warning,
                        )
                        // A failing progress observer cannot undo the committed transaction.
                        runCatching { onProgress(BackupProgress(BackupProgressPhase.COMPLETED)) }
                        finalResult
                    }
                } finally {
                    releaseTempOp(restore = true)
                }
                cont.resumeWith(outcome)
            }
        }
    }

    // ---- Internal helpers ----

    private fun validateExportInputs(password: CharArray, limits: BackupLimits) {
        if (password.isEmpty()) {
            throw BackupException(BackupErrorCode.EMPTY_PASSWORD, "Пароль не может быть пустым")
        }
        limits.validateForEncrypt()
    }

    private suspend fun readSnapshotInSingleTransaction(): FullLedgerSnapshot = db.withTransaction {
        val accounts = db.accountDao().getAll()
        val categories = db.categoryDao().getAll()
        val operations = db.operationDao().getAll()
        val postings = db.postingDao().getAll()
        val batches = db.importDao().getAllBatches()
        val rows = db.importDao().getAllRows()
        val allocations = db.importDao().getAllAllocations()
        val reconciliations = db.reconciliationDao().getAll()
        val settings = db.settingsDao().get()

        val counts = FullLedgerSnapshotCodec.computeCounts(
            accounts, categories, operations, postings, batches, rows, allocations, reconciliations, settings,
        )
        val totals = FullLedgerSnapshotCodec.computeTotals(accounts, operations, postings)
        FullLedgerSnapshot(
            snapshotFormatVersion = FullLedgerSnapshotCodec.SNAPSHOT_FORMAT_VERSION,
            exportedAtEpochMs = clockEpochMs(),
            currency = LedgerConstants.CURRENCY_KGS,
            counts = counts,
            totals = totals,
            accounts = accounts,
            categories = categories,
            operations = operations,
            postings = postings,
            importBatches = batches,
            importRows = rows,
            allocations = allocations,
            reconciliations = reconciliations,
            settings = settings,
        )
    }

    private suspend fun readLiveStateForPreview(): Pair<DatasetEntity, FullLedgerSnapshot> = db.withTransaction {
        val dataset = db.datasetDao().get() ?: DatasetEntity(
            id = 1,
            generation = 1L,
            revision = 0L,
            updatedAtEpochMs = 0L,
        )
        val accounts = db.accountDao().getAll()
        val categories = db.categoryDao().getAll()
        val operations = db.operationDao().getAll()
        val postings = db.postingDao().getAll()
        val batches = db.importDao().getAllBatches()
        val rows = db.importDao().getAllRows()
        val allocations = db.importDao().getAllAllocations()
        val reconciliations = db.reconciliationDao().getAll()
        val settings = db.settingsDao().get()

        val counts = FullLedgerSnapshotCodec.computeCounts(
            accounts, categories, operations, postings, batches, rows, allocations, reconciliations, settings,
        )
        val totals = FullLedgerSnapshotCodec.computeTotals(accounts, operations, postings)
        val snap = FullLedgerSnapshot(
            snapshotFormatVersion = FullLedgerSnapshotCodec.SNAPSHOT_FORMAT_VERSION,
            exportedAtEpochMs = dataset.updatedAtEpochMs,
            currency = LedgerConstants.CURRENCY_KGS,
            counts = counts,
            totals = totals,
            accounts = accounts,
            categories = categories,
            operations = operations,
            postings = postings,
            importBatches = batches,
            importRows = rows,
            allocations = allocations,
            reconciliations = reconciliations,
            settings = settings,
        )
        dataset to snap
    }

    private fun serializeSnapshotToTempFile(
        snapshot: FullLedgerSnapshot,
        tempFile: File,
        limits: BackupLimits,
        onProgress: (BackupProgress) -> Unit,
        checkCancel: () -> Unit,
    ): Long {
        checkFreeSpace(tempFile.parentFile ?: cacheDir, limits.freeSpaceSafetyMarginBytes)
        onProgress(BackupProgress(BackupProgressPhase.SERIALIZING))
        var bytesWritten = 0L
        tempFile.outputStream().buffered(64 * 1024).use { rawOut ->
            val trackedOut = ProgressCancelOutputStream(
                delegate = rawOut,
                maxBytes = limits.maxPayloadBytes,
                checkCancel = checkCancel,
                onBytes = { written ->
                    bytesWritten = written
                    onProgress(BackupProgress(BackupProgressPhase.SERIALIZING, written, 0L))
                },
            )
            FullLedgerSnapshotCodec.encode(snapshot, trackedOut, checkCancelled = checkCancel)
            trackedOut.flush()
            bytesWritten = trackedOut.bytesWritten
        }
        return bytesWritten
    }

    private fun encryptTempFileToFile(
        plainTemp: File,
        plaintextBytes: Long,
        encTemp: File,
        password: CharArray,
        limits: BackupLimits,
        onProgress: (BackupProgress) -> Unit,
        checkCancel: () -> Unit,
    ): Long {
        onProgress(BackupProgress(BackupProgressPhase.ENCRYPTING, 0L, plaintextBytes))
        plainTemp.inputStream().buffered(64 * 1024).use { rawIn ->
            val progressIn = ProgressCancelInputStream(
                delegate = rawIn,
                checkCancel = checkCancel,
                onBytes = { read ->
                    onProgress(BackupProgress(BackupProgressPhase.ENCRYPTING, read, plaintextBytes))
                },
            )
            encTemp.outputStream().buffered(64 * 1024).use { out ->
                BackupContainer.encrypt(
                    plaintext = progressIn,
                    plaintextLength = plaintextBytes,
                    output = out,
                    password = password,
                    limits = limits,
                )
            }
        }
        return encTemp.length()
    }

    private suspend fun verifySnapshotInTemporaryRoomDb(
        snapshot: FullLedgerSnapshot,
        limits: BackupLimits,
        checkCancel: () -> Unit,
    ) {
        checkFreeSpace(cacheDir, limits.freeSpaceSafetyMarginBytes)
        val tempDbFile = File(cacheDir, "sakuta-temp-verify-${UUID.randomUUID()}.db")
        val tempDb = Room.databaseBuilder(
            context.applicationContext ?: context,
            SakutaDatabase::class.java,
            tempDbFile.absolutePath,
        )
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()

        try {
            checkCancel()
            tempDb.withTransaction {
                if (snapshot.accounts.isNotEmpty()) tempDb.accountDao().insertAll(snapshot.accounts)
                if (snapshot.categories.isNotEmpty()) tempDb.categoryDao().insertAll(snapshot.categories)
                if (snapshot.operations.isNotEmpty()) tempDb.operationDao().insertAll(snapshot.operations)
                if (snapshot.postings.isNotEmpty()) tempDb.postingDao().insertAll(snapshot.postings)
                if (snapshot.importBatches.isNotEmpty()) tempDb.importDao().insertBatches(snapshot.importBatches)
                if (snapshot.importRows.isNotEmpty()) tempDb.importDao().insertRows(snapshot.importRows)
                if (snapshot.allocations.isNotEmpty()) tempDb.importDao().insertAllocations(snapshot.allocations)
                if (snapshot.reconciliations.isNotEmpty()) tempDb.reconciliationDao().insertAll(snapshot.reconciliations)
                if (snapshot.settings != null) tempDb.settingsDao().upsert(snapshot.settings.copy(id = 1))
            }

            checkCancel()
            val sqliteDb = tempDb.openHelper.readableDatabase

            sqliteDb.query("PRAGMA integrity_check").use { cursor ->
                val results = ArrayList<String>()
                while (cursor.moveToNext()) {
                    results.add(cursor.getString(0) ?: "")
                }
                if (results.size != 1 || !results[0].equals("ok", ignoreCase = true)) {
                    throw BackupException(
                        BackupErrorCode.INVALID_FORMAT,
                        "Проверка целостности временной БД (PRAGMA integrity_check) не пройдена",
                    )
                }
            }

            sqliteDb.query("PRAGMA foreign_key_check").use { cursor ->
                if (cursor.moveToFirst()) {
                    throw BackupException(
                        BackupErrorCode.INVALID_FORMAT,
                        "Обнаружено нарушение внешних ключей (PRAGMA foreign_key_check) во временной БД",
                    )
                }
            }

            checkCancel()
            // Re-read from temp Room DB and verify counts + financial totals match snapshot metadata.
            val readAccounts = tempDb.accountDao().getAll()
            val readCategories = tempDb.categoryDao().getAll()
            val readOperations = tempDb.operationDao().getAll()
            val readPostings = tempDb.postingDao().getAll()
            val readBatches = tempDb.importDao().getAllBatches()
            val readRows = tempDb.importDao().getAllRows()
            val readAllocations = tempDb.importDao().getAllAllocations()
            val readReconciliations = tempDb.reconciliationDao().getAll()
            val readSettings = tempDb.settingsDao().get()

            val verifiedCounts = FullLedgerSnapshotCodec.computeCounts(
                readAccounts, readCategories, readOperations, readPostings,
                readBatches, readRows, readAllocations, readReconciliations, readSettings,
            )
            if (verifiedCounts != snapshot.counts) {
                throw BackupException(
                    BackupErrorCode.INVALID_FORMAT,
                    "Количество записей во временной БД не совпадает со снимком",
                )
            }
            val verifiedTotals = FullLedgerSnapshotCodec.computeTotals(readAccounts, readOperations, readPostings)
            if (verifiedTotals != snapshot.totals) {
                throw BackupException(
                    BackupErrorCode.INVALID_FORMAT,
                    "Финансовые итоги во временной БД не совпадают со снимком",
                )
            }
        } catch (e: BackupException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw BackupException(
                BackupErrorCode.INVALID_FORMAT,
                "Ошибка проверки снимка во временной БД: ${e.message}",
                e,
            )
        } finally {
            runCatching { tempDb.close() }
            deleteSqliteFiles(tempDbFile)
        }
    }

    private data class PendingSafetyBackup(
        val safetyId: String,
        val sktbFile: File,
        val metaFile: File,
        val expectedTargetGeneration: Long,
        val sktbSha256: String,
        val sktbSizeBytes: Long,
        val createdAtEpochMs: Long,
        val counts: SnapshotCounts,
        val totals: SnapshotTotals,
    ) {
        fun deleteQuietly() {
            runCatching { if (sktbFile.exists()) sktbFile.delete() }
            runCatching { if (metaFile.exists()) metaFile.delete() }
        }
    }

    private data class ParsedSafetyMeta(
        val metaFile: File,
        val safetyId: String?,
        val createdAtEpochMs: Long,
        val expectedTargetGeneration: Long?,
        val sktbSha256: String?,
        val sktbSizeBytes: Long?,
        val counts: SnapshotCounts,
        val totals: SnapshotTotals,
    )

    private data class PromotionOutcome(
        val safetyBackup: SafetyBackupInfo?,
        val status: SafetyBackupPromotionStatus,
        val warning: String?,
    )

    private fun createVerifyAndStagePendingSafetyBackup(
        liveSnapshot: FullLedgerSnapshot,
        safetyBackupPassword: CharArray,
        expectedTargetGeneration: Long,
        limits: BackupLimits,
        checkCancel: () -> Unit,
    ): PendingSafetyBackup {
        ensureDirExists(cacheDir)
        ensureDirExists(safetyBackupDir)
        val passwordCopy = safetyBackupPassword.copyOf()
        val createdAtEpochMs = clockEpochMs()
        val snapshotToSave = liveSnapshot.copy(exportedAtEpochMs = createdAtEpochMs)

        val plainTemp = File.createTempFile("sakuta-safety-staging-plain-", ".tmp", cacheDir)
        val token = "${createdAtEpochMs}-${UUID.randomUUID()}"
        val pendingSktbFile = File(safetyBackupDir, "$PENDING_SAFETY_PREFIX$token.sktb")
        val pendingMetaFile = File(safetyBackupDir, "$PENDING_SAFETY_PREFIX$token.meta.json")
        val pendingMetaTemp = File(safetyBackupDir, "$PENDING_SAFETY_PREFIX$token.meta.tmp")
        var succeeded = false
        try {
            limits.validateForEncrypt()
            val plaintextBytes = serializeSnapshotToTempFile(
                snapshot = snapshotToSave,
                tempFile = plainTemp,
                limits = limits,
                onProgress = {},
                checkCancel = checkCancel,
            )
            val requiredSpace = plaintextBytes + BackupContainer.HEADER_BYTES + limits.freeSpaceSafetyMarginBytes
            checkFreeSpace(cacheDir, requiredSpace)
            checkFreeSpace(safetyBackupDir, requiredSpace)

            encryptTempFileToFile(
                plainTemp = plainTemp,
                plaintextBytes = plaintextBytes,
                encTemp = pendingSktbFile,
                password = passwordCopy,
                limits = limits,
                onProgress = {},
                checkCancel = checkCancel,
            )

            // Verify header + PBKDF2 + every AES-256-GCM chunk tag + EOF BEFORE allowing commit.
            checkCancel()
            val verifiedPlainBytes = pendingSktbFile.inputStream().buffered(64 * 1024).use { input ->
                BackupContainer.decrypt(
                    input = CancelCheckingInputStream(input, checkCancel),
                    output = NullOutputStream,
                    password = passwordCopy,
                    limits = limits,
                    targetDirectoryForSpaceCheck = null,
                )
            }
            if (verifiedPlainBytes != plaintextBytes) {
                throw SafetyBackupFailedException("Проверка страховочной копии не подтвердила размер данных")
            }

            val sktbSha256 = computeFileSha256Hex(pendingSktbFile, checkCancel)
            val sktbSizeBytes = pendingSktbFile.length()

            // Write metadata JSON (no password, no operation details) atomically to pending meta file.
            val metaJson = JSONObject().apply {
                put("schemaVersion", SAFETY_META_SCHEMA_VERSION)
                put("safetyId", token)
                put("createdAtEpochMs", createdAtEpochMs)
                put("expectedTargetGeneration", expectedTargetGeneration)
                put("sktbSha256", sktbSha256)
                put("sktbSizeBytes", sktbSizeBytes)
                put(
                    "counts",
                    JSONObject().apply {
                        put("accounts", snapshotToSave.counts.accounts)
                        put("categories", snapshotToSave.counts.categories)
                        put("operations", snapshotToSave.counts.operations)
                        put("postings", snapshotToSave.counts.postings)
                        put("importBatches", snapshotToSave.counts.importBatches)
                        put("importRows", snapshotToSave.counts.importRows)
                        put("allocations", snapshotToSave.counts.allocations)
                        put("reconciliations", snapshotToSave.counts.reconciliations)
                        put("hasSettings", snapshotToSave.counts.hasSettings)
                    },
                )
                put(
                    "totals",
                    JSONObject().apply {
                        put("activeAccountsCount", snapshotToSave.totals.activeAccountsCount)
                        put("activeOperationsCount", snapshotToSave.totals.activeOperationsCount)
                        put("activeAccountsBalanceMinor", snapshotToSave.totals.activeAccountsBalanceMinor)
                        put("allAccountsBalanceMinor", snapshotToSave.totals.allAccountsBalanceMinor)
                    },
                )
            }.toString()
            pendingMetaTemp.writeText(metaJson, StandardCharsets.UTF_8)
            defaultMoveAtomicallyOrReplace(pendingMetaTemp, pendingMetaFile)

            checkCancel()
            succeeded = true
            return PendingSafetyBackup(
                safetyId = token,
                sktbFile = pendingSktbFile,
                metaFile = pendingMetaFile,
                expectedTargetGeneration = expectedTargetGeneration,
                sktbSha256 = sktbSha256,
                sktbSizeBytes = sktbSizeBytes,
                createdAtEpochMs = createdAtEpochMs,
                counts = snapshotToSave.counts,
                totals = snapshotToSave.totals,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackupException) {
            if (e.code == BackupErrorCode.INSUFFICIENT_SPACE) {
                throw e
            }
            throw SafetyBackupFailedException("Не удалось создать или проверить страховочную копию: ${e.message}", e)
        } catch (e: SafetyBackupFailedException) {
            throw e
        } catch (t: Throwable) {
            throw SafetyBackupFailedException("Не удалось создать или проверить страховочную копию: ${t.message}", t)
        } finally {
            plainTemp.delete()
            runCatching { if (pendingMetaTemp.exists()) pendingMetaTemp.delete() }
            if (!succeeded) {
                runCatching { if (pendingSktbFile.exists()) pendingSktbFile.delete() }
                runCatching { if (pendingMetaFile.exists()) pendingMetaFile.delete() }
            }
            Arrays.fill(passwordCopy, '\u0000')
        }
    }

    private fun acquireRestoreProtection() {
        val acquired = synchronized(tempOpsLock) {
            if (restoreInProgress) {
                false
            } else {
                restoreInProgress = true
                activeTempOps += 1
                true
            }
        }
        if (!acquired) {
            throw SafetyBackupFailedException("Восстановление уже выполняется. Дождитесь завершения текущей операции.")
        }
    }

    private inline fun <T> withActiveTempOp(block: () -> T): T {
        synchronized(tempOpsLock) { activeTempOps++ }
        return try {
            block()
        } finally {
            releaseTempOp(restore = false)
        }
    }

    // All callers run on IO. An export or a preview may finish last, even
    // when the startup recovery request arrived during a restore.
    private fun releaseTempOp(restore: Boolean) {
        val retry = synchronized(tempOpsLock) {
            if (restore) restoreInProgress = false
            activeTempOps--
            if (activeTempOps == 0) deferredRecovery.also { deferredRecovery = null } else null
        }
        if (retry != null) runCatching { retry() }
    }

    private fun verifyPendingSafetyBeforeApply(pendingSafety: PendingSafetyBackup, checkCancel: () -> Unit) {
        checkCancel()
        val sktb = pendingSafety.sktbFile
        val meta = pendingSafety.metaFile
        val valid = sktb.isFile &&
            sktb.length() == pendingSafety.sktbSizeBytes &&
            meta.isFile &&
            run {
                val parsed = parseSafetyMetaFile(meta) ?: return@run false
                parsed.safetyId == pendingSafety.safetyId &&
                    parsed.createdAtEpochMs == pendingSafety.createdAtEpochMs &&
                    parsed.counts == pendingSafety.counts &&
                    parsed.totals == pendingSafety.totals &&
                    parsed.expectedTargetGeneration == pendingSafety.expectedTargetGeneration &&
                    parsed.sktbSizeBytes == pendingSafety.sktbSizeBytes &&
                    parsed.sktbSha256 != null &&
                    parsed.sktbSha256.equals(pendingSafety.sktbSha256, ignoreCase = true) &&
                    runCatching {
                        computeFileSha256Hex(sktb) {
                            onSafetyHashChunk?.invoke()
                            checkCancel()
                        }
                    }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                        ?.equals(pendingSafety.sktbSha256, ignoreCase = true) == true
            }
        if (!valid) {
            // Do NOT touch latest-safety-backup.* or live DB; clean only the broken pending pair.
            pendingSafety.deleteQuietly()
            throw SafetyBackupFailedException(
                "Страховочная копия недоступна или повреждена перед применением. Восстановление остановлено, текущие данные не изменены.",
            )
        }
    }

    private fun promotePendingSafetyBackup(
        pendingSafety: PendingSafetyBackup,
        committedGeneration: Long,
    ): PromotionOutcome {
        return synchronized(tempOpsLock) {
            val finalSktbFile = File(safetyBackupDir, SAFETY_BACKUP_FILE_NAME)
        val finalMetaFile = File(safetyBackupDir, SAFETY_BACKUP_META_FILE_NAME)
        val pendingMeta = ParsedSafetyMeta(
            metaFile = pendingSafety.metaFile,
            safetyId = pendingSafety.safetyId,
            createdAtEpochMs = pendingSafety.createdAtEpochMs,
            expectedTargetGeneration = pendingSafety.expectedTargetGeneration,
            sktbSha256 = pendingSafety.sktbSha256,
            sktbSizeBytes = pendingSafety.sktbSizeBytes,
            counts = pendingSafety.counts,
            totals = pendingSafety.totals,
        )

        var sktbMoved = false
        val promotionResult = runCatching {
            check(parseSafetyMetaFile(pendingSafety.metaFile) == pendingMeta)
            check(matchesSktbFile(pendingSafety.sktbFile, pendingMeta))
            fileMover(pendingSafety.sktbFile, finalSktbFile)
            sktbMoved = true
            fileMover(pendingSafety.metaFile, finalMetaFile)
        }

        if (promotionResult.isSuccess &&
            parseSafetyMetaFile(finalMetaFile) == pendingMeta.copy(metaFile = finalMetaFile) &&
            matchesSktbFile(finalSktbFile, pendingMeta)
        ) {
            cleanupStalePendingFilesAfterPromotion()
            return@synchronized PromotionOutcome(
                safetyBackup = SafetyBackupInfo(
                    file = finalSktbFile,
                    createdAtEpochMs = pendingSafety.createdAtEpochMs,
                    counts = pendingSafety.counts,
                    totals = pendingSafety.totals,
                    isPendingPromotion = false,
                    metadataVerified = true,
                ),
                status = SafetyBackupPromotionStatus.PROMOTED,
                warning = null,
            )
        }

        // Failure between the two renames: final .sktb is already updated, pending .meta.json remains.
        if (sktbMoved && parseSafetyMetaFile(pendingSafety.metaFile) == pendingMeta &&
            matchesSktbFile(finalSktbFile, pendingMeta)
        ) {
            return@synchronized PromotionOutcome(
                safetyBackup = SafetyBackupInfo(
                    file = finalSktbFile,
                    createdAtEpochMs = pendingSafety.createdAtEpochMs,
                    counts = pendingSafety.counts,
                    totals = pendingSafety.totals,
                    isPendingPromotion = true,
                    metadataVerified = true,
                ),
                status = SafetyBackupPromotionStatus.PENDING_PROMOTION,
                warning = "Данные восстановлены, но не удалось обновить метаданные страховочной копии. Сама копия прежних данных сохранена — можно откатиться к ней или экспортировать .sktb.",
            )
        }

        // Failure before the first rename: pending .sktb + .meta.json are still intact.
        if (parseSafetyMetaFile(pendingSafety.metaFile) == pendingMeta &&
            matchesSktbFile(pendingSafety.sktbFile, pendingMeta)
        ) {
            return@synchronized PromotionOutcome(
                safetyBackup = SafetyBackupInfo(
                    file = pendingSafety.sktbFile,
                    createdAtEpochMs = pendingSafety.createdAtEpochMs,
                    counts = pendingSafety.counts,
                    totals = pendingSafety.totals,
                    isPendingPromotion = true,
                    metadataVerified = true,
                ),
                status = SafetyBackupPromotionStatus.PENDING_PROMOTION,
                warning = "Данные восстановлены, но не удалось перенести страховочную копию в основной слот. Копия прежних данных сохранена — можно откатиться к ней или экспортировать .sktb.",
            )
        }

        // Fallback: preserve any surviving valid safety backup (never delete the sole copy).
        val surviving = runCatching { resolveLatestSafetyBackupLocked(committedGeneration) }.getOrNull()
        if (surviving != null) {
            PromotionOutcome(
                safetyBackup = surviving,
                status = SafetyBackupPromotionStatus.UNAVAILABLE,
                warning = "Данные восстановлены, но не удалось завершить сохранение новой страховочной копии. Доступна сохранившаяся копия — можно откатиться к ней или экспортировать .sktb.",
            )
        } else {
            PromotionOutcome(
                safetyBackup = null,
                status = SafetyBackupPromotionStatus.UNAVAILABLE,
                warning = "Данные восстановлены, но не удалось сохранить страховочную копию прежних данных. Рекомендуется сразу создать новую резервную копию вручную.",
            )
        }
        }
    }

    private fun recoverPendingSafetyBackupsLocked() {
        if (!safetyBackupDir.isDirectory) return
        val pendingFiles = safetyBackupDir.listFiles()
            ?.filter { it.name.startsWith(PENDING_SAFETY_PREFIX) }
            .orEmpty()
        if (pendingFiles.isEmpty()) return

        // Always remove incomplete temporary meta files.
        for (file in pendingFiles) {
            if (file.name.endsWith(".meta.tmp")) {
                runCatching { file.delete() }
            }
        }

        // If DB cannot be read (locked, busy, closed, etc.), abort without deleting or promoting anything.
        val currentGeneration = runCatching { readCurrentGenerationSync() }.getOrNull() ?: return
        val parsedPendingMetas = pendingFiles
            .filter { it.name.endsWith(".meta.json") && it.isFile }
            .mapNotNull { parseSafetyMetaFile(it) }

        val finalSktbFile = File(safetyBackupDir, SAFETY_BACKUP_FILE_NAME)
        val finalMetaFile = File(safetyBackupDir, SAFETY_BACKUP_META_FILE_NAME)

        // 1. Delete uncommitted pending-safety-* (process died BEFORE Room commit). Never touch latest-*!
        for (meta in parsedPendingMetas) {
            val expectedGen = meta.expectedTargetGeneration
            if (expectedGen != null && expectedGen > currentGeneration) {
                deletePendingPair(meta)
            }
        }

        // 2. Promote the newest committed pending-safety-* (process died AFTER Room commit).
        // A process may die after BOTH renames but before cleanup. A lingering pair
        // from an older generation must never replace this generation's rollback.
        val latestMeta = parseSafetyMetaFile(finalMetaFile)
        if (latestMeta != null && latestMeta.expectedTargetGeneration == currentGeneration &&
            matchesSktbFile(finalSktbFile, latestMeta)
        ) {
            cleanupStalePendingFilesAfterPromotion()
            return
        }
        val committedCandidates = parsedPendingMetas
            .filter { it.expectedTargetGeneration == currentGeneration }
            .sortedByDescending { it.createdAtEpochMs }

        for (meta in committedCandidates) {
            val pendingSktbFile = pendingSktbFileFor(meta)
            val canPromoteBoth = pendingSktbFile != null && matchesSktbFile(pendingSktbFile, meta)
            val canPromoteMetaOnly = (pendingSktbFile == null || !pendingSktbFile.exists()) &&
                matchesSktbFile(finalSktbFile, meta)

            if (canPromoteBoth || canPromoteMetaOnly) {
                val moved = runCatching {
                    if (canPromoteBoth) fileMover(checkNotNull(pendingSktbFile), finalSktbFile)
                    fileMover(meta.metaFile, finalMetaFile)
                }.isSuccess
                if (moved && parseSafetyMetaFile(finalMetaFile) == meta.copy(metaFile = finalMetaFile) &&
                    matchesSktbFile(finalSktbFile, meta)
                ) {
                    cleanupStalePendingFilesAfterPromotion()
                }
                // On partial failure keep all remaining files for the next recovery.
                return
            }
        }
    }

    private fun resolveLatestSafetyBackupLocked(currentGeneration: Long?): SafetyBackupInfo? {
        if (!safetyBackupDir.isDirectory) return null
        val finalSktbFile = File(safetyBackupDir, SAFETY_BACKUP_FILE_NAME)
        val finalMetaFile = File(safetyBackupDir, SAFETY_BACKUP_META_FILE_NAME)

        val allPendingMetas = safetyBackupDir.listFiles()
            ?.filter { it.name.startsWith(PENDING_SAFETY_PREFIX) && it.name.endsWith(".meta.json") && it.isFile }
            ?.mapNotNull { parseSafetyMetaFile(it) }
            ?.sortedWith(
                compareByDescending<ParsedSafetyMeta> { it.expectedTargetGeneration ?: Long.MIN_VALUE }
                    .thenByDescending { it.createdAtEpochMs },
            )
            .orEmpty()

        // 1. Prefer any committed pending-safety-* whose promotion could not finish yet,
        // ensuring .sktb and .meta.json are always cryptographically paired.
        val latestMeta = parseSafetyMetaFile(finalMetaFile)
        val validLatest = latestMeta != null && matchesSktbFile(finalSktbFile, latestMeta)
        val committedPending = if (currentGeneration != null) {
            allPendingMetas.filter {
                it.expectedTargetGeneration == currentGeneration &&
                    !(validLatest && latestMeta?.expectedTargetGeneration == currentGeneration)
            }
        } else {
            emptyList()
        }

        for (meta in committedPending) {
            val pendingSktb = pendingSktbFileFor(meta)
            // Case: failure between the two renames (final .sktb already updated, meta still in pending).
            if ((pendingSktb == null || !pendingSktb.exists()) && matchesSktbFile(finalSktbFile, meta)) {
                return SafetyBackupInfo(
                    file = finalSktbFile,
                    createdAtEpochMs = meta.createdAtEpochMs,
                    counts = meta.counts,
                    totals = meta.totals,
                    isPendingPromotion = true,
                    metadataVerified = true,
                )
            }
            // Case: failure before the first rename (both pending .sktb and pending .meta.json intact).
            if (pendingSktb != null && matchesSktbFile(pendingSktb, meta)) {
                return SafetyBackupInfo(
                    file = pendingSktb,
                    createdAtEpochMs = meta.createdAtEpochMs,
                    counts = meta.counts,
                    totals = meta.totals,
                    isPendingPromotion = true,
                    metadataVerified = true,
                )
            }
        }

        // If DB could not be read, still check if final .sktb already matches a pending .meta.json (failure between renames).
        if (currentGeneration == null) {
            for (meta in allPendingMetas) {
                val pendingSktb = pendingSktbFileFor(meta)
                if ((pendingSktb == null || !pendingSktb.exists()) && matchesSktbFile(finalSktbFile, meta)) {
                    return SafetyBackupInfo(
                        file = finalSktbFile,
                        createdAtEpochMs = meta.createdAtEpochMs,
                        counts = meta.counts,
                        totals = meta.totals,
                        isPendingPromotion = true,
                        metadataVerified = true,
                    )
                }
            }
        }

        // 2. Standard promoted latest-safety-backup.sktb + latest-safety-backup.meta.json pair.
        if (latestMeta != null && validLatest) {
            return SafetyBackupInfo(
                file = finalSktbFile,
                createdAtEpochMs = latestMeta.createdAtEpochMs,
                counts = latestMeta.counts,
                totals = latestMeta.totals,
                isPendingPromotion = false,
                metadataVerified = true,
            )
        }

        // 3. Last-resort survival: never hide or delete a potentially sole valid SKTB file if meta is missing/mismatched.
        if (finalSktbFile.isFile && finalSktbFile.length() > 0L && hasSktbMagic(finalSktbFile)) {
            return SafetyBackupInfo(
                file = finalSktbFile,
                createdAtEpochMs = finalSktbFile.lastModified(),
                counts = EMPTY_COUNTS,
                totals = EMPTY_TOTALS,
                isPendingPromotion = true,
                metadataVerified = false,
            )
        }

        // Last resort when the latest file is absent. Keep an older committed
        // pair accessible without promoting it over this generation's backup.
        for (meta in allPendingMetas) {
            if (currentGeneration == null || (meta.expectedTargetGeneration ?: Long.MAX_VALUE) < currentGeneration) {
                val pendingSktb = pendingSktbFileFor(meta)
                if (pendingSktb != null && matchesSktbFile(pendingSktb, meta)) {
                    return SafetyBackupInfo(
                        file = pendingSktb,
                        createdAtEpochMs = meta.createdAtEpochMs,
                        counts = meta.counts,
                        totals = meta.totals,
                        isPendingPromotion = true,
                        metadataVerified = true,
                    )
                }
            }
        }
        // An orphaned private file can still be decrypted and validated through
        // the normal preview. Never promote it or trust a missing digest.
        if (!restoreInProgress) {
            val orphan = safetyBackupDir.listFiles()?.singleOrNull {
                it.name.startsWith(PENDING_SAFETY_PREFIX) && it.name.endsWith(".sktb") && hasSktbMagic(it)
            }
            if (orphan != null) return SafetyBackupInfo(
                file = orphan,
                createdAtEpochMs = orphan.lastModified(),
                counts = EMPTY_COUNTS,
                totals = EMPTY_TOTALS,
                isPendingPromotion = true,
                metadataVerified = false,
            )
        }
        return null
    }

    private fun pendingSktbFileFor(meta: ParsedSafetyMeta): File? {
        val id = meta.safetyId ?: return null
        if (meta.metaFile.name != "$PENDING_SAFETY_PREFIX$id.meta.json") return null
        return File(safetyBackupDir, "$PENDING_SAFETY_PREFIX$id.sktb")
    }

    private fun deletePendingPair(meta: ParsedSafetyMeta) {
        pendingSktbFileFor(meta)?.let { sktb ->
            runCatching { if (sktb.exists()) sktb.delete() }
        }
        runCatching { if (meta.metaFile.exists()) meta.metaFile.delete() }
    }

    private fun cleanupStalePendingFilesAfterPromotion() {
        val remaining = runCatching {
            safetyBackupDir.listFiles()?.filter { it.name.startsWith(PENDING_SAFETY_PREFIX) }.orEmpty()
        }.getOrDefault(emptyList())
        for (file in remaining) {
            runCatching { file.delete() }
        }
    }

    private fun parseSafetyMetaFile(metaFile: File): ParsedSafetyMeta? {
        if (!metaFile.isFile || metaFile.length() !in 1L..16_384L) return null
        return runCatching {
            val json = JSONObject(metaFile.readText(StandardCharsets.UTF_8))
            require(json.getInt("schemaVersion") == SAFETY_META_SCHEMA_VERSION)
            val id = json.getString("safetyId")
            require(id.isNotBlank())
            if (metaFile.name != SAFETY_BACKUP_META_FILE_NAME) {
                require(metaFile.name == "$PENDING_SAFETY_PREFIX$id.meta.json")
            }
            val createdAt = json.getLong("createdAtEpochMs")
            val cObj = json.getJSONObject("counts")
            val tObj = json.getJSONObject("totals")
            ParsedSafetyMeta(
                metaFile = metaFile,
                safetyId = id,
                createdAtEpochMs = createdAt,
                expectedTargetGeneration = if (json.has("expectedTargetGeneration") && !json.isNull("expectedTargetGeneration")) {
                    json.getLong("expectedTargetGeneration")
                } else {
                    null
                },
                sktbSha256 = json.optString("sktbSha256", "").takeIf { it.isNotBlank() },
                sktbSizeBytes = if (json.has("sktbSizeBytes") && !json.isNull("sktbSizeBytes")) {
                    json.getLong("sktbSizeBytes")
                } else {
                    null
                },
                counts = SnapshotCounts(
                    accounts = cObj.getInt("accounts"),
                    categories = cObj.getInt("categories"),
                    operations = cObj.getInt("operations"),
                    postings = cObj.getInt("postings"),
                    importBatches = cObj.getInt("importBatches"),
                    importRows = cObj.getInt("importRows"),
                    allocations = cObj.getInt("allocations"),
                    reconciliations = cObj.getInt("reconciliations"),
                    hasSettings = cObj.getBoolean("hasSettings"),
                ),
                totals = SnapshotTotals(
                    activeAccountsCount = tObj.getInt("activeAccountsCount"),
                    activeOperationsCount = tObj.getInt("activeOperationsCount"),
                    activeAccountsBalanceMinor = tObj.getLong("activeAccountsBalanceMinor"),
                    allAccountsBalanceMinor = tObj.getLong("allAccountsBalanceMinor"),
                ),
            )
        }.getOrNull()
    }

    private fun matchesSktbFile(sktbFile: File, meta: ParsedSafetyMeta): Boolean {
        if (!sktbFile.isFile || sktbFile.length() <= 0L) return false
        if (sktbFile.length() != meta.sktbSizeBytes || meta.sktbSha256?.length != 64) return false
        val actualSha = runCatching { computeFileSha256Hex(sktbFile) }.getOrNull() ?: return false
        return actualSha.equals(meta.sktbSha256, ignoreCase = true)
    }

    private fun hasSktbMagic(file: File): Boolean {
        if (!file.isFile || file.length() < 4L) return false
        return runCatching {
            val magic = ByteArray(4)
            file.inputStream().use { it.read(magic) == 4 } &&
                magic[0] == 'S'.code.toByte() &&
                magic[1] == 'K'.code.toByte() &&
                magic[2] == 'T'.code.toByte() &&
                magic[3] == 'B'.code.toByte()
        }.getOrDefault(false)
    }

    private fun computeFileSha256Hex(file: File, checkCancel: () -> Unit = {}): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(64 * 1024).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                checkCancel()
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun readCurrentGenerationSync(): Long? {
        db.openHelper.readableDatabase.query("SELECT generation FROM datasets WHERE id = 1").use { cursor ->
            return if (cursor.moveToFirst()) cursor.getLong(0) else null
        }
    }

    private fun ensurePreviewMatchesLive(preview: RestorePreview, liveDataset: DatasetEntity) {
        if (liveDataset.generation != preview.capturedGeneration) {
            throw GenerationMismatchException(preview.capturedGeneration, liveDataset.generation)
        }
        if (liveDataset.revision != preview.capturedRevision) {
            throw StaleRevisionException(preview.capturedRevision, liveDataset.revision)
        }
    }

    private fun computeDiff(current: FullLedgerSnapshot, backup: FullLedgerSnapshot): RestoreDiff {
        val currentStats = current.toSummaryStats()
        val backupStats = backup.toSummaryStats()
        val diffs = ArrayList<String>()

        if (currentStats.accountsCount != backupStats.accountsCount) {
            diffs.add("Счетов: сейчас ${currentStats.accountsCount}, в копии ${backupStats.accountsCount}")
        }
        if (currentStats.activeOperationsCount != backupStats.activeOperationsCount) {
            diffs.add("Активных операций: сейчас ${currentStats.activeOperationsCount}, в копии ${backupStats.activeOperationsCount}")
        }
        if (currentStats.activeAccountsBalanceMinor != backupStats.activeAccountsBalanceMinor) {
            val delta = BigInteger.valueOf(backupStats.activeAccountsBalanceMinor)
                .subtract(BigInteger.valueOf(currentStats.activeAccountsBalanceMinor))
            diffs.add("Итоговый остаток изменится на ${formatSignedMinor(delta)}")
        }
        if (currentStats.categoriesCount != backupStats.categoriesCount) {
            diffs.add("Категорий: сейчас ${currentStats.categoriesCount}, в копии ${backupStats.categoriesCount}")
        }
        if (currentStats.importBatchesCount != backupStats.importBatchesCount) {
            diffs.add("Импортов выписок: сейчас ${currentStats.importBatchesCount}, в копии ${backupStats.importBatchesCount}")
        }
        if (currentStats.reconciliationsCount != backupStats.reconciliationsCount) {
            diffs.add("Сверок: сейчас ${currentStats.reconciliationsCount}, в копии ${backupStats.reconciliationsCount}")
        }
        if (current.settings != backup.settings) {
            diffs.add("Настройки отображения отличаются")
        }
        if (diffs.isEmpty() && (
                current.accounts.toSet() != backup.accounts.toSet() ||
                    current.categories.toSet() != backup.categories.toSet() ||
                    current.operations.toSet() != backup.operations.toSet() ||
                    current.postings.toSet() != backup.postings.toSet() ||
                    current.importBatches.toSet() != backup.importBatches.toSet() ||
                    current.importRows.toSet() != backup.importRows.toSet() ||
                    current.allocations.toSet() != backup.allocations.toSet() ||
                    current.reconciliations.toSet() != backup.reconciliations.toSet()
                )
        ) {
            diffs.add("Состав или реквизиты записей отличаются при совпадающих итогах")
        }

        return RestoreDiff(
            current = currentStats,
            backup = backupStats,
            differences = diffs,
        )
    }

    private fun FullLedgerSnapshot.toSummaryStats(): LedgerSummaryStats = LedgerSummaryStats(
        accountsCount = counts.accounts,
        activeAccountsCount = totals.activeAccountsCount,
        categoriesCount = counts.categories,
        operationsCount = counts.operations,
        activeOperationsCount = totals.activeOperationsCount,
        importBatchesCount = counts.importBatches,
        reconciliationsCount = counts.reconciliations,
        activeAccountsBalanceMinor = totals.activeAccountsBalanceMinor,
        allAccountsBalanceMinor = totals.allAccountsBalanceMinor,
    )

    private fun formatSignedMinor(minor: BigInteger): String {
        val sign = when {
            minor > BigInteger.ZERO -> "+"
            minor < BigInteger.ZERO -> "−"
            else -> ""
        }
        val (whole, frac) = minor.abs().divideAndRemainder(BigInteger.valueOf(100L))
        return String.format(Locale.US, "%s%s,%02d сом", sign, whole.toString(), frac.toInt())
    }

    private fun checkFreeSpace(directory: File, requiredBytes: Long) {
        val usable = freeSpaceProvider.usableSpaceBytes(directory)
        if (usable < requiredBytes) {
            throw BackupException(
                BackupErrorCode.INSUFFICIENT_SPACE,
                "Недостаточно свободного места (нужно $requiredBytes байт, доступно $usable байт)",
            )
        }
    }

    private suspend fun cancelChecker(isCancelled: () -> Boolean): () -> Unit {
        val ctx = coroutineContext
        return {
            ctx.ensureActive()
            if (isCancelled()) {
                throw CancellationException("Операция отменена")
            }
        }
    }

    private fun ensureDirExists(dir: File) {
        if (!dir.exists()) {
            dir.mkdirs()
        }
    }

    private fun moveAtomicallyOrReplace(source: File, destination: File) {
        defaultMoveAtomicallyOrReplace(source, destination)
    }

    private fun deleteSqliteFiles(dbFile: File) {
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
        File("${dbFile.absolutePath}-journal").delete()
    }

    private object NullOutputStream : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

    private class CancelCheckingInputStream(
        delegate: InputStream,
        private val checkCancel: () -> Unit,
    ) : FilterInputStream(delegate) {
        override fun read(): Int {
            checkCancel()
            return super.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            checkCancel()
            return super.read(b, off, len)
        }
    }

    private class ProgressCancelInputStream(
        delegate: InputStream,
        private val checkCancel: () -> Unit,
        private val onBytes: (Long) -> Unit,
    ) : FilterInputStream(delegate) {
        private var totalRead = 0L

        override fun read(): Int {
            checkCancel()
            val v = super.read()
            if (v >= 0) {
                totalRead += 1L
                if (totalRead and 0xFFFFL == 0L) onBytes(totalRead)
            }
            return v
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            checkCancel()
            val n = super.read(b, off, len)
            if (n > 0) {
                totalRead += n.toLong()
                onBytes(totalRead)
            }
            return n
        }
    }

    private class ProgressCancelOutputStream(
        delegate: OutputStream,
        private val maxBytes: Long,
        private val checkCancel: () -> Unit,
        private val onBytes: (Long) -> Unit,
    ) : FilterOutputStream(delegate) {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            checkCancel()
            checkLimit(1L)
            out.write(b)
            bytesWritten += 1L
            if (bytesWritten and 0xFFFFL == 0L) onBytes(bytesWritten)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            checkCancel()
            checkLimit(len.toLong())
            out.write(b, off, len)
            bytesWritten += len.toLong()
            onBytes(bytesWritten)
        }

        private fun checkLimit(delta: Long) {
            if (bytesWritten + delta > maxBytes) {
                throw BackupException(
                    BackupErrorCode.LIMIT_EXCEEDED,
                    "Размер снимка превышает лимит ($maxBytes байт)",
                )
            }
        }
    }

    companion object {
        const val SAFETY_BACKUP_DIR_NAME = "safety_backups"
        const val SAFETY_BACKUP_FILE_NAME = "latest-safety-backup.sktb"
        const val SAFETY_BACKUP_META_FILE_NAME = "latest-safety-backup.meta.json"
        const val PENDING_SAFETY_PREFIX = "pending-safety-"
        private const val SAFETY_META_SCHEMA_VERSION = 2

        private val EMPTY_COUNTS = SnapshotCounts(
            accounts = 0,
            categories = 0,
            operations = 0,
            postings = 0,
            importBatches = 0,
            importRows = 0,
            allocations = 0,
            reconciliations = 0,
            hasSettings = false,
        )
        private val EMPTY_TOTALS = SnapshotTotals(
            activeAccountsCount = 0,
            activeOperationsCount = 0,
            activeAccountsBalanceMinor = 0L,
            allAccountsBalanceMinor = 0L,
        )

        fun defaultMoveAtomicallyOrReplace(source: File, destination: File) {
            try {
                Files.move(
                    source.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                Files.move(
                    source.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        }

        fun hasPendingSafetyFiles(safetyBackupDir: File): Boolean {
            if (!safetyBackupDir.isDirectory) return false
            return runCatching {
                safetyBackupDir.listFiles()?.any { it.name.startsWith(PENDING_SAFETY_PREFIX) } == true
            }.getOrDefault(false)
        }

        private val ORPHANED_TEMP_PREFIXES = listOf(
            "sakuta-backup-",
            "sakuta-restore-",
            "sakuta-temp-verify-",
            "sakuta-export-",
            "sakuta-safety-staging-",
        )

        private val tempOpsLock = Any()
        private var activeTempOps: Int = 0
        private var restoreInProgress: Boolean = false
        private var deferredRecovery: (() -> Unit)? = null

        private val FILE_NAME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm", Locale.US)

        fun defaultBackupFileName(epochMs: Long = System.currentTimeMillis()): String {
            val zdt = Instant.ofEpochMilli(epochMs).atZone(LedgerConstants.BISHKEK_ZONE)
            return "sakuta-backup-${FILE_NAME_FORMATTER.format(zdt)}.sktb"
        }

        fun cleanupOrphanedTempFiles(cacheDir: File): Boolean {
            return synchronized(tempOpsLock) {
                if (activeTempOps > 0 || restoreInProgress) {
                    return@synchronized false
                }
                val files = runCatching { cacheDir.listFiles() }.getOrNull() ?: return@synchronized true
                for (file in files) {
                    val name = file.name
                    if (ORPHANED_TEMP_PREFIXES.any { prefix -> name.startsWith(prefix) }) {
                        runCatching { file.delete() }
                    }
                }
                true
            }
        }
    }
}
