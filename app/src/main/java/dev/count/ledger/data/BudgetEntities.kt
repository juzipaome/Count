package dev.count.ledger.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.RoomWarnings

@Entity(tableName = "tag")
data class Tag(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String,
    @ColumnInfo(defaultValue = "0") val archived: Boolean = false)

@Entity(tableName = "budget_plan", foreignKeys = [
    ForeignKey(entity = Category::class, parentColumns = ["id"], childColumns = ["category_id"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = Tag::class, parentColumns = ["id"], childColumns = ["tag_id"], onDelete = ForeignKey.RESTRICT),
], indices = [
    Index(value = ["category_id"], name = "ix_budget_category"), Index(value = ["tag_id"], name = "ix_budget_tag")])
data class BudgetPlan(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String,
    @ColumnInfo(name = "scope_type") val scopeType: String,
    @ColumnInfo(name = "category_id") val categoryId: Long? = null,
    @ColumnInfo(name = "tag_id") val tagId: Long? = null,
    val cycle: String, @ColumnInfo(name = "rollover_policy", defaultValue = "'NONE'") val rolloverPolicy: String = "NONE",
    @ColumnInfo(defaultValue = "0") val archived: Boolean = false)

// UNIQUE(plan_id, start_date) already indexes this foreign key in SQL. Verified by create_seed.py.
@Suppress(RoomWarnings.MISSING_INDEX_ON_FOREIGN_KEY_CHILD)
@Entity(tableName = "budget_period", foreignKeys = [
    ForeignKey(entity = BudgetPlan::class, parentColumns = ["id"], childColumns = ["plan_id"], onDelete = ForeignKey.RESTRICT),
])
data class BudgetPeriod(@PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "plan_id") val planId: Long,
    @ColumnInfo(name = "start_date") val startDate: String,
    @ColumnInfo(name = "end_date") val endDate: String,
    @ColumnInfo(name = "limit_minor") val limitMinor: Long)
