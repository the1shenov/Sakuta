package com.the1shenov.sakuta.importing

import org.xml.sax.Attributes
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import org.xml.sax.helpers.XMLFilterImpl
import java.io.ByteArrayInputStream
import javax.xml.parsers.SAXParserFactory

/** Accept only UTF-8. Reject declarations even on Android SAX engines without Xerces feature flags. */
internal fun parseSheetXml(bytes: ByteArray, cancelled: () -> Boolean, handler: DefaultHandler) {
    for (i in bytes.indices) {
        if (i % 16384 == 0 && cancelled()) throw ImportCancelledException()
        if (bytes[i] == 0.toByte() || (bytes[i] == '<'.code.toByte() &&
                bytes.getOrNull(i + 1) == '!'.code.toByte() &&
                bytes.getOrNull(i + 2) !in listOf('-'.code.toByte(), '['.code.toByte()))) {
            throw ImportFailureException(null, null, "DTD, сущности и кодировки кроме UTF-8 запрещены")
        }
    }
    val factory = SAXParserFactory.newInstance().apply {
        isNamespaceAware = true
        isValidating = false
        for ((key, value) in listOf(
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
            "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
        )) {
            try {
                setFeature(key, value)
            } catch (_: Exception) {
                // Preflight rejects declarations across the entire input, not just the prolog.
            }
        }
    }
    val reader = factory.newSAXParser().xmlReader
    reader.entityResolver = EntityResolver { _, _ ->
        throw ImportFailureException(null, null, "Внешние сущности запрещены")
    }
    reader.contentHandler = object : XMLFilterImpl() {
        private var depth = 0
        override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
            if (cancelled()) throw ImportCancelledException()
            if (++depth > 64 || attrs.length > 128 || (0 until attrs.length).any { attrs.getValue(it).length > 4096 }) {
                throw ImportFailureException(null, null, "Превышен лимит вложенности или атрибутов XML")
            }
            super.startElement(uri, localName, qName, attrs)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            depth--
            super.endElement(uri, localName, qName)
        }
    }.apply { contentHandler = handler }
    reader.parse(InputSource(ByteArrayInputStream(bytes)).apply { encoding = "UTF-8" })
}

internal class SheetBudget(private val limits: ImportLimits) {
    private var totalCells = 0
    private var totalText = 0
    fun count(sheet: String, row: Int, value: CellValue) {
        totalText += when (value) {
            is CellValue.Text -> value.value.length
            is CellValue.NumberValue -> value.plainText.length
            else -> 0
        }
        if (++totalCells > limits.maxTotalCells || totalText > limits.maxTotalTextLength) {
            throw ImportFailureException(sheet, row, "Превышен общий лимит ячеек или текста книги")
        }
    }
}
