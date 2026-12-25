package com.bittyferrari.dbserver.core.mysql

import com.bittyferrari.dbserver.core.sql.SqlBackend
import com.bittyferrari.dbserver.core.sql.SqlDb
import com.bittyferrari.dbserver.core.validDbName
import java.io.File

/** MySQL 的「資料庫」= 一個 SQLite 檔案：<dir>/<name>.sqlite */
class MySqlCatalog(val dir: File, val backend: SqlBackend) {
    init { dir.mkdirs() }

    fun list(): List<String> = (dir.listFiles() ?: emptyArray())
        .filter { it.isFile && it.name.endsWith(EXT) }
        .map { it.name.removeSuffix(EXT) }
        .sortedBy { it.lowercase() }

    /** 不分大小寫找到實際名稱 */
    fun resolve(name: String): String? = list().firstOrNull { it.equals(name, ignoreCase = true) }

    fun file(name: String) = File(dir, name + EXT)

    fun create(name: String) {
        require(validDbName(name)) { "Invalid database name '$name'" }
        open(name).use { it.query("PRAGMA user_version") }
    }

    fun drop(name: String): Boolean {
        val f = file(name)
        val ok = f.delete()
        for (s in listOf("-journal", "-wal", "-shm")) File(f.path + s).delete()
        return ok
    }

    fun open(name: String): SqlDb {
        val db = backend.open(file(name))
        runCatching { db.execute("PRAGMA foreign_keys = ON") }
        return db
    }

    fun sizeOf(name: String) = file(name).length()

    companion object { const val EXT = ".sqlite" }
}

/** 一個欄位的資訊（DESCRIBE / information_schema 共用） */
class ColInfo(
    val name: String,
    val type: String,
    val notNull: Boolean,
    val default: String?,
    val pk: Int,
    var key: String,
    val autoInc: Boolean,
    val position: Int,
)

class IdxInfo(val name: String, val displayName: String, val unique: Boolean, val primary: Boolean, val columns: List<String>)

object Schema {
    /** 使用者的資料表和 view。android_metadata 是 Android 開啟資料庫時自動建立的內部表，不列出來 */
    fun tables(db: SqlDb): List<Pair<String, String>> =
        db.query("SELECT name, type FROM sqlite_master WHERE type IN ('table','view') AND name NOT LIKE 'sqlite_%' AND name <> 'android_metadata' ORDER BY name")
            .rows.map { it[0].toString() to it[1].toString() }

    fun tableSql(db: SqlDb, table: String): String? =
        db.query("SELECT sql FROM sqlite_master WHERE name = ? COLLATE NOCASE AND type IN ('table','view')", listOf(table)).rows.firstOrNull()?.get(0)?.toString()

    fun realTableName(db: SqlDb, table: String): String? =
        db.query("SELECT name FROM sqlite_master WHERE name = ? COLLATE NOCASE AND type IN ('table','view')", listOf(table)).rows.firstOrNull()?.get(0)?.toString()

    fun indexes(db: SqlDb, table: String): List<IdxInfo> {
        val out = ArrayList<IdxInfo>()
        val cols = columnsRaw(db, table)
        val pkCols = cols.filter { it.pk > 0 }.sortedBy { it.pk }.map { it.name }
        if (pkCols.isNotEmpty()) out += IdxInfo("PRIMARY", "PRIMARY", unique = true, primary = true, columns = pkCols)
        val list = db.query("PRAGMA index_list(${SqlLexer.quoteIdent(table)})")
        val nameIdx = list.columns.indexOf("name")
        val uniqIdx = list.columns.indexOf("unique")
        val originIdx = list.columns.indexOf("origin")
        for (r in list.rows) {
            val name = r[nameIdx].toString()
            if (originIdx >= 0 && r[originIdx] == "pk") continue
            val ic = db.query("PRAGMA index_info(${SqlLexer.quoteIdent(name)})").rows.sortedBy { (it[0] as Number).toLong() }.map { it[2]?.toString() ?: "" }
            val unique = (r[uniqIdx] as? Number)?.toLong() == 1L
            val display = when {
                name.startsWith(table + "__") -> name.removePrefix(table + "__")
                name.startsWith("sqlite_autoindex_") -> ic.firstOrNull() ?: name
                else -> name
            }
            out += IdxInfo(name, display, unique, primary = false, columns = ic)
        }
        return out
    }

    private fun columnsRaw(db: SqlDb, table: String): List<ColInfo> {
        val r = db.query("PRAGMA table_info(${SqlLexer.quoteIdent(table)})")
        return r.rows.map { row ->
            ColInfo(
                name = row[1].toString(),
                type = row[2]?.toString() ?: "",
                notNull = (row[3] as? Number)?.toLong() == 1L,
                default = row[4]?.toString(),
                pk = (row[5] as? Number)?.toInt() ?: 0,
                key = "",
                autoInc = false,
                position = ((row[0] as? Number)?.toInt() ?: 0) + 1,
            )
        }
    }

    fun columns(db: SqlDb, table: String): List<ColInfo> {
        val cols = columnsRaw(db, table)
        val sql = tableSql(db, table) ?: ""
        val hasAutoInc = sql.contains("AUTOINCREMENT", ignoreCase = true)
        val idx = runCatching { indexes(db, table) }.getOrDefault(emptyList())
        return cols.map { c ->
            val key = when {
                c.pk > 0 -> "PRI"
                idx.any { it.unique && it.columns == listOf(c.name) } -> "UNI"
                idx.any { it.columns.firstOrNull() == c.name } -> "MUL"
                else -> ""
            }
            ColInfo(
                c.name, c.type.lowercase(), c.notNull || c.pk > 0, unquoteDefault(c.default), c.pk, key,
                autoInc = c.pk > 0 && c.type.equals("INTEGER", true) && hasAutoInc && cols.count { it.pk > 0 } == 1,
                position = c.position,
            )
        }
    }

    private fun unquoteDefault(d: String?): String? {
        if (d == null) return null
        if (d.equals("NULL", true)) return null
        if (d.length >= 2 && d.startsWith("'") && d.endsWith("'")) return d.substring(1, d.length - 1).replace("''", "'")
        return d
    }

    /** SQLite 型別 → MySQL 的 DATA_TYPE（給 information_schema） */
    fun dataType(type: String): String {
        val t = type.lowercase().substringBefore('(').trim()
        return when {
            t.isEmpty() -> "text"
            t == "integer" -> "int"
            t == "boolean" || t == "bool" -> "tinyint"
            t == "real" -> "double"
            else -> t
        }
    }
}
