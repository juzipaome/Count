package dev.count.ledger.spreadsheet

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

object CsvReader {
    fun read(file: File): List<List<String>> = readSheet(file).rows

    fun readSheet(file: File): ParsedXlsxSheet {
        if (!file.exists()) throw SpreadsheetFormatException("找不到 CSV 文件")
        if (file.length() > SpreadsheetLimits.MAX_FILE_BYTES) {
            throw SpreadsheetFormatException("CSV 文件大小超过上限（最大 ${SpreadsheetLimits.MAX_FILE_BYTES / (1024 * 1024)} MiB）")
        }
        val bytes = file.readBytes()
        val text = decodeText(bytes)
        val parsed = parseTextWithLines(text)
        return ParsedXlsxSheet(name = "CSV", rows = parsed.rows, rowNumbers = parsed.rowNumbers)
    }

    internal fun decodeText(bytes: ByteArray): String {
        val (charset, offset) = detectEncoding(bytes)
        val raw = if (charset != null) {
            tryStrictDecode(bytes, offset, bytes.size - offset, charset)
                ?: throw SpreadsheetFormatException("CSV 文件编码损坏或包含无法识别的字节序列，请另存为 UTF-8 或 GBK 后重试")
        } else {
            tryStrictDecode(bytes, 0, bytes.size, StandardCharsets.UTF_8)
                ?: tryStrictDecode(bytes, 0, bytes.size, Charset.forName("GB18030"))
                ?: throw SpreadsheetFormatException("CSV 文件编码损坏或包含无法识别的字节序列，请另存为 UTF-8 或 GBK 后重试")
        }
        return raw.removePrefix("\uFEFF")
    }

    private fun detectEncoding(bytes: ByteArray): Pair<Charset?, Int> {
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return StandardCharsets.UTF_8 to 3
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return StandardCharsets.UTF_16LE to 2
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return StandardCharsets.UTF_16BE to 2
        }
        return null to 0
    }

    private fun tryStrictDecode(bytes: ByteArray, offset: Int, length: Int, charset: Charset): String? {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes, offset, length)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    private data class CsvParseResult(
        val rows: List<List<String>>,
        val rowNumbers: List<Int>,
    )

    internal fun parseText(text: String): List<List<String>> = parseTextWithLines(text).rows

    private fun parseTextWithLines(text: String): CsvParseResult {
        val rows = ArrayList<List<String>>()
        val rowNumbers = ArrayList<Int>()
        var currentRow = ArrayList<String>()
        val field = StringBuilder()
        var inQuotes = false
        var justClosedQuote = false
        var atFieldStart = true
        var lineNumber = 1
        var recordStartLine = 1
        var overflowColHasData = false
        var totalExtractedChars = 0L
        var i = 0
        val n = text.length

        fun appendFieldChar(ch: Char) {
            totalExtractedChars++
            if (totalExtractedChars > SpreadsheetLimits.MAX_TOTAL_EXTRACTED_CHARS) {
                throw SpreadsheetFormatException("CSV 解析后累计文本量超过上限，请精简或拆分文件后导入")
            }
            if (field.length >= SpreadsheetLimits.MAX_CELL_CHARS) {
                throw SpreadsheetFormatException("CSV 第 $recordStartLine 行单元格长度超过上限（最多 ${SpreadsheetLimits.MAX_CELL_CHARS} 字符）")
            }
            field.append(ch)
        }

        fun flushField() {
            if (currentRow.size < SpreadsheetLimits.MAX_COLUMNS) {
                currentRow.add(field.toString())
            } else if (field.any { !it.isWhitespace() }) {
                overflowColHasData = true
            }
            field.clear()
            atFieldStart = true
            justClosedQuote = false
        }

        fun flushRow() {
            flushField()
            if (overflowColHasData) {
                throw SpreadsheetFormatException("CSV 第 $recordStartLine 行列数超过上限（最多 ${SpreadsheetLimits.MAX_COLUMNS} 列）")
            }
            if (currentRow.any { it.isNotBlank() }) {
                if (rows.size >= SpreadsheetLimits.MAX_ROWS) {
                    throw SpreadsheetFormatException("表格行数超过上限（最多 ${SpreadsheetLimits.MAX_ROWS} 行），请拆分后分批导入")
                }
                rows.add(currentRow)
                rowNumbers.add(recordStartLine)
            }
            currentRow = ArrayList()
            atFieldStart = true
            justClosedQuote = false
            overflowColHasData = false
            recordStartLine = lineNumber
        }

        while (i < n) {
            val ch = text[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < n && text[i + 1] == '"') {
                        appendFieldChar('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                        justClosedQuote = true
                        i++
                        continue
                    }
                } else {
                    if (ch == '\r') {
                        if (i + 1 < n && text[i + 1] == '\n') {
                            appendFieldChar('\r')
                            appendFieldChar('\n')
                            lineNumber++
                            i += 2
                            continue
                        }
                        lineNumber++
                    } else if (ch == '\n') {
                        lineNumber++
                    }
                    appendFieldChar(ch)
                    i++
                    continue
                }
            }

            if (justClosedQuote && ch != ',' && ch != '\r' && ch != '\n') {
                if (ch.isWhitespace()) {
                    i++
                    continue
                }
                throw SpreadsheetFormatException("CSV 第 $recordStartLine 行引号闭合后存在非法字符，请检查文件格式")
            }

            when (ch) {
                '"' -> {
                    if (atFieldStart) {
                        inQuotes = true
                        atFieldStart = false
                        justClosedQuote = false
                    } else {
                        throw SpreadsheetFormatException("CSV 第 $recordStartLine 行未加引号字段中存在非法双引号，请检查文件格式")
                    }
                }
                ',' -> flushField()
                '\r' -> {
                    if (i + 1 < n && text[i + 1] == '\n') i++
                    lineNumber++
                    flushRow()
                }
                '\n' -> {
                    lineNumber++
                    flushRow()
                }
                else -> {
                    appendFieldChar(ch)
                    atFieldStart = false
                }
            }
            i++
        }

        if (inQuotes) {
            throw SpreadsheetFormatException("CSV 第 $recordStartLine 行存在未闭合的双引号，请检查文件格式")
        }

        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            flushRow()
        }
        return CsvParseResult(rows = rows, rowNumbers = rowNumbers)
    }
}
