package dev.count.ledger.backup

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.count.ledger.data.LedgerDatabase
import java.io.File
import java.util.Locale
import java.util.UUID

internal fun verifyCanonicalSchemaAgainstSeedAsset(
    appContext: Context,
    targetDb: SupportSQLiteDatabase,
) {
    val seedTemp = File(appContext.noBackupFilesDir, "seed-ref-${UUID.randomUUID()}.db")
    try {
        appContext.assets.open("db/p${LedgerDatabase.CURRENT_SCHEMA_VERSION}.db").use { input ->
            seedTemp.outputStream().use { out -> input.copyTo(out) }
        }
        SQLiteDatabase.openDatabase(
            seedTemp.path,
            null,
            SQLiteDatabase.OPEN_READONLY,
            DatabaseSwapper.NO_DELETE_ERROR_HANDLER,
        ).use { seedDb ->
            data class MasterEntry(val type: String, val name: String, val sql: String)

            fun loadMasterEntries(queryFn: (String) -> Cursor): Map<Pair<String, String>, MasterEntry> {
                val map = LinkedHashMap<Pair<String, String>, MasterEntry>()
                queryFn(
                    """SELECT type, name, COALESCE(sql, '')
                       FROM sqlite_master
                       WHERE NOT (
                           type = 'table'
                           AND name IN ('android_metadata', 'room_master_table', 'sqlite_sequence', 'sqlite_stat1', 'sqlite_stat2', 'sqlite_stat3', 'sqlite_stat4')
                       )
                         AND NOT (
                           type = 'index'
                           AND substr(name, 1, 17) = 'sqlite_autoindex_'
                       )
                       ORDER BY type, name""",
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val type = cursor.getString(0)
                        val name = cursor.getString(1)
                        val sql = cursor.getString(2)
                        map[type to name] = MasterEntry(type, name, sql)
                    }
                }
                return map
            }

            val expected = loadMasterEntries { sql -> seedDb.rawQuery(sql, null) }
            val actual = loadMasterEntries { sql -> targetDb.query(sql) }

            check(actual.keys == expected.keys) {
                val missing = expected.keys - actual.keys
                val extra = actual.keys - expected.keys
                "数据库结构与 Schema ${LedgerDatabase.CURRENT_SCHEMA_VERSION} 规范不一致（缺少=$missing，多余=$extra）"
            }

            for ((key, expEntry) in expected) {
                val actEntry = actual.getValue(key)
                check(
                    normalizeSqlPreservingLiterals(actEntry.sql) ==
                        normalizeSqlPreservingLiterals(expEntry.sql),
                ) {
                    "数据库${expEntry.type} `${expEntry.name}` 定义与规范不一致"
                }
                if (expEntry.type == "table") {
                    verifyTableMetadataAgainstSeed(
                        seedDb = seedDb,
                        targetDb = targetDb,
                        tableName = expEntry.name,
                    )
                }
            }
        }
    } finally {
        seedTemp.delete()
        DatabaseSwapper.deleteSidecars(seedTemp)
    }
}

private fun verifyTableMetadataAgainstSeed(
    seedDb: SQLiteDatabase,
    targetDb: SupportSQLiteDatabase,
    tableName: String,
) {
    val quotedTable = "\"${tableName.replace("\"", "\"\"")}\""

    data class ColumnDef(
        val name: String,
        val type: String,
        val notNull: Int,
        val defaultValue: String?,
        val pk: Int,
    )

    fun readColumns(queryFn: (String) -> Cursor): List<ColumnDef> =
        queryFn("PRAGMA table_info($quotedTable)").use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        ColumnDef(
                            name = cursor.getString(1).lowercase(Locale.ROOT),
                            type = cursor.getString(2).orEmpty().uppercase(Locale.ROOT),
                            notNull = cursor.getInt(3),
                            defaultValue = if (cursor.isNull(4)) null else cursor.getString(4),
                            pk = cursor.getInt(5),
                        ),
                    )
                }
            }
        }

    val expectedColumns = readColumns { sql -> seedDb.rawQuery(sql, null) }
    val actualColumns = readColumns { sql -> targetDb.query(sql) }
    check(actualColumns == expectedColumns) {
        "数据表 `$tableName` 列结构与规范不一致"
    }

    data class ForeignKeyStep(
        val seq: Int,
        val fromCol: String,
        val toCol: String,
    )

    data class ForeignKeyDef(
        val refTable: String,
        val steps: List<ForeignKeyStep>,
        val onUpdate: String,
        val onDelete: String,
        val matchClause: String,
    )

    fun readForeignKeys(queryFn: (String) -> Cursor): Set<ForeignKeyDef> {
        val byId = LinkedHashMap<Int, MutableList<Pair<ForeignKeyStep, Array<String>>>>()
        queryFn("PRAGMA foreign_key_list($quotedTable)").use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getInt(0)
                val seq = cursor.getInt(1)
                val refTable = cursor.getString(2).lowercase(Locale.ROOT)
                val fromCol = cursor.getString(3).lowercase(Locale.ROOT)
                val toCol = cursor.getString(4).orEmpty().lowercase(Locale.ROOT)
                val onUpdate = cursor.getString(5).uppercase(Locale.ROOT)
                val onDelete = cursor.getString(6).uppercase(Locale.ROOT)
                val matchClause = cursor.getString(7).uppercase(Locale.ROOT)
                byId.getOrPut(id) { mutableListOf() } += ForeignKeyStep(seq, fromCol, toCol) to
                    arrayOf(refTable, onUpdate, onDelete, matchClause)
            }
        }
        return byId.values.mapTo(HashSet()) { entries ->
            val meta = entries.first().second
            ForeignKeyDef(
                refTable = meta[0],
                steps = entries.map { it.first }.sortedBy { it.seq },
                onUpdate = meta[1],
                onDelete = meta[2],
                matchClause = meta[3],
            )
        }
    }

    val expectedFks = readForeignKeys { sql -> seedDb.rawQuery(sql, null) }
    val actualFks = readForeignKeys { sql -> targetDb.query(sql) }
    check(actualFks == expectedFks) {
        "数据表 `$tableName` 外键约束与规范不一致"
    }

    data class TableIndexDef(
        val explicitName: String?,
        val unique: Int,
        val columns: List<String>,
    )

    fun readIndexColumns(queryFn: (String) -> Cursor, indexName: String): List<String> {
        val quotedIdx = "\"${indexName.replace("\"", "\"\"")}\""
        return queryFn("PRAGMA index_info($quotedIdx)").use { cursor ->
            val pairs = ArrayList<Pair<Int, String>>()
            while (cursor.moveToNext()) {
                val seqno = cursor.getInt(0)
                val colName = if (cursor.isNull(2)) "<expr>" else cursor.getString(2).lowercase(Locale.ROOT)
                pairs += seqno to colName
            }
            pairs.sortedBy { it.first }.map { it.second }
        }
    }

    fun readTableIndexes(queryFn: (String) -> Cursor): Set<TableIndexDef> {
        val rawIndexes = ArrayList<Triple<String, Int, String>>()
        queryFn("PRAGMA index_list($quotedTable)").use { cursor ->
            while (cursor.moveToNext()) {
                val idxName = cursor.getString(1)
                val unique = cursor.getInt(2)
                val origin = cursor.getString(3).lowercase(Locale.ROOT)
                rawIndexes += Triple(idxName, unique, origin)
            }
        }
        return rawIndexes.mapTo(HashSet()) { (idxName, unique, origin) ->
            val explicit = if (origin == "u" || origin == "pk" || idxName.startsWith("sqlite_autoindex_")) {
                null
            } else {
                idxName
            }
            TableIndexDef(
                explicitName = explicit,
                unique = unique,
                columns = readIndexColumns(queryFn, idxName),
            )
        }
    }

    val expectedIndexes = readTableIndexes { sql -> seedDb.rawQuery(sql, null) }
    val actualIndexes = readTableIndexes { sql -> targetDb.query(sql) }
    check(actualIndexes == expectedIndexes) {
        "数据表 `$tableName` 索引或唯一约束与规范不一致"
    }
}

/**
 * Normalizes unquoted SQL keywords/identifiers and whitespace while preserving comments stripped
 * with token separation and keeping `'...'`, `"..."`, `` `...` ``, and `[...]` tokens verbatim.
 */
internal fun normalizeSqlPreservingLiterals(sql: String): String {
    val sb = StringBuilder(sql.length)
    var i = 0
    var lastWasSpace = true

    fun appendSpace() {
        if (!lastWasSpace && sb.isNotEmpty()) {
            sb.append(' ')
            lastWasSpace = true
        }
    }

    while (i < sql.length) {
        val ch = sql[i]
        when {
            ch == '\'' -> {
                sb.append('\'')
                i++
                while (i < sql.length) {
                    val c = sql[i]
                    sb.append(c)
                    i++
                    if (c == '\'') {
                        if (i < sql.length && sql[i] == '\'') {
                            sb.append('\'')
                            i++
                        } else {
                            break
                        }
                    }
                }
                lastWasSpace = false
            }
            ch == '"' -> {
                sb.append('"')
                i++
                while (i < sql.length) {
                    val c = sql[i]
                    sb.append(c)
                    i++
                    if (c == '"') {
                        if (i < sql.length && sql[i] == '"') {
                            sb.append('"')
                            i++
                        } else {
                            break
                        }
                    }
                }
                lastWasSpace = false
            }
            ch == '`' -> {
                sb.append('`')
                i++
                while (i < sql.length) {
                    val c = sql[i]
                    sb.append(c)
                    i++
                    if (c == '`') {
                        if (i < sql.length && sql[i] == '`') {
                            sb.append('`')
                            i++
                        } else {
                            break
                        }
                    }
                }
                lastWasSpace = false
            }
            ch == '[' -> {
                sb.append('[')
                i++
                while (i < sql.length) {
                    val c = sql[i]
                    sb.append(c)
                    i++
                    if (c == ']') break
                }
                lastWasSpace = false
            }
            ch == '-' && i + 1 < sql.length && sql[i + 1] == '-' -> {
                i += 2
                while (i < sql.length && sql[i] != '\n') i++
                appendSpace()
            }
            ch == '/' && i + 1 < sql.length && sql[i + 1] == '*' -> {
                i += 2
                while (i < sql.length) {
                    if (sql[i] == '*' && i + 1 < sql.length && sql[i + 1] == '/') {
                        i += 2
                        break
                    }
                    i++
                }
                appendSpace()
            }
            ch.isWhitespace() -> {
                appendSpace()
                i++
            }
            else -> {
                sb.append(ch.lowercaseChar())
                lastWasSpace = false
                i++
            }
        }
    }
    return sb.toString().trim().removeSuffix(";").trim()
}
