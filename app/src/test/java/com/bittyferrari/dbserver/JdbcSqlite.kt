package com.bittyferrari.dbserver

import com.bittyferrari.dbserver.core.sql.SqlBackend
import com.bittyferrari.dbserver.core.sql.SqlChange
import com.bittyferrari.dbserver.core.sql.SqlDb
import com.bittyferrari.dbserver.core.sql.SqlException
import com.bittyferrari.dbserver.core.sql.SqlRows
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.sql.Types

/** 電腦上測試用的 SQLite（sqlite-jdbc）。 */
object JdbcSqlite : SqlBackend {
    override fun open(file: File): SqlDb = JdbcDb(DriverManager.getConnection("jdbc:sqlite:" + file.absolutePath))
    override fun openMemory(): SqlDb = JdbcDb(DriverManager.getConnection("jdbc:sqlite::memory:"))
}

private class JdbcDb(private val c: Connection) : SqlDb {
    init {
        c.createStatement().use { it.execute("PRAGMA busy_timeout = 3000") }
    }

    private inline fun <T> wrap(block: () -> T): T = try { block() } catch (e: SQLException) {
        throw SqlException(e.message?.removePrefix("[SQLITE_ERROR] SQL error or missing database ")?.trim('(', ')') ?: e.toString(), e)
    }

    override fun query(sql: String, args: List<String>): SqlRows = wrap {
        c.prepareStatement(sql).use { st ->
            args.forEachIndexed { i, a -> st.setString(i + 1, a) }
            st.executeQuery().use { rs ->
                val md = rs.metaData
                val n = md.columnCount
                val cols = (1..n).map { md.getColumnLabel(it) }
                val rows = ArrayList<Array<Any?>>()
                while (rs.next()) {
                    rows += Array(n) { i ->
                        val v = rs.getObject(i + 1)
                        when (v) {
                            null -> null
                            is Int -> v.toLong()
                            is Long -> v
                            is Double -> v
                            is Float -> v.toDouble()
                            is ByteArray -> v
                            else -> v.toString()
                        }
                    }
                }
                SqlRows(cols, rows)
            }
        }
    }

    override fun execute(sql: String, args: List<Any?>): SqlChange = wrap {
        c.prepareStatement(sql).use { st ->
            args.forEachIndexed { i, a ->
                when (a) {
                    null -> st.setNull(i + 1, Types.NULL)
                    is Long -> st.setLong(i + 1, a)
                    is Int -> st.setLong(i + 1, a.toLong())
                    is Double -> st.setDouble(i + 1, a)
                    is ByteArray -> st.setBytes(i + 1, a)
                    else -> st.setString(i + 1, a.toString())
                }
            }
            st.execute()
        }
        c.createStatement().use { st ->
            st.executeQuery("SELECT changes(), last_insert_rowid()").use { rs ->
                rs.next(); SqlChange(rs.getLong(1), rs.getLong(2))
            }
        }
    }

    override fun begin() = wrap { c.autoCommit = false }
    override fun commit() = wrap { c.commit(); c.autoCommit = true }
    override fun rollback() = wrap { c.rollback(); c.autoCommit = true }
    override val inTransaction get() = !c.autoCommit
    override fun close() { runCatching { c.close() } }
}
