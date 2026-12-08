package dev.count.ledger.spreadsheet

import dev.count.ledger.core.Money
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.time.temporal.ChronoField
import java.util.Locale

object TableImportParsers {
    private val tail4Regex = Regex("""(?<!\d)\d{4}(?!\d)""")
    private val tagSplitRegex = Regex("""[,，、]+""")
    internal val statusTokenSplitRegex = Regex("""[·|｜;；,，]+""")
    private val blankTokens = setOf("", "/", "-", "--", "无")
    private val creditChannelKeywords = listOf(
        "花呗", "借呗", "信用卡", "贷记卡", "分付", "白条", "月付", "先用后付", "信用购",
    )
    private val failedStatusKeywords = listOf(
        "交易关闭", "支付失败", "付款失败", "已撤销", "等待付款", "待付款", "超时关闭", "未支付",
    )
    private val pendingOrFailedRefundKeywords = listOf(
        "退款中", "退款处理中", "退款申请中", "退款受理中", "退款审核中", "售后处理中",
        "等待退款", "退款关闭", "退款取消", "退款撤销", "已关闭", "已取消",
        "退回中", "退还中", "待退款", "退款失败", "退回失败", "审核中", "处理中",
    )
    private val currencyColumnNames = setOf(
        "币种", "货币", "货币类型", "交易币种", "结算币种",
        "原币种", "原始币种", "支付币种", "账单币种", "入账币种", "币别",
        "currency", "currencycode", "currency_code", "ccy",
    )
    private val rmbCurrencyColumnTokens = setOf(
        "cny", "rmb", "cnh", "人民币", "人民币元", "中国人民币", "元",
        "¥", "￥", "cn¥", "cn￥", "rmb¥", "rmb￥", "cny¥", "cny￥",
        "人民币(cny)", "人民币(rmb)", "cny(人民币)", "rmb(人民币)",
        "人民币/cny", "cny/人民币", "人民币/rmb", "rmb/人民币",
        "cny-人民币", "rmb-人民币", "人民币-cny", "人民币-rmb",
        "chineseyuan", "renminbi", "yuan",
    )
    private val currencyHeaderSeparators = Regex(
        """[\p{P}\p{S}\p{Z}\s]+""",
    )
    private val nonCurrencySpaceSuffixTokens = setOf(
        "rate", "rates", "fx", "exchange", "exchangerate", "conversion",
        "symbol", "symbols", "sign", "name", "names", "format",
        "amount", "amounts", "value", "total", "fee", "fees", "tax",
        "汇率", "折算", "折算率", "换算", "符号", "名称", "金额", "手续费",
    )
    private val countKnownColumns = setOf(
        "时间", "类型", "大类", "小类", "金额", "原始金额", "账户", "转入账户",
        "商户", "标签", "优惠额", "消费地点", "状态标记", "不计入收支", "不计入预算", "备注",
    )
    private val wechatKnownColumns = setOf(
        "交易时间", "交易类型", "交易对方", "商品", "收/支", "金额(元)", "金额（元）", "金额",
        "支付方式", "当前状态", "交易状态", "交易单号", "商户单号", "备注",
    )
    private val alipayKnownColumns = setOf(
        "交易时间", "付款时间", "交易创建时间", "交易分类", "交易对方", "对方账号", "商品说明", "商品名称",
        "收/支", "类型", "金额", "金额(元)", "金额（元）", "收/付款方式", "付款方式",
        "交易状态", "资金状态", "交易订单号", "交易号", "商家订单号", "备注",
    )
    private class NonRmbCurrencyException(message: String) : IllegalArgumentException(message)

    private val strictMoneyCommaRegex = Regex("""^[+-]?(?:0|[1-9]\d{0,2})(?:,\d{3})+(?:\.\d{1,2})?$""")
    private val strictMoneyPlainRegex = Regex("""^[+-]?(?:\d+(?:\.\d{1,2})?|\.\d{1,2})$""")
    private val offsetExactParsers = listOf(
        DateTimeFormatterBuilder()
            .appendPattern("uuuu-M-d H:mm:ss")
            .optionalStart()
            .appendFraction(ChronoField.MILLI_OF_SECOND, 1, 3, true)
            .optionalEnd()
            .appendPattern("XXX")
            .toFormatter(Locale.US)
            .withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("uuuu/M/d H:mm:ssXXX", Locale.US).withResolverStyle(ResolverStyle.STRICT),
    )
    private val offsetMinuteParsers = listOf(
        DateTimeFormatter.ofPattern("uuuu-M-d H:mmXXX", Locale.US).withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("uuuu/M/d H:mmXXX", Locale.US).withResolverStyle(ResolverStyle.STRICT),
    )
    private val dateTimeExactParsers = listOf(
        DateTimeFormatter.ofPattern("uuuu-M-d H:mm:ss", Locale.US).withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("uuuu/M/d H:mm:ss", Locale.US).withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("uuuu.M.d H:mm:ss", Locale.US).withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatterBuilder()
            .appendPattern("uuuu-M-d H:mm:ss")
            .appendFraction(ChronoField.MILLI_OF_SECOND, 1, 3, true)
            .toFormatter(Locale.US)
            .withResolverStyle(ResolverStyle.STRICT),
    )
    private val dateTimeMinuteParsers = listOf(
        DateTimeFormatter.ofPattern("uuuu-M-d H:mm", Locale.US).withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("uuuu/M/d H:mm", Locale.US).withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("uuuu.M.d H:mm", Locale.US).withResolverStyle(ResolverStyle.STRICT),
    )
    private val dateOnlyParsers = listOf(
        DateTimeFormatter.ofPattern("uuuu-M-d", Locale.US).withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("uuuu/M/d", Locale.US).withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("uuuu.M.d", Locale.US).withResolverStyle(ResolverStyle.STRICT),
    )

    private val countTypeLabels = mapOf(
        "支出" to "EXPENSE",
        "收入" to "INCOME",
        "转账" to "TRANSFER",
        "余额调整" to "ADJUSTMENT",
        "退款" to "REFUND",
        "商品返利" to "REBATE",
        "报销到账" to "REIMBURSEMENT",
        "aa回款" to "AA_RECEIPT",
        "aa 回款" to "AA_RECEIPT",
    )

    fun parseSpreadsheetFile(file: File, displayName: String? = null): ParsedSpreadsheet {
        if (!file.exists()) throw SpreadsheetFormatException("找不到要导入的表格文件")
        if (file.length() > SpreadsheetLimits.MAX_FILE_BYTES) {
            throw SpreadsheetFormatException("表格文件大小超过上限（最大 ${SpreadsheetLimits.MAX_FILE_BYTES / (1024 * 1024)} MiB）")
        }
        val effectiveName = displayName?.takeIf { it.isNotBlank() } ?: file.name
        val isXlsx = isZipFile(file) || effectiveName.endsWith(".xlsx", ignoreCase = true)
        val sheets = if (isXlsx) {
            XlsxReader.read(file)
        } else {
            listOf(CsvReader.readSheet(file))
        }
        return parseSheets(sheets, effectiveName)
    }

    internal fun parseSheets(sheets: List<ParsedXlsxSheet>, fileName: String): ParsedSpreadsheet {
        if (sheets.isEmpty()) throw SpreadsheetFormatException("表格文件不包含任何工作表")
        val recognized = ArrayList<Pair<ParsedXlsxSheet, DetectedHeader>>()
        for (sheet in sheets) {
            val detected = detectHeader(sheet.rows) ?: continue
            recognized.add(sheet to detected)
        }
        if (recognized.isEmpty()) {
            throw SpreadsheetFormatException("未能识别表格表头，请确认文件为 Count 标准模板、微信支付账单或支付宝账单")
        }
        val populated = recognized.filter { (sheet, header) -> hasDataRows(sheet, header) }
        if (populated.isEmpty()) {
            throw SpreadsheetFormatException("表格中未找到任何账单数据行")
        }
        val (firstSheet, firstHeader) = populated.first()
        val skippedRecognizedSheetNames = populated.drop(1).map { it.first.name }
        return parseSheetWithHeader(
            sheet = firstSheet,
            header = firstHeader,
            fileName = fileName,
            totalSheetCount = sheets.size,
            skippedRecognizedSheetNames = skippedRecognizedSheetNames,
        )
    }

    private fun recognizedBillColumnIndices(
        sheet: ParsedXlsxSheet,
        header: DetectedHeader,
        currencyColIndices: List<Int> = emptyList(),
    ): Set<Int> {
        val knownNames = when (header.format) {
            ImportSourceFormat.COUNT_TEMPLATE -> countKnownColumns
            ImportSourceFormat.WECHAT_PAY -> wechatKnownColumns
            ImportSourceFormat.ALIPAY -> alipayKnownColumns
        }
        val headerCells = sheet.rows.getOrNull(header.headerRowIndex).orEmpty()
        val result = LinkedHashSet<Int>()
        for ((idx, cell) in headerCells.withIndex()) {
            val norm = normalizeHeaderCell(cell)
            if (norm in knownNames || isCurrencyColumnHeader(cell)) {
                result.add(idx)
            }
        }
        result.addAll(currencyColIndices)
        return result
    }

    private fun hasDataRows(sheet: ParsedXlsxSheet, header: DetectedHeader): Boolean {
        val recognizedCols = recognizedBillColumnIndices(sheet, header)
        for (rawRow in sheet.rows.drop(header.headerRowIndex + 1)) {
            val cleaned = rawRow.map { cleanCell(it) }
            if (isBillDataRow(cleaned, recognizedCols, header.format)) return true
        }
        return false
    }

    private fun isZipFile(file: File): Boolean {
        if (file.length() < 4L) return false
        return runCatching {
            file.inputStream().use { input ->
                val header = ByteArray(4)
                val read = input.read(header)
                read >= 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()
            }
        }.getOrDefault(false)
    }

    private data class DetectedHeader(
        val format: ImportSourceFormat,
        val headerRowIndex: Int,
        val columns: Map<String, Int>,
    )

    private fun detectHeader(rows: List<List<String>>): DetectedHeader? {
        val scanLimit = minOf(rows.size, 30)
        val preambleRows = rows.take(scanLimit)
        val hasWeChatPreamble = preambleContains(preambleRows, "微信支付账单")
        val hasAlipayPreamble = preambleContains(preambleRows, "支付宝")
        for (rowIndex in 0 until scanLimit) {
            val cells = rows[rowIndex].map { normalizeHeaderCell(it) }
            if (cells.all { it.isEmpty() }) continue
            val colMap = buildColumnMap(cells)
            if (isWeChatHeader(colMap, hasWeChatPreamble)) {
                return DetectedHeader(ImportSourceFormat.WECHAT_PAY, rowIndex, colMap)
            }
            if (isAlipayHeader(colMap, hasAlipayPreamble)) {
                return DetectedHeader(ImportSourceFormat.ALIPAY, rowIndex, colMap)
            }
            if (isCountHeader(colMap)) {
                return DetectedHeader(ImportSourceFormat.COUNT_TEMPLATE, rowIndex, colMap)
            }
        }
        return null
    }

    private fun preambleContains(rows: List<List<String>>, keyword: String): Boolean {
        for (row in rows) {
            for (cell in row) {
                val sample = if (cell.length > 512) cell.substring(0, 512) else cell
                if (sample.contains(keyword)) return true
            }
        }
        return false
    }

    private fun buildColumnMap(normalizedCells: List<String>): Map<String, Int> {
        val map = LinkedHashMap<String, Int>()
        normalizedCells.forEachIndexed { idx, name ->
            if (name.isNotEmpty() && !map.containsKey(name)) {
                map[name] = idx
            }
        }
        return map
    }

    private fun isCountHeader(cols: Map<String, Int>): Boolean =
        "时间" in cols && "类型" in cols && "账户" in cols && ("金额" in cols || "原始金额" in cols)

    private fun isWeChatHeader(cols: Map<String, Int>, hasWeChatPreamble: Boolean): Boolean {
        val hasTime = "交易时间" in cols
        val hasDir = "收/支" in cols
        val hasPay = "支付方式" in cols
        val hasTradeId = "交易单号" in cols
        val hasAmount = "金额(元)" in cols || "金额（元）" in cols || "金额" in cols
        return hasTime && hasDir && hasAmount && (hasPay || hasTradeId || hasWeChatPreamble)
    }

    private fun isAlipayHeader(cols: Map<String, Int>, hasAlipayPreamble: Boolean): Boolean {
        val hasTime = "交易时间" in cols || "交易创建时间" in cols || "付款时间" in cols
        val hasDir = "收/支" in cols || "类型" in cols
        val hasAlipaySpecific = "收/付款方式" in cols ||
            "交易订单号" in cols ||
            "商家订单号" in cols ||
            "交易号" in cols ||
            "商品说明" in cols ||
            "资金状态" in cols ||
            hasAlipayPreamble
        val hasAmount = "金额" in cols || "金额(元)" in cols || "金额（元）" in cols
        return hasTime && hasDir && hasAmount && hasAlipaySpecific && "支付方式" !in cols
    }

    private fun isCurrencyColumnHeader(rawHeader: String): Boolean {
        val header = cleanCell(rawHeader).lowercase(Locale.ROOT)
        val tokens = currencyHeaderSeparators.split(header).filter { it.isNotEmpty() }
        if (tokens.joinToString("") in currencyColumnNames) return true
        val suffixIndex = when {
            tokens.size >= 3 && (tokens[0] + tokens[1]) in currencyColumnNames -> 2
            tokens.size >= 2 && tokens[0] in currencyColumnNames -> 1
            else -> return false
        }
        val suffixTokens = tokens.drop(suffixIndex)
        val suffix = suffixTokens.joinToString("")
        return suffixTokens.none { it in nonCurrencySpaceSuffixTokens || it.endsWith("汇率") } &&
            suffix !in nonCurrencySpaceSuffixTokens &&
            !suffix.endsWith("汇率")
    }

    private fun findNonRmbCurrencyColumnValue(
        cleanedRow: List<String>,
        currencyColIndices: List<Int>,
    ): String? {
        for (idx in currencyColIndices) {
            val raw = nonBlankValue(cleanedRow.getOrNull(idx).orEmpty()) ?: continue
            val normalized = raw
                .replace(" ", "")
                .replace("\u3000", "")
                .replace("（", "(")
                .replace("）", ")")
                .replace("／", "/")
                .replace("－", "-")
                .replace("—", "-")
                .replace("–", "-")
                .lowercase(Locale.ROOT)
            if (normalized !in rmbCurrencyColumnTokens) {
                return raw
            }
        }
        return null
    }

    private fun parseSheetWithHeader(
        sheet: ParsedXlsxSheet,
        header: DetectedHeader,
        fileName: String,
        totalSheetCount: Int = 1,
        skippedRecognizedSheetNames: List<String> = emptyList(),
    ): ParsedSpreadsheet {
        val currencyColIndices = sheet.rows[header.headerRowIndex].mapIndexedNotNull { idx, h ->
            if (isCurrencyColumnHeader(h)) idx else null
        }
        val recognizedCols = recognizedBillColumnIndices(sheet, header, currencyColIndices)
        val dataRows = sheet.rows.drop(header.headerRowIndex + 1)
        val parsed = ArrayList<ParsedImportRow>(dataRows.size)
        var logicalRowIndex = 0
        dataRows.forEachIndexed { offset, rawRow ->
            val cleaned = rawRow.map { cleanCell(it) }
            if (!isBillDataRow(cleaned, recognizedCols, header.format)) return@forEachIndexed
            val physicalIdx = header.headerRowIndex + 1 + offset
            val sourceLineNumber = sheet.rowNumbers.getOrNull(physicalIdx) ?: (physicalIdx + 1)
            val row = when (header.format) {
                ImportSourceFormat.COUNT_TEMPLATE -> parseCountRow(logicalRowIndex, sourceLineNumber, cleaned, header.columns)
                ImportSourceFormat.WECHAT_PAY -> parseWeChatRow(logicalRowIndex, sourceLineNumber, cleaned, header.columns)
                ImportSourceFormat.ALIPAY -> parseAlipayRow(logicalRowIndex, sourceLineNumber, cleaned, header.columns)
            }
            val nonRmbCurrencyVal = findNonRmbCurrencyColumnValue(cleaned, currencyColIndices)
            val finalRow = if (nonRmbCurrencyVal != null && row.rawKind != ImportRowKind.PARSE_ERROR) {
                val fallbackTime = firstNonBlankCol(
                    cleaned,
                    header.columns,
                    "时间", "交易时间", "付款时间", "交易创建时间",
                )
                errorRow(
                    rowIndex = logicalRowIndex,
                    lineNumber = sourceLineNumber,
                    timeText = fallbackTime,
                    merchant = row.merchant,
                    accountRaw = row.accountRaw,
                    reason = "币种列包含非人民币币种「$nonRmbCurrencyVal」（当前账本仅支持人民币）",
                )
            } else {
                row
            }
            parsed.add(finalRow)
            logicalRowIndex++
        }
        if (parsed.isEmpty()) {
            throw SpreadsheetFormatException("表格中未找到任何账单数据行")
        }
        return ParsedSpreadsheet(
            format = header.format,
            fileName = fileName,
            sheetName = sheet.name,
            rows = parsed,
            totalSheetCount = totalSheetCount,
            skippedRecognizedSheetNames = skippedRecognizedSheetNames,
        )
    }

    private fun isBillDataRow(cells: List<String>, recognizedCols: Set<Int>, format: ImportSourceFormat): Boolean {
        val first = cells.firstOrNull().orEmpty()
        val hasFooterMarker = format != ImportSourceFormat.COUNT_TEMPLATE && (
            first.startsWith("--------") ||
                first.startsWith("共") && (first.contains("笔记录") || first.contains("交易笔数")) ||
                first.startsWith("导出时间") ||
                first.startsWith("特别提示")
            )
        // A platform footer can occupy the first column. Keep rows with other populated bill fields.
        return recognizedCols.any { idx ->
            (!hasFooterMarker || idx != 0) && cells.getOrNull(idx).orEmpty().isNotEmpty()
        }
    }

    private fun firstNonEmptyCol(row: List<String>, cols: Map<String, Int>, vararg names: String): String =
        names.firstNotNullOfOrNull { name ->
            cols[name]?.let { idx -> row.getOrNull(idx) }?.takeIf { it.isNotEmpty() }
        }.orEmpty()

    private fun firstNonBlankCol(row: List<String>, cols: Map<String, Int>, vararg names: String): String =
        names.firstNotNullOfOrNull { name ->
            cols[name]?.let { idx -> row.getOrNull(idx) }?.let(::nonBlankValue)
        }.orEmpty()

    private fun parseCountRow(
        rowIndex: Int,
        lineNumber: Int,
        row: List<String>,
        cols: Map<String, Int>,
    ): ParsedImportRow {
        fun col(vararg names: String): String = firstNonEmptyCol(row, cols, *names)

        val timeText = col("时间")
        val typeText = col("类型")
        val majorCategory = nonBlankValue(col("大类"))
        val minorCategory = nonBlankValue(col("小类"))
        val amountText = col("金额", "原始金额")
        val accountRaw = nonBlankValue(col("账户"))
        val targetAccountRaw = nonBlankValue(col("转入账户"))
        val merchant = nonBlankValue(col("商户"))
        val tagsText = col("标签")
        val discountText = col("优惠额")
        val locationText = nonBlankValue(col("消费地点"))
        val statusFlagsText = col("状态标记")
        val excludeStatsText = col("不计入收支")
        val excludeBudgetText = col("不计入预算")
        val note = nonBlankValue(col("备注"))

        val type = countTypeLabels[typeText.lowercase(Locale.ROOT)]
        if (type == null) {
            return errorRow(rowIndex, lineNumber, timeText, merchant, accountRaw, "不支持的账单类型「$typeText」")
        }

        val parsedTime = parseDateTime(timeText)
            ?: return errorRow(rowIndex, lineNumber, timeText, merchant, accountRaw, "时间格式无效「$timeText」")

        val amountMinor = try {
            parseMoneyText(amountText)
        } catch (e: NonRmbCurrencyException) {
            return errorRow(rowIndex, lineNumber, timeText, merchant, accountRaw, e.message ?: "金额包含非人民币币种「$amountText」")
        } catch (e: Exception) {
            return errorRow(rowIndex, lineNumber, timeText, merchant, accountRaw, "金额格式无效「$amountText」")
        }
        if (type == "ADJUSTMENT" && amountMinor == 0L) {
            return errorRow(rowIndex, lineNumber, timeText, merchant, accountRaw, "余额调整金额不能为 0")
        }
        if (type != "ADJUSTMENT" && amountMinor <= 0L) {
            return errorRow(rowIndex, lineNumber, timeText, merchant, accountRaw, "金额必须大于 0")
        }

        val discountMinor = if (discountText.isEmpty()) {
            0L
        } else {
            try {
                parseMoneyText(discountText).also { require(it >= 0L) }
            } catch (e: NonRmbCurrencyException) {
                return errorRow(
                    rowIndex,
                    lineNumber,
                    timeText,
                    merchant,
                    accountRaw,
                    "优惠额包含非人民币币种「$discountText」（当前账本仅支持人民币）",
                )
            } catch (_: Exception) {
                return errorRow(rowIndex, lineNumber, timeText, merchant, accountRaw, "优惠额格式无效「$discountText」")
            }
        }

        val statusTokens = statusFlagsText.split(statusTokenSplitRegex).map { it.trim() }.filter { it.isNotEmpty() }
        val fixedStatusTokens = statusTokens
            .filterNot { it.startsWith("归类收入:") || it.startsWith("归类收入：") }
            .toSet()
        val isDeletedInExport = "已删除" in fixedStatusTokens
        val isCredit = !isDeletedInExport && (
            isCreditChannelHint(accountRaw) ||
                (type == "TRANSFER" && isCreditChannelHint(targetAccountRaw))
            )
        val excludeStats = parseBoolFlag(excludeStatsText) ||
            "不计收支" in fixedStatusTokens || "不计入收支" in fixedStatusTokens
        val excludeBudget = parseBoolFlag(excludeBudgetText) ||
            "不计预算" in fixedStatusTokens || "不计入预算" in fixedStatusTokens
        val normalizedExcludeStats = if (type in setOf("EXPENSE", "INCOME")) excludeStats else false
        val normalizedExcludeBudget = if (type == "EXPENSE") excludeBudget else false

        val tags = tagsText.split(tagSplitRegex).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val hasUntrustedRefundTime = !isDeletedInExport &&
            type in setOf("REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT") &&
            "退款时间待核对" in fixedStatusTokens
        val rawKind = when {
            isDeletedInExport -> ImportRowKind.FAILED_CLOSED
            isCredit -> ImportRowKind.CREDIT_CHANNEL
            hasUntrustedRefundTime -> ImportRowKind.SUSPECTED_DUPLICATE
            type == "REFUND" -> ImportRowKind.REFUND
            else -> ImportRowKind.NORMAL
        }
        val reason = when {
            isDeletedInExport -> "导出文件中的已删除账单"
            isCredit && hasUntrustedRefundTime ->
                "账户名称包含信用渠道关键词，第一版仅限改选已有资产账户后导入 · 历史记录缺少可信退款时间证据，请核对时间"
            isCredit -> "账户名称包含信用渠道关键词，第一版仅限改选已有资产账户后导入"
            hasUntrustedRefundTime -> "历史记录缺少可信退款时间证据，已默认取消勾选，请核对时间后再勾选导入"
            else -> null
        }

        return ParsedImportRow(
            rowIndex = rowIndex,
            sourceRowNumber = lineNumber,
            rawKind = rawKind,
            type = type,
            occurredAt = parsedTime.occurredAt,
            utcOffsetMin = parsedTime.utcOffsetMin,
            timePrecision = parsedTime.timePrecision,
            amountMinor = amountMinor,
            discountMinor = discountMinor,
            accountRaw = accountRaw,
            targetAccountRaw = targetAccountRaw,
            majorCategoryRaw = if (type in setOf("EXPENSE", "INCOME")) majorCategory else null,
            minorCategoryRaw = if (type in setOf("EXPENSE", "INCOME")) minorCategory else null,
            merchant = merchant,
            note = note,
            locationText = locationText,
            tags = tags,
            excludeFromStats = normalizedExcludeStats,
            excludeFromBudget = normalizedExcludeBudget,
            isCreditChannel = isCredit,
            rawStatusText = statusFlagsText.ifEmpty { null },
            reasonText = reason,
        )
    }

    private fun parseWeChatRow(
        rowIndex: Int,
        lineNumber: Int,
        row: List<String>,
        cols: Map<String, Int>,
    ): ParsedImportRow {
        fun col(vararg names: String): String = firstNonEmptyCol(row, cols, *names)

        val timeText = firstNonBlankCol(row, cols, "交易时间")
        val txTypeRaw = col("交易类型")
        val counterparty = nonBlankValue(col("交易对方"))
        val product = nonBlankValue(col("商品"))
        val directionRaw = col("收/支")
        val amountText = col("金额(元)", "金额（元）", "金额")
        val payMethodRaw = nonBlankValue(col("支付方式"))
        val statusRaw = col("当前状态", "交易状态")
        val tradeNo = nonBlankValue(col("交易单号"))
        val merchantOrderNo = nonBlankValue(col("商户单号"))
        val noteRaw = nonBlankValue(col("备注"))

        val parsedTime = parseDateTime(timeText)
            ?: return errorRow(rowIndex, lineNumber, timeText, counterparty, payMethodRaw, "交易时间格式无效「$timeText」")

        val amountMinor = try {
            kotlin.math.abs(parseMoneyText(amountText))
        } catch (e: NonRmbCurrencyException) {
            return errorRow(rowIndex, lineNumber, timeText, counterparty, payMethodRaw, e.message ?: "金额包含非人民币币种「$amountText」")
        } catch (_: Exception) {
            return errorRow(rowIndex, lineNumber, timeText, counterparty, payMethodRaw, "金额格式无效「$amountText」")
        }
        if (amountMinor <= 0L) {
            return errorRow(rowIndex, lineNumber, timeText, counterparty, payMethodRaw, "交易金额必须大于 0")
        }

        val combinedNote = listOfNotNull(
            product?.takeIf { it != counterparty },
            noteRaw,
        ).joinToString(" · ").takeIf { it.isNotEmpty() }

        val isRefundEvent = txTypeRaw.contains("退款") ||
            txTypeRaw.contains("退还") ||
            txTypeRaw.contains("退回") ||
            (directionRaw != "支出" && (
                statusRaw.contains("退款") ||
                    statusRaw.contains("退回") ||
                    statusRaw.contains("退还") ||
                    (product?.contains("退款") == true && statusRaw.contains("已存入零钱"))
                ))
        val isPendingOrFailedRefund = isRefundEvent && (
            pendingOrFailedRefundKeywords.any { statusRaw.contains(it) } || statusRaw == "关闭"
            )
        val isFailed = failedStatusKeywords.any { statusRaw.contains(it) } || statusRaw == "关闭" || isPendingOrFailedRefund
        val isRefund = !isFailed && isRefundEvent
        val isCredit = !isFailed && isCreditChannelHint(payMethodRaw)
        val isNeutral = !isFailed && !isRefund && directionRaw != "支出" && directionRaw != "收入"

        val resolvedType = when {
            isRefund -> "REFUND"
            directionRaw == "支出" -> "EXPENSE"
            directionRaw == "收入" -> "INCOME"
            else -> "TRANSFER"
        }

        val kind = when {
            isFailed -> ImportRowKind.FAILED_CLOSED
            isCredit -> ImportRowKind.CREDIT_CHANNEL
            isRefund -> ImportRowKind.REFUND
            isNeutral -> ImportRowKind.NEUTRAL
            else -> ImportRowKind.NORMAL
        }

        val reason = when (kind) {
            ImportRowKind.FAILED_CLOSED -> if (isPendingOrFailedRefund) {
                "退款尚未到账或已失败（状态「$statusRaw」）"
            } else {
                "交易状态为「${statusRaw.ifEmpty { "失败/关闭" }}」"
            }
            ImportRowKind.CREDIT_CHANNEL -> "支付方式「$payMethodRaw」属于信用渠道，仅限改选资产账户后导入"
            ImportRowKind.NEUTRAL -> "收/支为「${directionRaw.ifEmpty { "/" }}」的中性交易，可按需勾选并设为转账"
            ImportRowKind.REFUND -> listOfNotNull(txTypeRaw.takeIf { it.isNotEmpty() }, statusRaw.takeIf { it.isNotEmpty() }).joinToString(" · ")
            else -> null
        }

        val effectiveAccountRaw = when {
            payMethodRaw != null -> payMethodRaw
            resolvedType == "INCOME" || resolvedType == "REFUND" ->
                if (statusRaw.contains("零钱") || txTypeRaw.contains("红包") || txTypeRaw.contains("转账")) "零钱" else null
            else -> null
        }
        val tail4 = effectiveAccountRaw?.let { tail4Regex.findAll(it).lastOrNull()?.value }
        val origTradeHint = if (isRefund) merchantOrderNo else null
        val origTradeHintKind = if (origTradeHint != null) OriginalTradeHintKind.MERCHANT_ORDER_NO else null

        return ParsedImportRow(
            rowIndex = rowIndex,
            sourceRowNumber = lineNumber,
            rawKind = kind,
            type = resolvedType,
            occurredAt = parsedTime.occurredAt,
            utcOffsetMin = parsedTime.utcOffsetMin,
            timePrecision = parsedTime.timePrecision,
            amountMinor = amountMinor,
            accountRaw = effectiveAccountRaw,
            cardTail4Hint = tail4,
            merchant = counterparty ?: txTypeRaw.takeIf { it.isNotEmpty() },
            note = combinedNote,
            officialTradeId = tradeNo,
            merchantOrderNo = merchantOrderNo,
            originalTradeIdHint = origTradeHint,
            isCreditChannel = isCredit,
            rawStatusText = statusRaw.ifEmpty { null },
            reasonText = reason,
            originalTradeIdHintKind = origTradeHintKind,
        )
    }

    private fun parseAlipayRow(
        rowIndex: Int,
        lineNumber: Int,
        row: List<String>,
        cols: Map<String, Int>,
    ): ParsedImportRow {
        fun col(vararg names: String): String = firstNonEmptyCol(row, cols, *names)

        val timeText = firstNonBlankCol(row, cols, "交易时间", "付款时间", "交易创建时间")
        val txCategory = nonBlankValue(col("交易分类"))
        val counterparty = nonBlankValue(col("交易对方"))
        val product = nonBlankValue(col("商品说明", "商品名称"))
        val directionRaw = col("收/支", "类型")
        val amountText = col("金额", "金额(元)", "金额（元）")
        val payMethodRaw = nonBlankValue(col("收/付款方式", "付款方式"))
        val statusRaw = col("交易状态", "资金状态")
        val tradeNo = nonBlankValue(col("交易订单号", "交易号"))
        val merchantOrderNo = nonBlankValue(col("商家订单号"))
        val noteRaw = nonBlankValue(col("备注"))

        val parsedTime = parseDateTime(timeText)
            ?: return errorRow(rowIndex, lineNumber, timeText, counterparty, payMethodRaw, "交易时间格式无效「$timeText」")

        val amountMinor = try {
            kotlin.math.abs(parseMoneyText(amountText))
        } catch (e: NonRmbCurrencyException) {
            return errorRow(rowIndex, lineNumber, timeText, counterparty, payMethodRaw, e.message ?: "金额包含非人民币币种「$amountText」")
        } catch (_: Exception) {
            return errorRow(rowIndex, lineNumber, timeText, counterparty, payMethodRaw, "金额格式无效「$amountText」")
        }
        if (amountMinor <= 0L) {
            return errorRow(rowIndex, lineNumber, timeText, counterparty, payMethodRaw, "交易金额必须大于 0")
        }

        val combinedNote = listOfNotNull(
            product?.takeIf { it != counterparty },
            noteRaw,
        ).joinToString(" · ").takeIf { it.isNotEmpty() }

        val isRefundEvent = (txCategory?.contains("退款") == true) ||
            (directionRaw != "支出" && (
                statusRaw.contains("退款") ||
                    product?.startsWith("退款") == true ||
                    (tradeNo != null && tradeNo.contains('_') && product?.contains("退款") == true)
                ))
        val isPendingOrFailedRefund = isRefundEvent && (
            pendingOrFailedRefundKeywords.any { statusRaw.contains(it) } || statusRaw == "关闭"
            )
        val isFailed = failedStatusKeywords.any { statusRaw.contains(it) } || statusRaw == "关闭" || isPendingOrFailedRefund
        val isRefund = !isFailed && isRefundEvent
        val isCredit = !isFailed && isCreditChannelHint(payMethodRaw)
        val isNeutral = !isFailed && !isRefund && directionRaw != "支出" && directionRaw != "收入"

        val resolvedType = when {
            isRefund -> "REFUND"
            directionRaw == "支出" -> "EXPENSE"
            directionRaw == "收入" -> "INCOME"
            else -> "TRANSFER"
        }

        val kind = when {
            isFailed -> ImportRowKind.FAILED_CLOSED
            isCredit -> ImportRowKind.CREDIT_CHANNEL
            isRefund -> ImportRowKind.REFUND
            isNeutral -> ImportRowKind.NEUTRAL
            else -> ImportRowKind.NORMAL
        }

        val reason = when (kind) {
            ImportRowKind.FAILED_CLOSED -> if (isPendingOrFailedRefund) {
                "退款尚未到账或已失败（状态「$statusRaw」）"
            } else {
                "交易状态为「${statusRaw.ifEmpty { "交易关闭" }}」"
            }
            ImportRowKind.CREDIT_CHANNEL -> "支付方式「$payMethodRaw」属于信用渠道，仅限改选资产账户后导入"
            ImportRowKind.NEUTRAL -> "收/支为「${directionRaw.ifEmpty { "不计收支" }}」的中性交易，可按需勾选并设为转账"
            ImportRowKind.REFUND -> listOfNotNull(statusRaw.takeIf { it.isNotEmpty() }, product).joinToString(" · ")
            else -> null
        }

        val effectiveAccountRaw = when {
            payMethodRaw != null -> payMethodRaw
            resolvedType == "INCOME" || resolvedType == "REFUND" -> "支付宝余额"
            else -> null
        }
        val tail4 = effectiveAccountRaw?.let { tail4Regex.findAll(it).lastOrNull()?.value }
        val alipayDerivedOrig = if (isRefund) ImportOperationKeys.alipayRefundOriginFromTradeId(tradeNo) else null
        val origTradeHint = if (isRefund) {
            alipayDerivedOrig ?: merchantOrderNo
        } else {
            null
        }
        val origTradeHintKind = when {
            !isRefund || origTradeHint == null -> null
            alipayDerivedOrig != null -> OriginalTradeHintKind.PLATFORM_TRADE_ID
            else -> OriginalTradeHintKind.MERCHANT_ORDER_NO
        }

        val categoryHint = if (!isFailed && resolvedType in setOf("EXPENSE", "INCOME")) {
            txCategory?.takeIf { it != "退款" && it != "其他" }
        } else {
            null
        }

        return ParsedImportRow(
            rowIndex = rowIndex,
            sourceRowNumber = lineNumber,
            rawKind = kind,
            type = resolvedType,
            occurredAt = parsedTime.occurredAt,
            utcOffsetMin = parsedTime.utcOffsetMin,
            timePrecision = parsedTime.timePrecision,
            amountMinor = amountMinor,
            accountRaw = effectiveAccountRaw,
            cardTail4Hint = tail4,
            majorCategoryRaw = categoryHint,
            merchant = counterparty ?: product,
            note = combinedNote,
            officialTradeId = tradeNo,
            merchantOrderNo = merchantOrderNo,
            originalTradeIdHint = origTradeHint,
            isCreditChannel = isCredit,
            rawStatusText = statusRaw.ifEmpty { null },
            reasonText = reason,
            originalTradeIdHintKind = origTradeHintKind,
        )
    }

    internal fun isCreditChannelHint(payMethod: String?): Boolean {
        val text = payMethod?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return creditChannelKeywords.any { text.contains(it) }
    }

    private fun errorRow(
        rowIndex: Int,
        lineNumber: Int,
        timeText: String,
        merchant: String?,
        accountRaw: String?,
        reason: String,
    ): ParsedImportRow {
        val now = System.currentTimeMillis()
        val offset = ZoneId.systemDefault().rules.getOffset(Instant.ofEpochMilli(now)).totalSeconds / 60
        return ParsedImportRow(
            rowIndex = rowIndex,
            sourceRowNumber = lineNumber,
            rawKind = ImportRowKind.PARSE_ERROR,
            type = "EXPENSE",
            occurredAt = now,
            utcOffsetMin = offset,
            timePrecision = "MINUTE",
            amountMinor = 0L,
            accountRaw = accountRaw,
            merchant = merchant ?: timeText.ifEmpty { null },
            reasonText = "第 $lineNumber 行：$reason",
        )
    }

    private data class ParsedDateTime(
        val occurredAt: Long,
        val utcOffsetMin: Int,
        val timePrecision: String,
    )

    private fun parseDateTime(raw: String): ParsedDateTime? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        for (fmt in offsetExactParsers) {
            val odt = runCatching { OffsetDateTime.parse(clean, fmt) }.getOrNull()
            if (odt != null) {
                val offsetMin = odt.offset.totalSeconds / 60
                if (offsetMin !in -840..840) return null
                return ParsedDateTime(odt.toInstant().toEpochMilli(), offsetMin, "EXACT")
            }
        }
        for (fmt in offsetMinuteParsers) {
            val odt = runCatching { OffsetDateTime.parse(clean, fmt) }.getOrNull()
            if (odt != null) {
                val offsetMin = odt.offset.totalSeconds / 60
                if (offsetMin !in -840..840) return null
                return ParsedDateTime(odt.toInstant().toEpochMilli(), offsetMin, "MINUTE")
            }
        }
        val zone = ZoneId.systemDefault()
        for (fmt in dateTimeExactParsers) {
            val dt = runCatching { LocalDateTime.parse(clean, fmt) }.getOrNull()
            if (dt != null) {
                val instant = dt.atZone(zone).toInstant()
                return ParsedDateTime(instant.toEpochMilli(), zone.rules.getOffset(instant).totalSeconds / 60, "EXACT")
            }
        }
        for (fmt in dateTimeMinuteParsers) {
            val dt = runCatching { LocalDateTime.parse(clean, fmt) }.getOrNull()
            if (dt != null) {
                val instant = dt.atZone(zone).toInstant()
                return ParsedDateTime(instant.toEpochMilli(), zone.rules.getOffset(instant).totalSeconds / 60, "MINUTE")
            }
        }
        for (fmt in dateOnlyParsers) {
            val d = runCatching { LocalDate.parse(clean, fmt) }.getOrNull()
            if (d != null) {
                val instant = d.atStartOfDay(zone).toInstant()
                return ParsedDateTime(instant.toEpochMilli(), zone.rules.getOffset(instant).totalSeconds / 60, "DAY")
            }
        }
        return null
    }

    private fun isExplicitNonRmbCurrency(raw: String): Boolean =
        NonRmbCurrencyDetector.detect(raw) != null

    private fun parseMoneyText(raw: String): Long {
        var s = raw.trim()
        require(s.isNotEmpty()) { "金额不能为空" }
        if (isExplicitNonRmbCurrency(s)) {
            throw NonRmbCurrencyException("金额包含非人民币币种「$raw」（当前账本仅支持人民币）")
        }
        var sign = ""
        if (s.startsWith('+') || s.startsWith('-')) {
            sign = s.substring(0, 1)
            s = s.substring(1).trimStart()
        }
        for (prefix in listOf("¥", "￥", "CNY", "RMB")) {
            if (s.startsWith(prefix, ignoreCase = true)) {
                s = s.substring(prefix.length).trimStart()
                if (sign.isEmpty() && (s.startsWith('+') || s.startsWith('-'))) {
                    sign = s.substring(0, 1)
                    s = s.substring(1).trimStart()
                }
                break
            }
        }
        if (s.endsWith("元")) {
            s = s.dropLast(1).trimEnd()
        }
        val normalized = "$sign$s"
        val valid = if (',' in normalized) {
            strictMoneyCommaRegex.matches(normalized)
        } else {
            strictMoneyPlainRegex.matches(normalized)
        }
        require(valid) { "金额格式无效「$raw」" }
        return Money.parse(normalized.replace(",", ""))
    }

    private fun parseBoolFlag(raw: String): Boolean {
        val lower = raw.trim().lowercase(Locale.ROOT)
        return lower in setOf("是", "true", "1", "y", "yes", "✓", "不计入")
    }

    private fun normalizeHeaderCell(raw: String): String {
        val cleaned = cleanCell(raw)
        val sb = StringBuilder(cleaned.length)
        for (ch in cleaned) {
            when (ch) {
                ' ', '\u3000' -> continue
                '（', '｛' -> sb.append('(')
                '）', '｝' -> sb.append(')')
                '［', '【', '〔' -> sb.append('[')
                '］', '】', '〕' -> sb.append(']')
                '／' -> sb.append('/')
                '：' -> sb.append(':')
                '－', '—', '–' -> sb.append('-')
                '｜' -> sb.append('|')
                else -> sb.append(ch)
            }
        }
        val normalized = sb.toString()
        return if (normalized == "金额(元)") "金额(元)" else normalized
    }

    private fun cleanCell(raw: String): String =
        raw.replace('\u00A0', ' ')
            .trim()
            .trim('\t')
            .removePrefix("'")
            .trim()

    private fun nonBlankValue(cleaned: String): String? =
        cleaned.takeIf { it.isNotEmpty() && it !in blankTokens }
}
