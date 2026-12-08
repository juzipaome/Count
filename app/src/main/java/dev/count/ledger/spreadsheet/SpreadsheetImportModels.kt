package dev.count.ledger.spreadsheet

import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.data.Account
import java.time.LocalDate

enum class ImportSourceFormat(
    val displayName: String,
    val formatTag: String,
    val platform: AutomationPlatform?,
) {
    COUNT_TEMPLATE("Count 账单表格", "count", null),
    WECHAT_PAY("微信支付账单", "wechat", AutomationPlatform.WECHAT),
    ALIPAY("支付宝账单", "alipay", AutomationPlatform.ALIPAY),
}

enum class ImportRowKind(val label: String) {
    NORMAL("正常"),
    REFUND("退款"),
    NEUTRAL("中性交易"),
    FAILED_CLOSED("失败/关闭"),
    CREDIT_CHANNEL("信用渠道"),
    DUPLICATE_EXISTING("已存在"),
    DUPLICATE_TRASH("已在回收站"),
    SUSPECTED_DUPLICATE("疑似重复"),
    PARSE_ERROR("解析异常"),
}

enum class RefundHandlingMode(val label: String, val shortHint: String) {
    LINK_EXPENSE("关联原消费", "作为退款导入，冲减对应原消费支出"),
    AS_INCOME("按普通收入导入", "不关联原消费，直接计入账户与普通收入"),
    PENDING_REFUND("留待处理退款", "作为未关联退款单导入，入账后进入「待分配」"),
    SKIP("跳过不导入", "忽略此笔退款行"),
}

sealed interface RefundTarget {
    val title: String
    val occurredAt: Long
    val utcOffsetMin: Int
    val timePrecision: String
    val amountMinor: Long

    data class ExistingExpense(
        val transactionId: Long,
        override val title: String,
        override val occurredAt: Long,
        override val utcOffsetMin: Int,
        override val timePrecision: String,
        override val amountMinor: Long,
        val version: Long = 1L,
    ) : RefundTarget

    data class BatchRow(
        val rowIndex: Int,
        override val title: String,
        override val occurredAt: Long,
        override val utcOffsetMin: Int,
        override val timePrecision: String,
        override val amountMinor: Long,
    ) : RefundTarget
}

data class RefundCandidate(
    val target: RefundTarget,
    val matchReason: String,
    val highConfidence: Boolean,
    val exactIdentityMatch: Boolean = false,
)

sealed interface AccountResolution {
    data object Unresolved : AccountResolution
    data class Existing(val accountId: Long, val accountName: String) : AccountResolution
    data class CreateNew(
        val name: String,
        val accountType: String,
        val openingDate: LocalDate,
        val openingMinor: Long = 0L,
    ) : AccountResolution
}

sealed interface CategoryResolution {
    data object Uncategorized : CategoryResolution
    data class Existing(val categoryId: Long, val displayName: String) : CategoryResolution
    data class CreateNew(
        val direction: String,
        val parentName: String?,
        val name: String,
    ) : CategoryResolution
}

data class ParsedImportRow(
    val rowIndex: Int,
    val sourceRowNumber: Int,
    val rawKind: ImportRowKind,
    val type: String,
    val occurredAt: Long,
    val utcOffsetMin: Int,
    val timePrecision: String,
    val amountMinor: Long,
    val discountMinor: Long = 0L,
    val accountRaw: String? = null,
    val targetAccountRaw: String? = null,
    val cardTail4Hint: String? = null,
    val majorCategoryRaw: String? = null,
    val minorCategoryRaw: String? = null,
    val merchant: String? = null,
    val note: String? = null,
    val locationText: String? = null,
    val tags: List<String> = emptyList(),
    val excludeFromStats: Boolean = false,
    val excludeFromBudget: Boolean = false,
    val officialTradeId: String? = null,
    val merchantOrderNo: String? = null,
    val originalTradeIdHint: String? = null,
    val isCreditChannel: Boolean = false,
    val rawStatusText: String? = null,
    val reasonText: String? = null,
    val originalTradeIdHintKind: OriginalTradeHintKind? = null,
)

enum class OriginalTradeHintKind {
    PLATFORM_TRADE_ID,
    MERCHANT_ORDER_NO,
}

data class ParsedSpreadsheet(
    val format: ImportSourceFormat,
    val fileName: String,
    val sheetName: String,
    val rows: List<ParsedImportRow>,
    val totalSheetCount: Int = 1,
    val skippedRecognizedSheetNames: List<String> = emptyList(),
)

data class MissingAccountEntry(
    val rawName: String,
    val inferredType: String,
    val earliestDate: LocalDate,
    val resolution: AccountResolution = AccountResolution.Unresolved,
)

data class MissingCategoryKey(
    val direction: String,
    val majorName: String,
    val minorName: String,
) {
    val displayPath: String
        get() = if (minorName.isBlank()) majorName else "$majorName / $minorName"
}

data class MissingCategoryEntry(
    val key: MissingCategoryKey,
    val resolution: CategoryResolution = CategoryResolution.Uncategorized,
)

data class PlannedImportRow(
    val parsed: ParsedImportRow,
    val kind: ImportRowKind,
    val statusReason: String?,
    val selected: Boolean,
    val selectionLocked: Boolean,
    val type: String,
    val accountResolution: AccountResolution,
    val targetAccountResolution: AccountResolution = AccountResolution.Unresolved,
    val categoryResolution: CategoryResolution = CategoryResolution.Uncategorized,
    val refundMode: RefundHandlingMode = RefundHandlingMode.LINK_EXPENSE,
    val refundTarget: RefundTarget? = null,
    val refundCandidates: List<RefundCandidate> = emptyList(),
    val merchant: String? = parsed.merchant,
    val note: String? = parsed.note,
    val tags: List<String> = parsed.tags,
    val manualSelectionOverride: Boolean = false,
    val manualRefundTargetOverride: Boolean = false,
    val selectedBeforeSkip: Boolean? = null,
) {
    fun effectiveType(): String = if (isRefundRow()) {
        when (refundMode) {
            RefundHandlingMode.AS_INCOME -> "INCOME"
            RefundHandlingMode.LINK_EXPENSE, RefundHandlingMode.PENDING_REFUND -> "REFUND"
            RefundHandlingMode.SKIP -> type
        }
    } else {
        type
    }

    fun isRefundRow(): Boolean = parsed.type == "REFUND"
}

data class ImportOpeningRequirement(
    val account: Account,
    val earliestOccurredAt: Long,
    val minAllowedDate: LocalDate,
    val maxAllowedDate: LocalDate,
)

data class ImportPlanSummary(
    val totalRows: Int,
    val selectedCount: Int,
    val expenseCount: Int,
    val incomeCount: Int,
    val transferCount: Int,
    val refundCount: Int,
    val otherCount: Int,
    val skippedCount: Int,
    val attentionCount: Int,
    val duplicateCount: Int,
    val expenseTotalMinor: Long?,
    val incomeTotalMinor: Long?,
    val transferTotalMinor: Long?,
    val refundTotalMinor: Long?,
    val linkedRefundCount: Int,
)

data class ImportPlan(
    val batchId: String,
    val fileName: String,
    val format: ImportSourceFormat,
    val rows: List<PlannedImportRow>,
    val globalRefundMode: RefundHandlingMode,
    val addPlatformSourceTag: Boolean = false,
    val missingAccounts: Map<String, MissingAccountEntry> = emptyMap(),
    val missingCategories: Map<MissingCategoryKey, MissingCategoryEntry> = emptyMap(),
    val sheetName: String = "",
    val totalSheetCount: Int = 1,
    val skippedRecognizedSheetNames: List<String> = emptyList(),
)

data class ImportCommitResult(
    val importedCount: Int,
    val createdAccountCount: Int,
    val createdCategoryCount: Int,
    val linkedRefundCount: Int,
)
