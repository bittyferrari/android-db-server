package com.bittyferrari.dbserver

import android.database.Cursor
import android.database.CursorWindow
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.Build
import com.bittyferrari.dbserver.core.sql.SqlBackend
import com.bittyferrari.dbserver.core.sql.SqlChange
import com.bittyferrari.dbserver.core.sql.SqlDb
import com.bittyferrari.dbserver.core.sql.SqlException
import com.bittyferrari.dbserver.core.sql.SqlRows
import java.io.File

/** Android 內建 SQLite */
object AndroidSqlite : SqlBackend {
    override fun open(file: File): SqlDb {
        file.parentFile?.mkdirs()
        val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY)
        // WAL：讀取不會被寫入擋住
        runCatching { db.enableWriteAheadLogging() }
        return AndroidDb(db)
    }

    override fun openMemory(): SqlDb = AndroidDb(SQLiteDatabase.create(null))
}

private val FK_PRAGMA = Regex("""^\s*PRAGMA\s+foreign_keys\s*=\s*(\w+)""", RegexOption.IGNORE_CASE)

private class AndroidDb(private val db: SQLiteDatabase) : SqlDb {

    private inline fun <T> wrap(block: () -> T): T = try { block() } catch (e: SQLiteException) {
        throw SqlException(e.message ?: e.toString(), e)
    }

    override fun query(sql: String, args: List<String>): SqlRows = wrap {
        val c = db.rawQuery(sql, if (args.isEmpty()) null else args.toTypedArray())
        // Mongo 文件可能超過預設 2MB 的 CursorWindow
        if (Build.VERSION.SDK_INT >= 28 && c is SQLiteCursor && sql.contains("SELECT doc", ignoreCase = true)) {
            c.setWindow(CursorWindow("big", 20L * 1024 * 1024))
        }
        c.use { readAll(it) }
    }

    private fun readAll(c: Cursor): SqlRows {
        val cols = c.columnNames.toList()
        val n = cols.size
        val rows = ArrayList<Array<Any?>>()
        while (c.moveToNext()) {
            rows += Array(n) { i ->
                when (c.getType(i)) {
                    Cursor.FIELD_TYPE_NULL -> null
                    Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                    Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                    Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                    else -> c.getString(i)
                }
            }
        }
        return SqlRows(cols, rows)
    }

    override fun execute(sql: String, args: List<Any?>): SqlChange = wrap {
        val head = sql.trimStart().substringBefore(' ').uppercase()
        // foreign_keys 是每條連線各自的設定；WAL 有多條連線，要用 Android 的 API 一次設定全部
        FK_PRAGMA.find(sql)?.let { m ->
            val on = m.groupValues[1].uppercase() in setOf("ON", "1", "TRUE", "YES")
            runCatching { db.setForeignKeyConstraintsEnabled(on) }
            return@wrap SqlChange(0, 0)
        }
        // PRAGMA 在交易內不一定生效、而且可能回傳資料列；VACUUM 不能在交易內
        if (head == "PRAGMA" || head == "VACUUM" || head == "ATTACH" || head == "DETACH") {
            if (head == "PRAGMA") db.rawQuery(sql, null).use { it.moveToFirst() } else db.execSQL(sql)
            return@wrap SqlChange(0, 0)
        }
        // 包在交易裡，確保 changes() 讀的是同一條連線
        val own = !db.inTransaction()
        if (own) db.beginTransactionNonExclusive()
        try {
            db.compileStatement(sql).use { st ->
                args.forEachIndexed { i, a ->
                    val k = i + 1
                    when (a) {
                        null -> st.bindNull(k)
                        is Long -> st.bindLong(k, a)
                        is Int -> st.bindLong(k, a.toLong())
                        is Double -> st.bindDouble(k, a)
                        is ByteArray -> st.bindBlob(k, a)
                        else -> st.bindString(k, a.toString())
                    }
                }
                st.execute()
            }
            val ch = db.rawQuery("SELECT changes(), last_insert_rowid()", null).use {
                it.moveToFirst(); SqlChange(it.getLong(0), it.getLong(1))
            }
            if (own) db.setTransactionSuccessful()
            ch
        } finally {
            if (own) db.endTransaction()
        }
    }

    override fun begin() = wrap { db.beginTransactionNonExclusive() }
    override fun commit() = wrap { db.setTransactionSuccessful(); db.endTransaction() }
    override fun rollback() = wrap { db.endTransaction() }
    override val inTransaction: Boolean get() = db.inTransaction()
    override fun close() { runCatching { db.close() } }
}
