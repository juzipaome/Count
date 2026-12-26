package dev.count.ledger.data

import android.content.Context
import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory

import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.spreadsheet.ImportOperationKeys

@Database(entities = [Account::class, Category::class, AppSettings::class,
    DebtCase::class, BusinessTransaction::class, AccountEntry::class, TransactionItem::class,
    SettlementCase::class, ConsumptionAllocation::class, Tag::class, TransactionTag::class,
    BudgetPlan::class, BudgetPeriod::class, ReceiptIncome::class, LegacyOriginalAmount::class,
    RecognitionTask::class, RecognitionIdentity::class, RecognitionCandidateIndex::class, RecognitionAliasIndex::class,
    BackupMetadata::class, ClassificationRule::class, CategoryAccountPreference::class, RecurringRule::class, RecurringOccurrence::class],
    views = [LiveTransaction::class, LiveAccountEntry::class, EffectiveAllocation::class,
        ExpenseComponents::class], version = 16, exportSchema = true)
abstract class LedgerDatabase : RoomDatabase() {
    abstract fun foundation(): FoundationDao
    abstract fun ledger(): LedgerDao
    abstract fun budget(): BudgetDao
    abstract fun statistics(): StatisticsDao
    abstract fun recognition(): RecognitionDao
    abstract fun backup(): BackupDao
    abstract fun memoryRules(): MemoryRuleDao

    companion object {
        const val CURRENT_SCHEMA_VERSION = 16

        fun open(context: Context, name: String = "count-ledger.db"): LedgerDatabase =
            Room.databaseBuilder(context.applicationContext, LedgerDatabase::class.java, name)
                .openHelperFactory(NoDeleteCorruptionOpenHelperFactory())
                .createFromAsset("db/p16.db")
                .addMigrations(migration1To2(context), migration2To3(context), migration3To4(context), migration4To5(context))
                .addMigrations(migration5To6(context), migration6To7(context), migration7To8(context), migration8To9(context), migration9To10(context), migration10To11(context), migration11To12(context), migration12To13(context), migration13To14(context), migration14To15(context), migration15To16(context))
                .build()

        fun openExistingForMigration(context: Context, name: String): LedgerDatabase =
            Room.databaseBuilder(context.applicationContext, LedgerDatabase::class.java, name)
                .openHelperFactory(NoDeleteCorruptionOpenHelperFactory())
                .addMigrations(migration1To2(context), migration2To3(context), migration3To4(context), migration4To5(context))
                .addMigrations(migration5To6(context), migration6To7(context), migration7To8(context), migration8To9(context), migration9To10(context), migration10To11(context), migration11To12(context), migration12To13(context), migration13To14(context), migration14To15(context), migration15To16(context))
                .build()

        fun migration1To2(context: Context): Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                executeMigrationSql(context, db, "db/1_2.sql")
            }
        }

        fun migration2To3(context: Context): Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                executeMigrationSql(context, db, "db/2_3.sql")
            }
        }

        fun migration3To4(context: Context): Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                executeMigrationSql(context, db, "db/3_4.sql")
            }
        }

        fun migration4To5(context: Context): Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                executeMigrationSql(context, db, "db/4_5.sql")
                val covered = db.query("""SELECT sc.expense_id, sc.version, c.gross_minor, c.refund_rebate_minor,
                    c.reimbursement_minor, c.aa_minor, c.gross_storage_type, c.refund_storage_type,
                    c.reimbursement_storage_type, c.aa_storage_type
                    FROM settlement_case sc JOIN v_expense_components c ON c.expense_id=sc.expense_id
                    WHERE sc.kind='REIMBURSEMENT' AND sc.status='OPEN'""").use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            check((6..9).all { cursor.getString(it) == "integer" }) { "消费金额存储类型异常" }
                            val net = Math.subtractExact(Math.subtractExact(Math.subtractExact(cursor.getLong(2),
                                cursor.getLong(3)), cursor.getLong(4)), cursor.getLong(5))
                            if (net <= 0) add(cursor.getLong(0) to Math.addExact(cursor.getLong(1), 1))
                        }
                    }
                }
                val now = System.currentTimeMillis()
                for ((id, version) in covered) {
                    db.execSQL("""UPDATE settlement_case SET status='CLOSED', auto_closed=1,
                        closed_at=?, version=? WHERE expense_id=? AND kind='REIMBURSEMENT'""", arrayOf(now, version, id))
                }
            }
        }

        fun migration5To6(context: Context): Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val affected = db.query("""SELECT code, label, COUNT(*) FROM (
                    SELECT currency_code AS code, '账户（含停用）' AS label FROM account
                    UNION ALL SELECT settlement_currency, '实结账单（含回收站）' FROM business_transaction
                    UNION ALL SELECT currency_code, '预算（含归档）' FROM budget_plan
                ) WHERE code <> 'CNY' GROUP BY code, label ORDER BY code, label""").use { rows ->
                    buildList {
                        while (rows.moveToNext()) add("${rows.getString(0)} ${rows.getString(1)} ${rows.getLong(2)} 项")
                    }
                }
                check(affected.isEmpty()) { "账本含非人民币记录，已停止升级并保留原账本。\n" +
                    affected.joinToString("\n") + "\n请先确定这些记录的处置方式。" }
                db.query("PRAGMA foreign_key_check").use {
                    check(!it.moveToFirst()) { "历史账本存在无效关联，已停止升级并保留原账本。" }
                }
                db.query("""SELECT 1 FROM currency_unit WHERE code='CNY' AND minor_unit<>2
                    AND (EXISTS(SELECT 1 FROM account) OR EXISTS(SELECT 1 FROM business_transaction)
                    OR EXISTS(SELECT 1 FROM budget_plan))""").use {
                    check(!it.moveToFirst()) { "历史人民币精度异常，已停止升级并保留原账本。" }
                }
                executeMigrationSql(context, db, "db/5_6.sql")
            }
        }

        fun migration6To7(context: Context): Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                executeMigrationSql(context, db, "db/6_7.sql")
            }
        }

        fun migration7To8(context: Context): Migration = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                executeMigrationSql(context, db, "db/7_8.sql")
            }
        }

        fun migration8To9(context: Context): Migration = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.query(
                    """SELECT bp.name FROM budget_plan bp
                       JOIN category c ON c.id = bp.category_id
                       WHERE bp.category_id IS NOT NULL AND c.direction <> 'EXPENSE'
                       LIMIT 1""",
                ).use { cursor ->
                    check(!cursor.moveToFirst()) {
                        "预算「${cursor.getString(0)}」绑定了非支出分类，无法升级到 Schema 9"
                    }
                }
                executeMigrationSql(context, db, "db/8_9.sql")
            }
        }

        fun migration9To10(context: Context): Migration = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                executeMigrationSql(context, db, "db/9_10.sql")
            }
        }

        fun migration10To11(context: Context): Migration = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                executeMigrationSql(context, db, "db/10_11.sql")
            }
        }

        fun migration11To12(context: Context): Migration = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                executeMigrationSql(context, db, "db/11_12.sql")
            }
        }

        fun migration15To16(context: Context): Migration = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                executeMigrationSql(context, db, "db/15_16.sql")
            }
        }

        fun migration14To15(context: Context): Migration = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                executeMigrationSql(context, db, "db/14_15.sql")
            }
        }

        fun migration13To14(context: Context): Migration = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                executeMigrationSql(context, db, "db/13_14.sql")
            }
        }

        fun migration12To13(context: Context): Migration = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                executeMigrationSql(context, db, "db/12_13.sql")
                backfillRecognitionIndexes12To13(db)
            }
        }

        private fun backfillRecognitionIndexes12To13(db: SupportSQLiteDatabase) {
            data class RawTaskRow(
                val id: String,
                val sourcePackage: String,
                val state: String,
                val captureAt: Long,
                val extractedText: String?,
                val parsedJson: String?,
                val txDeleted: Boolean?,
            )
            val rows = db.query(
                """SELECT rt.id, rt.source_package, rt.state, rt.capture_at, rt.extracted_text, rt.parsed_json, bt.is_deleted
                   FROM recognition_task rt
                   LEFT JOIN business_transaction bt ON bt.id = rt.saved_transaction_id
                   WHERE rt.state = 'NEEDS_REVIEW' OR (rt.state = 'SAVED' AND bt.id IS NOT NULL AND bt.is_deleted = 0)""",
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            RawTaskRow(
                                id = cursor.getString(0),
                                sourcePackage = cursor.getString(1),
                                state = cursor.getString(2),
                                captureAt = cursor.getLong(3),
                                extractedText = if (cursor.isNull(4)) null else cursor.getString(4),
                                parsedJson = if (cursor.isNull(5)) null else cursor.getString(5),
                                txDeleted = if (cursor.isNull(6)) null else cursor.getInt(6) != 0,
                            ),
                        )
                    }
                }
            }
            for (row in rows) {
                val namespace = AutomationPlatform.fromPackage(row.sourcePackage)?.id ?: "WECHAT"
                val payload = AutomationDraftPayload.fromJsonOrNull(row.parsedJson, row.extractedText)
                val txType = payload?.observedTransactionType?.ifBlank { null }
                    ?: payload?.transactionType
                    ?: "EXPENSE"
                val obsAmount = payload?.observedAmountMinor
                val obsDiscount = payload?.discountMinor?.coerceAtLeast(0L) ?: 0L
                val obsOriginal = if (obsAmount != null) {
                    if (obsDiscount > 0L) runCatching { Math.addExact(obsAmount, obsDiscount) }.getOrNull() ?: obsAmount
                    else obsAmount
                } else null
                val obsTime = payload?.observedOccurredAt
                val hasSeconds = if (payload?.hasExactObservedTimeSeconds == true) 1 else 0
                val normMerchant = RecognitionIdentityHelpers.normalizeHistoryMatchMerchant(payload?.observedMerchant)
                val syntheticKey = payload?.syntheticDedupKey?.trim()?.takeIf { it.isNotEmpty() }
                db.execSQL(
                    """INSERT OR REPLACE INTO recognition_candidate_index(
                        task_id, namespace, tx_type, observed_amount_minor, observed_original_minor,
                        observed_time_ms, time_has_seconds, capture_at, normalized_merchant, synthetic_key
                    ) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                    arrayOf<Any?>(
                        row.id, namespace, txType, obsAmount, obsOriginal,
                        obsTime, hasSeconds, row.captureAt, normMerchant, syntheticKey,
                    ),
                )
                if (payload != null) {
                    fun insertAlias(ns: String, kind: String, value: String?) {
                        val cleanNs = ns.trim().uppercase().takeIf { it.isNotEmpty() } ?: return
                        val cleanVal = value?.trim()?.takeIf { it.isNotEmpty() } ?: return
                        db.execSQL(
                            "INSERT OR IGNORE INTO recognition_alias_index(namespace, alias_kind, alias_value, task_id) VALUES(?, ?, ?, ?)",
                            arrayOf<Any?>(cleanNs, kind, cleanVal, row.id),
                        )
                    }
                    if (AutomationDraftPayload.isReceiptType(txType)) {
                        val fakeTask = RecognitionTask(
                            id = row.id,
                            sourcePackage = row.sourcePackage,
                            pageType = "HISTORY_DETAIL",
                            state = row.state,
                            captureAt = row.captureAt,
                            extractedText = row.extractedText,
                            parsedJson = row.parsedJson,
                            createdAt = row.captureAt,
                            updatedAt = row.captureAt,
                        )
                        val (platIds, fallbackIds) = RecognitionIdentityHelpers.extractRoleScopedRefundIds(fakeTask, payload, namespace)
                        val primaryRef = payload.tradeId?.trim()?.takeIf { payload.tradeIdIsPrimaryRefundId && it.isNotEmpty() }
                        for (pid in platIds) {
                            if (pid != primaryRef) insertAlias(namespace, "REFUND_ORIGIN_TRADE_ID", pid)
                        }
                        for (fid in fallbackIds) {
                            insertAlias(namespace, "REFUND_FALLBACK_ALIAS", fid)
                        }
                    } else {
                        val (_, merchIds) = ImportOperationKeys.extractNamespaceTypedTradeIds(
                            payload = payload,
                            extractedText = row.extractedText,
                            targetNamespace = namespace,
                            taskSourcePackage = row.sourcePackage,
                        )
                        for (mid in merchIds) {
                            insertAlias(namespace, RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO, mid)
                        }
                        for (scoped in payload.scopedMerchantOrderNos) {
                            insertAlias(scoped.namespace, RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO, scoped.value)
                        }
                    }
                }
            }
            // Migrate any legacy non-primary identity rows out of unique recognition_identity into recognition_alias_index
            db.execSQL(
                """INSERT OR IGNORE INTO recognition_alias_index(namespace, alias_kind, alias_value, task_id)
                   SELECT ri.namespace, ri.identity_kind, ri.identity_value, ri.task_id
                   FROM recognition_identity ri
                   JOIN recognition_task rt ON rt.id = ri.task_id
                   WHERE ri.identity_kind IN ('MERCHANT_ORDER_NO', 'REFUND_FALLBACK_ALIAS')
                     AND rt.state IN ('NEEDS_REVIEW', 'SAVED')""",
            )
            db.execSQL(
                """DELETE FROM recognition_identity
                   WHERE identity_kind NOT IN ('TRADE_ID', 'REFUND_TRADE_ID')""",
            )
        }

        private fun executeMigrationSql(context: Context, db: SupportSQLiteDatabase, asset: String) {
            val sql = context.assets.open(asset).bufferedReader().use { it.readText() }
            sql.replace("\r\n", "\n").split("\n-- statement\n")
                .filter { it.isNotBlank() }.forEach { db.execSQL(it) }
        }
    }
}

internal class NoDeleteCorruptionOpenHelperFactory(
    private val delegate: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory(),
) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val original = configuration.callback
        val wrappedCallback = object : SupportSQLiteOpenHelper.Callback(original.version) {
            override fun onConfigure(db: SupportSQLiteDatabase) {
                original.onConfigure(db)
            }

            override fun onCreate(db: SupportSQLiteDatabase) {
                original.onCreate(db)
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                original.onUpgrade(db, oldVersion, newVersion)
            }

            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                original.onDowngrade(db, oldVersion, newVersion)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                original.onOpen(db)
            }

            override fun onCorruption(db: SupportSQLiteDatabase) {
                // Never delete the live database file or fall back to empty asset re-seeding on corruption.
                throw SQLiteDatabaseCorruptException("数据库文件损坏，已保留原文件，请重启或从备份恢复")
            }
        }
        val safeConfig = SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
            .name(configuration.name)
            .callback(wrappedCallback)
            .noBackupDirectory(configuration.useNoBackupDirectory)
            .allowDataLossOnRecovery(false)
            .build()
        return delegate.create(safeConfig)
    }
}
