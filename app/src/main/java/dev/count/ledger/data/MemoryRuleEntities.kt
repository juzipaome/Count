package dev.count.ledger.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "classification_rule",
    foreignKeys = [
        ForeignKey(
            entity = Category::class,
            parentColumns = ["id"],
            childColumns = ["category_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["category_id"], name = "ix_rule_category"),
        Index(value = ["direction", "match_type", "normalized_pattern"], name = "ix_rule_lookup"),
        Index(value = ["direction", "source_platform", "updated_at"], name = "ix_rule_platform"),
    ],
)
data class ClassificationRule(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val direction: String,
    @ColumnInfo(name = "source_platform") val sourcePlatform: String? = null,
    @ColumnInfo(name = "match_type") val matchType: String,
    @ColumnInfo(name = "match_pattern") val matchPattern: String,
    @ColumnInfo(name = "normalized_pattern") val normalizedPattern: String,
    @ColumnInfo(name = "category_id") val categoryId: Long,
    @ColumnInfo(name = "recommended_note") val recommendedNote: String? = null,
    @ColumnInfo(name = "pending_note_candidate") val pendingNoteCandidate: String? = null,
    @ColumnInfo(name = "pending_note_clear_count", defaultValue = "0") val pendingNoteClearCount: Int = 0,
    @ColumnInfo(defaultValue = "'AUTO'") val origin: String = ORIGIN_AUTO,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
) {
    companion object {
        const val MATCH_EXACT = "EXACT"
        const val MATCH_CONTAINS = "CONTAINS"
        const val ORIGIN_AUTO = "AUTO"
        const val ORIGIN_MANUAL = "MANUAL"
    }
}

@Entity(
    tableName = "category_account_preference",
    foreignKeys = [
        ForeignKey(
            entity = Category::class,
            parentColumns = ["id"],
            childColumns = ["category_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = Account::class,
            parentColumns = ["id"],
            childColumns = ["account_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["account_id"], name = "ix_category_account_pref_account"),
    ],
)
data class CategoryAccountPreference(
    @PrimaryKey @ColumnInfo(name = "category_id") val categoryId: Long,
    @ColumnInfo(name = "account_id") val accountId: Long,
    @ColumnInfo(defaultValue = "'AUTO'") val origin: String = ClassificationRule.ORIGIN_AUTO,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)
