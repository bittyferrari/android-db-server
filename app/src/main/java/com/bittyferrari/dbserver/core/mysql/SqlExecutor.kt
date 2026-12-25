package com.bittyferrari.dbserver.core.mysql

import com.bittyferrari.dbserver.core.LogEvent
import com.bittyferrari.dbserver.core.LogText
import com.bittyferrari.dbserver.core.mysql.MySqlTranslator.lit
import com.bittyferrari.dbserver.core.sql.SqlDb
import com.bittyferrari.dbserver.core.sql.SqlException
import com.bittyferrari.dbserver.core.sql.SqlRows
import com.bittyferrari.dbserver.core.validDbName
import java.io.ByteArrayOutputStream

sealed class Res {
    class Ok(val affected: Long = 0, val lastId: Long = 0, val info: String? = null) : Res()
    class Err(val code: Int, val state: String, val msg: String) : Res()
    class Rows(val columns: List<String>, val rows: List<Array<Any?>>) : Res()
}

class Stmt(val id: Int, val sql: String, val toks: List<Tok>, val nParams: Int) {
    val types = IntArray(nParams) { ColType.VAR_STRING }
    val longData = HashMap<Int, ByteArrayOutputStream>()
}

/** 一條 MySQL 連線的狀態與語句執行。 */
internal class SqlExecutor(private val srv: MySqlServer, private val session: MySqlSession) : TranslateContext {
    override var currentDb: String? = null
        private set
    private var db: SqlDb? = null
    private var memDb: SqlDb? = null
    /** 這條語句用 `db`.`table` 指定的資料庫（和 currentDb 不同時才有值） */
    private var routedDb: String? = null
    /** routedDb 用的連線；平常語句結束就關掉，在交易中則留到 COMMIT / ROLLBACK */
    private val otherDbs = LinkedHashMap<String, SqlDb>()
    /** 用 BEGIN / START TRANSACTION 開始、還沒結束的交易 */
    private var explicitTx = false
    private val activeDb get() = routedDb ?: currentDb
    var autocommit = true
        private set
    val inTransaction get() = openDbs().any { it.inTransaction }

    override var lastInsertId = 0L
    override var foundRows = 0L
    override var rowCount = -1L
    override val userAtHost get() = "${session.user}@${session.host}"
    override val connectionId get() = session.id

    private val userVars = HashMap<String, Any?>()
    private val sessVars = HashMap<String, Any?>()
    val stmts = HashMap<Int, Stmt>()
    private var nextStmt = 1

    private val catalog get() = srv.catalog

    override fun sysVar(name: String): Any? {
        if (sessVars.containsKey(name)) return sessVars[name]
        return when (name) {
            "autocommit" -> if (autocommit) 1L else 0L
            "last_insert_id", "identity" -> lastInsertId
            "port" -> srv.port.toLong()
            "pseudo_thread_id" -> session.id
            else -> srv.globalVars[name]
        }
    }

    override fun userVar(name: String): Any? = userVars[name]

    private fun openDbs(): List<SqlDb> = listOfNotNull(db, memDb) + otherDbs.values

    private fun handle(): SqlDb {
        routedDb?.let { name ->
            return otherDbs.getOrPut(name) {
                catalog.open(name).also { if (sessVars["foreign_key_checks"] == 0L) it.execute("PRAGMA foreign_keys = OFF") }
            }
        }
        if (currentDb != null && !currentDb.equals("information_schema", true)) {
            db?.let { return it }
            return catalog.open(currentDb!!).also { db = it }
        }
        return memDb ?: srv.catalog.backend.openMemory().also { memDb = it }
    }

    fun close() {
        for (d in openDbs()) {
            runCatching { if (d.inTransaction) d.rollback() }
            runCatching { d.close() }
        }
        db = null; memDb = null; otherDbs.clear()
    }

    // ───────────────────────── 切換資料庫 ─────────────────────────

    fun use(name: String): Res.Err? {
        if (name.equals("information_schema", true)) {
            switchTo("information_schema"); return null
        }
        val real = catalog.resolve(name) ?: return Res.Err(1049, "42000", "Unknown database '$name'")
        switchTo(real)
        return null
    }

    private fun switchTo(name: String?) {
        if (name == currentDb) return
        runCatching { if (db?.inTransaction == true) db?.commit() }
        runCatching { db?.close() }
        db = name?.let { otherDbs.remove(it) } // 交易中已經開著的連線直接沿用，避免自己鎖住自己
        currentDb = name
    }

    private fun commitAll() {
        explicitTx = false
        for (d in openDbs()) if (d.inTransaction) d.commit()
    }

    private fun rollbackAll() {
        explicitTx = false
        for (d in openDbs()) if (d.inTransaction) d.rollback()
    }

    private fun closeIdleOthers() {
        val it = otherDbs.values.iterator()
        while (it.hasNext()) {
            val d = it.next()
            if (!d.inTransaction) { runCatching { d.close() }; it.remove() }
        }
    }

    /** 語句指定了別的資料庫時設定 routedDb；沒辦法執行時回傳錯誤。 */
    private fun route(toks: List<Tok>): Res.Err? {
        val refs = DbRefs.find(toks)
        // information_schema 是另外模擬的，由 Plan.InfoQuery 處理
        if (refs.dbs.isEmpty() || refs.dbs.any { it.equals("information_schema", true) }) return null
        val names = refs.dbs.map { catalog.resolve(it) ?: return Res.Err(1049, "42000", "Unknown database '$it'") }.distinct()
        if (refs.hasUnqualified && currentDb == null) return Res.Err(1046, "3D000", "No database selected")
        val all = if (refs.hasUnqualified) (names + currentDb!!).distinct() else names
        if (all.size > 1) return Res.Err(1235, "42000", "DbServer does not support using several databases in one statement (${all.joinToString(", ")})")
        if (all[0] == currentDb) return null
        if (toks[0].isWord("CREATE") && toks.getOrNull(1)?.isWord("TEMPORARY") == true)
            return Res.Err(1235, "42000", "DbServer can only create temporary tables in the current database; run USE `${all[0]}` first")
        routedDb = all[0]
        return null
    }

    /** 翻譯時把 routedDb 當成目前的資料庫，這樣 `db`.`table` 的前綴會被去掉 */
    private inner class RoutedContext(override val currentDb: String?) : TranslateContext by this@SqlExecutor {
        override val sessionDb get() = this@SqlExecutor.currentDb
    }

    // ───────────────────────── 執行 ─────────────────────────

    fun runText(sql: String): List<Res> {
        MySqlTranslator.originalSource.set(sql)
        val toks = try { SqlLexer.lex(sql) } catch (e: SqlSyntaxError) {
            return listOf(Res.Err(1064, "42000", "You have an error in your SQL syntax: ${e.message}"))
        }
        val stmts = MySqlTranslator.splitStatements(toks)
        if (stmts.isEmpty()) return listOf(Res.Err(1065, "42000", "Query was empty"))
        val out = ArrayList<Res>()
        for (s in stmts) {
            val r = runOne(s)
            out += r
            if (r is Res.Err) break
        }
        return out
    }

    fun prepare(sql: String): Stmt {
        val toks = SqlLexer.lex(sql)
        val parts = MySqlTranslator.splitStatements(toks)
        if (parts.size > 1) throw SqlSyntaxError("Prepared statements cannot contain multiple statements")
        val body = parts.firstOrNull() ?: emptyList()
        val st = Stmt(nextStmt++, sql, body, body.count { it.type == T.PARAM })
        stmts[st.id] = st
        return st
    }

    fun runPrepared(st: Stmt, values: List<Any?>): Res {
        MySqlTranslator.originalSource.set(st.sql)
        var k = 0
        val bound = st.toks.map { t -> if (t.type == T.PARAM) lit(values.getOrNull(k++), t.pre) else t }
        return runOne(bound)
    }

    private fun runOne(toks: List<Tok>): Res = try {
        route(toks) ?: runRouted(toks)
    } finally {
        routedDb = null
        closeIdleOthers()
    }

    private fun runRouted(toks: List<Tok>): Res {
        val ctx = if (routedDb != null) RoutedContext(routedDb) else this
        val plan = try { MySqlTranslator.translate(toks, ctx) } catch (e: SqlSyntaxError) {
            return Res.Err(1064, "42000", "You have an error in your SQL syntax: ${e.message}")
        } catch (e: IndexOutOfBoundsException) {
            return Res.Err(1064, "42000", "You have an error in your SQL syntax near '${SqlLexer.render(toks).take(80)}'")
        }
        return try {
            execPlan(plan)
        } catch (e: SqlException) {
            mapError(e.message ?: "")
        } catch (e: SqlSyntaxError) {
            Res.Err(1064, "42000", "You have an error in your SQL syntax: ${e.message}")
        } catch (e: Exception) {
            mapError(e.message ?: e.toString())
        }
    }

    private fun execPlan(plan: Plan): Res = when (plan) {
        is Plan.Query -> {
            val r = handle().query(plan.sql)
            foundRows = r.rows.size.toLong(); rowCount = -1
            Res.Rows(r.columns, r.rows)
        }
        is Plan.InfoQuery -> {
            val info = InfoSchema.build(srv, catalog.backend)
            try {
                val r = info.query(plan.sql)
                foundRows = r.rows.size.toLong()
                Res.Rows(r.columns, r.rows)
            } finally { info.close() }
        }
        is Plan.Exec -> runExec(plan)
        is Plan.Use -> use(plan.db) ?: Res.Ok()
        is Plan.CreateDb -> {
            val existing = catalog.resolve(plan.name)
            when {
                existing != null || plan.name.equals("information_schema", true) ->
                    if (plan.ifNotExists) Res.Ok() else Res.Err(1007, "HY000", "Can't create database '${plan.name}'; database exists")
                !validDbName(plan.name) -> Res.Err(1102, "42000", "Incorrect database name '${plan.name}' (use letters, digits, _ - \$)")
                else -> {
                    catalog.create(plan.name)
                    srv.log(LogEvent.Kind.WRITE, LogText.DB_CREATED, plan.name)
                    srv.dataChanged()
                    Res.Ok(1)
                }
            }
        }
        is Plan.DropDb -> {
            val real = catalog.resolve(plan.name)
            if (real == null) {
                if (plan.ifExists) Res.Ok() else Res.Err(1008, "HY000", "Can't drop database '${plan.name}'; database doesn't exist")
            } else {
                if (real == currentDb) switchTo(null)
                otherDbs.remove(real)?.let { d -> runCatching { if (d.inTransaction) d.rollback() }; runCatching { d.close() } }
                catalog.drop(real)
                srv.log(LogEvent.Kind.WRITE, LogText.DB_DROPPED, real)
                srv.dataChanged()
                Res.Ok(0)
            }
        }
        is Plan.Show -> show(plan.toks)
        is Plan.Describe -> describe(plan.table, plan.db, plan.full)
        is Plan.SetVars -> { for (it in plan.items) setVar(it); Res.Ok() }
        Plan.Begin -> { commitAll(); handle().begin(); explicitTx = true; Res.Ok() }
        Plan.Commit -> { commitAll(); Res.Ok() }
        Plan.Rollback -> { rollbackAll(); Res.Ok() }
        is Plan.Ok -> Res.Ok(info = plan.info)
        is Plan.Fail -> Res.Err(plan.code, plan.state, plan.msg)
    }

    private fun runExec(plan: Plan.Exec): Res {
        if (activeDb.equals("information_schema", true)) return Res.Err(1044, "42000", "Access denied to database 'information_schema'")
        val h = handle()
        if ((!autocommit || explicitTx) && !h.inTransaction) h.begin()
        var affected = 0L
        var lastId = 0L
        for (raw in plan.sqls) {
            var sql = raw
            if (sql.startsWith(MySqlTranslator.CREATE_LIKE)) {
                createLike(h, sql); continue
            }
            if (plan.upsertTable != null) sql = sql.replace(MySqlTranslator.CONFLICT_TARGET, conflictTarget(h, plan.upsertTable, sql))
            val ch = try { h.execute(sql) } catch (e: SqlException) {
                // TRUNCATE 時 sqlite_sequence 可能不存在
                if (sql.contains("sqlite_sequence")) continue else throw e
            }
            if (plan.dml) {
                affected += ch.changes
                if (plan.isInsert && ch.changes > 0) lastId = ch.lastInsertId
            }
        }
        if (plan.isInsert && lastId > 0) lastInsertId = lastId
        rowCount = affected
        if (!plan.dml) srv.dataChanged()
        if (srv.config.logWrites) srv.log(LogEvent.Kind.WRITE, LogText.RAW, (activeDb?.let { "$it: " } ?: "") + plan.sqls.first().take(160))
        return Res.Ok(affected, if (plan.isInsert) lastId else 0)
    }

    private fun createLike(h: SqlDb, marker: String) {
        val parts = marker.removePrefix(MySqlTranslator.CREATE_LIKE).split('\u0000')
        val (newName, src, ine) = Triple(parts[0], parts[1], parts[2] == "1")
        val realSrc = Schema.realTableName(h, src) ?: throw SqlException("no such table: $src")
        val sql = Schema.tableSql(h, realSrc)!!
        val body = sql.substring(sql.indexOf('('))
        h.execute("CREATE TABLE ${if (ine) "IF NOT EXISTS " else ""}${SqlLexer.quoteIdent(newName)} $body")
        val idx = h.query("SELECT name, sql FROM sqlite_master WHERE type = 'index' AND tbl_name = ? AND sql IS NOT NULL", listOf(realSrc))
        for (r in idx.rows) {
            val oldName = r[0].toString()
            val display = if (oldName.startsWith(realSrc + "__")) oldName.removePrefix(realSrc + "__") else oldName
            val isql = r[1].toString()
            val unique = isql.trimStart().startsWith("CREATE UNIQUE", true)
            val cols = isql.substring(isql.lastIndexOf('('))
            h.execute("CREATE ${if (unique) "UNIQUE " else ""}INDEX ${SqlLexer.quoteIdent(MySqlTranslator.indexName(newName, display))} ON ${SqlLexer.quoteIdent(newName)} $cols")
        }
    }

    /** ON DUPLICATE KEY UPDATE → 找出 INSERT 欄位涵蓋的主鍵或唯一索引當作衝突目標 */
    private fun conflictTarget(h: SqlDb, table: String, sql: String): String {
        val real = Schema.realTableName(h, table) ?: return ""
        val idx = Schema.indexes(h, real).filter { it.unique }
        val m = Regex("""INTO\s+(?:"(?:[^"]|"")*"|[^\s(]+)\s*\(([^)]*)\)""", RegexOption.IGNORE_CASE).find(sql)
        val insertCols = m?.groupValues?.get(1)?.split(',')?.map { it.trim().trim('"', '`').lowercase() }
        val pick = if (insertCols != null) idx.firstOrNull { k -> k.columns.all { it.lowercase() in insertCols } } else null
        val chosen = pick ?: idx.firstOrNull { it.primary } ?: idx.firstOrNull() ?: return ""
        return "(" + chosen.columns.joinToString(", ") { SqlLexer.quoteIdent(it) } + ")"
    }

    private fun setVar(item: SetItem) {
        val v = evalValue(item.value)
        if (item.isUser) { userVars[item.name] = v; return }
        val name = item.name.removePrefix("@@")
        when (name) {
            "autocommit" -> {
                val on = when (v) { is Number -> v.toLong() != 0L; is String -> v.equals("ON", true) || v == "1" || v.equals("TRUE", true); else -> true }
                if (on && !autocommit) commitAll()
                autocommit = on
            }
            "foreign_key_checks" -> {
                // mysqldump 匯入時會先關掉外鍵檢查
                val on = when (v) { is Number -> v.toLong() != 0L; is String -> v.equals("ON", true) || v == "1"; else -> true }
                sessVars[name] = if (on) 1L else 0L
                val h = handle()
                if (!h.inTransaction) runCatching { h.execute("PRAGMA foreign_keys = ${if (on) "ON" else "OFF"}") }
            }
            else -> sessVars[name] = v
        }
    }

    private fun evalValue(toks: List<Tok>): Any? {
        val t = toks.singleOrNull()
        if (t != null) {
            when (t.type) {
                T.STRING -> return t.text
                T.NUMBER -> return t.text.toLongOrNull() ?: t.text.toDoubleOrNull()
                T.WORD -> return when (t.up) { "NULL" -> null; "TRUE", "ON" -> if (t.up == "ON") "ON" else 1L; "FALSE", "OFF" -> if (t.up == "OFF") "OFF" else 0L; "DEFAULT" -> null; else -> t.text }
                T.QIDENT -> return t.text
                T.SYSVAR -> return sysVar(t.text)
                T.USERVAR -> return userVar(t.text)
                else -> {}
            }
        }
        val expr = MySqlTranslator.rewrite(MySqlTranslator.operatorPass(toks, this), this)
        return handle().query("SELECT " + SqlLexer.render(expr)).rows.firstOrNull()?.get(0)
    }

    // ───────────────────────── 錯誤轉換 ─────────────────────────

    /**
     * 取出 SQLite 真正的錯誤訊息：
     * Android：no such table: t (code 1 SQLITE_ERROR[1]): , while compiling: SELECT ...
     * sqlite-jdbc：[SQLITE_CONSTRAINT_UNIQUE] A UNIQUE constraint failed (UNIQUE constraint failed: t.id)
     */
    private fun sqliteMessage(raw: String): String {
        val code = ANDROID_CODE.find(raw)
        return when {
            code != null -> raw.substring(0, code.range.first)
            raw.startsWith("[SQLITE") -> raw.substringAfter("(", raw).removeSuffix(")")
            else -> raw
        }.trim().ifEmpty { raw }
    }

    private fun mapError(raw: String): Res.Err {
        val msg = sqliteMessage(raw)
        fun after(key: String) = msg.substringAfter(key).trim()
        return when {
            msg.contains("no such table:") -> {
                val t = after("no such table:")
                if (activeDb == null) Res.Err(1046, "3D000", "No database selected")
                else Res.Err(1146, "42S02", "Table '$activeDb.$t' doesn't exist")
            }
            msg.contains("no such column:") -> Res.Err(1054, "42S22", "Unknown column '${after("no such column:")}' in 'field list'")
            msg.contains("UNIQUE constraint failed:") -> Res.Err(1062, "23000", "Duplicate entry for key '${after("UNIQUE constraint failed:")}'")
            msg.contains("PRIMARY KEY") && msg.contains("constraint failed") -> Res.Err(1062, "23000", "Duplicate entry for key 'PRIMARY'")
            msg.contains("NOT NULL constraint failed:") -> Res.Err(1048, "23000", "Column '${after("NOT NULL constraint failed:").substringAfter('.')}' cannot be null")
            msg.contains("FOREIGN KEY constraint failed") -> Res.Err(1452, "23000", "Cannot add or update a child row: a foreign key constraint fails")
            msg.contains("already exists") && msg.contains("table", true) -> Res.Err(1050, "42S01", "Table '${msg.substringAfter("table ").substringBefore(" already").trim('"')}' already exists")
            msg.contains("already exists") && msg.contains("index", true) -> Res.Err(1061, "42000", "Duplicate key name")
            msg.contains("duplicate column name") -> Res.Err(1060, "42S21", "Duplicate column name '${after("duplicate column name:")}'")
            msg.contains("no such function:") -> Res.Err(1305, "42000", "FUNCTION ${after("no such function:")} does not exist (not supported by DbServer)")
            msg.contains("no such index:") -> Res.Err(1091, "42000", "Can't DROP '${after("no such index:")}'; check that column/key exists")
            msg.contains("database is locked") || msg.contains("SQLITE_BUSY") -> Res.Err(1205, "HY000", "Lock wait timeout exceeded; try restarting transaction")
            msg.contains("syntax error") || msg.contains("near \"") -> Res.Err(1064, "42000", "You have an error in your SQL syntax ($msg)")
            msg.contains("no such savepoint") -> Res.Err(1305, "42000", "SAVEPOINT does not exist")
            else -> Res.Err(1105, "HY000", msg)
        }
    }

    // ───────────────────────── SHOW / DESCRIBE ─────────────────────────

    private fun likeRegex(p: String): Regex {
        val sb = StringBuilder()
        var i = 0
        while (i < p.length) {
            val c = p[i]
            when {
                c == '\\' && i + 1 < p.length -> { sb.append(Regex.escape(p[i + 1].toString())); i++ }
                c == '%' -> sb.append(".*")
                c == '_' -> sb.append(".")
                else -> sb.append(Regex.escape(c.toString()))
            }
            i++
        }
        return Regex(sb.toString(), setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    }

    private inline fun <T> withDb(name: String?, block: (SqlDb, String) -> T): T {
        val n = name ?: currentDb ?: throw NoDb()
        if (n.equals(currentDb, true) && db != null) return block(db!!, currentDb!!)
        val real = catalog.resolve(n) ?: throw UnknownDb(n)
        if (real == currentDb) return block(handle(), real)
        val d = catalog.open(real)
        try { return block(d, real) } finally { d.close() }
    }

    private class NoDb : Exception()
    private class UnknownDb(val name: String) : Exception()

    private fun rows(cols: List<String>, data: List<List<Any?>>) = Res.Rows(cols, data.map { it.toTypedArray() })

    private fun show(toks: List<Tok>): Res = try { showInner(toks) } catch (e: NoDb) {
        Res.Err(1046, "3D000", "No database selected")
    } catch (e: UnknownDb) {
        Res.Err(1049, "42000", "Unknown database '${e.name}'")
    }

    private fun showInner(toks: List<Tok>): Res {
        var i = 1
        var full = false
        while (i < toks.size && toks[i].isWord("GLOBAL", "SESSION", "LOCAL", "FULL", "EXTENDED", "STORAGE")) { if (toks[i].isWord("FULL")) full = true; i++ }
        val w = toks.getOrNull(i)?.up ?: return Res.Err(1064, "42000", "SHOW what?")
        val likeIdx = toks.indexOfFirst { it.isWord("LIKE") }
        val like = if (likeIdx > 0) toks.getOrNull(likeIdx + 1)?.takeIf { it.type == T.STRING }?.let { likeRegex(it.text) } else null
        val whereIdx = toks.indexOfFirst { it.isWord("WHERE") }
        val whereNames = if (whereIdx > 0) toks.drop(whereIdx).filter { it.type == T.STRING }.map { it.text.lowercase() }.toSet() else null
        fun fromArg(after: Int): String? {
            for (k in after until toks.size) if (toks[k].isWord("FROM", "IN")) return toks.getOrNull(k + 1)?.text
            return null
        }
        fun ok(name: String) = (like == null || like.matches(name)) && (whereNames == null || whereNames.isEmpty() || name.lowercase() in whereNames)

        return when (w) {
            "DATABASES", "SCHEMAS" -> rows(listOf("Database"), (listOf("information_schema") + catalog.list()).filter { ok(it) }.map { listOf(it) })
            "TABLES" -> {
                val dbName = fromArg(i + 1) ?: currentDb ?: throw NoDb()
                if (dbName.equals("information_schema", true)) {
                    val names = InfoSchema.TABLE_NAMES.filter { ok(it) }
                    return rows(listOf("Tables_in_information_schema") + (if (full) listOf("Table_type") else emptyList()),
                        names.map { if (full) listOf(it, "SYSTEM VIEW") else listOf(it) })
                }
                withDb(dbName) { d, real ->
                    val list = Schema.tables(d).filter { ok(it.first) }
                    rows(listOf("Tables_in_$real") + (if (full) listOf("Table_type") else emptyList()),
                        list.map { (n, t) -> if (full) listOf(n, if (t == "view") "VIEW" else "BASE TABLE") else listOf(n) })
                }
            }
            "COLUMNS", "FIELDS" -> {
                val k = toks.indexOfFirst { it.isWord("FROM", "IN") }
                val (table, next, qdb) = MySqlTranslator.tableNameDb(toks, k + 1)
                val dbName = qdb ?: fromArg(next)
                describe(table, dbName, full, like)
            }
            "INDEX", "INDEXES", "KEYS" -> {
                val k = toks.indexOfFirst { it.isWord("FROM", "IN") }
                val (table, next, qdb) = MySqlTranslator.tableNameDb(toks, k + 1)
                withDb(qdb ?: fromArg(next)) { d, real ->
                    val t = Schema.realTableName(d, table) ?: return Res.Err(1146, "42S02", "Table '$real.$table' doesn't exist")
                    val cols = Schema.columns(d, t).associateBy { it.name }
                    val data = ArrayList<List<Any?>>()
                    for (ix in Schema.indexes(d, t)) for ((seq, c) in ix.columns.withIndex()) {
                        data += listOf(t, if (ix.unique) 0L else 1L, ix.displayName, (seq + 1).toLong(), c, "A", null, null, null,
                            if (cols[c]?.notNull == true) "" else "YES", "BTREE", "", "", "YES", null)
                    }
                    rows(listOf("Table", "Non_unique", "Key_name", "Seq_in_index", "Column_name", "Collation", "Cardinality", "Sub_part",
                        "Packed", "Null", "Index_type", "Comment", "Index_comment", "Visible", "Expression"), data)
                }
            }
            "CREATE" -> {
                val what = toks.getOrNull(i + 1)?.up
                when (what) {
                    "DATABASE", "SCHEMA" -> {
                        var k = i + 2
                        if (toks.getOrNull(k)?.isWord("IF") == true) k += 3
                        val n = toks[k].text
                        val real = catalog.resolve(n) ?: return Res.Err(1049, "42000", "Unknown database '$n'")
                        rows(listOf("Database", "Create Database"), listOf(listOf(real, "CREATE DATABASE `$real` /*!40100 DEFAULT CHARACTER SET utf8mb4 */")))
                    }
                    "TABLE", "VIEW" -> {
                        val (table, _, qdb) = MySqlTranslator.tableNameDb(toks, i + 2)
                        withDb(qdb) { d, real ->
                            val t = Schema.realTableName(d, table) ?: return Res.Err(1146, "42S02", "Table '$real.$table' doesn't exist")
                            val sql = Schema.tableSql(d, t) ?: ""
                            val extra = d.query("SELECT sql FROM sqlite_master WHERE type = 'index' AND tbl_name = ? AND sql IS NOT NULL", listOf(t)).rows.joinToString("") { ";\n" + it[0] }
                            if (what == "VIEW") rows(listOf("View", "Create View", "character_set_client", "collation_connection"), listOf(listOf(t, sql, "utf8mb4", "utf8mb4_general_ci")))
                            else rows(listOf("Table", "Create Table"), listOf(listOf(t, sql + extra)))
                        }
                    }
                    else -> Res.Err(1235, "42000", "SHOW CREATE $what is not supported")
                }
            }
            "VARIABLES" -> {
                val all = sortedMapOf<String, Any?>()
                all.putAll(srv.globalVars)
                all["autocommit"] = if (autocommit) "ON" else "OFF"
                all["port"] = srv.port.toLong()
                all.putAll(sessVars)
                rows(listOf("Variable_name", "Value"), all.filter { ok(it.key) }.map { listOf(it.key, it.value?.toString() ?: "") })
            }
            "STATUS" -> {
                val st = linkedMapOf<String, Any?>(
                    "Uptime" to (System.currentTimeMillis() - srv.startedAt) / 1000,
                    "Threads_connected" to srv.connectionCount.toLong(),
                    "Threads_running" to 1L,
                    "Questions" to srv.queries.get(),
                    "Queries" to srv.queries.get(),
                    "Ssl_cipher" to "",
                    "Ssl_version" to "",
                )
                rows(listOf("Variable_name", "Value"), st.filter { ok(it.key) }.map { listOf(it.key, it.value.toString()) })
            }
            "WARNINGS", "ERRORS" -> rows(listOf("Level", "Code", "Message"), emptyList())
            "COUNT" -> rows(listOf("@@session.warning_count"), listOf(listOf(0L)))
            "ENGINES" -> rows(listOf("Engine", "Support", "Comment", "Transactions", "XA", "Savepoints"),
                listOf(listOf("SQLite", "DEFAULT", "DbServer stores every database in an SQLite file", "YES", "NO", "YES"),
                    listOf("InnoDB", "YES", "Alias of SQLite", "YES", "NO", "YES")))
            "CHARACTER", "CHARSET" -> rows(listOf("Charset", "Description", "Default collation", "Maxlen"),
                listOf(listOf("utf8mb4", "UTF-8 Unicode", "utf8mb4_general_ci", 4L), listOf("utf8mb3", "UTF-8 Unicode", "utf8mb3_general_ci", 3L),
                    listOf("utf8", "UTF-8 Unicode", "utf8_general_ci", 3L), listOf("binary", "Binary pseudo charset", "binary", 1L)).filter { ok(it[0] as String) })
            "COLLATION" -> rows(listOf("Collation", "Charset", "Id", "Default", "Compiled", "Sortlen", "Pad_attribute"),
                listOf(listOf("utf8mb4_general_ci", "utf8mb4", 45L, "Yes", "Yes", 1L, "PAD SPACE"), listOf("utf8mb4_bin", "utf8mb4", 46L, "", "Yes", 1L, "PAD SPACE"),
                    listOf("utf8mb4_0900_ai_ci", "utf8mb4", 255L, "", "Yes", 0L, "NO PAD"), listOf("binary", "binary", 63L, "Yes", "Yes", 1L, "NO PAD")).filter { ok(it[0] as String) })
            "PROCESSLIST" -> rows(listOf("Id", "User", "Host", "db", "Command", "Time", "State", "Info"),
                srv.sessions.values.sortedBy { it.id }.map { s ->
                    listOf(s.id, s.user, s.host, s.exec.currentDb, s.command, (System.currentTimeMillis() - s.connectedAt) / 1000, "", s.info)
                })
            "TABLE" -> {
                withDb(fromArg(i + 1)) { d, _ ->
                    rows(listOf("Name", "Engine", "Version", "Row_format", "Rows", "Avg_row_length", "Data_length", "Max_data_length", "Index_length",
                        "Data_free", "Auto_increment", "Create_time", "Update_time", "Check_time", "Collation", "Checksum", "Create_options", "Comment"),
                        Schema.tables(d).filter { ok(it.first) }.map { (n, t) ->
                            val count = if (t == "table") runCatching { d.query("SELECT COUNT(*) FROM ${SqlLexer.quoteIdent(n)}").rows[0][0] }.getOrNull() else null
                            val ai = if (t == "table") runCatching { d.query("SELECT seq FROM sqlite_sequence WHERE name = ?", listOf(n)).rows.firstOrNull()?.get(0) }.getOrNull() else null
                            listOf(n, if (t == "view") null else "SQLite", 10L, "Dynamic", count, 0L, 0L, 0L, 0L, 0L,
                                (ai as? Number)?.toLong()?.plus(1), null, null, null, "utf8mb4_general_ci", null, "", if (t == "view") "VIEW" else "")
                        })
                }
            }
            "GRANTS" -> rows(listOf("Grants for ${session.user}@%"), listOf(listOf("GRANT ALL PRIVILEGES ON *.* TO `${session.user}`@`%` WITH GRANT OPTION")))
            "PLUGINS" -> rows(listOf("Name", "Status", "Type", "Library", "License"),
                listOf(listOf(Auth.CACHING_SHA2, "ACTIVE", "AUTHENTICATION", null, "N/A"), listOf(Auth.NATIVE, "ACTIVE", "AUTHENTICATION", null, "N/A")))
            "PRIVILEGES" -> rows(listOf("Privilege", "Context", "Comment"), listOf(listOf("All", "Server Admin", "All privileges")))
            "TRIGGERS" -> rows(listOf("Trigger", "Event", "Table", "Statement", "Timing", "Created", "sql_mode", "Definer"), emptyList())
            "EVENTS" -> rows(listOf("Db", "Name", "Definer", "Time zone", "Type"), emptyList())
            "PROCEDURE", "FUNCTION" -> rows(listOf("Db", "Name", "Type", "Definer", "Modified", "Created", "Security_type", "Comment"), emptyList())
            "OPEN" -> rows(listOf("Database", "Table", "In_use", "Name_locked"), emptyList())
            "MASTER", "SLAVE", "REPLICA", "REPLICAS", "BINARY", "BINLOG", "RELAYLOG", "PROFILES", "PROFILE" -> rows(listOf("Value"), emptyList())
            else -> Res.Err(1064, "42000", "SHOW $w is not supported by DbServer")
        }
    }

    private fun describe(table: String, dbName: String?, full: Boolean, like: Regex? = null): Res = try {
        withDb(dbName) { d, real ->
            val t = Schema.realTableName(d, table) ?: return Res.Err(1146, "42S02", "Table '$real.$table' doesn't exist")
            val cols = Schema.columns(d, t).filter { like == null || like.matches(it.name) }
            val head = if (full) listOf("Field", "Type", "Collation", "Null", "Key", "Default", "Extra", "Privileges", "Comment")
            else listOf("Field", "Type", "Null", "Key", "Default", "Extra")
            rows(head, cols.map { c ->
                val extra = if (c.autoInc) "auto_increment" else ""
                val type = c.type.ifEmpty { "text" }
                if (full) listOf(c.name, type, if (isTextType(type)) "utf8mb4_general_ci" else null, if (c.notNull) "NO" else "YES", c.key, c.default, extra, "select,insert,update,references", "")
                else listOf(c.name, type, if (c.notNull) "NO" else "YES", c.key, c.default, extra)
            })
        }
    } catch (e: NoDb) {
        Res.Err(1046, "3D000", "No database selected")
    } catch (e: UnknownDb) {
        Res.Err(1049, "42000", "Unknown database '${e.name}'")
    }

    private fun isTextType(t: String) = t.contains("char", true) || t.contains("text", true) || t.contains("enum", true)

    @Suppress("unused")
    private fun SqlRows.toRes() = Res.Rows(columns, rows)

    private companion object {
        val ANDROID_CODE = Regex(""" \(code \d+""")
    }
}
