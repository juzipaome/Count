package dev.count.ledger.spreadsheet

import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigDecimal
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class XlsxAndCsvCodecTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun xlsxWriterAndReaderRoundTripPreservesExactDecimalsAndXmlSafety() {
        val file = tempFolder.newFile("roundtrip.xlsx")
        val sheets = listOf(
            XlsxSheet(
                name = "账单明细",
                rows = listOf(
                    listOf(XlsxCell.Text("时间"), XlsxCell.Text("金额"), XlsxCell.Text("备注")),
                    listOf(
                        XlsxCell.Text("2026-11-20 12:30"),
                        XlsxCell.NumberLiteral("123456.78"),
                        XlsxCell.Text("A & B <tag> \"q\" 's'\u0001"),
                    ),
                    listOf(
                        XlsxCell.Text("2026-11-21"),
                        XlsxCell.NumberLiteral("-99.05"),
                        XlsxCell.Blank,
                    ),
                ),
            ),
            XlsxSheet(
                name = "账户:汇总/表",
                rows = listOf(
                    listOf(XlsxCell.Text("账户"), XlsxCell.Text("余额")),
                    listOf(XlsxCell.Text("微信零钱"), XlsxCell.NumberLiteral("0.00")),
                ),
            ),
        )
        file.outputStream().use { XlsxWriter.write(sheets, it) }

        val parsed = XlsxReader.read(file)
        assertEquals(2, parsed.size)
        assertEquals("账单明细", parsed[0].name)
        assertEquals(listOf("时间", "金额", "备注"), parsed[0].rows[0])
        assertEquals(listOf("2026-11-20 12:30", "123456.78", "A & B <tag> \"q\" 's'"), parsed[0].rows[1])
        assertEquals(listOf("2026-11-21", "-99.05"), parsed[0].rows[2])
        assertEquals("账户_汇总_表", parsed[1].name)
        assertEquals(listOf("微信零钱", "0.00"), parsed[1].rows[1])
    }

    @Test
    fun xlsxWriterAndReaderPreserveEmojiAndCjkExtBSurrogates() {
        val file = tempFolder.newFile("emoji.xlsx")
        val text = "☕ 早餐 🍜 & 𠮷野家🚇"
        val sheet = XlsxSheet(
            name = "Emoji",
            rows = listOf(
                listOf(XlsxCell.Text("备注")),
                listOf(XlsxCell.Text(text)),
            ),
        )
        file.outputStream().use { XlsxWriter.write(listOf(sheet), it) }
        val parsed = XlsxReader.read(file)
        assertEquals(text, parsed.single().rows[1][0])
    }

    @Test
    fun xlsxReaderHandlesCaseInsensitivePathsCjkDatesInlineRPhPhysicalRowsAndGuards() {
        val file = tempFolder.newFile("edge-cases.xlsx")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""",
            )
            add(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""",
            )
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="Sheet1" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""",
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/Sheet1.xml"/>
                </Relationships>""",
            )
            add(
                "xl/Styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <cellXfs count="2">
                    <xf numFmtId="0"/>
                    <xf numFmtId="31" applyNumberFormat="1"/>
                  </cellXfs>
                </styleSheet>""",
            )
            add(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1"><c r="A1" t="inlineStr"><is><r><t>时间</t></r><rPh><t>SKIP</t></rPh></is></c><c r="B1" t="inlineStr"><is><t>金额</t></is></c></row>
                    <row r="2"></row>
                    <row r="5"><c r="A5" s="1"><v>45658</v></c><c r="B5"><v>1E+10000000</v></c></row>
                    <row r="6"><c r="A6" s="1"><v>999999999</v></c><c r="B6"><v>1.5E+2</v></c></row>
                  </sheetData>
                </worksheet>""",
            )
        }

        val parsed = XlsxReader.read(file).single()
        assertEquals(listOf("时间", "金额"), parsed.rows[0])
        assertEquals("2025-01-01", parsed.rows[1][0])
        assertEquals("1E+10000000", parsed.rows[1][1]) // scientific OOM guard leaves raw text safely
        assertEquals("999999999", parsed.rows[2][0]) // extreme date serial guard does not throw DateTimeException
        assertEquals("150", parsed.rows[2][1])
        assertEquals(listOf(1, 5, 6), parsed.rowNumbers)
        assertEquals(Int.MAX_VALUE, XlsxReader.decodeColumnIndex("AAAAAAAAAAAA1"))
        assertTrue(XlsxReader.isDateTimeFormat(31, null))
        assertTrue(XlsxReader.isDateTimeFormat(55, null))
    }

    @Test(expected = SpreadsheetFormatException::class)
    fun xlsxReaderRejectsCaseInsensitiveDuplicateCriticalEntry() {
        val file = tempFolder.newFile("dup-case.xlsx")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("xl/Styles.xml"))
            zip.write("<styleSheet/>".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("xl/styles.xml"))
            zip.write("<styleSheet/>".toByteArray())
            zip.closeEntry()
        }
        XlsxReader.read(file)
    }

    @Test(expected = SpreadsheetFormatException::class)
    fun xlsxReaderRejectsDtdDeclaration() {
        val file = tempFolder.newFile("dtd.xlsx")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add("[Content_Types].xml", "<Types/>")
            add("_rels/.rels", "<Relationships/>")
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE workbook [ <!ENTITY lol "lol"> ]>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheets/></workbook>""",
            )
            add("xl/_rels/workbook.xml.rels", "<Relationships/>")
        }
        XlsxReader.read(file)
    }

    @Test
    fun csvReaderRejectsUnclosedQuoteAndTrailingGarbageAndTracksPhysicalLines() {
        val multi = CsvReader.parseText("h1,h2\n\n\"a\nb\",10\nc,20\n")
        assertEquals(3, multi.size)

        val unclosed = tempFolder.newFile("unclosed.csv")
        unclosed.writeText("h1,h2\n1,\"unclosed\n2,20\n")
        val unclosedErr = runCatching { CsvReader.readSheet(unclosed) }.exceptionOrNull()
        assertTrue(unclosedErr is SpreadsheetFormatException)

        val trailing = tempFolder.newFile("trailing.csv")
        trailing.writeText("h1,h2\n1,\"ok\"bad,2\n")
        val trailingErr = runCatching { CsvReader.readSheet(trailing) }.exceptionOrNull()
        assertTrue(trailingErr is SpreadsheetFormatException)

        val gapped = tempFolder.newFile("gapped.csv")
        gapped.writeText("a,b\n\n\nx,1\n")
        val sheet = CsvReader.readSheet(gapped)
        assertEquals(listOf(1, 4), sheet.rowNumbers)
    }

    @Test
    fun xlsxReaderHandlesSharedStringsRichTextSparseColsAndExcelDates() {
        val file = tempFolder.newFile("excel-style.xlsx")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""",
            )
            add(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""",
            )
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="Sheet1" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""",
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="/xl/worksheets/sheet1.xml"/>
                </Relationships>""",
            )
            add(
                "xl/sharedStrings.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <si><t>日期</t></si>
                  <si><r><t>星巴</t></r><r><t>克</t></r><rPh><t>IGNORED</t></rPh></si>
                </sst>""",
            )
            add(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <numFmts count="1"><numFmt numFmtId="164" formatCode="[Red]yyyy-mm-dd\ hh:mm:ss"/></numFmts>
                  <cellXfs count="2">
                    <xf numFmtId="0"/>
                    <xf numFmtId="164" applyNumberFormat="1"/>
                  </cellXfs>
                </styleSheet>""",
            )
            add(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1"><c r="A1" t="s"><v>0</v></c><c r="C1" t="s"><v>1</v></c></row>
                    <row r="2"><c r="A2" s="1"><v>46346.5208333333</v></c><c r="C2"><v>1.25E+3</v></c></row>
                  </sheetData>
                </worksheet>""",
            )
        }

        val parsed = XlsxReader.read(file)
        assertEquals(1, parsed.size)
        assertEquals(listOf("日期", "", "星巴克"), parsed[0].rows[0])
        assertEquals("2026-11-20 12:30:00", parsed[0].rows[1][0])
        assertEquals("", parsed[0].rows[1][1])
        assertEquals("1250", parsed[0].rows[1][2])
    }

    @Test
    fun excelSerialDateHandles1900And1904Epochs() {
        // 2025-01-01 in 1900 date system is 45658
        assertEquals("2025-01-01", XlsxReader.formatExcelSerialDate(BigDecimal("45658"), date1904 = false))
        assertEquals("2025-01-01 08:15:00", XlsxReader.formatExcelSerialDate(BigDecimal("45658.34375"), date1904 = false))
        assertEquals("1904-01-02", XlsxReader.formatExcelSerialDate(BigDecimal("1"), date1904 = true))
        assertFalse(XlsxReader.isDateTimeFormat(2, "0.00"))
        assertTrue(XlsxReader.isDateTimeFormat(164, "yyyy-mm-dd"))
    }

    @Test(expected = SpreadsheetFormatException::class)
    fun xlsxReaderRejectsZipSlip() {
        val file = tempFolder.newFile("zipslip.xlsx")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("../../evil.xml"))
            zip.write("<x/>".toByteArray())
            zip.closeEntry()
        }
        XlsxReader.read(file)
    }

    @Test(expected = SpreadsheetFormatException::class)
    fun xlsxReaderRejectsExceedingMaxRows() {
        val file = tempFolder.newFile("toomany.xlsx")
        val rows = (1..(SpreadsheetLimits.MAX_ROWS + 5)).map { listOf(XlsxCell.Text("row-$it")) }
        file.outputStream().use { XlsxWriter.write(listOf(XlsxSheet("Sheet1", rows)), it) }
        XlsxReader.read(file)
    }

    @Test
    fun csvReaderSupportsUtf8BomGbkAndRfc4180Quotes() {
        val utf8BomFile = tempFolder.newFile("utf8bom.csv")
        val content = "\uFEFF时间,备注,金额\r\n2026-11-20,\"午餐,\n\"\"双份\"\"\",35.50\r\n"
        utf8BomFile.writeBytes(content.toByteArray(StandardCharsets.UTF_8))
        val parsedUtf8 = CsvReader.read(utf8BomFile)
        assertEquals(2, parsedUtf8.size)
        assertEquals("时间", parsedUtf8[0][0])
        assertEquals("午餐,\n\"双份\"", parsedUtf8[1][1])
        assertEquals("35.50", parsedUtf8[1][2])

        val gbkFile = tempFolder.newFile("alipay-gbk.csv")
        val gbkText = "交易时间,交易对方,收/支,金额\n2026-11-20 12:00:00,支付宝商户\t,支出,18.80\n"
        gbkFile.writeBytes(gbkText.toByteArray(Charset.forName("GBK")))
        val parsedGbk = CsvReader.read(gbkFile)
        assertEquals(2, parsedGbk.size)
        assertEquals("支付宝商户\t", parsedGbk[1][1])
        assertEquals("18.80", parsedGbk[1][3])
    }

    @Test
    fun dateScientificNotationNonDateFormatsAndMidnightTimeHandling() {
        assertEquals(
            XlsxReader.ExcelDateFormatKind.NONE,
            XlsxReader.classifyDateTimeFormat(164, "\"CNY\"#,##0.00"),
        )
        assertEquals(
            XlsxReader.ExcelDateFormatKind.NONE,
            XlsxReader.classifyDateTimeFormat(165, "\"RMB\"0.00"),
        )
        assertEquals(
            XlsxReader.ExcelDateFormatKind.NONE,
            XlsxReader.classifyDateTimeFormat(166, "\"USD\"@"),
        )
        assertEquals(
            XlsxReader.ExcelDateFormatKind.NONE,
            XlsxReader.classifyDateTimeFormat(167, "_a#,##0.00"),
        )
        assertEquals(
            XlsxReader.ExcelDateFormatKind.DATE_TIME,
            XlsxReader.classifyDateTimeFormat(168, "hh:mm:ss.000"),
        )
        assertEquals(
            XlsxReader.ExcelDateFormatKind.DATE_ONLY,
            XlsxReader.classifyDateTimeFormat(169, "yyyy-mm-dd"),
        )

        val file = tempFolder.newFile("date-edges.xlsx")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""",
            )
            add(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""",
            )
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="Edge" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""",
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>""",
            )
            add(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <numFmts count="3">
                    <numFmt numFmtId="164" formatCode="yyyy-mm-dd hh:mm:ss"/>
                    <numFmt numFmtId="165" formatCode="yyyy-mm-dd"/>
                    <numFmt numFmtId="166" formatCode="&quot;CNY&quot;#,##0.00"/>
                  </numFmts>
                  <cellXfs count="4">
                    <xf numFmtId="0"/>
                    <xf numFmtId="164" applyNumberFormat="1"/>
                    <xf numFmtId="165" applyNumberFormat="1"/>
                    <xf numFmtId="166" applyNumberFormat="1"/>
                  </cellXfs>
                </styleSheet>""",
            )
            add(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" s="1"><v>46346</v></c>
                      <c r="B1" s="2"><v>46346</v></c>
                      <c r="C1" s="1"><v>1E+10000000</v></c>
                      <c r="D1" s="1"><v>1E-10000000</v></c>
                      <c r="E1" s="3"><v>46346</v></c>
                    </row>
                  </sheetData>
                </worksheet>""",
            )
        }
        val parsed = XlsxReader.read(file).single().rows.single()
        assertEquals("2026-11-20 00:00:00", parsed[0])
        assertEquals("2026-11-20", parsed[1])
        assertEquals("1E+10000000", parsed[2])
        assertEquals("1E-10000000", parsed[3])
        assertEquals("46346", parsed[4])
    }

    @Test(expected = SpreadsheetFormatException::class)
    fun xlsxReaderRejectsSharedStringExpansionBomb() {
        val file = tempFolder.newFile("sst-bomb.xlsx")
        val bigPayload = "x".repeat(32_000)
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""",
            )
            add(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""",
            )
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="Bomb" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""",
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>
                </Relationships>""",
            )
            add(
                "xl/sharedStrings.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="1" uniqueCount="1">
                  <si><t>$bigPayload</t></si>
                </sst>""",
            )
            val rowsXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
                // 600 cells * 32,000 chars = 19,200,000 > MAX_TOTAL_EXTRACTED_CHARS (16,000,000)
                for (r in 1..60) {
                    append("<row r=\"$r\">")
                    for (c in 0 until 10) {
                        val col = ('A'.code + c).toChar()
                        append("<c r=\"$col$r\" t=\"s\"><v>0</v></c>")
                    }
                    append("</row>")
                }
                append("</sheetData></worksheet>")
            }
            add("xl/worksheets/sheet1.xml", rowsXml)
        }
        XlsxReader.read(file)
    }

    @Test
    fun csvReaderRejectsCorruptEncodingAndBareQuotesInUnquotedField() {
        val corruptUtf8Bom = tempFolder.newFile("corrupt-utf8-bom.csv")
        corruptUtf8Bom.writeBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 0xFF.toByte(), 0xFE.toByte()))
        val bomErr = runCatching { CsvReader.read(corruptUtf8Bom) }.exceptionOrNull()
        assertTrue(bomErr is SpreadsheetFormatException)

        val corruptBinary = tempFolder.newFile("corrupt-binary.csv")
        corruptBinary.writeBytes(byteArrayOf(0x80.toByte(), 0x81.toByte(), 0xFF.toByte(), 0xFE.toByte()))
        val binErr = runCatching { CsvReader.read(corruptBinary) }.exceptionOrNull()
        assertTrue(binErr is SpreadsheetFormatException)

        val bareQuoteErr = runCatching { CsvReader.parseText("a,b\"c,d\n") }.exceptionOrNull()
        assertTrue(bareQuoteErr is SpreadsheetFormatException)
    }

    @Test
    fun xlsxReaderTagsExplicitNonRmbCurrencyStylesAndKeepsRmbNumericPlain() {
        val file = tempFolder.newFile("currency-styles.xlsx")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""",
            )
            add(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""",
            )
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="Currency" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""",
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>""",
            )
            add(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <numFmts count="9">
                    <numFmt numFmtId="164" formatCode="&quot;USD &quot;#,##0.00"/>
                    <numFmt numFmtId="165" formatCode="[${'$'}USD]#,##0.00"/>
                    <numFmt numFmtId="166" formatCode="[${'$'}${'$'}-409]#,##0.00"/>
                    <numFmt numFmtId="167" formatCode="${'$'}#,##0.00"/>
                    <numFmt numFmtId="168" formatCode="[${'$'}€-2]#,##0.00"/>
                    <numFmt numFmtId="169" formatCode="[${'$'}¥-411]#,##0.00"/>
                    <numFmt numFmtId="170" formatCode="&quot;CNY&quot;#,##0.00"/>
                    <numFmt numFmtId="171" formatCode="[${'$'}¥-804]#,##0.00"/>
                    <numFmt numFmtId="172" formatCode="_ * #,##0.00_ ;_ * -#,##0.00_ ;_ * &quot;-&quot;??_ ;_ @_ "/>
                  </numFmts>
                  <cellStyleXfs count="2">
                    <xf numFmtId="0"/>
                    <xf numFmtId="164"/>
                  </cellStyleXfs>
                  <cellXfs count="12">
                    <xf numFmtId="2" applyNumberFormat="1"/>
                    <xf numFmtId="164" applyNumberFormat="1"/>
                    <xf numFmtId="165" applyNumberFormat="1"/>
                    <xf numFmtId="166" applyNumberFormat="1"/>
                    <xf numFmtId="167" applyNumberFormat="1"/>
                    <xf numFmtId="168" applyNumberFormat="1"/>
                    <xf numFmtId="169" applyNumberFormat="1"/>
                    <xf numFmtId="7" applyNumberFormat="1"/>
                    <xf numFmtId="0" xfId="1" applyNumberFormat="0"/>
                    <xf numFmtId="170" applyNumberFormat="1"/>
                    <xf numFmtId="171" applyNumberFormat="1"/>
                    <xf numFmtId="172" applyNumberFormat="1"/>
                  </cellXfs>
                </styleSheet>""",
            )
            add(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" s="0"><v>12.34</v></c>
                      <c r="B1" s="1"><v>12.34</v></c>
                      <c r="C1" s="2"><v>12.34</v></c>
                      <c r="D1" s="3"><v>12.34</v></c>
                      <c r="E1" s="4"><v>12.34</v></c>
                      <c r="F1" s="5"><v>12.34</v></c>
                      <c r="G1" s="6"><v>12.34</v></c>
                      <c r="H1" s="7"><v>12.34</v></c>
                      <c r="I1" s="8"><v>12.34</v></c>
                      <c r="J1" s="9"><v>12.34</v></c>
                      <c r="K1" s="10"><v>12.34</v></c>
                      <c r="L1" s="11"><v>12.34</v></c>
                    </row>
                  </sheetData>
                </worksheet>""",
            )
        }
        val row = XlsxReader.read(file).single().rows.single()
        assertEquals("12.34", row[0])
        assertEquals("USD 12.34", row[1])
        assertEquals("USD 12.34", row[2])
        assertEquals("$ 12.34", row[3])
        assertEquals("$ 12.34", row[4])
        assertEquals("€ 12.34", row[5])
        assertEquals("JPY 12.34", row[6])
        assertEquals("$ 12.34", row[7])
        assertEquals("USD 12.34", row[8])
        assertEquals("12.34", row[9])
        assertEquals("12.34", row[10])
        assertEquals("12.34", row[11])
    }

    @Test
    fun xlsxReaderInheritsDefaultZeroRowAndColCurrencyStylesWhenCellSOmitted() {
        val file = tempFolder.newFile("default-row-col-usd.xlsx")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""",
            )
            add(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""",
            )
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="Inherit" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""",
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>""",
            )
            add(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <numFmts count="2">
                    <numFmt numFmtId="164" formatCode="&quot;USD &quot;#,##0.00"/>
                    <numFmt numFmtId="165" formatCode="0.00"/>
                  </numFmts>
                  <cellXfs count="3">
                    <xf numFmtId="164" applyNumberFormat="1"/>
                    <xf numFmtId="165" applyNumberFormat="1"/>
                    <xf numFmtId="164" applyNumberFormat="1"/>
                  </cellXfs>
                </styleSheet>""",
            )
            add(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <cols><col min="2" max="2" style="2"/></cols>
                  <sheetData>
                    <row r="1">
                      <c r="A1"><v>12.34</v></c>
                      <c r="B1"><v>25.00</v></c>
                    </row>
                    <row r="2" s="2" customFormat="1">
                      <c r="A2"><v>35.00</v></c>
                      <c r="B2" s="1"><v>45.00</v></c>
                    </row>
                  </sheetData>
                </worksheet>""",
            )
        }
        val rows = XlsxReader.read(file).single().rows
        assertEquals("USD 12.34", rows[0][0]) // cellXfs[0] default style
        assertEquals("USD 25.00", rows[0][1]) // <col style="2">
        assertEquals("USD 35.00", rows[1][0]) // <row s="2" customFormat="1">
        assertEquals("45.00", rows[1][1]) // explicit s="1" overrides row/col style
    }

    @Test
    fun rejectsExtendedIsoNonRmbCurrencyFormatsIncludingMxnThroughRealSpreadsheetParser() {
        val xlsx = tempFolder.newFile("extended-non-rmb-mxn.xlsx")
        ZipOutputStream(xlsx.outputStream()).use { zip ->
            fun add(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""",
            )
            add(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""",
            )
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="账单明细" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""",
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>""",
            )
            add(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <numFmts count="5">
                    <numFmt numFmtId="164" formatCode="&quot;MXN &quot;0.00"/>
                    <numFmt numFmtId="165" formatCode="&quot;BRL &quot;#,##0.00"/>
                    <numFmt numFmtId="166" formatCode="&quot;TRY &quot;#,##0.00"/>
                    <numFmt numFmtId="167" formatCode="&quot;try &quot;0.00"/>
                    <numFmt numFmtId="168" formatCode="&quot;CNY &quot;#,##0.00"/>
                  </numFmts>
                  <cellXfs count="6">
                    <xf numFmtId="0" applyNumberFormat="1"/>
                    <xf numFmtId="164" applyNumberFormat="1"/>
                    <xf numFmtId="165" applyNumberFormat="1"/>
                    <xf numFmtId="166" applyNumberFormat="1"/>
                    <xf numFmtId="167" applyNumberFormat="1"/>
                    <xf numFmtId="168" applyNumberFormat="1"/>
                  </cellXfs>
                </styleSheet>""",
            )
            add(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="inlineStr"><is><t>时间</t></is></c>
                      <c r="B1" t="inlineStr"><is><t>类型</t></is></c>
                      <c r="C1" t="inlineStr"><is><t>金额</t></is></c>
                      <c r="D1" t="inlineStr"><is><t>账户</t></is></c>
                    </row>
                    <row r="2">
                      <c r="A2" t="inlineStr"><is><t>2026-11-29 18:00</t></is></c>
                      <c r="B2" t="inlineStr"><is><t>支出</t></is></c>
                      <c r="C2" s="1"><v>12.34</v></c>
                      <c r="D2" t="inlineStr"><is><t>零钱</t></is></c>
                    </row>
                    <row r="3">
                      <c r="A3" t="inlineStr"><is><t>2026-11-29 18:05</t></is></c>
                      <c r="B3" t="inlineStr"><is><t>支出</t></is></c>
                      <c r="C3" s="2"><v>45.67</v></c>
                      <c r="D3" t="inlineStr"><is><t>零钱</t></is></c>
                    </row>
                    <row r="4">
                      <c r="A4" t="inlineStr"><is><t>2026-11-29 18:10</t></is></c>
                      <c r="B4" t="inlineStr"><is><t>支出</t></is></c>
                      <c r="C4" s="3"><v>89.00</v></c>
                      <c r="D4" t="inlineStr"><is><t>零钱</t></is></c>
                    </row>
                    <row r="5">
                      <c r="A5" t="inlineStr"><is><t>2026-11-29 18:15</t></is></c>
                      <c r="B5" t="inlineStr"><is><t>支出</t></is></c>
                      <c r="C5" s="4"><v>15.00</v></c>
                      <c r="D5" t="inlineStr"><is><t>零钱</t></is></c>
                    </row>
                    <row r="6">
                      <c r="A6" t="inlineStr"><is><t>2026-11-29 18:20</t></is></c>
                      <c r="B6" t="inlineStr"><is><t>支出</t></is></c>
                      <c r="C6" s="5"><v>25.50</v></c>
                      <c r="D6" t="inlineStr"><is><t>零钱</t></is></c>
                    </row>
                  </sheetData>
                </worksheet>""",
            )
        }
        val parsed = TableImportParsers.parseSpreadsheetFile(xlsx)
        assertEquals(5, parsed.rows.size)
        // MXN, BRL, TRY must all be rejected as PARSE_ERROR with 非人民币
        for (i in 0..2) {
            assertEquals("row $i should fail currency check", ImportRowKind.PARSE_ERROR, parsed.rows[i].rawKind)
            assertTrue("row $i reason=${parsed.rows[i].reasonText}", parsed.rows[i].reasonText?.contains("非人民币") == true)
        }
        // Lowercase "try" inside format must NOT falsely fail currency detection; CNY 25.50 must parse cleanly as RMB
        assertEquals(ImportRowKind.NORMAL, parsed.rows[3].rawKind)
        assertEquals(1500L, parsed.rows[3].amountMinor)
        assertEquals(ImportRowKind.NORMAL, parsed.rows[4].rawKind)
        assertEquals(2550L, parsed.rows[4].amountMinor)
        assertEquals("RMB", if (NonRmbCurrencyDetector.detect("CNY 25.50") == null) "RMB" else "NON_RMB")
        assertEquals("MXN", NonRmbCurrencyDetector.detect("mxn 12.34"))
    }

    @Test
    fun importOperationKeysEncodeAndDecodeMerchantOrderNoLosslessly() {
        val plain = ImportOperationKeys.forPlatformRefundWithOccurrence(
            namespace = "WECHAT",
            tradeId = "420000T1",
            occurredAt = 1_760_000_000_000L,
            amountMinor = 3000L,
            occurrenceIndex = 0,
            merchantOrderNo = "M_ORDER:100%A",
        )!!
        val parsedPlain = ImportOperationKeys.parsePlatformRefundKey(plain)!!
        assertEquals("WECHAT", parsedPlain.namespace)
        assertEquals("420000T1", parsedPlain.tradeId)
        assertEquals(1_760_000_000_000L, parsedPlain.originalOccurredAt)
        assertEquals(3000L, parsedPlain.originalAmountMinor)
        assertEquals("M_ORDER:100%A", parsedPlain.merchantOrderNo)

        val percentLiteral = ImportOperationKeys.forPlatformRefundWithOccurrence(
            namespace = "WECHAT",
            tradeId = "420000T2",
            occurredAt = 1_760_000_000_000L,
            amountMinor = 2000L,
            occurrenceIndex = 2,
            merchantOrderNo = "M%3A_25",
        )!!
        val parsedPercent = ImportOperationKeys.parsePlatformRefundKey(percentLiteral)!!
        assertEquals("M%3A_25", parsedPercent.merchantOrderNo)

        val legacyWithoutMerchant = ImportOperationKeys.forPlatformRefundWithOccurrence(
            namespace = "WECHAT",
            tradeId = "420000T3",
            occurredAt = 1_760_000_000_000L,
            amountMinor = 1000L,
            occurrenceIndex = 0,
            merchantOrderNo = null,
        )!!
        assertEquals("import:wechat:refund:420000T3:p:1760000000000:1000", legacyWithoutMerchant)
        assertEquals(null, ImportOperationKeys.parsePlatformRefundKey(legacyWithoutMerchant)?.merchantOrderNo)

        // P1 #1: merchantOrderNo equal to tradeId must STILL encode :m: segment
        val equalIds = ImportOperationKeys.forPlatformRefundWithOccurrence(
            namespace = "WECHAT",
            tradeId = "SAME_M_100",
            occurredAt = 1_760_000_000_000L,
            amountMinor = 4000L,
            occurrenceIndex = 0,
            merchantOrderNo = "SAME_M_100",
        )!!
        val parsedEqual = ImportOperationKeys.parsePlatformRefundKey(equalIds)!!
        assertEquals("SAME_M_100", parsedEqual.tradeId)
        assertEquals("SAME_M_100", parsedEqual.merchantOrderNo)

        // P1 #1: merchant-only refund key (blank official tradeId, valid merchantOrderNo)
        val merchantOnly = ImportOperationKeys.forPlatformRefundMerchantOnly(
            namespace = "WECHAT",
            merchantOrderNo = "M_ORDER:100%A",
            occurredAt = 1_760_000_000_000L,
            amountMinor = 3000L,
            occurrenceIndex = 0,
        )!!
        assertEquals("import:wechat:refund::p:1760000000000:3000:0:m:M_ORDER%3A100%25A", merchantOnly)
        val parsedMerchantOnly = ImportOperationKeys.parsePlatformRefundKey(merchantOnly)!!
        assertEquals("WECHAT", parsedMerchantOnly.namespace)
        assertEquals(null, parsedMerchantOnly.tradeId)
        assertEquals(3000L, parsedMerchantOnly.originalAmountMinor)
        assertEquals("M_ORDER:100%A", parsedMerchantOnly.merchantOrderNo)
        assertEquals(null, ImportOperationKeys.extractPlatformRefundTrade(merchantOnly))
    }

    @Test
    fun rejectsArbitraryCurrencySymbolsCostDollarAndUppercaseAllWhileKeepingRmbAndJpyContext() {
        val xlsx = tempFolder.newFile("round10-symbols-currency.xlsx")
        ZipOutputStream(xlsx.outputStream()).use { zip ->
            fun add(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""",
            )
            add(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""",
            )
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="账单明细" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""",
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>""",
            )
            add(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <numFmts count="8">
                    <numFmt numFmtId="164" formatCode="&quot;₣ &quot;0.00"/>
                    <numFmt numFmtId="165" formatCode="&quot;Cost$ &quot;0.00"/>
                    <numFmt numFmtId="166" formatCode="&quot;ALL &quot;0.00"/>
                    <numFmt numFmtId="167" formatCode="[$¥-411]#,##0.00"/>
                    <numFmt numFmtId="168" formatCode="[$¥-804]#,##0.00"/>
                    <numFmt numFmtId="169" formatCode="&quot;¥ &quot;0.00"/>
                    <numFmt numFmtId="170" formatCode="&quot;￥&quot;#,##0.00"/>
                    <numFmt numFmtId="171" formatCode="&quot;all &quot;0.00"/>
                  </numFmts>
                  <cellXfs count="9">
                    <xf numFmtId="0" applyNumberFormat="1"/>
                    <xf numFmtId="164" applyNumberFormat="1"/>
                    <xf numFmtId="165" applyNumberFormat="1"/>
                    <xf numFmtId="166" applyNumberFormat="1"/>
                    <xf numFmtId="167" applyNumberFormat="1"/>
                    <xf numFmtId="168" applyNumberFormat="1"/>
                    <xf numFmtId="169" applyNumberFormat="1"/>
                    <xf numFmtId="170" applyNumberFormat="1"/>
                    <xf numFmtId="171" applyNumberFormat="1"/>
                  </cellXfs>
                </styleSheet>""",
            )
            add(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="inlineStr"><is><t>时间</t></is></c>
                      <c r="B1" t="inlineStr"><is><t>类型</t></is></c>
                      <c r="C1" t="inlineStr"><is><t>金额</t></is></c>
                      <c r="D1" t="inlineStr"><is><t>账户</t></is></c>
                    </row>
                    <row r="2"><c r="A2" t="inlineStr"><is><t>2026-11-29 18:00</t></is></c><c r="B2" t="inlineStr"><is><t>支出</t></is></c><c r="C2" s="1"><v>12.34</v></c><c r="D2" t="inlineStr"><is><t>零钱</t></is></c></row>
                    <row r="3"><c r="A3" t="inlineStr"><is><t>2026-11-29 18:05</t></is></c><c r="B3" t="inlineStr"><is><t>支出</t></is></c><c r="C3" s="2"><v>12.34</v></c><c r="D3" t="inlineStr"><is><t>零钱</t></is></c></row>
                    <row r="4"><c r="A4" t="inlineStr"><is><t>2026-11-29 18:10</t></is></c><c r="B4" t="inlineStr"><is><t>支出</t></is></c><c r="C4" s="3"><v>12.34</v></c><c r="D4" t="inlineStr"><is><t>零钱</t></is></c></row>
                    <row r="5"><c r="A5" t="inlineStr"><is><t>2026-11-29 18:15</t></is></c><c r="B5" t="inlineStr"><is><t>支出</t></is></c><c r="C5" s="4"><v>12.34</v></c><c r="D5" t="inlineStr"><is><t>零钱</t></is></c></row>
                    <row r="6"><c r="A6" t="inlineStr"><is><t>2026-11-29 18:20</t></is></c><c r="B6" t="inlineStr"><is><t>支出</t></is></c><c r="C6" s="5"><v>12.34</v></c><c r="D6" t="inlineStr"><is><t>零钱</t></is></c></row>
                    <row r="7"><c r="A7" t="inlineStr"><is><t>2026-11-29 18:25</t></is></c><c r="B7" t="inlineStr"><is><t>支出</t></is></c><c r="C7" s="6"><v>12.34</v></c><c r="D7" t="inlineStr"><is><t>零钱</t></is></c></row>
                    <row r="8"><c r="A8" t="inlineStr"><is><t>2026-11-29 18:30</t></is></c><c r="B8" t="inlineStr"><is><t>支出</t></is></c><c r="C8" s="7"><v>12.34</v></c><c r="D8" t="inlineStr"><is><t>零钱</t></is></c></row>
                    <row r="9"><c r="A9" t="inlineStr"><is><t>2026-11-29 18:35</t></is></c><c r="B9" t="inlineStr"><is><t>支出</t></is></c><c r="C9" s="8"><v>12.34</v></c><c r="D9" t="inlineStr"><is><t>零钱</t></is></c></row>
                  </sheetData>
                </worksheet>""",
            )
        }
        val parsed = TableImportParsers.parseSpreadsheetFile(xlsx)
        assertEquals(8, parsed.rows.size)
        // Rows 0..3 ("₣ ", "Cost$ ", "ALL ", [$¥-411] JPY) must fail as PARSE_ERROR with 非人民币
        for (i in 0..3) {
            assertEquals("row $i must be PARSE_ERROR", ImportRowKind.PARSE_ERROR, parsed.rows[i].rawKind)
            assertTrue("row $i reason=${parsed.rows[i].reasonText}", parsed.rows[i].reasonText?.contains("非人民币") == true)
        }
        // Rows 4..7 ([$¥-804], "¥ ", "￥", lowercase "all ") must pass cleanly as RMB 12.34
        for (i in 4..7) {
            assertEquals("row $i should pass as RMB", ImportRowKind.NORMAL, parsed.rows[i].rawKind)
            assertEquals(1234L, parsed.rows[i].amountMinor)
        }
    }

    @Test
    fun importOperationKeysRoundTripWithMerchantOrderAndAlipayOriginEvidence() {
        val plain = ImportOperationKeys.forPlatformTradeWithMerchant("WECHAT", "420000WX0001", null)
        assertEquals("import:wechat:trade:420000WX0001", plain)
        assertEquals(ParsedPlatformTradeKey("WECHAT", "420000WX0001", null), ImportOperationKeys.parsePlatformTradeKey(plain!!))
        assertEquals("WECHAT" to "420000WX0001", ImportOperationKeys.extractPlatformTrade(plain))

        val withMerchant = ImportOperationKeys.forPlatformTradeWithMerchant("WECHAT", "420000WX0001", "M:100%A")
        assertEquals("import:wechat:trade:420000WX0001:m:M%3A100%25A", withMerchant)
        assertEquals(ParsedPlatformTradeKey("WECHAT", "420000WX0001", "M:100%A"), ImportOperationKeys.parsePlatformTradeKey(withMerchant!!))
        assertEquals("WECHAT" to "420000WX0001", ImportOperationKeys.extractPlatformTrade(withMerchant))

        val aliWithMerchant = ImportOperationKeys.forPlatformTradeWithMerchant("ALIPAY", "20261129ALI_A", "M_ALI_1")
        assertEquals(ParsedPlatformTradeKey("ALIPAY", "20261129ALI_A", "M_ALI_1"), ImportOperationKeys.parsePlatformTradeKey(aliWithMerchant!!))

        val derivedA = AlipayOriginEvidence(derivedOrigins = setOf("20261129ALI_A"))
        assertTrue(ImportOperationKeys.alipayOriginsConflict(derivedA, AlipayOriginEvidence(rawTradeIds = setOf("20261129ALI"))))
        assertFalse(ImportOperationKeys.alipayOriginsConflict(derivedA, AlipayOriginEvidence(rawTradeIds = setOf("20261129ALI_A"))))
        assertTrue(ImportOperationKeys.alipayOriginsConflict(derivedA, AlipayOriginEvidence(rawTradeIds = setOf("20261129ALI_B"))))
        assertTrue(ImportOperationKeys.alipayOriginsConflict(derivedA, AlipayOriginEvidence(derivedOrigins = setOf("20261129ALI"))))
        assertFalse(ImportOperationKeys.alipayOriginsConflict(derivedA, AlipayOriginEvidence(derivedOrigins = setOf("20261129ALI_A"))))

        val rawR1 = AlipayOriginEvidence(rawTradeIds = setOf("20261129ALI_A_R1"))
        assertFalse(ImportOperationKeys.alipayOriginsConflict(rawR1, AlipayOriginEvidence(rawTradeIds = setOf("20261129ALI_A"))))
        assertTrue(ImportOperationKeys.alipayOriginsConflict(rawR1, AlipayOriginEvidence(rawTradeIds = setOf("20261129ALI"))))
    }

    @Test
    fun preservesMillisecondsInExcelSerialDatesWithoutRoundingIntoNextDay() {
        assertEquals(
            "2026-11-20 23:59:59.800",
            XlsxReader.formatExcelSerialDate(BigDecimal("46346.999997685185"), date1904 = false, includeTimeOnMidnight = true),
        )
        assertEquals(
            "2026-11-30 23:59:59.800",
            XlsxReader.formatExcelSerialDate(BigDecimal("46356.999997685185"), date1904 = false, includeTimeOnMidnight = true),
        )
        assertEquals(
            "2026-11-20 12:30:00",
            XlsxReader.formatExcelSerialDate(BigDecimal("46346.520833333336"), date1904 = false, includeTimeOnMidnight = true),
        )

        val xlsx = tempFolder.newFile("millis-month-end.xlsx")
        ZipOutputStream(xlsx.outputStream()).use { zip ->
            fun add(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""",
            )
            add(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""",
            )
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="账单明细" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""",
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>""",
            )
            add(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <numFmts count="1">
                    <numFmt numFmtId="164" formatCode="yyyy-mm-dd hh:mm:ss.000"/>
                  </numFmts>
                  <cellXfs count="2">
                    <xf numFmtId="0"/>
                    <xf numFmtId="164" applyNumberFormat="1"/>
                  </cellXfs>
                </styleSheet>""",
            )
            add(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="inlineStr"><is><t>时间</t></is></c>
                      <c r="B1" t="inlineStr"><is><t>类型</t></is></c>
                      <c r="C1" t="inlineStr"><is><t>金额</t></is></c>
                      <c r="D1" t="inlineStr"><is><t>账户</t></is></c>
                    </row>
                    <row r="2">
                      <c r="A2" s="1"><v>46356.999997685185</v></c>
                      <c r="B2" t="inlineStr"><is><t>支出</t></is></c>
                      <c r="C2"><v>19.90</v></c>
                      <c r="D2" t="inlineStr"><is><t>零钱</t></is></c>
                    </row>
                  </sheetData>
                </worksheet>""",
            )
        }
        val parsed = TableImportParsers.parseSpreadsheetFile(xlsx)
        val row = parsed.rows.single()
        assertEquals(ImportRowKind.NORMAL, row.rawKind)
        assertEquals("EXACT", row.timePrecision)
        val dt = java.time.Instant.ofEpochMilli(row.occurredAt).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()
        assertEquals(2026, dt.year)
        assertEquals(11, dt.monthValue)
        assertEquals(30, dt.dayOfMonth)
        assertEquals(23, dt.hour)
        assertEquals(59, dt.minute)
        assertEquals(59, dt.second)
    }
}
