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

@Database(entities = [Account::class, Category::class, AppSettings::class,
    DebtCase::class, BusinessTransaction::class, AccountEntry::class, TransactionItem::class,
    SettlementCase::class, ConsumptionAllocation::class, Tag::class, TransactionTag::class,
    BudgetPlan::class, BudgetPeriod::class, ReceiptIncome::class, LegacyOriginalAmount::class,
    RecognitionTask::class, RecognitionIdentity::class, BackupMetadata::class,
    ClassificationRule::class, CategoryAccountPreference::class],
    views = [LiveTransaction::class, LiveAccountEntry::class, EffectiveAllocation::class,
        ExpenseComponents::class], version = 12, exportSchema = true)
abstract class LedgerDatabase : RoomDatabase() {
    abstract fun foundation(): FoundationDao
    abstract fun ledger(): LedgerDao
    abstract fun budget(): BudgetDao
    abstract fun statistics(): StatisticsDao
    abstract fun recognition(): RecognitionDao
    abstract fun backup(): BackupDao
    abstract fun memoryRules(): MemoryRuleDao

    companion object {
        const val CURRENT_SCHEMA_VERSION = 12

        fun open(context: Context, name: String = "count-ledger.db"): LedgerDatabase =
            Room.databaseBuilder(context.applicationContext, LedgerDatabase::class.java, name)
                .openHelperFactory(NoDeleteCorruptionOpenHelperFactory())
                .createFromAsset("db/p12.db")
                .addMigrations(migration1To2(context), migration2To3(context), migration3To4(context), migration4To5(context))
                .addMigrations(migration5To6(context), migration6To7(context), migration7To8(context), migration8To9(context), migration9To10(context), migration10To11(context), migration11To12(context))
                .build()

        fun openExistingForMigration(context: Context, name: String): LedgerDatabase =
            Room.databaseBuilder(context.applicationContext, LedgerDatabase::class.java, name)
                .openHelperFactory(NoDeleteCorruptionOpenHelperFactory())
                .addMigrations(migration1To2(context), migration2To3(context), migration3To4(context), migration4To5(context))
                .addMigrations(migration5To6(context), migration6To7(context), migration7To8(context), migration8To9(context), migration9To10(context), migration10To11(context), migration11To12(context))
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
