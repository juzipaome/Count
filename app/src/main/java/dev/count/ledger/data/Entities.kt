package dev.count.ledger.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "account",
)
data class Account(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    @ColumnInfo(name = "account_type") val accountType: String,
    @ColumnInfo(defaultValue = "'ASSET'") val nature: String = "ASSET",
    @ColumnInfo(name = "opening_minor") val openingMinor: Long,
    @ColumnInfo(name = "opening_at") val openingAt: Long,
    @ColumnInfo(name = "icon_key") val iconKey: String? = null,
    @ColumnInfo(name = "sort_order", defaultValue = "0") val sortOrder: Int = 0,
    @ColumnInfo(defaultValue = "0") val archived: Boolean = false,
    @ColumnInfo(name = "credit_limit_minor") val creditLimitMinor: Long? = null,
    @ColumnInfo(defaultValue = "1") val version: Long = 1,
)

@Entity(
    tableName = "category",
    foreignKeys = [ForeignKey(entity = Category::class, parentColumns = ["id"], childColumns = ["parent_id"], onDelete = ForeignKey.RESTRICT)],
    indices = [Index(value = ["parent_id", "sort_order"], name = "ix_category_parent")],
)
data class Category(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "parent_id") val parentId: Long? = null,
    val direction: String,
    val name: String,
    @ColumnInfo(name = "icon_key") val iconKey: String? = null,
    @ColumnInfo(name = "sort_order", defaultValue = "0") val sortOrder: Int = 0,
    @ColumnInfo(defaultValue = "0") val archived: Boolean = false,
)

@Entity(tableName = "app_settings")
data class AppSettings(
    @PrimaryKey val id: Long = 1,
    @ColumnInfo(name = "format_version", defaultValue = "1") val formatVersion: Int = 1,
    @ColumnInfo(name = "settings_json") val settingsJson: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)
