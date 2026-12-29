package dev.count.ledger.ui

import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.nav.core.NavKey

@Serializable
sealed interface CountRoute : NavKey {
    @Serializable data object Home : CountRoute

    @Serializable data class StatisticsMonthly(val direction: String, val period: String? = null) : CountRoute
    @Serializable data class StatisticsCategory(val direction: String, val categoryKey: String, val period: String? = null) : CountRoute
    @Serializable data class StatisticsTrend(val kind: String, val period: String? = null) : CountRoute

    @Serializable data object Budgets : CountRoute
    @Serializable data class BudgetEdit(val id: Long? = null) : CountRoute

    @Serializable data object Settings : CountRoute
    @Serializable data object About : CountRoute
    @Serializable data object Licenses : CountRoute
    @Serializable data object Trash : CountRoute

    @Serializable data class AiChat(val scope: AiStatsScope) : CountRoute
    @Serializable data object CategoryAudit : CountRoute
    @Serializable data object AiSettings : CountRoute
    @Serializable data class AiReview(val filtered: Boolean = false, val transactionId: Long? = null, val taskKey: String? = null) : CountRoute
    @Serializable data object AutomationSettings : CountRoute
    @Serializable data object Recurring : CountRoute
    @Serializable data class RecurringReview(val id: String, val day: Long) : CountRoute
    @Serializable data class RecurringEdit(val id: String?, val revision: Long) : CountRoute
    @Serializable data object AutomationMemory : CountRoute
    @Serializable data object AutomationDrafts : CountRoute
    @Serializable data class AutomationDraft(val taskId: String) : CountRoute

    @Serializable data class AccountEdit(val id: Long? = null) : CountRoute
    @Serializable data class AccountEntries(val id: Long) : CountRoute

    @Serializable data class ExpenseNew(val date: String? = null) : CountRoute
    @Serializable data object AdjustmentNew : CountRoute
    @Serializable data object Calendar : CountRoute
    @Serializable data class History(val focusSearch: Boolean = false) : CountRoute

    @Serializable data object PendingExpenses : CountRoute
    @Serializable data class BatchSettlement(val type: String, val parts: List<dev.count.ledger.data.ReceiptPart>) : CountRoute
    @Serializable data object PendingReceipts : CountRoute

    @Serializable data class TransactionDetail(val id: Long) : CountRoute
    @Serializable data class TransactionIncomeClassification(val id: Long) : CountRoute
    @Serializable data class TransactionAllocations(val id: Long) : CountRoute
    @Serializable data class TransactionReceiptNew(val id: Long) : CountRoute
    @Serializable data class TransactionSettlementNew(val id: Long, val type: String? = null) : CountRoute
    @Serializable data class TransactionEdit(val id: Long) : CountRoute

    @Serializable data object Backup : CountRoute
    @Serializable data object WebDavBackup : CountRoute
    @Serializable data object ImportExport : CountRoute
    @Serializable data object Categories : CountRoute
    @Serializable data class CategoryEdit(val id: Long? = null, val direction: String = "EXPENSE") : CountRoute
}
