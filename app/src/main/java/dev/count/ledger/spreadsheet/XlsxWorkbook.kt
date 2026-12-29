package dev.count.ledger.spreadsheet

import java.io.BufferedWriter
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.StringReader
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.charset.StandardCharsets
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParser
import javax.xml.parsers.SAXParserFactory
import kotlin.math.abs
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXNotRecognizedException
import org.xml.sax.SAXNotSupportedException
import org.xml.sax.ext.LexicalHandler
import org.xml.sax.helpers.DefaultHandler

sealed interface XlsxCell {
    data class Text(val value: String) : XlsxCell
    data class NumberLiteral(val decimalText: String) : XlsxCell
    data object Blank : XlsxCell
}

data class XlsxSheet(
    val name: String,
    val rows: List<List<XlsxCell>>,
    val columnWidths: List<Double> = emptyList(),
)

data class ParsedXlsxSheet(
    val name: String,
    val rows: List<List<String>>,
    val rowNumbers: List<Int> = emptyList(),
)

object XlsxWriter {
    private val decimalPattern = Regex("""^-?(?:0|[1-9]\d*)(?:\.\d+)?$""")
    private val forbiddenSheetChars = Regex("""[:\\/?*\[\]]""")

    fun write(sheets: List<XlsxSheet>, output: OutputStream) {
        require(sheets.isNotEmpty()) { "至少需要一个工作表" }
        val sanitizedNames = sanitizeSheetNames(sheets.map { it.name })
        ZipOutputStream(output).use { zip ->
            writeUtf8Entry(zip, "[Content_Types].xml", buildContentTypesXml(sheets.size))
            writeUtf8Entry(zip, "_rels/.rels", ROOT_RELS_XML)
            writeUtf8Entry(zip, "xl/workbook.xml", buildWorkbookXml(sanitizedNames))
            writeUtf8Entry(zip, "xl/_rels/workbook.xml.rels", buildWorkbookRelsXml(sheets.size))
            writeUtf8Entry(zip, "xl/styles.xml", STYLES_XML)
            sheets.forEachIndexed { index, sheet ->
                writeWorksheetEntry(zip, "xl/worksheets/sheet${index + 1}.xml", sheet)
            }
        }
    }

    private fun writeUtf8Entry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(StandardCharsets.UTF_8))
        zip.closeEntry()
    }

    private fun writeWorksheetEntry(zip: ZipOutputStream, name: String, sheet: XlsxSheet) {
        zip.putNextEntry(ZipEntry(name))
        val writer = BufferedWriter(OutputStreamWriter(zip, StandardCharsets.UTF_8), 8192)
        writeWorksheetXml(sheet, writer)
        writer.flush()
        zip.closeEntry()
    }

    private fun sanitizeSheetNames(names: List<String>): List<String> {
        val used = HashSet<String>()
        return names.mapIndexed { index, raw ->
            val base = forbiddenSheetChars.replace(raw.trim(), "_")
                .trim('\'')
                .ifEmpty { "Sheet${index + 1}" }
                .take(31)
            var candidate = base
            var suffix = 2
            while (!used.add(candidate.lowercase(Locale.ROOT))) {
                val tail = "_$suffix"
                candidate = base.take((31 - tail.length).coerceAtLeast(1)) + tail
                suffix++
            }
            candidate
        }
    }

    private fun buildContentTypesXml(sheetCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
        append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
        append("""<Default Extension="xml" ContentType="application/xml"/>""")
        append("""<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""")
        append("""<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""")
        for (i in 1..sheetCount) {
            append("""<Override PartName="/xl/worksheets/sheet$i.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")
        }
        append("""</Types>""")
    }

    private fun buildWorkbookXml(sheetNames: List<String>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">""")
        append("""<sheets>""")
        sheetNames.forEachIndexed { index, name ->
            val id = index + 1
            append("""<sheet name="${escapeXmlAttr(name)}" sheetId="$id" r:id="rId$id"/>""")
        }
        append("""</sheets></workbook>""")
    }

    private fun buildWorkbookRelsXml(sheetCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        for (i in 1..sheetCount) {
            append("""<Relationship Id="rId$i" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet$i.xml"/>""")
        }
        val styleId = sheetCount + 1
        append("""<Relationship Id="rId$styleId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
        append("""</Relationships>""")
    }

    private fun writeWorksheetXml(sheet: XlsxSheet, out: Appendable) {
        out.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        out.append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
        if (sheet.rows.isNotEmpty()) {
            out.append("""<sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>""")
        }
        if (sheet.columnWidths.isNotEmpty()) {
            out.append("<cols>")
            sheet.columnWidths.forEachIndexed { index, width ->
                val col = index + 1
                val safeWidth = String.format(Locale.US, "%.1f", width.coerceIn(6.0, 80.0))
                out.append("""<col min="$col" max="$col" width="$safeWidth" customWidth="1"/>""")
            }
            out.append("</cols>")
        }
        out.append("<sheetData>")
        sheet.rows.forEachIndexed { rowIdx, row ->
            val excelRow = rowIdx + 1
            val isHeader = rowIdx == 0
            out.append("""<row r="$excelRow">""")
            row.forEachIndexed { colIdx, cell ->
                val ref = "${columnLetters(colIdx)}$excelRow"
                when (cell) {
                    XlsxCell.Blank -> Unit
                    is XlsxCell.Text -> {
                        val styleAttr = if (isHeader) """ s="1"""" else ""
                        out.append("""<c r="$ref" t="inlineStr"$styleAttr><is><t xml:space="preserve">""")
                        out.append(escapeXmlText(cell.value))
                        out.append("</t></is></c>")
                    }
                    is XlsxCell.NumberLiteral -> {
                        val trimmed = cell.decimalText.trim()
                        require(decimalPattern.matches(trimmed)) { "无效数值格式: ${cell.decimalText}" }
                        val styleAttr = if (isHeader) """ s="1"""" else """ s="2""""
                        out.append("""<c r="$ref"$styleAttr><v>$trimmed</v></c>""")
                    }
                }
            }
            out.append("</row>")
        }
        out.append("</sheetData></worksheet>")
    }

    internal fun columnLetters(zeroBasedCol: Int): String {
        var n = zeroBasedCol + 1
        val sb = StringBuilder()
        while (n > 0) {
            val rem = (n - 1) % 26
            sb.append(('A'.code + rem).toChar())
            n = (n - 1) / 26
        }
        return sb.reverse().toString()
    }

    private fun escapeXmlText(raw: String): String = buildString(raw.length) {
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            val charCount = Character.charCount(cp)
            when (cp) {
                '&'.code -> append("&amp;")
                '<'.code -> append("&lt;")
                '>'.code -> append("&gt;")
                else -> if (isValidXmlCodePoint(cp)) appendCodePoint(cp)
            }
            i += charCount
        }
    }

    private fun escapeXmlAttr(raw: String): String = buildString(raw.length) {
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            val charCount = Character.charCount(cp)
            when (cp) {
                '&'.code -> append("&amp;")
                '<'.code -> append("&lt;")
                '>'.code -> append("&gt;")
                '"'.code -> append("&quot;")
                '\''.code -> append("&apos;")
                else -> if (isValidXmlCodePoint(cp)) appendCodePoint(cp)
            }
            i += charCount
        }
    }

    private fun isValidXmlCodePoint(cp: Int): Boolean =
        cp == 0x09 || cp == 0x0A || cp == 0x0D ||
            (cp in 0x20..0xD7FF) ||
            (cp in 0xE000..0xFFFD) ||
            (cp in 0x10000..0x10FFFF)

    private const val ROOT_RELS_XML =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
            """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>""" +
            """</Relationships>"""

    // Style 0 = normal, Style 1 = bold header + #F2F2F2 fill, Style 2 = 0.00 number format.
    private const val STYLES_XML =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""" +
            """<fonts count="2"><font><sz val="11"/><name val="SansSerif"/></font><font><b/><sz val="11"/><name val="SansSerif"/></font></fonts>""" +
            """<fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FFF2F2F2"/></patternFill></fill></fills>""" +
            """<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>""" +
            """<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>""" +
            """<cellXfs count="3">""" +
            """<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>""" +
            """<xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/>""" +
            """<xf numFmtId="2" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>""" +
            """</cellXfs>""" +
            """</styleSheet>"""
}

internal object NonRmbCurrencyDetector {
    private val dollarSymbolRegex = Regex(
        """(?<![A-Za-z])(?:US|HK|NT|NZ|AU|CA|SG|MX|Mex|AR|Arg|CL|CO|Col|RD|TT|JM|BB|BS|BZ|FJ|GY|LR|NA|SB|SR|ZW|A|B|C|R|S|Z)?\$""",
        RegexOption.IGNORE_CASE,
    )
    private val chineseCurrencyRegex = Regex(
        """美元|美金|欧元|英镑|港币|港元|日元|日圆|新台币|台币|韩元|澳元|加元|新币|瑞郎|澳门币|澳门元|比索|雷亚尔|卢布|卢比|泰铢|林吉特|克朗|法郎|里拉|越南盾|迪拉姆|里亚尔|兹罗提|福林|兰特|谢克尔|第纳尔""",
    )
    private val threeLetterTokenRegex = Regex("""(?<![A-Za-z])([A-Za-z]{3})(?![A-Za-z])""")

    private fun findNonRmbUnicodeCurrencySymbol(text: String): String? {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val count = Character.charCount(cp)
            if (cp != '¥'.code && cp != '￥'.code &&
                (Character.getType(cp) == Character.CURRENCY_SYMBOL.toInt() || cp == 'ƒ'.code)
            ) {
                return String(Character.toChars(cp))
            }
            i += count
        }
        return null
    }
    private val excludedCodes = setOf("CNY", "RMB", "CNH", "XXX", "XTS", "XBA", "XBB", "XBC", "XBD", "XSU", "XUA")
    private val caseSensitiveWordIsoCodes = setOf(
        "ALL", "ANG", "BAD", "BOB", "CHE", "CUP", "DEM", "EEK", "ESP",
        "GEL", "MAD", "MOP", "PEN", "SIT", "SKK", "SOS", "STD", "TOP", "TRY", "USS",
    )
    private val staticIso4217NonRmbCodes = setOf(
        "AED", "AFN", "ALL", "AMD", "ANG", "AOA", "ARS", "AUD", "AWG", "AZN",
        "BAM", "BBD", "BDT", "BGN", "BHD", "BIF", "BMD", "BND", "BOB", "BOV",
        "BRL", "BSD", "BTN", "BWP", "BYN", "BYR", "BZD", "CAD", "CDF", "CHE",
        "CHF", "CHW", "CLF", "CLP", "COP", "COU", "CRC", "CUC", "CUP", "CVE",
        "CZK", "DJF", "DKK", "DOP", "DZD", "EGP", "ERN", "ETB", "EUR", "FJD",
        "FKP", "GBP", "GEL", "GHS", "GIP", "GMD", "GNF", "GTQ", "GYD", "HKD",
        "HNL", "HRK", "HTG", "HUF", "IDR", "ILS", "INR", "IQD", "IRR", "ISK",
        "JMD", "JOD", "JPY", "KES", "KGS", "KHR", "KMF", "KPW", "KRW", "KWD",
        "KYD", "KZT", "LAK", "LBP", "LKR", "LRD", "LSL", "LYD", "MAD", "MDL",
        "MGA", "MKD", "MMK", "MNT", "MOP", "MRU", "MUR", "MVR", "MWK", "MXN",
        "MXV", "MYR", "MZN", "NAD", "NGN", "NIO", "NOK", "NPR", "NZD", "OMR",
        "PAB", "PEN", "PGK", "PHP", "PKR", "PLN", "PYG", "QAR", "RON", "RSD",
        "RUB", "RWF", "SAR", "SBD", "SCR", "SDG", "SEK", "SGD", "SHP", "SLE",
        "SLL", "SOS", "SRD", "SSP", "STN", "SVC", "SYP", "SZL", "THB", "TJS",
        "TMT", "TND", "TOP", "TRY", "TTD", "TWD", "TZS", "UAH", "UGX", "USD",
        "USN", "UYI", "UYU", "UYW", "UZS", "VED", "VES", "VND", "VUV", "WST",
        "XAF", "XAG", "XAU", "XCD", "XCG", "XDR", "XOF", "XPD", "XPF", "XPT",
        "YER", "ZAR", "ZMW", "ZWG", "ZWL",
    )
    private val allNonRmbIsoCodes: Set<String> by lazy {
        val jdkCodes = runCatching {
            java.util.Currency.getAvailableCurrencies()
                .asSequence()
                .map { it.currencyCode.uppercase(Locale.ROOT) }
                .toSet()
        }.getOrDefault(emptySet())
        (staticIso4217NonRmbCodes + jdkCodes) - excludedCodes
    }

    fun detect(text: String): String? {
        dollarSymbolRegex.find(text)?.value?.let { return it.uppercase(Locale.ROOT) }
        findNonRmbUnicodeCurrencySymbol(text)?.let { return it }
        for (match in threeLetterTokenRegex.findAll(text)) {
            val raw = match.groupValues[1]
            val upper = raw.uppercase(Locale.ROOT)
            if (upper !in allNonRmbIsoCodes) continue
            if (upper in caseSensitiveWordIsoCodes && raw != upper) continue
            return upper
        }
        chineseCurrencyRegex.find(text)?.value?.let { return it }
        return null
    }
}

object XlsxReader {
    internal enum class ExcelDateFormatKind {
        NONE,
        DATE_ONLY,
        DATE_TIME,
    }

    internal data class ExcelCellStyleInfo(
        val dateKind: ExcelDateFormatKind = ExcelDateFormatKind.NONE,
        val nonRmbCurrencyCode: String? = null,
    )

    private val dateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val dateTimeMillisFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
    private val quotedLiteralRegex = Regex(""""[^"]*"""")
    private val bracketModifierRegex = Regex("""\[[^\]]*]""")
    private val escapedOrWidthRegex = Regex("""[\\_].""")
    private val widthOrFillFormatRegex = Regex("""[_\*].""")
    private val escapedLiteralFormatRegex = Regex("""\\(.)""")
    private val subsecondZeroRegex = Regex("""(?<=s)\.0+""", RegexOption.IGNORE_CASE)
    private val timeTokenRegex = Regex(
        """(?<![A-Za-z])(?:hh|h|ss|s|am/pm|a/p)(?![A-Za-z])|(?<![A-Za-z])m{1,2}\s*:|:\s*m{1,2}(?![A-Za-z])""",
        RegexOption.IGNORE_CASE,
    )
    private val dateTokenRegex = Regex("""(?<![A-Za-z])(?:yyyy|yy|mm|m|dd|d|aaa+)(?![A-Za-z])""", RegexOption.IGNORE_CASE)

    fun read(file: File): List<ParsedXlsxSheet> {
        if (!file.exists()) throw SpreadsheetFormatException("找不到表格文件")
        if (file.length() > SpreadsheetLimits.MAX_FILE_BYTES) {
            throw SpreadsheetFormatException("表格文件大小超过上限（最大 ${SpreadsheetLimits.MAX_FILE_BYTES / (1024 * 1024)} MiB）")
        }
        val budget = AtomicLong(SpreadsheetLimits.MAX_UNCOMPRESSED_XML_BYTES)
        val extractedCharsBudget = AtomicLong(SpreadsheetLimits.MAX_TOTAL_EXTRACTED_CHARS)
        val zipFile = try {
            ZipFile(file)
        } catch (e: Exception) {
            throw SpreadsheetFormatException("无法读取 .xlsx 文件，可能不是有效的压缩包格式", e)
        }
        return zipFile.use { zip ->
            val entriesByPath = collectValidatedEntries(zip)
            val workbookEntry = entriesByPath["xl/workbook.xml"]
                ?: throw SpreadsheetFormatException("XLSX 缺少 xl/workbook.xml")
            val relsEntry = entriesByPath["xl/_rels/workbook.xml.rels"]
                ?: throw SpreadsheetFormatException("XLSX 缺少工作表关系定义")

            val rels = parseWorkbookRels(zip, relsEntry, budget)
            val workbookInfo = parseWorkbook(zip, workbookEntry, budget)
            val sharedStrings = entriesByPath["xl/sharedstrings.xml"]
                ?.let { parseSharedStrings(zip, it, budget) }
                ?: emptyList()
            val xfStyles = entriesByPath["xl/styles.xml"]
                ?.let { parseStyles(zip, it, budget) }
                ?: emptyList()

            if (workbookInfo.sheets.isEmpty()) {
                throw SpreadsheetFormatException("XLSX 文件中未找到任何工作表")
            }

            workbookInfo.sheets.map { sheetMeta ->
                val target = rels[sheetMeta.relId]
                    ?: throw SpreadsheetFormatException("工作表「${sheetMeta.name}」缺少有效路径映射")
                val entry = entriesByPath[target.lowercase(Locale.ROOT)]
                    ?: throw SpreadsheetFormatException("找不到工作表文件：$target")
                val sheetRows = parseSheetRows(
                    zip = zip,
                    entry = entry,
                    budget = budget,
                    extractedCharsBudget = extractedCharsBudget,
                    sharedStrings = sharedStrings,
                    xfStyles = xfStyles,
                    date1904 = workbookInfo.date1904,
                )
                ParsedXlsxSheet(name = sheetMeta.name, rows = sheetRows.rows, rowNumbers = sheetRows.rowNumbers)
            }
        }
    }

    private fun collectValidatedEntries(zip: ZipFile): Map<String, ZipEntry> {
        val result = LinkedHashMap<String, ZipEntry>()
        val entries = zip.entries()
        var totalEntries = 0
        while (entries.hasMoreElements()) {
            totalEntries++
            if (totalEntries > 2048) {
                throw SpreadsheetFormatException("XLSX 归档条目数量过多，已拒绝读取")
            }
            val entry = entries.nextElement()
            val name = entry.name
            if (name.startsWith("/") || name.contains("\\") || name.split('/').any { it == ".." }) {
                throw SpreadsheetFormatException("XLSX 包含非法路径：$name")
            }
            val normalizedKey = name.trimStart('/').lowercase(Locale.ROOT)
            if (result.containsKey(normalizedKey) && isCriticalPath(normalizedKey)) {
                throw SpreadsheetFormatException("XLSX 包含重复结构文件：$name")
            }
            if (entry.size > SpreadsheetLimits.MAX_UNCOMPRESSED_XML_BYTES) {
                throw SpreadsheetFormatException("XLSX 内部条目体积超过上限")
            }
            result[normalizedKey] = entry
        }
        return result
    }

    private fun isCriticalPath(path: String): Boolean {
        val lower = path.lowercase(Locale.ROOT)
        return lower == "[content_types].xml" ||
            lower == "_rels/.rels" ||
            lower == "xl/workbook.xml" ||
            lower == "xl/_rels/workbook.xml.rels" ||
            lower == "xl/sharedstrings.xml" ||
            lower == "xl/styles.xml" ||
            lower.startsWith("xl/worksheets/")
    }

    private fun openBudgetedXml(zip: ZipFile, entry: ZipEntry, budget: AtomicLong): InputStream =
        BudgetedXmlInputStream(zip.getInputStream(entry), budget)

    private fun parseWithSafeSax(stream: InputStream, handler: DefaultHandler) {
        try {
            val parser = createSafeSaxParser()
            val reader = parser.xmlReader
            reader.entityResolver = org.xml.sax.EntityResolver { _, _ -> InputSource(StringReader("")) }
            try {
                reader.setProperty(
                    "http://xml.org/sax/properties/lexical-handler",
                    object : LexicalHandler {
                        override fun startDTD(name: String?, publicId: String?, systemId: String?) {
                            throw SAXException("XLSX XML 不允许包含 DOCTYPE 声明")
                        }
                        override fun endDTD() = Unit
                        override fun startEntity(name: String?) = Unit
                        override fun endEntity(name: String?) = Unit
                        override fun startCDATA() = Unit
                        override fun endCDATA() = Unit
                        override fun comment(ch: CharArray?, start: Int, length: Int) = Unit
                    },
                )
            } catch (_: SAXNotRecognizedException) {
            } catch (_: SAXNotSupportedException) {
            }
            reader.contentHandler = handler
            reader.parse(InputSource(stream))
        } catch (e: SpreadsheetFormatException) {
            throw e
        } catch (e: SAXException) {
            throw SpreadsheetFormatException(e.message ?: "XLSX XML 解析失败", e)
        }
    }

    private fun createSafeSaxParser(): SAXParser {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        trySetFeature(factory, "http://apache.org/xml/features/disallow-doctype-decl", true)
        trySetFeature(factory, "http://xml.org/sax/features/external-general-entities", false)
        trySetFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false)
        trySetFeature(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        trySetFeature(factory, XMLConstants.FEATURE_SECURE_PROCESSING, true)
        return factory.newSAXParser()
    }

    private fun trySetFeature(factory: SAXParserFactory, feature: String, value: Boolean) {
        try {
            factory.setFeature(feature, value)
        } catch (_: SAXNotRecognizedException) {
        } catch (_: SAXNotSupportedException) {
        }
    }

    private data class SheetMeta(val name: String, val relId: String)
    private data class WorkbookInfo(val date1904: Boolean, val sheets: List<SheetMeta>)

    private fun parseWorkbookRels(zip: ZipFile, entry: ZipEntry, budget: AtomicLong): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        openBudgetedXml(zip, entry, budget).use { stream ->
            parseWithSafeSax(stream, object : DefaultHandler() {
                override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
                    val name = localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':') ?: ""
                    if (name == "Relationship") {
                        val id = attrs.getValue("Id")?.trim().orEmpty()
                        val rawTarget = attrs.getValue("Target")?.trim().orEmpty()
                        if (id.isNotEmpty() && rawTarget.isNotEmpty()) {
                            map[id] = normalizeXlTarget(rawTarget)
                        }
                    }
                }
            })
        }
        return map
    }

    private fun normalizeXlTarget(rawTarget: String): String {
        val clean = rawTarget.replace('\\', '/')
        val combined = if (clean.startsWith("/")) clean.trimStart('/') else "xl/${clean.removePrefix("./")}"
        val segments = ArrayList<String>()
        for (part in combined.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> throw SpreadsheetFormatException("XLSX 工作表引用包含非法相对路径：$rawTarget")
                else -> segments.add(part)
            }
        }
        return segments.joinToString("/")
    }

    private fun parseWorkbook(zip: ZipFile, entry: ZipEntry, budget: AtomicLong): WorkbookInfo {
        var date1904 = false
        val sheets = ArrayList<SheetMeta>()
        openBudgetedXml(zip, entry, budget).use { stream ->
            parseWithSafeSax(stream, object : DefaultHandler() {
                override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
                    val name = localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':') ?: ""
                    when (name) {
                        "workbookPr" -> {
                            val attr = attrs.getValue("date1904")
                            if (attr == "1" || attr.equals("true", ignoreCase = true)) {
                                date1904 = true
                            }
                        }
                        "sheet" -> {
                            val sheetName = attrs.getValue("name")?.takeIf { it.isNotEmpty() } ?: return
                            val relId = attrs.getValue(REL_NS, "id")
                                ?: attrs.getValue("r:id")
                                ?: attrs.getValue("id")
                                ?: return
                            sheets.add(SheetMeta(sheetName, relId))
                        }
                    }
                }
            })
        }
        return WorkbookInfo(date1904 = date1904, sheets = sheets)
    }

    private fun parseSharedStrings(zip: ZipFile, entry: ZipEntry, budget: AtomicLong): List<String> {
        val strings = ArrayList<String>()
        openBudgetedXml(zip, entry, budget).use { stream ->
            parseWithSafeSax(stream, object : DefaultHandler() {
                private var inSi = false
                private var inPhonetic = false
                private var inT = false
                private val currentSi = StringBuilder()

                override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
                    val name = localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':') ?: ""
                    when (name) {
                        "si" -> {
                            inSi = true
                            currentSi.clear()
                        }
                        "rPh" -> if (inSi) inPhonetic = true
                        "t" -> if (inSi && !inPhonetic) inT = true
                    }
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (inT) appendCapped(currentSi, ch, start, length)
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    val name = localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':') ?: ""
                    when (name) {
                        "t" -> inT = false
                        "rPh" -> inPhonetic = false
                        "si" -> {
                            if (inSi) strings.add(currentSi.toString())
                            inSi = false
                        }
                    }
                }
            })
        }
        return strings
    }

    private fun parseStyles(zip: ZipFile, entry: ZipEntry, budget: AtomicLong): List<ExcelCellStyleInfo> {
        val customFormats = HashMap<Int, String>()
        val styleXfNumFmts = ArrayList<Int>()
        val rawCellXfs = ArrayList<Triple<Int, Int?, Boolean>>()
        openBudgetedXml(zip, entry, budget).use { stream ->
            parseWithSafeSax(stream, object : DefaultHandler() {
                private var inCellXfs = false
                private var inCellStyleXfs = false

                override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
                    val name = localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':') ?: ""
                    when (name) {
                        "numFmt" -> {
                            val id = attrs.getValue("numFmtId")?.toIntOrNull() ?: return
                            val code = attrs.getValue("formatCode") ?: ""
                            customFormats[id] = code
                        }
                        "cellStyleXfs" -> inCellStyleXfs = true
                        "cellXfs" -> inCellXfs = true
                        "xf" -> if (inCellStyleXfs) {
                            styleXfNumFmts.add(attrs.getValue("numFmtId")?.toIntOrNull() ?: 0)
                        } else if (inCellXfs) {
                            val numFmtId = attrs.getValue("numFmtId")?.toIntOrNull() ?: 0
                            val xfId = attrs.getValue("xfId")?.toIntOrNull()
                            val applyNumFmt = attrs.getValue("applyNumberFormat")
                            val hasNumFmt = applyNumFmt == null || applyNumFmt == "1" || applyNumFmt.equals("true", ignoreCase = true)
                            rawCellXfs.add(Triple(numFmtId, xfId, hasNumFmt))
                        }
                    }
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    val name = localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':') ?: ""
                    if (name == "cellXfs") inCellXfs = false
                    if (name == "cellStyleXfs") inCellStyleXfs = false
                }
            })
        }
        return rawCellXfs.map { (numFmtId, xfId, hasNumFmt) ->
            val effectiveId = if (hasNumFmt) {
                numFmtId
            } else {
                xfId?.let { styleXfNumFmts.getOrNull(it) } ?: numFmtId
            }
            val code = customFormats[effectiveId]
            ExcelCellStyleInfo(
                dateKind = classifyDateTimeFormat(effectiveId, code),
                nonRmbCurrencyCode = classifyNonRmbCurrencyFormat(effectiveId, code),
            )
        }
    }

    internal fun classifyNonRmbCurrencyFormat(numFmtId: Int, formatCode: String?): String? {
        if (classifyDateTimeFormat(numFmtId, formatCode) != ExcelDateFormatKind.NONE) {
            return null
        }
        val code = formatCode?.takeIf { it.isNotBlank() }
        if (code == null) {
            return if (numFmtId in setOf(5, 6, 7, 8, 42, 44)) "$" else null
        }
        val sections = splitFormatSectionsOutsideQuotes(code).take(3)
        for (section in sections) {
            for (bracketMatch in bracketModifierRegex.findAll(section)) {
                val inner = bracketMatch.value.removePrefix("[").removeSuffix("]")
                if (inner.startsWith('$')) {
                    val body = inner.substring(1)
                    val dashIdx = body.indexOf('-')
                    val symbol = (if (dashIdx >= 0) body.substring(0, dashIdx) else body).trim()
                    val lcid = if (dashIdx >= 0) body.substring(dashIdx + 1).trim() else ""
                    if (symbol.isNotEmpty()) {
                        if (symbol == "¥" || symbol == "￥") {
                            val cleanLcid = lcid.trimStart('0')
                            if (cleanLcid.equals("411", ignoreCase = true) || lcid.equals("ja-JP", ignoreCase = true)) {
                                return "JPY"
                            }
                            continue
                        }
                        if (symbol.equals("CNY", ignoreCase = true) ||
                            symbol.equals("RMB", ignoreCase = true) ||
                            symbol == "元" ||
                            symbol == "人民币"
                        ) {
                            continue
                        }
                        return symbol
                    }
                }
            }
            for (quoteMatch in quotedLiteralRegex.findAll(section)) {
                val literal = quoteMatch.value.removePrefix("\"").removeSuffix("\"")
                detectNonRmbCurrencyToken(literal)?.let { return it }
            }
            val bare = escapedLiteralFormatRegex.replace(
                widthOrFillFormatRegex.replace(
                    bracketModifierRegex.replace(quotedLiteralRegex.replace(section, ""), ""),
                    "",
                ),
                "$1",
            )
            detectNonRmbCurrencyToken(bare)?.let { return it }
        }
        return null
    }

    private fun splitFormatSectionsOutsideQuotes(code: String): List<String> {
        val sections = ArrayList<String>(4)
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < code.length) {
            val ch = code[i]
            when {
                ch == '\\' && !inQuotes && i + 1 < code.length -> {
                    current.append(ch).append(code[i + 1])
                    i += 2
                    continue
                }
                ch == '"' -> {
                    inQuotes = !inQuotes
                    current.append(ch)
                }
                ch == ';' && !inQuotes -> {
                    sections.add(current.toString())
                    current.clear()
                }
                else -> current.append(ch)
            }
            i++
        }
        sections.add(current.toString())
        return sections
    }

    private fun detectNonRmbCurrencyToken(text: String): String? =
        NonRmbCurrencyDetector.detect(text)

    internal fun classifyDateTimeFormat(numFmtId: Int, formatCode: String?): ExcelDateFormatKind {
        if (numFmtId in setOf(18, 19, 20, 21, 22, 45, 46, 47, 55, 56)) {
            return ExcelDateFormatKind.DATE_TIME
        }
        if (numFmtId in 14..17 || numFmtId in 27..36 || numFmtId in 50..54 || numFmtId in 57..58) {
            return ExcelDateFormatKind.DATE_ONLY
        }
        val code = formatCode ?: return ExcelDateFormatKind.NONE
        val stripped = escapedOrWidthRegex.replace(
            bracketModifierRegex.replace(quotedLiteralRegex.replace(code, ""), ""),
            "",
        ).substringBefore(';')
        if (stripped.contains("General", ignoreCase = true) || stripped.contains('#') || stripped.contains('@')) {
            return ExcelDateFormatKind.NONE
        }
        val withoutSubsecZeros = subsecondZeroRegex.replace(stripped, "")
        if (withoutSubsecZeros.contains('0') || withoutSubsecZeros.contains('?')) {
            return ExcelDateFormatKind.NONE
        }
        if (timeTokenRegex.containsMatchIn(withoutSubsecZeros)) {
            return ExcelDateFormatKind.DATE_TIME
        }
        if (dateTokenRegex.containsMatchIn(withoutSubsecZeros)) {
            return ExcelDateFormatKind.DATE_ONLY
        }
        return ExcelDateFormatKind.NONE
    }

    internal fun isDateTimeFormat(numFmtId: Int, formatCode: String?): Boolean =
        classifyDateTimeFormat(numFmtId, formatCode) != ExcelDateFormatKind.NONE

    private data class SheetRowsResult(
        val rows: List<List<String>>,
        val rowNumbers: List<Int>,
    )

    private fun parseSheetRows(
        zip: ZipFile,
        entry: ZipEntry,
        budget: AtomicLong,
        extractedCharsBudget: AtomicLong,
        sharedStrings: List<String>,
        xfStyles: List<ExcelCellStyleInfo>,
        date1904: Boolean,
    ): SheetRowsResult {
        val rows = ArrayList<List<String>>()
        val rowNumbers = ArrayList<Int>()
        openBudgetedXml(zip, entry, budget).use { stream ->
            parseWithSafeSax(stream, object : DefaultHandler() {
                private var inRow = false
                private var currentRowCells = ArrayList<String>()
                private var nextSequentialCol = 0
                private var physicalRowNumber = 0
                private var nextSequentialRowNumber = 1
                private val colStyles = HashMap<Int, Int>()
                private var rowStyleIndex: Int? = null

                private var inCell = false
                private var cellColIndex = -1
                private var cellType = ""
                private var cellStyleIndex = 0
                private var inValue = false
                private var inInlineIs = false
                private var inInlinePhonetic = false
                private var inInlineT = false
                private val valueBuffer = StringBuilder()

                override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
                    val name = localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':') ?: ""
                    when (name) {
                        "col" -> {
                            val minCol = attrs.getValue("min")?.toIntOrNull()?.takeIf { it >= 1 } ?: return
                            val maxCol = attrs.getValue("max")?.toIntOrNull()?.takeIf { it >= minCol } ?: minCol
                            val style = attrs.getValue("style")?.toIntOrNull()?.takeIf { it >= 0 } ?: return
                            val cappedMax = minOf(maxCol, SpreadsheetLimits.MAX_COLUMNS)
                            for (c in minCol..cappedMax) {
                                colStyles[c - 1] = style
                            }
                        }
                        "row" -> {
                            inRow = true
                            currentRowCells = ArrayList()
                            nextSequentialCol = 0
                            val attrRow = attrs.getValue("r")?.toIntOrNull()?.takeIf { it > 0 }
                            physicalRowNumber = attrRow ?: nextSequentialRowNumber
                            nextSequentialRowNumber = physicalRowNumber + 1
                            val rowCustomFormat = attrs.getValue("customFormat")
                            val hasRowStyle = rowCustomFormat == "1" || rowCustomFormat.equals("true", ignoreCase = true)
                            val rowS = attrs.getValue("s")?.toIntOrNull()?.takeIf { it >= 0 }
                            rowStyleIndex = if (hasRowStyle) rowS else null
                        }
                        "c" -> if (inRow) {
                            inCell = true
                            val ref = attrs.getValue("r")
                            val decodedCol = if (ref != null) decodeColumnIndex(ref) else -1
                            cellColIndex = if (decodedCol >= 0) decodedCol else nextSequentialCol
                            if (cellColIndex in 0 until Int.MAX_VALUE) {
                                nextSequentialCol = cellColIndex + 1
                            }
                            cellType = attrs.getValue("t") ?: ""
                            val explicitStyle = attrs.getValue("s")?.toIntOrNull()?.takeIf { it >= 0 }
                            cellStyleIndex = explicitStyle ?: rowStyleIndex ?: colStyles[cellColIndex] ?: 0
                            valueBuffer.clear()
                        }
                        "v" -> if (inCell) {
                            inValue = true
                            valueBuffer.clear()
                        }
                        "is" -> if (inCell) {
                            inInlineIs = true
                            inInlinePhonetic = false
                            valueBuffer.clear()
                        }
                        "rPh" -> if (inInlineIs) {
                            inInlinePhonetic = true
                        }
                        "t" -> if (inInlineIs && !inInlinePhonetic) {
                            inInlineT = true
                        }
                    }
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (inValue || inInlineT) {
                        appendCapped(valueBuffer, ch, start, length)
                    }
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    val name = localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':') ?: ""
                    when (name) {
                        "v" -> inValue = false
                        "t" -> inInlineT = false
                        "rPh" -> inInlinePhonetic = false
                        "is" -> {
                            inInlineIs = false
                            inInlinePhonetic = false
                            inInlineT = false
                        }
                        "c" -> if (inCell) {
                            val resolved = resolveCellText(
                                cellType = cellType,
                                rawValue = valueBuffer.toString(),
                                styleIndex = cellStyleIndex,
                                sharedStrings = sharedStrings,
                                xfStyles = xfStyles,
                                date1904 = date1904,
                            )
                            if (resolved.isNotEmpty()) {
                                val remainingChars = extractedCharsBudget.addAndGet(-resolved.length.toLong())
                                if (remainingChars < 0L) {
                                    throw SpreadsheetFormatException("表格解析后累计文本量超过上限，请精简或拆分文件后导入")
                                }
                            }
                            if (cellColIndex >= SpreadsheetLimits.MAX_COLUMNS) {
                                if (resolved.isNotBlank()) {
                                    throw SpreadsheetFormatException("表格第 $physicalRowNumber 行列数超过上限（最多 ${SpreadsheetLimits.MAX_COLUMNS} 列）")
                                }
                            } else if (cellColIndex >= 0) {
                                while (currentRowCells.size <= cellColIndex) {
                                    currentRowCells.add("")
                                }
                                currentRowCells[cellColIndex] = resolved
                            }
                            inCell = false
                        }
                        "row" -> if (inRow) {
                            rowStyleIndex = null
                            if (currentRowCells.any { it.isNotBlank() }) {
                                if (rows.size >= SpreadsheetLimits.MAX_ROWS) {
                                    throw SpreadsheetFormatException("表格行数超过上限（最多 ${SpreadsheetLimits.MAX_ROWS} 行），请拆分后分批导入")
                                }
                                rows.add(currentRowCells)
                                rowNumbers.add(physicalRowNumber)
                            }
                            inRow = false
                        }
                    }
                }
            })
        }
        return SheetRowsResult(rows = rows, rowNumbers = rowNumbers)
    }

    private fun appendCapped(sb: StringBuilder, ch: CharArray, start: Int, length: Int) {
        if (sb.length + length > SpreadsheetLimits.MAX_CELL_CHARS) {
            throw SpreadsheetFormatException("单个单元格文本长度超过上限（最多 ${SpreadsheetLimits.MAX_CELL_CHARS} 字符）")
        }
        sb.append(ch, start, length)
    }

    private fun resolveCellText(
        cellType: String,
        rawValue: String,
        styleIndex: Int,
        sharedStrings: List<String>,
        xfStyles: List<ExcelCellStyleInfo>,
        date1904: Boolean,
    ): String = when (cellType) {
        "s" -> {
            val idx = rawValue.trim().toIntOrNull()
            if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else ""
        }
        "inlineStr", "str", "e" -> rawValue
        "b" -> if (rawValue.trim() == "1" || rawValue.trim().equals("true", ignoreCase = true)) "TRUE" else "FALSE"
        else -> {
            val trimmed = rawValue.trim()
            val styleInfo = if (styleIndex in xfStyles.indices) xfStyles[styleIndex] else ExcelCellStyleInfo()
            val dateKind = styleInfo.dateKind
            if (trimmed.isEmpty()) ""
            else if (dateKind != ExcelDateFormatKind.NONE) {
                val serial = if (trimmed.length <= 64) trimmed.toBigDecimalOrNull() else null
                if (serial != null && isWithinSafeBigDecimalBounds(serial)) {
                    formatExcelSerialDate(
                        serial = serial,
                        date1904 = date1904,
                        rawFallback = trimmed,
                        includeTimeOnMidnight = dateKind == ExcelDateFormatKind.DATE_TIME,
                    )
                } else {
                    trimmed
                }
            } else {
                val plainNumber = if (trimmed.contains('e', ignoreCase = true) && trimmed.length <= 64) {
                    runCatching {
                        val bd = BigDecimal(trimmed)
                        if (isWithinSafeBigDecimalBounds(bd)) {
                            bd.stripTrailingZeros().toPlainString()
                        } else {
                            trimmed
                        }
                    }.getOrDefault(trimmed)
                } else {
                    trimmed
                }
                val nonRmb = styleInfo.nonRmbCurrencyCode
                if (nonRmb != null) "$nonRmb $plainNumber" else plainNumber
            }
        }
    }

    private fun isWithinSafeBigDecimalBounds(bd: BigDecimal): Boolean {
        val magnitude = bd.precision() - bd.scale() - 1
        return abs(bd.scale()) <= 30 && abs(magnitude) <= 30
    }

    internal fun formatExcelSerialDate(
        serial: BigDecimal,
        date1904: Boolean,
        rawFallback: String? = null,
        includeTimeOnMidnight: Boolean = false,
    ): String {
        val fallback = rawFallback ?: serial.toString()
        if (!isWithinSafeBigDecimalBounds(serial) ||
            serial < BigDecimal("-365000") ||
            serial > BigDecimal("3650000")
        ) {
            return fallback
        }
        return try {
            val wholeDays = serial.setScale(0, RoundingMode.FLOOR).longValueExact()
            val frac = serial.subtract(BigDecimal.valueOf(wholeDays))
            var totalMillis = frac.multiply(BigDecimal.valueOf(86_400_000L))
                .setScale(0, RoundingMode.HALF_UP)
                .toLong()
            var effectiveDays = wholeDays
            if (totalMillis >= 86_400_000L) {
                effectiveDays += totalMillis / 86_400_000L
                totalMillis %= 86_400_000L
            }
            val baseDate = if (date1904) {
                LocalDate.of(1904, 1, 1)
            } else {
                // Adjust for Excel's 1900 leap-year bug (serial 60 = non-existent 1900-02-29).
                if (effectiveDays < 60L) LocalDate.of(1899, 12, 31) else LocalDate.of(1899, 12, 30)
            }
            val date = baseDate.plusDays(effectiveDays)
            if (totalMillis <= 0L && !includeTimeOnMidnight) {
                date.format(dateFormatter)
            } else {
                val safeMillis = totalMillis.coerceAtLeast(0L)
                val secondOfDay = safeMillis / 1_000L
                val millisOfSecond = (safeMillis % 1_000L).toInt()
                val dt = LocalDateTime.of(
                    date,
                    java.time.LocalTime.ofSecondOfDay(secondOfDay).withNano(millisOfSecond * 1_000_000),
                )
                if (millisOfSecond == 0) {
                    dt.format(dateTimeFormatter)
                } else {
                    dt.format(dateTimeMillisFormatter)
                }
            }
        } catch (_: DateTimeException) {
            fallback
        } catch (_: ArithmeticException) {
            fallback
        }
    }

    internal fun decodeColumnIndex(cellRef: String): Int {
        var acc = 0
        var hasLetter = false
        for (ch in cellRef) {
            val upper = ch.uppercaseChar()
            if (upper in 'A'..'Z') {
                hasLetter = true
                if (acc > 100_000) return Int.MAX_VALUE
                acc = acc * 26 + (upper.code - 'A'.code + 1)
            } else {
                break
            }
        }
        return if (hasLetter) acc - 1 else -1
    }

    private const val REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
}
