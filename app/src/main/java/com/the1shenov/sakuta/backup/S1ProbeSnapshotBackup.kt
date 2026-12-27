package com.the1shenov.sakuta.backup

import androidx.room.withTransaction
import com.the1shenov.sakuta.data.ProbeEntryEntity
import com.the1shenov.sakuta.data.SakutaDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * S1 logical snapshot export/restore helper for testing T10 end-to-end against Room:
 * - Exports logical rows (never copies open .db separately from WAL) via a sibling temp file
 *   and atomic replace so an existing backup file is never truncated on error.
 * - Uses a strict integer-only JSON parser (no org.json Double/truncation coercion!) verifying
 *   exact Long range, positive unique IDs, no trailing garbage, and schema version BEFORE
 *   opening a write transaction. Any failure leaves the existing database untouched.
 */
object S1ProbeSnapshotBackup {
    const val SNAPSHOT_SCHEMA_VERSION = 1

    suspend fun exportToFile(
        db: SakutaDatabase,
        destinationFile: File,
        password: CharArray,
        limits: BackupLimits = BackupLimits(),
    ): Long {
        if (password.isEmpty()) {
            throw BackupException(BackupErrorCode.EMPTY_PASSWORD, "Пароль не может быть пустым")
        }
        limits.validateForEncrypt()

        val entries = db.probeEntryDao().getAll()
        val root = JSONObject().apply {
            put("snapshotVersion", SNAPSHOT_SCHEMA_VERSION)
            put("currency", "KGS")
            val arr = JSONArray()
            for (e in entries) {
                arr.put(
                    JSONObject().apply {
                        put("id", e.id)
                        put("amountMinor", e.amountMinor)
                        put("createdAtEpochMs", e.createdAtEpochMs)
                    },
                )
            }
            put("entries", arr)
        }
        val payload = root.toString().toByteArray(StandardCharsets.UTF_8)

        val parentDir = destinationFile.parentFile ?: File(".")
        val tempFile = File.createTempFile("sakuta-export-", ".tmp", parentDir)
        try {
            tempFile.outputStream().buffered().use { out ->
                BackupContainer.encrypt(
                    plaintext = ByteArrayInputStream(payload),
                    plaintextLength = payload.size.toLong(),
                    output = out,
                    password = password,
                    limits = limits,
                )
            }
            try {
                Files.move(
                    tempFile.toPath(),
                    destinationFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                Files.move(
                    tempFile.toPath(),
                    destinationFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            return payload.size.toLong()
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }
    }

    suspend fun restoreFromFile(
        db: SakutaDatabase,
        sourceFile: File,
        password: CharArray,
        limits: BackupLimits = BackupLimits(),
        targetDirectoryForSpaceCheck: File? = sourceFile.parentFile,
        freeSpaceProvider: FreeSpaceProvider = FreeSpaceProvider { dir -> dir.usableSpace },
    ): Int {
        val plainOut = ByteArrayOutputStream()
        sourceFile.inputStream().buffered().use { input ->
            BackupContainer.decrypt(
                input = input,
                output = plainOut,
                password = password,
                limits = limits,
                targetDirectoryForSpaceCheck = targetDirectoryForSpaceCheck,
                freeSpaceProvider = freeSpaceProvider,
            )
        }

        val parsedEntries = parseAndValidateSnapshotStrict(plainOut.toByteArray())

        // Replace atomically in a single Room transaction only after all checks pass.
        db.withTransaction {
            val dao = db.probeEntryDao()
            dao.deleteAll()
            dao.insertAll(parsedEntries)
        }
        return parsedEntries.size
    }

    internal fun parseAndValidateSnapshotStrict(bytes: ByteArray): List<ProbeEntryEntity> {
        val text = String(bytes, StandardCharsets.UTF_8)
        val parser = StrictJsonParser(text)
        val rootObj = parser.parseRootObject()

        val versionRaw = rootObj["snapshotVersion"]
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует snapshotVersion")
        val version = (versionRaw as? StrictJsonValue.Int64)?.value
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "snapshotVersion должен быть целым числом")
        if (version != SNAPSHOT_SCHEMA_VERSION.toLong()) {
            throw BackupException(
                BackupErrorCode.UNSUPPORTED_VERSION,
                "Неподдерживаемая версия снимка: $version",
            )
        }

        val currency = (rootObj["currency"] as? StrictJsonValue.Str)?.value
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует валюта снимка")
        if (currency != "KGS") {
            throw BackupException(BackupErrorCode.INVALID_FORMAT, "Неподдерживаемая валюта снимка: $currency")
        }

        val entriesArr = (rootObj["entries"] as? StrictJsonValue.Arr)?.items
            ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Отсутствует массив entries")

        val seenIds = HashSet<Long>(entriesArr.size)
        val result = ArrayList<ProbeEntryEntity>(entriesArr.size)
        for ((index, item) in entriesArr.withIndex()) {
            val obj = (item as? StrictJsonValue.Obj)?.fields
                ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Некорректная запись #$index в снимке")
            val id = (obj["id"] as? StrictJsonValue.Int64)?.value
                ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Некорректный id в записи #$index")
            if (id <= 0L) {
                throw BackupException(BackupErrorCode.INVALID_FORMAT, "id записи #$index должен быть > 0")
            }
            if (!seenIds.add(id)) {
                throw BackupException(BackupErrorCode.INVALID_FORMAT, "Дублирующийся id=$id в снимке")
            }
            val amountMinor = (obj["amountMinor"] as? StrictJsonValue.Int64)?.value
                ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Некорректный amountMinor в записи #$index")
            if (amountMinor <= 0L) {
                throw BackupException(BackupErrorCode.INVALID_FORMAT, "amountMinor записи #$index должен быть > 0")
            }
            val createdAt = (obj["createdAtEpochMs"] as? StrictJsonValue.Int64)?.value
                ?: throw BackupException(BackupErrorCode.INVALID_FORMAT, "Некорректный createdAtEpochMs в записи #$index")
            result.add(
                ProbeEntryEntity(
                    id = id,
                    amountMinor = amountMinor,
                    createdAtEpochMs = createdAt,
                ),
            )
        }
        return result
    }

    private sealed interface StrictJsonValue {
        data class Str(val value: String) : StrictJsonValue
        data class Int64(val value: Long) : StrictJsonValue
        data class Bool(val value: Boolean) : StrictJsonValue
        data object Null : StrictJsonValue
        data class Arr(val items: List<StrictJsonValue>) : StrictJsonValue
        data class Obj(val fields: Map<String, StrictJsonValue>) : StrictJsonValue
    }

    /**
     * Minimal strict JSON parser that:
     * - rejects fractional/scientific numbers where Int64 is required (never coerces 1700.9 -> 1700),
     * - rejects Long overflow (never clamps 9223372036854775808 -> Long.MAX_VALUE),
     * - rejects duplicate keys and any trailing tokens after the root object.
     */
    private class StrictJsonParser(private val s: String) {
        private var pos = 0

        fun parseRootObject(): Map<String, StrictJsonValue> {
            skipWs()
            val obj = parseObject()
            skipWs()
            if (pos != s.length) {
                throw BackupException(BackupErrorCode.INVALID_FORMAT, "Лишние символы после конца JSON снимка")
            }
            return obj.fields
        }

        private fun parseValue(): StrictJsonValue {
            skipWs()
            if (pos >= s.length) fail("Неожиданный конец JSON")
            return when (s[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> StrictJsonValue.Str(parseString())
                '-', in '0'..'9' -> parseStrictInt64()
                't' -> { expectLiteral("true"); StrictJsonValue.Bool(true) }
                'f' -> { expectLiteral("false"); StrictJsonValue.Bool(false) }
                'n' -> { expectLiteral("null"); StrictJsonValue.Null }
                else -> fail("Неожиданный символ '${s[pos]}' в позиции $pos")
            }
        }

        private fun parseObject(): StrictJsonValue.Obj {
            expect('{')
            skipWs()
            val map = LinkedHashMap<String, StrictJsonValue>()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return StrictJsonValue.Obj(map)
            }
            while (true) {
                skipWs()
                val key = parseString()
                skipWs()
                expect(':')
                val value = parseValue()
                if (map.put(key, value) != null) {
                    fail("Дублирующийся ключ JSON: $key")
                }
                skipWs()
                if (pos >= s.length) fail("Незакрытый JSON объект")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> { pos++; return StrictJsonValue.Obj(map) }
                    else -> fail("Ожидалась ',' или '}' в позиции $pos")
                }
            }
        }

        private fun parseArray(): StrictJsonValue.Arr {
            expect('[')
            skipWs()
            val list = ArrayList<StrictJsonValue>()
            if (pos < s.length && s[pos] == ']') {
                pos++
                return StrictJsonValue.Arr(list)
            }
            while (true) {
                list.add(parseValue())
                skipWs()
                if (pos >= s.length) fail("Незакрытый JSON массив")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> { pos++; return StrictJsonValue.Arr(list) }
                    else -> fail("Ожидалась ',' или ']' в позиции $pos")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < s.length) {
                val ch = s[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= s.length) fail("Незавершённая escape-последовательность")
                        when (val esc = s[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) fail("Некорректный \\u escape")
                                val hex = s.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: fail("Некорректный \\u$hex")
                                sb.append(code.toChar())
                                pos += 4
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

        private fun parseStrictInt64(): StrictJsonValue.Int64 {
            val start = pos
            if (s[pos] == '-') pos++
            if (pos >= s.length || s[pos] !in '0'..'9') fail("Некорректное число в JSON")
            if (s[pos] == '0') {
                pos++
                if (pos < s.length && s[pos] in '0'..'9') fail("Ведущие нули в числе JSON запрещены")
            } else {
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos < s.length && (s[pos] == '.' || s[pos] == 'e' || s[pos] == 'E')) {
                fail("Дробные и экспоненциальные числа в снимке запрещены")
            }
            val token = s.substring(start, pos)
            val parsed = token.toLongOrNull()
                ?: fail("Переполнение целого числа Long в JSON: $token")
            return StrictJsonValue.Int64(parsed)
        }

        private fun expect(c: Char) {
            if (pos >= s.length || s[pos] != c) fail("Ожидался символ '$c' в позиции $pos")
            pos++
        }

        private fun expectLiteral(lit: String) {
            if (!s.startsWith(lit, pos)) fail("Ожидалось '$lit' в позиции $pos")
            pos += lit.length
        }

        private fun skipWs() {
            while (pos < s.length && (s[pos] == ' ' || s[pos] == '\t' || s[pos] == '\n' || s[pos] == '\r')) {
                pos++
            }
        }

        private fun fail(msg: String): Nothing {
            throw BackupException(BackupErrorCode.INVALID_FORMAT, msg)
        }
    }
}
