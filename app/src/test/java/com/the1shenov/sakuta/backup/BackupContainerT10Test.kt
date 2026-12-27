package com.the1shenov.sakuta.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.the1shenov.sakuta.data.ProbeEntryEntity
import com.the1shenov.sakuta.data.SakutaDatabase
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupContainerT10Test {

    @Test
    fun t10Streaming15MiB16MiB32MiBAndExactLimitBoundary() {
        val limits = BackupLimits() // maxPayloadBytes = 32 MiB, PBKDF2 210,000 iterations
        val password = "Sakuta-T10-Test-Password!".toCharArray()

        for (sizeMiB in listOf(15, 16, 32)) {
            val sizeBytes = sizeMiB.toLong() * 1024L * 1024L
            val tempContainer = File.createTempFile("sakuta-t10-${sizeMiB}m-", ".sktb")
            try {
                val srcDigest = MessageDigest.getInstance("SHA-256")
                val rt = Runtime.getRuntime()
                System.gc()
                val beforeMem = rt.totalMemory() - rt.freeMemory()

                val encStart = System.nanoTime()
                tempContainer.outputStream().buffered().use { out ->
                    BackupContainer.encrypt(
                        plaintext = DeterministicPatternInputStream(sizeBytes, srcDigest),
                        plaintextLength = sizeBytes,
                        output = out,
                        password = password,
                        limits = limits,
                    )
                }
                val encMs = (System.nanoTime() - encStart) / 1_000_000L

                val dstDigest = MessageDigest.getInstance("SHA-256")
                val decStart = System.nanoTime()
                val decryptedLen = tempContainer.inputStream().buffered().use { input ->
                    BackupContainer.decrypt(
                        input = input,
                        output = DigestOnlyOutputStream(dstDigest),
                        password = password,
                        limits = limits,
                    )
                }
                val decMs = (System.nanoTime() - decStart) / 1_000_000L
                val afterMem = rt.totalMemory() - rt.freeMemory()
                val deltaMiB = ((afterMem - beforeMem).coerceAtLeast(0L)).toDouble() / (1024.0 * 1024.0)

                assertEquals(sizeBytes, decryptedLen)
                assertTrue(
                    "SHA-256 mismatch for $sizeMiB MiB round-trip",
                    srcDigest.digest().contentEquals(dstDigest.digest()),
                )
                println(
                    "S1_BENCHMARK BACKUP_${sizeMiB}MiB: containerBytes=${tempContainer.length()} " +
                        "encMs=$encMs decMs=$decMs heapDeltaMiB=${Math.round(deltaMiB * 100.0) / 100.0}",
                )
            } finally {
                tempContainer.delete()
            }
        }

        // Exact limit edge: 32 MiB + 1 byte must be rejected!
        val overLimit = limits.maxPayloadBytes + 1L
        val sink = DigestOnlyOutputStream(MessageDigest.getInstance("SHA-256"))
        try {
            BackupContainer.encrypt(
                plaintext = DeterministicPatternInputStream(overLimit, null),
                plaintextLength = overLimit,
                output = sink,
                password = password,
                limits = limits,
            )
            fail("Expected BackupException(LIMIT_EXCEEDED) for 32 MiB + 1 byte")
        } catch (e: BackupException) {
            assertEquals(BackupErrorCode.LIMIT_EXCEEDED, e.code)
        }
    }

    @Test
    fun t10CleanInstallRestoreAndNonDestructiveFailures() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceDbName = "sakuta-t10-src.db"
        val cleanDbName = "sakuta-t10-clean.db"
        context.deleteDatabase(sourceDbName)
        context.deleteDatabase(cleanDbName)

        val backupFile = File.createTempFile("sakuta-t10-snapshot-", ".sktb")
        val password = "strong-passphrase-2026".toCharArray()

        val srcDb = Room.databaseBuilder(context, SakutaDatabase::class.java, sourceDbName)
            .allowMainThreadQueries()
            .build()
        try {
            srcDb.probeEntryDao().insert(ProbeEntryEntity(amountMinor = 1700L, createdAtEpochMs = 1000L))
            srcDb.probeEntryDao().insert(ProbeEntryEntity(amountMinor = 125050L, createdAtEpochMs = 2000L))
            S1ProbeSnapshotBackup.exportToFile(srcDb, backupFile, password)
        } finally {
            srcDb.close()
        }

        // 1. Clean install reads exported backup cleanly.
        val cleanDb = Room.databaseBuilder(context, SakutaDatabase::class.java, cleanDbName)
            .allowMainThreadQueries()
            .build()
        try {
            val restoredCount = S1ProbeSnapshotBackup.restoreFromFile(cleanDb, backupFile, password)
            assertEquals(2, restoredCount)
            val rows = cleanDb.probeEntryDao().getAll()
            assertEquals(listOf(125050L, 1700L), rows.map { it.amountMinor })

            // Keep an existing sentinel state to verify EVERY failure mode leaves DB untouched.
            val expectedBeforeFailure = rows

            // 2. Wrong password -> fails, DB unchanged.
            assertRestoreFails(BackupErrorCode.WRONG_PASSWORD_OR_CORRUPTED) {
                S1ProbeSnapshotBackup.restoreFromFile(cleanDb, backupFile, "wrong-password".toCharArray())
            }
            assertEquals(expectedBeforeFailure, cleanDb.probeEntryDao().getAll())

            // 3. "{}" non-container file -> fails, DB unchanged.
            val emptyJsonFile = File.createTempFile("sakuta-t10-empty-", ".sktb").apply {
                writeText("{}")
            }
            try {
                assertRestoreFails(BackupErrorCode.INVALID_FORMAT) {
                    S1ProbeSnapshotBackup.restoreFromFile(cleanDb, emptyJsonFile, password)
                }
                assertEquals(expectedBeforeFailure, cleanDb.probeEntryDao().getAll())
            } finally {
                emptyJsonFile.delete()
            }

            // 4. Corrupted ciphertext byte -> fails, DB unchanged.
            val corruptedFile = File.createTempFile("sakuta-t10-corrupt-", ".sktb").apply {
                val bytes = backupFile.readBytes()
                bytes[bytes.lastIndex] = (bytes[bytes.lastIndex].toInt() xor 0xFF).toByte()
                writeBytes(bytes)
            }
            try {
                assertRestoreFails(BackupErrorCode.WRONG_PASSWORD_OR_CORRUPTED) {
                    S1ProbeSnapshotBackup.restoreFromFile(cleanDb, corruptedFile, password)
                }
                assertEquals(expectedBeforeFailure, cleanDb.probeEntryDao().getAll())
            } finally {
                corruptedFile.delete()
            }

            // 5. Foreign container version (99) -> fails, DB unchanged.
            val foreignVerFile = File.createTempFile("sakuta-t10-ver99-", ".sktb").apply {
                val bytes = backupFile.readBytes()
                val bb = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
                bb.putShort(4, 99.toShort())
                writeBytes(bytes)
            }
            try {
                assertRestoreFails(BackupErrorCode.UNSUPPORTED_VERSION) {
                    S1ProbeSnapshotBackup.restoreFromFile(cleanDb, foreignVerFile, password)
                }
                assertEquals(expectedBeforeFailure, cleanDb.probeEntryDao().getAll())
            } finally {
                foreignVerFile.delete()
            }

            // 6. Insufficient free space -> fails, DB unchanged.
            assertRestoreFails(BackupErrorCode.INSUFFICIENT_SPACE) {
                S1ProbeSnapshotBackup.restoreFromFile(
                    db = cleanDb,
                    sourceFile = backupFile,
                    password = password,
                    freeSpaceProvider = FreeSpaceProvider { 100L },
                )
            }
            assertEquals(expectedBeforeFailure, cleanDb.probeEntryDao().getAll())

            // 7. P0.3: Strict JSON inside valid encrypted container rejects float version, float amount,
            //    Long overflow, id=0, duplicate id, and trailing garbage — DB stays untouched!
            val maliciousPayloads = listOf(
                """{"snapshotVersion":1.5,"currency":"KGS","entries":[]}""",
                """{"snapshotVersion":1,"currency":"KGS","entries":[{"id":7,"amountMinor":1700.9,"createdAtEpochMs":1000}]}""",
                """{"snapshotVersion":1,"currency":"KGS","entries":[{"id":7,"amountMinor":9223372036854775808,"createdAtEpochMs":1000}]}""",
                """{"snapshotVersion":1,"currency":"KGS","entries":[{"id":0,"amountMinor":1700,"createdAtEpochMs":1000}]}""",
                """{"snapshotVersion":1,"currency":"KGS","entries":[{"id":7,"amountMinor":1700,"createdAtEpochMs":1000},{"id":7,"amountMinor":1800,"createdAtEpochMs":2000}]}""",
                """{"snapshotVersion":1,"currency":"KGS","entries":[]} trailing""",
            )
            for (badJson in maliciousPayloads) {
                val encBad = File.createTempFile("sakuta-t10-badjson-", ".sktb")
                try {
                    val bytes = badJson.toByteArray()
                    encBad.outputStream().buffered().use { out ->
                        BackupContainer.encrypt(bytes.inputStream(), bytes.size.toLong(), out, password)
                    }
                    assertRestoreFails(BackupErrorCode.INVALID_FORMAT) {
                        S1ProbeSnapshotBackup.restoreFromFile(cleanDb, encBad, password)
                    }
                    assertEquals(expectedBeforeFailure, cleanDb.probeEntryDao().getAll())
                } finally {
                    encBad.delete()
                }
            }

            // 8. P1.6: Failed export does NOT truncate/destroy an existing backup file.
            val originalBackupBytes = backupFile.readBytes()
            assertRestoreFails(BackupErrorCode.EMPTY_PASSWORD) {
                S1ProbeSnapshotBackup.exportToFile(cleanDb, backupFile, CharArray(0))
            }
            assertTrue(originalBackupBytes.contentEquals(backupFile.readBytes()))

            // 9. Symmetric BackupLimits validation rejects chunkSize < 4 KiB at encrypt time.
            assertRestoreFails(BackupErrorCode.INVALID_FORMAT) {
                S1ProbeSnapshotBackup.exportToFile(
                    cleanDb,
                    backupFile,
                    password,
                    limits = BackupLimits(chunkSizeBytes = 2048),
                )
            }
            assertTrue(originalBackupBytes.contentEquals(backupFile.readBytes()))
        } finally {
            cleanDb.close()
            backupFile.delete()
            context.deleteDatabase(sourceDbName)
            context.deleteDatabase(cleanDbName)
        }
    }

    private suspend fun assertRestoreFails(expectedCode: BackupErrorCode, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected BackupException($expectedCode)")
        } catch (e: BackupException) {
            assertEquals(expectedCode, e.code)
        }
    }

    private class DeterministicPatternInputStream(
        private var remaining: Long,
        private val digest: MessageDigest?,
    ) : InputStream() {
        private var counter = 0

        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = (counter++ * 31 + 7) and 0xFF
            remaining -= 1L
            digest?.update(b.toByte())
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val toWrite = minOf(remaining, len.toLong()).toInt()
            for (i in 0 until toWrite) {
                b[off + i] = ((counter++ * 31 + 7) and 0xFF).toByte()
            }
            remaining -= toWrite.toLong()
            digest?.update(b, off, toWrite)
            return toWrite
        }
    }

    private class DigestOnlyOutputStream(private val digest: MessageDigest) : OutputStream() {
        override fun write(b: Int) {
            digest.update(b.toByte())
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            digest.update(b, off, len)
        }
    }
}
