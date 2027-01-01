package dev.count.ledger.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.withTransaction
import dev.count.ledger.automation.AutomationDraftPayload
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.ZoneId
import java.time.ZoneOffset

@Entity(
    tableName = "recurring_occurrence",
    primaryKeys = ["rule_id", "planned_day"],
    foreignKeys = [ForeignKey(entity = RecurringRule::class, parentColumns = ["id", "revision"],
        childColumns = ["rule_id", "revision"], onDelete = ForeignKey.RESTRICT)],
    indices = [Index(value = ["rule_id", "period"], unique = true), Index("rule_id", "revision")],
)
data class RecurringOccurrence(
    @ColumnInfo(name = "rule_id") val ruleId: String,
    val revision: Long,
    @ColumnInfo(name = "planned_day") val plannedDay: Long,
    val period: String,
    val state: String,
    val reason: String? = null,
    @ColumnInfo(name = "transaction_id") val transactionId: Long? = null,
)

data class RecurringRow(
    @androidx.room.Embedded val occurrence: RecurringOccurrence,
    @ColumnInfo(name = "account_id") val accountId: Long,
    @ColumnInfo(name = "category_id") val categoryId: Long?,
    @ColumnInfo(name = "to_account_id") val toAccountId: Long?,
    @ColumnInfo(name = "bill_deleted") val billDeleted: Boolean,
    val direction: String,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    val note: String,
)

data class RecurringEdit(
    val accountId: Long, val categoryId: Long?, val amountMinor: Long, val note: String,
    val opening: OpeningConfirmation? = null,
    val toAccountId: Long? = null,
    val toOpening: OpeningConfirmation? = null,
)

internal const val RECURRING_KEY_PREFIX = "recurring:"

data class RecurringOverlap(val reason: String, val evidence: List<String>)
class RecurringOverlapException(val overlap: RecurringOverlap) : IllegalArgumentException(overlap.reason)

class RecurringExecution(private val database: LedgerDatabase, private val ledger: LedgerRepository) {
    private val dao = database.foundation()
    val rows = dao.recurringRows()

    suspend fun checkDue(zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone)) {
        val day = today.toEpochDay()
        for (id in dao.dueRuleIds(day)) {
            try {
                runRule(id, today, zone)
            } catch (failure: Exception) {
                if (failure !is ArithmeticException && failure !is IllegalArgumentException &&
                    failure !is android.database.sqlite.SQLiteConstraintException) throw failure
                // The failed ledger write must roll back before recording a review.
                runRule(id, today, zone, "账务校验失败，请核对金额和余额")
            }
        }
    }

    private suspend fun runRule(id: String, today: LocalDate, zone: ZoneId, failure: String? = null) {
        database.withTransaction {
            val rule = dao.latestRule(id)?.takeIf { it.status == "ACTIVE" } ?: return@withTransaction
            val next = collectMissed(rule, today)
            val following = if (next == today) {
                val period = rule.period(today)
                if (!dao.hasOccurrence(id, today.toEpochDay(), period)) {
                    val row = RecurringOccurrence(id, rule.revision, today.toEpochDay(), period, "DRAFT")
                    val start = today.atStartOfDay(zone)
                    val reason = failure ?: reviewReason(rule, start.toInstant().toEpochMilli())
                        ?: overlap(rule, start)?.reason
                    val outcome = when {
                        reason != null -> row.copy(state = "REVIEW", reason = reason)
                        !rule.autoPost -> row
                        else -> row.copy(state = "POSTED", transactionId = post(rule, row, start, null))
                    }
                    dao.insertOccurrence(outcome)
                }
                requireNotNull(rule.nextDate(today.plusDays(1)))
            } else next
            check(dao.advanceRule(id, rule.revision, following.toEpochDay()) == 1)
        }
    }

    internal suspend fun collectMissed(rule: RecurringRule, today: LocalDate): LocalDate {
        // Schema 14 was preview-only. Its first execution starts on the upgrade day.
        var next = rule.nextDay?.let(LocalDate::ofEpochDay) ?: requireNotNull(rule.nextDate(today))
        while (next < today) {
            val period = rule.period(next)
            if (!dao.hasOccurrence(rule.id, next.toEpochDay(), period)) {
                dao.insertOccurrence(RecurringOccurrence(rule.id, rule.revision, next.toEpochDay(), period, "MISSED"))
            }
            next = requireNotNull(rule.nextDate(next.plusDays(1)))
        }
        return next
    }

    private suspend fun reviewReason(rule: RecurringRule, at: Long): String? {
        val account = dao.account(rule.accountId) ?: return "账户不存在"
        if (account.archived || account.nature != "ASSET") return "账户不可用"
        if (at < account.openingAt) return "计划日期早于账户期初"
        if (rule.direction == "TRANSFER") {
            val to = rule.toAccountId?.let { dao.account(it) } ?: return "转入账户不存在"
            if (to.archived || to.nature != "ASSET") return "转入账户不可用"
            if (at < to.openingAt) return "计划日期早于转入账户期初"
            if (account.version != rule.accountVersion || to.version != rule.toAccountVersion) return "转账账户已变更"
            return null
        }
        val category = rule.categoryId?.let { dao.category(it) } ?: return "分类不存在"
        if (category.archived || category.direction != rule.direction ||
            category.parentId?.let { dao.category(it)?.archived != false } == true) return "分类不可用"
        if (category.parentId == null && dao.hasActiveChildCategories(category.id)) {
            return "该分类已有二级分类，请重新选择"
        }
        if (rule.autoPost && rule.accountVersion == null) return "需要重新确认自动入账"
        if (rule.accountVersion != null && (account.version != rule.accountVersion ||
                category.name != rule.categoryName || category.parentId != rule.categoryParentId)) {
            return "账户或分类已变更"
        }
        return null
    }

    private suspend fun post(rule: RecurringRule, row: RecurringOccurrence, start: ZonedDateTime,
                             edit: RecurringEdit?): Long {
        val key = "$RECURRING_KEY_PREFIX${rule.id}:${row.period}"
        if (rule.direction == "TRANSFER") {
            val to = requireNotNull(rule.toAccountId) { "请选择转入账户" }
            val openings = buildMap {
                edit?.opening?.let { put(rule.accountId, it) }
                edit?.toOpening?.let { put(to, it) }
            }
            val draft = TransferDraft(key, rule.accountId, to, rule.amountMinor,
                start.toInstant().toEpochMilli(), start.offset.totalSeconds / 60, rule.note, timePrecision = "DAY")
            return ledger.saveTransferInTransaction(draft, openings, source = "AUTOMATION")
        }
        val draft = ExpenseDraft(key, rule.accountId, rule.amountMinor,
            start.toInstant().toEpochMilli(), start.offset.totalSeconds / 60, categoryId = rule.categoryId,
            note = rule.note, timePrecision = "DAY")
        return ledger.saveManualTransactionInTransaction(draft, rule.direction, edit?.opening, source = "AUTOMATION")
    }

    suspend fun resolve(
        selected: List<RecurringOccurrence>, skip: Boolean, edit: RecurringEdit? = null,
        accepted: RecurringOverlap? = null,
    ) = database.withTransaction {
        require(selected.isNotEmpty()) { "请选择期次" }
        require(edit == null || (!skip && selected.size == 1)) { "只能修改一笔记录" }
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        for (row in selected.sortedBy { it.plannedDay }) {
            check(row.state in setOf("DRAFT", "REVIEW", "MISSED") &&
                row == dao.occurrence(row.ruleId, row.plannedDay)) { "期次已变更，请刷新后重试" }
            val day = LocalDate.ofEpochDay(row.plannedDay)
            require(day <= today) { "不能处理未来期次" }
            val txId = if (skip) null else {
                val original = requireNotNull(dao.ruleVersion(row.ruleId, row.revision))
                val rule = if (edit == null) original else {
                    if (original.direction != "TRANSFER") {
                        val catId = requireNotNull(edit.categoryId) { "请选择分类" }
                        require(catId in MemoryRuleMatcher.buildSelectableCategoryIds(dao.allCategoriesList(), original.direction)) {
                            "该分类下有二级分类，请选择具体的二级分类"
                        }
                    }
                    original.copy(accountId = edit.accountId,
                        toAccountId = edit.toAccountId, categoryId = edit.categoryId, amountMinor = edit.amountMinor, note = edit.note.trim())
                }
                val start = day.atStartOfDay(zone)
                if (edit == null) {
                    val problem = reviewReason(rule, start.toInstant().toEpochMilli())
                    require(problem == null) { "$day $problem，请单独核对；本批未入账" }
                }
                val conflict = overlap(rule, start)
                if (conflict != null && (accepted != conflict || edit == null)) {
                    require(edit != null) { "$day ${conflict.reason}，请单独核对；本批未入账" }
                    throw RecurringOverlapException(conflict)
                }
                post(rule, row, start, edit)
            }
            check(dao.finishOccurrence(row.ruleId, row.plannedDay, if (skip) "SKIPPED" else "POSTED", txId) == 1)
        }
    }

    internal suspend fun paymentOverlap(direction: String, amount: Long?, at: Long, offsetMin: Int? = null): RecurringOverlap? {
        if (amount == null || direction !in setOf("EXPENSE", "INCOME", "TRANSFER")) return null
        val zone = ZoneId.systemDefault()
        val instant = Instant.ofEpochMilli(at)
        val deviceDay = instant.atZone(zone).toLocalDate()
        val originalDay = offsetMin?.takeIf { it in -840..840 }
            ?.let { instant.atOffset(ZoneOffset.ofTotalSeconds(it * 60)).toLocalDate() }
        val matches = listOfNotNull(deviceDay, originalDay).distinct().flatMap { day ->
            dao.matchingOccurrences(null, direction, amount, day.toEpochDay(),
                day.atStartOfDay(zone).toInstant().toEpochMilli(), day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
                .map { day to it }
        }.distinctBy { it.second }
        if (matches.isEmpty()) return null
        val kind = if (matches.any { it.second.state == "POSTED" }) "已入账的周期账单" else "待处理的周期记录"
        val dates = matches.map { it.first }.distinct().joinToString("、")
        return RecurringOverlap("$dates 有同方向同金额的$kind，请核对是否重复",
            matches.map { (_, row) -> "${row.ruleId}:${row.plannedDay}:${row.state}" })
    }

    private suspend fun overlap(rule: RecurringRule, start: ZonedDateTime): RecurringOverlap? {
        val at = start.toInstant().toEpochMilli()
        val end = start.toLocalDate().plusDays(1).atStartOfDay(start.zone).toInstant().toEpochMilli()
        val evidence = mutableListOf<String>()
        val reasons = mutableListOf<String>()
        // Keep device-day matches and also check the original local dates used by reports.
        val day = start.toLocalDate()
        val utc = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val dayMs = 86_400_000L
        val maxOffset = 840 * 60_000L
        fun sameDay(time: Long, offsetMin: Int): Boolean {
            val midnight = utc - offsetMin * 60_000L
            return time in at until end || time in midnight until midnight + dayMs
        }
        val bills = database.ledger().liveTransactionsByTypeAmountInWindow(rule.direction, rule.amountMinor,
            minOf(at, utc - maxOffset), maxOf(end, utc + dayMs + maxOffset) - 1)
            .map { it.checked() }.filter { sameDay(it.occurredAt, it.utcOffsetMin) }
        if (bills.isNotEmpty()) {
            evidence += bills.map { "bill:${it.id}:${it.version}" }
            reasons += "已入账账单"
        }
        val pending = dao.matchingOccurrences(rule.id, rule.direction, rule.amountMinor,
            start.toLocalDate().toEpochDay(), at, end).filter { it.state != "POSTED" }
        if (pending.isNotEmpty()) {
            evidence += pending.map { "rule:${it.ruleId}:${it.plannedDay}" }
            reasons += "其他周期记录"
        }
        for (task in dao.unconfirmedPayments()) {
            val payment = AutomationDraftPayload.fromJsonOrNull(task.parsedJson) ?: continue
            if (payment.transactionType == rule.direction && sameDay(payment.occurredAt, payment.utcOffsetMin) &&
                (payment.amountMinor == rule.amountMinor || payment.observedAmountMinor == rule.amountMinor)) {
                evidence += "payment:${task.id}:${task.version}"
                if ("支付识别草稿" !in reasons) reasons += "支付识别草稿"
            }
        }
        return if (evidence.isEmpty()) null else RecurringOverlap(
            "当天有同方向同金额的${reasons.joinToString("、")}", evidence)
    }
}
