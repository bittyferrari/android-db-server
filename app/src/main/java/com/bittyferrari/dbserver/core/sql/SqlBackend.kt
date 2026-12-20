package com.bittyferrari.dbserver.core.sql

import java.io.Closeable
import java.io.File

/**
 * 底層 SQLite 的抽象層。
 * Android 上用 android.database.sqlite（AndroidSqlite.kt），
 * 電腦上測試用 sqlite-jdbc（src/test 裡的 JdbcSqlite.kt）。
 *
 * 值的型別只會是：Long、Double、String、ByteArray、null。
 */
interface SqlBackend {
    fun open(file: File): SqlDb
    fun openMemory(): SqlDb
}

class SqlRows(val columns: List<String>, val rows: List<Array<Any?>>)

class SqlChange(val changes: Long, val lastInsertId: Long)

class SqlException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 一條 SQLite 連線。同一個物件只會被同一個執行緒使用（或由呼叫端加鎖）。 */
interface SqlDb : Closeable {
    /** 會回傳資料列的語句（SELECT、PRAGMA…）。args 只放 String。 */
    fun query(sql: String, args: List<String> = emptyList()): SqlRows

    /** 不回傳資料列的語句。回傳影響列數與最後的 rowid。 */
    fun execute(sql: String, args: List<Any?> = emptyList()): SqlChange

    fun begin()
    fun commit()
    fun rollback()
    val inTransaction: Boolean
}

fun SqlDb.queryLong(sql: String, args: List<String> = emptyList()): Long? =
    query(sql, args).rows.firstOrNull()?.get(0)?.let { (it as? Number)?.toLong() ?: it.toString().toLongOrNull() }

/** 在交易裡執行；已經在交易中就直接執行。 */
inline fun <T> SqlDb.tx(block: () -> T): T {
    if (inTransaction) return block()
    begin()
    try {
        val r = block()
        commit()
        return r
    } catch (e: Throwable) {
        runCatching { rollback() }
        throw e
    }
}
