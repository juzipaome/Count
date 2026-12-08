package dev.count.ledger.spreadsheet

import androidx.room.withTransaction
import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.backup.LedgerWriteGate
import dev.count.ledger.core.Money
import dev.count.ledger.data.ExpenseComponents
import dev.count.ledger.data.LedgerDatabase
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

sealed interface ExportDateRange {
    data object All : ExportDateRange
    data class Month(val month: YearMonth) : ExportDateRange
    data class Custom(val startDate: LocalDate, val endDate: LocalDate) : ExportDateRange
}

data class ExportOptions(
    val range: ExportDateRange = ExportDateRange.All,
    val includeTrash: Boolean = false,
)

data class ExportResult(
    val transactionCount: Int,
    val allocationCount: Int,
    val accountCount: Int,
)

object LedgerXlsxExporter {
    private val dateTimeMinuteFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)
    private val dateTimeExactOffsetFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ssxxx", Locale.US)
    private val dateTimeExactMillisOffsetFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSxxx", Locale.US)
    private val dateTimeMinuteOffsetFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mmxxx", Locale.US)
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

    val SHEET1_EXPORT_HEADERS = listOf(
        "时间", "类型", "大类", "小类", "原始金额", "已返还汇总", "实际净额",
        "账户", "转入账户", "商户", "标签", "优惠额", "消费地点", "状态标记", "备注",
    )

    val TEMPLATE_HEADERS = listOf(
        "时间", "类型", "大类", "小类", "金额", "账户", "转入账户",
        "商户", "标签", "优惠额", "消费地点", "不计入收支", "不计入预算", "备注",
    )

    private val accountTypeLabels = mapOf(
        "CASH" to "现金",
        "BANK" to "储蓄卡",
        "WALLET" to "电子钱包",
        "PLATFORM" to "平台账户",
        "OTHER" to "其他资产",
    )

    suspend fun exportLedger(
        database: LedgerDatabase,
        options: ExportOptions,
        output: OutputStream,
        writeGate: LedgerWriteGate? = null,
    ): ExportResult {
        val rangeBounds = when (val r = options.range) {
            ExportDateRange.All -> null
            is ExportDateRange.Month -> r.month.atDay(1) to r.month.atEndOfMonth()
            is ExportDateRange.Custom -> {
                require(!r.startDate.isAfter(r.endDate)) { "开始日期不能晚于结束日期" }
                r.startDate to r.endDate
            }
        }
        val zone = ZoneId.systemDefault()
        val loadSnapshotBlock: suspend () -> ExportSnapshot = {
            database.withTransaction {
                val exportNow = System.currentTimeMillis()
                val ledgerDao = database.ledger()
                val foundationDao = database.foundation()
                val balanceSources = ledgerDao.allBalanceSources()
                val categories = foundationDao.allCategoriesList()
                val transactions = ledgerDao.exportTransactions(options.includeTrash).map { it.checked() }
                val entries = ledgerDao.exportEntries().map { it.checked() }
                val allocations = ledgerDao.exportAllocations().map { it.checked() }
                val settlementCases = ledgerDao.exportSettlementCases().map { it.checked() }
                val receiptIncomes = ledgerDao.exportReceiptIncomes().map { it.checked() }
                val expenseComponents = ledgerDao.exportExpenseComponents()
                val txTags = ledgerDao.exportTransactionTags()
                val untrustedRefundTimeTxIds = database.recognition()
                    .allRecognitionTaskPayloads()
                    .asSequence()
                    .map { it.checked() }
                    .mapNotNull { row ->
                        val txId = row.transactionId ?: return@mapNotNull null
                        val payload = AutomationDraftPayload.fromJsonOrNull(row.parsedJson, row.taskExtractedText)
                            ?: return@mapNotNull null
                        if (payload.legacyRefundTimeUntrusted) txId else null
                    }
                    .toSet()
                ExportSnapshot(
                    exportNow = exportNow,
                    balanceSources = balanceSources,
                    categories = categories,
                    transactions = transactions,
                    entries = entries,
                    allocations = allocations,
                    settlementCases = settlementCases,
                    receiptIncomes = receiptIncomes,
                    expenseComponents = expenseComponents,
                    txTags = txTags,
                    untrustedRefundTimeTxIds = untrustedRefundTimeTxIds,
                )
            }
        }
        val snapshot = if (writeGate != null) {
            writeGate.withWriteAccess(loadSnapshotBlock)
        } else {
            loadSnapshotBlock()
        }

        val exportNow = snapshot.exportNow
        val asOfEpochMs = when (val r = options.range) {
            ExportDateRange.All -> exportNow
            is ExportDateRange.Month -> r.month.atEndOfMonth()
                .atTime(23, 59, 59, 999_000_000)
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
            is ExportDateRange.Custom -> r.endDate
                .atTime(23, 59, 59, 999_000_000)
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
        }
        val asOfOffset = zone.rules.getOffset(Instant.ofEpochMilli(asOfEpochMs))
        val asOfOffsetLabel = if (asOfOffset == ZoneOffset.UTC) "UTC+00:00" else "UTC${asOfOffset.id}"
        val asOfDisplay = when (val r = options.range) {
            ExportDateRange.All -> "${Instant.ofEpochMilli(exportNow).atZone(zone).format(dateTimeMinuteFormatter)} ($asOfOffsetLabel)"
            is ExportDateRange.Month -> "${r.month.atEndOfMonth().format(dateFormatter)} 23:59 ($asOfOffsetLabel)"
            is ExportDateRange.Custom -> "${r.endDate.format(dateFormatter)} 23:59 ($asOfOffsetLabel)"
        }

        val accountsById = snapshot.balanceSources.associate { source ->
            val acc = source.row.checked()
            acc.id to acc
        }
        val categoriesById = snapshot.categories.associateBy { it.id }
        val entriesByTx = snapshot.entries.groupBy { it.transactionId }
        val settlementsByExpense = snapshot.settlementCases.groupBy { it.expenseId }
        val incomeByReceipt = snapshot.receiptIncomes.associateBy { it.receiptId }
        val componentsByExpense = snapshot.expenseComponents.associateBy { it.expenseId }
        val tagsByTx = snapshot.txTags.groupBy { it.transactionId }

        fun localDateOf(epochMs: Long, utcOffsetMin: Int): LocalDate =
            Instant.ofEpochMilli(epochMs).atOffset(ZoneOffset.ofTotalSeconds(utcOffsetMin * 60)).toLocalDate()

        fun inRange(epochMs: Long, utcOffsetMin: Int): Boolean {
            val bounds = rangeBounds ?: return true
            val d = localDateOf(epochMs, utcOffsetMin)
            return !d.isBefore(bounds.first) && !d.isAfter(bounds.second)
        }

        fun formatTime(epochMs: Long, utcOffsetMin: Int, precision: String): String {
            val instant = Instant.ofEpochMilli(epochMs)
            val txOffset = ZoneOffset.ofTotalSeconds(utcOffsetMin * 60)
            val dt = instant.atOffset(txOffset)
            return when (precision) {
                "DAY" -> dt.format(dateFormatter)
                "MINUTE" -> dt.format(dateTimeMinuteOffsetFormatter)
                else -> dt.format(if (dt.nano != 0) dateTimeExactMillisOffsetFormatter else dateTimeExactOffsetFormatter)
            }
        }

        val filteredTxs = snapshot.transactions.filter { inRange(it.occurredAt, it.utcOffsetMin) }

        val sheet1Rows = ArrayList<List<XlsxCell>>(filteredTxs.size + 1)
        sheet1Rows.add(SHEET1_EXPORT_HEADERS.map { XlsxCell.Text(it) })
        for (tx in filteredTxs) {
            val category = tx.categoryId?.let { categoriesById[it] }
            val parentCategory = category?.parentId?.let { categoriesById[it] }
            val majorCategory = if (category == null) "" else parentCategory?.name ?: category.name
            val minorCategory = if (category != null && parentCategory != null) category.name else ""

            val txEntries = entriesByTx[tx.id].orEmpty()
            val primaryAccountName = if (tx.type == "TRANSFER") {
                val outId = txEntries.firstOrNull { it.role == "TRANSFER_OUT" }?.accountId
                outId?.let { accountsById[it]?.name }.orEmpty()
            } else {
                val singleId = txEntries.firstOrNull { it.role == "SINGLE" }?.accountId
                singleId?.let { accountsById[it]?.name }.orEmpty()
            }
            val targetAccountName = if (tx.type == "TRANSFER") {
                val inId = txEntries.firstOrNull { it.role == "TRANSFER_IN" }?.accountId
                inId?.let { accountsById[it]?.name }.orEmpty()
            } else ""

            val grossMinor = if (tx.type == "ADJUSTMENT") {
                txEntries.firstOrNull { it.role == "SINGLE" }?.deltaMinor ?: tx.settlementMinor
            } else {
                tx.settlementMinor
            }

            var returnedCell: XlsxCell = XlsxCell.Blank
            var netCell: XlsxCell = XlsxCell.Blank
            var expenseProjection: ProjectedExpense? = null
            if (tx.type == "EXPENSE" && !tx.isDeleted) {
                val comp = componentsByExpense[tx.id]
                val projected = comp?.projectStrict() ?: ProjectedExpense(
                    returnedMinor = 0L,
                    netMinor = tx.settlementMinor,
                    status = if (settlementsByExpense[tx.id].orEmpty().any { it.status == "OPEN" }) "PENDING" else "FINAL",
                    conflict = false,
                )
                expenseProjection = projected
                returnedCell = XlsxCell.NumberLiteral(Money.format(projected.returnedMinor))
                netCell = XlsxCell.NumberLiteral(Money.format(projected.netMinor))
            }

            val tagText = tagsByTx[tx.id].orEmpty().joinToString("，") { it.tagName }
            val locationText = listOfNotNull(
                tx.locationName?.trim()?.takeIf { it.isNotEmpty() },
                tx.locationAddress?.trim()?.takeIf { it.isNotEmpty() && it != tx.locationName?.trim() },
            ).joinToString(" · ")

            val statusMarks = buildList {
                if (tx.isDeleted) add("已删除")
                if (tx.type == "EXPENSE" && !tx.isDeleted) {
                    val openCases = settlementsByExpense[tx.id].orEmpty().filter { it.status == "OPEN" }
                    if (openCases.any { it.kind == "REIMBURSEMENT" }) add("待报销")
                    if (openCases.any { it.kind == "AA" }) add("待AA")
                    if (expenseProjection?.status == "OVER_RECOVERED") add("超额异常")
                    else if (expenseProjection?.conflict == true) add("关联冲突")
                }
                incomeByReceipt[tx.id]?.let { income ->
                    val rawCatName = categoriesById[income.categoryId]?.name ?: "普通收入"
                    val safeCatName = rawCatName.replace(TableImportParsers.statusTokenSplitRegex, " ").trim().ifEmpty { "普通收入" }
                    add("归类收入:$safeCatName ${Money.format(income.amountMinor)}")
                }
                if (tx.type in setOf("REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT") &&
                    tx.id in snapshot.untrustedRefundTimeTxIds
                ) {
                    add("退款时间待核对")
                }
                if (tx.excludeFromStats) add("不计收支")
                if (tx.excludeFromBudget) add("不计预算")
            }.joinToString(" · ")

            sheet1Rows.add(
                listOf(
                    XlsxCell.Text(formatTime(tx.occurredAt, tx.utcOffsetMin, tx.timePrecision)),
                    XlsxCell.Text(txTypeLabel(tx.type)),
                    textOrBlank(majorCategory),
                    textOrBlank(minorCategory),
                    XlsxCell.NumberLiteral(Money.format(grossMinor)),
                    returnedCell,
                    netCell,
                    textOrBlank(primaryAccountName),
                    textOrBlank(targetAccountName),
                    textOrBlank(tx.merchant),
                    textOrBlank(tagText),
                    if (tx.discountMinor > 0L) XlsxCell.NumberLiteral(Money.format(tx.discountMinor)) else XlsxCell.Blank,
                    textOrBlank(locationText),
                    textOrBlank(statusMarks),
                    textOrBlank(tx.note),
                ),
            )
        }

        val filteredAllocations = snapshot.allocations.filter { row ->
            val includeByState = if (options.includeTrash) {
                true
            } else {
                !row.receiptDeleted && !row.expenseDeleted && row.linkState in setOf("ACTIVE", "CONFLICT")
            }
            includeByState && (
                inRange(row.receiptOccurredAt, row.receiptUtcOffsetMin) ||
                    inRange(row.expenseOccurredAt, row.expenseUtcOffsetMin)
                )
        }

        val sheet2Rows = ArrayList<List<XlsxCell>>(filteredAllocations.size + 1)
        sheet2Rows.add(
            listOf("到账时间", "到账摘要", "原消费时间", "原消费摘要", "返还类型", "分配金额", "关联状态")
                .map { XlsxCell.Text(it) },
        )
        for (row in filteredAllocations) {
            val receiptSummary = listOfNotNull(
                row.receiptMerchant?.trim()?.takeIf { it.isNotEmpty() } ?: txTypeLabel(row.receiptType),
                Money.format(row.receiptSettlementMinor),
                row.receiptNote?.trim()?.takeIf { it.isNotEmpty() },
            ).joinToString(" · ")
            val expenseSummary = listOfNotNull(
                row.expenseMerchant?.trim()?.takeIf { it.isNotEmpty() }
                    ?: row.expenseCategoryName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: "消费",
                Money.format(row.expenseSettlementMinor),
                row.expenseNote?.trim()?.takeIf { it.isNotEmpty() },
            ).joinToString(" · ")
            val stateLabel = buildList {
                add(
                    when (row.linkState) {
                        "ACTIVE" -> "已生效"
                        "CONFLICT" -> "关联冲突"
                        "SUSPENDED" -> "已暂停"
                        else -> row.linkState
                    },
                )
                if (row.receiptDeleted) add("到账已删除")
                if (row.expenseDeleted) add("原消费已删除")
                if (!inRange(row.receiptOccurredAt, row.receiptUtcOffsetMin)) add("到账在范围外")
                if (!inRange(row.expenseOccurredAt, row.expenseUtcOffsetMin)) add("原消费在范围外")
            }.joinToString(" · ")

            sheet2Rows.add(
                listOf(
                    XlsxCell.Text(formatTime(row.receiptOccurredAt, row.receiptUtcOffsetMin, row.receiptTimePrecision)),
                    XlsxCell.Text(receiptSummary),
                    XlsxCell.Text(formatTime(row.expenseOccurredAt, row.expenseUtcOffsetMin, row.expenseTimePrecision)),
                    XlsxCell.Text(expenseSummary),
                    XlsxCell.Text(txTypeLabel(row.receiptType)),
                    XlsxCell.NumberLiteral(Money.format(row.amountMinor)),
                    XlsxCell.Text(stateLabel),
                ),
            )
        }

        val sheet3Rows = ArrayList<List<XlsxCell>>(snapshot.balanceSources.size + 1)
        sheet3Rows.add(
            listOf("账户名称", "账户类型", "期初余额", "期初时间", "余额基准时间", "账面余额", "状态")
                .map { XlsxCell.Text(it) },
        )
        for (source in snapshot.balanceSources) {
            val account = source.row.checked()
            val openingTimeStr = Instant.ofEpochMilli(account.openingAt).atZone(zone).format(dateFormatter)
            val balance = source.balance(asOfEpochMs)
            sheet3Rows.add(
                listOf(
                    XlsxCell.Text(account.name),
                    XlsxCell.Text(accountTypeLabels[account.accountType] ?: account.accountType),
                    XlsxCell.NumberLiteral(Money.format(account.openingMinor)),
                    XlsxCell.Text(openingTimeStr),
                    XlsxCell.Text(asOfDisplay),
                    if (balance != null) XlsxCell.NumberLiteral(Money.format(balance)) else XlsxCell.Text("早于期初"),
                    XlsxCell.Text(if (account.archived) "已停用" else "正常"),
                ),
            )
        }

        val sheets = listOf(
            XlsxSheet(
                name = "账单明细",
                rows = sheet1Rows,
                columnWidths = listOf(18.0, 11.0, 12.0, 12.0, 12.0, 12.0, 12.0, 15.0, 15.0, 20.0, 16.0, 10.0, 22.0, 18.0, 24.0),
            ),
            XlsxSheet(
                name = "返还关联明细",
                rows = sheet2Rows,
                columnWidths = listOf(18.0, 26.0, 18.0, 26.0, 12.0, 12.0, 22.0),
            ),
            XlsxSheet(
                name = "账户汇总",
                rows = sheet3Rows,
                columnWidths = listOf(18.0, 12.0, 12.0, 14.0, 18.0, 14.0, 10.0),
            ),
        )
        XlsxWriter.write(sheets, output)
        return ExportResult(
            transactionCount = filteredTxs.size,
            allocationCount = filteredAllocations.size,
            accountCount = snapshot.balanceSources.size,
        )
    }

    fun writeStandardTemplate(output: OutputStream) {
        val dataSheet = XlsxSheet(
            name = "账单明细",
            rows = listOf(TEMPLATE_HEADERS.map { XlsxCell.Text(it) }),
            columnWidths = listOf(18.0, 10.0, 12.0, 12.0, 12.0, 15.0, 15.0, 20.0, 16.0, 10.0, 22.0, 12.0, 12.0, 24.0),
        )
        val guideRows = listOf(
            listOf("字段名称", "是否必填", "格式要求与填写说明", "示例").map { XlsxCell.Text(it) },
            rowText("时间", "必填", "支持 yyyy-MM-dd HH:mm 或 yyyy-MM-dd（也支持 Excel 原生日期单元格）", "2026-11-20 12:30"),
            rowText("类型", "必填", "支出 / 收入 / 转账（也支持 余额调整 / 退款 / 商品返利 / 报销到账 / AA 回款）", "支出"),
            rowText("大类", "收支必填", "对应方向的分类大类名称；收入与支出必填，转账无需填写", "餐饮美食"),
            rowText("小类", "选填", "对应大类下的二级分类名称；可只填大类", "三餐正餐"),
            rowText("金额", "必填", "人民币金额（最多两位小数）；余额调整允许正负数，其余类型必须大于 0", "35.50"),
            rowText("账户", "必填", "资产账户名称（转账时为转出账户）；不存在时可在导入预检页映射或新建", "微信零钱"),
            rowText("转入账户", "转账必填", "仅类型=转账时填写，且不能与转出账户相同", "招商银行储蓄卡"),
            rowText("商户", "选填", "商户名称或交易对象", "星巴克"),
            rowText("标签", "选填", "多个标签可用中文逗号、英文逗号或顿号分隔，不存在时导入自动创建", "工作餐，咖啡"),
            rowText("优惠额", "选填", "说明性优惠金额，仅作记录不影响账户扣款", "5.00"),
            rowText("消费地点", "选填", "消费地点名称或地址", "陆家嘴中心"),
            rowText("不计入收支", "选填", "填 是/否（或 1/0），留空默认为 否；仅支出/收入有效", "否"),
            rowText("不计入预算", "选填", "填 是/否（或 1/0），留空默认为 否；仅支出有效", "否"),
            rowText("备注", "选填", "补充说明文字", "团队午餐"),
            rowText("---", "---", "--- 以下为填写示例（请填在「账单明细」工作表，不要直接在本说明表填数据）---", "---"),
            rowText("示例：支出", "2026-11-20 12:30", "餐饮美食 / 三餐正餐 · 35.50", "账户：微信零钱 · 商户：麦当劳"),
            rowText("示例：收入", "2026-11-20 09:00", "工资补贴 / 工资薪水 · 8000.00", "账户：招商银行储蓄卡"),
            rowText("示例：转账", "2026-11-21", "不填分类 · 1000.00", "招商银行储蓄卡 → 支付宝余额"),
        )
        val guideSheet = XlsxSheet(
            name = "填写说明",
            rows = guideRows,
            columnWidths = listOf(16.0, 12.0, 52.0, 28.0),
        )
        XlsxWriter.write(listOf(dataSheet, guideSheet), output)
    }

    private fun rowText(a: String, b: String, c: String, d: String): List<XlsxCell> =
        listOf(XlsxCell.Text(a), XlsxCell.Text(b), XlsxCell.Text(c), XlsxCell.Text(d))

    private fun textOrBlank(raw: String?): XlsxCell {
        val trimmed = raw?.trim().orEmpty()
        return if (trimmed.isEmpty()) XlsxCell.Blank else XlsxCell.Text(trimmed)
    }

    private fun txTypeLabel(type: String): String = when (type) {
        "EXPENSE" -> "支出"
        "INCOME" -> "收入"
        "TRANSFER" -> "转账"
        "ADJUSTMENT" -> "余额调整"
        "REFUND" -> "退款"
        "REBATE" -> "商品返利"
        "REIMBURSEMENT" -> "报销到账"
        "AA_RECEIPT" -> "AA 回款"
        else -> type
    }

    private data class ProjectedExpense(
        val returnedMinor: Long,
        val netMinor: Long,
        val status: String,
        val conflict: Boolean,
    )

    private fun ExpenseComponents.projectStrict(): ProjectedExpense {
        check(
            listOf(grossStorageType, refundStorageType, reimbursementStorageType, aaStorageType)
                .all { it == "integer" },
        ) { "消费金额存储类型异常" }
        val returned = Math.addExact(Math.addExact(refundRebateMinor, reimbursementMinor), aaMinor)
        val net = Math.subtractExact(grossMinor, returned)
        val status = when {
            net < 0L -> "OVER_RECOVERED"
            restoreConflictCount > 0L -> "RESTORE_CONFLICT"
            openCount > 0L -> "PENDING"
            else -> "FINAL"
        }
        return ProjectedExpense(
            returnedMinor = returned,
            netMinor = net,
            status = status,
            conflict = status == "OVER_RECOVERED" || status == "RESTORE_CONFLICT",
        )
    }

    private data class ExportSnapshot(
        val exportNow: Long,
        val balanceSources: List<dev.count.ledger.data.AccountBalanceSource>,
        val categories: List<dev.count.ledger.data.Category>,
        val transactions: List<dev.count.ledger.data.BusinessTransaction>,
        val entries: List<dev.count.ledger.data.AccountEntry>,
        val allocations: List<dev.count.ledger.data.ExportAllocationRow>,
        val settlementCases: List<dev.count.ledger.data.SettlementCase>,
        val receiptIncomes: List<dev.count.ledger.data.ReceiptIncome>,
        val expenseComponents: List<ExpenseComponents>,
        val txTags: List<dev.count.ledger.data.TransactionTagRow>,
        val untrustedRefundTimeTxIds: Set<Long>,
    )
}
