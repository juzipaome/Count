package dev.count.ledger.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters

// Keep the terms that applied to missed dates when a rule changes.
@Entity(
    tableName = "recurring_rule",
    primaryKeys = ["id", "revision"],
    foreignKeys = [
        ForeignKey(entity = Account::class, parentColumns = ["id"], childColumns = ["account_id"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = Account::class, parentColumns = ["id"], childColumns = ["to_account_id"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = Category::class, parentColumns = ["id"], childColumns = ["category_id"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [Index("account_id"), Index("category_id"), Index("to_account_id")],
)
data class RecurringRule(
    val id: String,
    val revision: Long,
    @ColumnInfo(name = "effective_day") val effectiveDay: Long,
    @ColumnInfo(name = "start_day") val startDay: Long,
    val weekly: Boolean,
    @ColumnInfo(name = "scheduled_day") val scheduledDay: Int,
    val direction: String,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    @ColumnInfo(name = "account_id") val accountId: Long,
    @ColumnInfo(name = "category_id") val categoryId: Long?,
    val note: String,
    val status: String,
    @ColumnInfo(name = "auto_post", defaultValue = "0") val autoPost: Boolean = false,
    @ColumnInfo(name = "account_version") val accountVersion: Long? = null,
    @ColumnInfo(name = "category_name") val categoryName: String? = null,
    @ColumnInfo(name = "category_parent_id") val categoryParentId: Long? = null,
    @ColumnInfo(name = "next_day") val nextDay: Long? = null,
    @ColumnInfo(name = "to_account_id") val toAccountId: Long? = null,
    @ColumnInfo(name = "to_account_version") val toAccountVersion: Long? = null,
) {
    fun period(date: LocalDate): String =
        if (weekly) "W" + date.with(DayOfWeek.MONDAY) else "M" + YearMonth.from(date)

    fun nextDate(today: LocalDate): LocalDate? {
        if (status != "ACTIVE") return null
        val from = maxOf(today, LocalDate.ofEpochDay(maxOf(startDay, effectiveDay)))
        if (weekly) return from.with(TemporalAdjusters.nextOrSame(DayOfWeek.of(scheduledDay)))
        fun inMonth(month: YearMonth) = month.atDay(minOf(scheduledDay, month.lengthOfMonth()))
        val month = YearMonth.from(from)
        return inMonth(month).takeUnless { it < from } ?: inMonth(month.plusMonths(1))
    }
}
