package com.the1shenov.sakuta.importing

import java.io.ByteArrayOutputStream
import java.io.InputStream

object FormatDetector {
    private val OLE2_MAGIC = byteArrayOf(
        0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
        0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte(),
    )
    private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

    fun detect(bytes: ByteArray): SpreadsheetFormat {
        if (bytes.size >= OLE2_MAGIC.size && startsWith(bytes, OLE2_MAGIC)) {
            return SpreadsheetFormat.XLS_BIFF8
        }
        if (bytes.size >= ZIP_MAGIC.size && startsWith(bytes, ZIP_MAGIC)) {
            return SpreadsheetFormat.XLSX
        }
        throw ImportFailureException(
            sheetName = null,
            rowNumber1Based = null,
            reason = "Неподдерживаемый или повреждённый формат файла (ожидается XLS BIFF8 или XLSX)",
        )
    }

    fun readBounded(
        input: InputStream,
        maxBytes: Long,
        isCancelled: () -> Boolean = { false },
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            if (isCancelled()) throw ImportCancelledException()
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw ImportFailureException(
                    sheetName = null,
                    rowNumber1Based = null,
                    reason = "Размер файла превышает лимит ($maxBytes байт)",
                )
            }
            out.write(buf, 0, n)
        }
        if (total == 0L) {
            throw ImportFailureException(null, null, "Пустой файл")
        }
        return out.toByteArray()
    }

    private fun startsWith(data: ByteArray, prefix: ByteArray): Boolean {
        for (i in prefix.indices) {
            if (data[i] != prefix[i]) return false
        }
        return true
    }
}
