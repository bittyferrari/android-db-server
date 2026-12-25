package com.bittyferrari.dbserver.core.mysql

import com.bittyferrari.dbserver.core.mysql.SqlLexer.render

/** 翻譯時需要的連線狀態 */
interface TranslateContext {
    /** 語句執行時所在的資料庫 */
    val currentDb: String?
    /** 連線選擇的資料庫（USE），也就是 DATABASE() 的值；語句指定別的資料庫時會和 currentDb 不同 */
    val sessionDb: String? get() = currentDb
    val lastInsertId: Long
    val foundRows: Long
    val rowCount: Long
    val userAtHost: String
    val connectionId: Long
    fun sysVar(name: String): Any?
    fun userVar(name: String): Any?
}

/** 翻譯結果：要做什麼事 */
sealed class Plan {
    class Query(val sql: String) : Plan()
    /** 查 information_schema：在臨時的記憶體資料庫執行 */
    class InfoQuery(val sql: String) : Plan()
    /** 寫入 / DDL。dml=true 時回報影響列數。upsertTable 不為 null 時，要把 CONFLICT_TARGET 換成衝突欄位 */
    class Exec(val sqls: List<String>, val dml: Boolean, val isInsert: Boolean = false, val upsertTable: String? = null) : Plan()
    class Use(val db: String) : Plan()
    class CreateDb(val name: String, val ifNotExists: Boolean) : Plan()
    class DropDb(val name: String, val ifExists: Boolean) : Plan()
    class Show(val toks: List<Tok>) : Plan()
    class Describe(val table: String, val db: String?, val full: Boolean) : Plan()
    class SetVars(val items: List<SetItem>) : Plan()
    object Begin : Plan()
    object Commit : Plan()
    object Rollback : Plan()
    class Ok(val info: String? = null) : Plan()
    class Fail(val code: Int, val state: String, val msg: String) : Plan()
}

class SetItem(val isUser: Boolean, val name: String, val value: List<Tok>)

/** 把 MySQL 語法翻成 SQLite 語法（盡力而為，涵蓋常用的部分）。 */
object MySqlTranslator {
    const val CONFLICT_TARGET = "/*CONFLICT_TARGET*/"

    fun indexName(table: String, name: String) = "${table}__$name"

    fun splitStatements(toks: List<Tok>): List<List<Tok>> {
        val out = ArrayList<List<Tok>>()
        var cur = ArrayList<Tok>()
        for (t in toks) {
            if (t.isOp(";")) { if (cur.isNotEmpty()) out += cur; cur = ArrayList() } else cur += t
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    fun translate(toks0: List<Tok>, ctx: TranslateContext): Plan {
        if (toks0.isEmpty()) return Plan.Ok()
        val toks = toks0
        val w0 = toks[0].up
        val w1 = toks.getOrNull(1)?.up ?: ""
        return when (w0) {
            "SELECT", "WITH", "(", "VALUES", "TABLE" -> query(toks, ctx)
            "INSERT", "REPLACE" -> insert(toks, ctx)
            "UPDATE", "DELETE" -> updateDelete(toks, ctx)
            "CREATE" -> create(toks, ctx)
            "DROP" -> drop(toks, ctx)
            "ALTER" -> alter(toks, ctx)
            "TRUNCATE" -> {
                var i = 1
                if (toks.getOrNull(i)?.isWord("TABLE") == true) i++
                val (name, _) = tableName(toks, i)
                Plan.Exec(listOf(
                    "DELETE FROM ${SqlLexer.quoteIdent(name)}",
                    "DELETE FROM sqlite_sequence WHERE name = ${SqlLexer.quoteString(name)}",
                ), dml = false)
            }
            "RENAME" -> {
                // RENAME TABLE a TO b, c TO d
                val parts = splitTop(toks.drop(2), ",")
                Plan.Exec(parts.map { p ->
                    val (a, i) = tableName(p, 0)
                    val (b, _) = tableName(p, i + 1)
                    "ALTER TABLE ${SqlLexer.quoteIdent(a)} RENAME TO ${SqlLexer.quoteIdent(b)}"
                }, dml = false)
            }
            "USE" -> Plan.Use(identText(toks.getOrNull(1) ?: return Plan.Fail(1064, "42000", "USE needs a database name")))
            "SHOW" -> Plan.Show(toks)
            "DESCRIBE", "DESC", "EXPLAIN" -> {
                val t1 = toks.getOrNull(1)
                if (t1 != null && t1.isIdent && !t1.isWord("SELECT", "WITH", "INSERT", "UPDATE", "DELETE", "REPLACE", "FORMAT", "ANALYZE", "EXTENDED", "PARTITIONS", "TABLE")) {
                    val (name, i, db) = tableNameDb(toks, 1)
                    Plan.Describe(name, db, full = false).also { if (i < 0) Unit }
                } else {
                    var rest = toks.drop(1)
                    while (rest.firstOrNull()?.isWord("FORMAT", "ANALYZE", "EXTENDED", "PARTITIONS") == true || rest.firstOrNull()?.isOp("=") == true ||
                        rest.firstOrNull()?.isWord("TREE", "JSON", "TRADITIONAL") == true) rest = rest.drop(1)
                    val inner = query(rest, ctx)
                    if (inner is Plan.Query) Plan.Query("EXPLAIN QUERY PLAN " + inner.sql) else inner
                }
            }
            "SET" -> set(toks)
            "BEGIN" -> if (w1 == "" || w1 == "WORK") Plan.Begin else Plan.Fail(1064, "42000", "Compound statements are not supported")
            "START" -> Plan.Begin
            "COMMIT" -> Plan.Commit
            "ROLLBACK" -> {
                val toIdx = toks.indexOfFirst { it.isWord("TO") }
                if (toIdx > 0) {
                    var j = toIdx + 1
                    if (toks.getOrNull(j)?.isWord("SAVEPOINT") == true) j++
                    Plan.Exec(listOf("ROLLBACK TO SAVEPOINT " + SqlLexer.quoteIdent(identText(toks[j]))), dml = false)
                } else Plan.Rollback
            }
            "SAVEPOINT" -> Plan.Exec(listOf("SAVEPOINT " + SqlLexer.quoteIdent(identText(toks[1]))), dml = false)
            "RELEASE" -> Plan.Exec(listOf("RELEASE SAVEPOINT " + SqlLexer.quoteIdent(identText(toks.last()))), dml = false)
            "LOCK", "UNLOCK", "FLUSH", "ANALYZE", "OPTIMIZE", "CHECK", "REPAIR", "KILL", "GRANT", "REVOKE",
            "DO", "RESET", "PURGE", "CHECKSUM", "INSTALL", "UNINSTALL", "CACHE", "BINLOG" -> Plan.Ok()
            "CALL", "LOAD", "HANDLER", "PREPARE", "EXECUTE", "DEALLOCATE", "XA", "IMPORT", "CLONE", "SHUTDOWN", "RESTART" ->
                Plan.Fail(1235, "42000", "DbServer does not support '$w0' yet")
            else -> Plan.Fail(1064, "42000", "You have an error in your SQL syntax near '${toks[0].text}'")
        }
    }

    // ───────────────────────── SELECT ─────────────────────────

    private fun mentionsInfoSchema(toks: List<Tok>) = toks.any { it.isIdent && it.text.equals("information_schema", true) } ||
        false

    fun query(toks0: List<Tok>, ctx: TranslateContext): Plan {
        var toks = toks0
        if (toks.firstOrNull()?.isWord("TABLE") == true) {
            toks = SqlLexer.lex("SELECT * FROM") + toks.drop(1)
        }
        val info = mentionsInfoSchema(toks) || ctx.currentDb.equals("information_schema", true)
        // 去掉 information_schema. 前綴
        if (info) toks = stripQualifier(toks, "information_schema")
        val pass = operatorPass(toks, ctx)
        val sql = render(selectWithAliases(pass, toks0, ctx))
        return if (info) Plan.InfoQuery(sql) else Plan.Query(sql)
    }

    /** 處理 SELECT 欄位清單：沒有別名但內容被改寫的欄位，補上原本的文字當別名（MySQL 的欄位名就是原文）。 */
    private fun selectWithAliases(toks: List<Tok>, orig: List<Tok>, ctx: TranslateContext): List<Tok> {
        var out = toks
        // 移除 SELECT 修飾詞、FROM DUAL、FOR UPDATE 等
        out = out.filterNot { it.isWord("SQL_CALC_FOUND_ROWS", "SQL_NO_CACHE", "SQL_CACHE", "HIGH_PRIORITY", "STRAIGHT_JOIN", "SQL_SMALL_RESULT", "SQL_BIG_RESULT", "SQL_BUFFER_RESULT") }
        out = removeTrailingLocks(out)
        out = removeFromDual(out)
        if (out.firstOrNull()?.isWord("SELECT") != true) return rewrite(out, ctx)

        // 找出欄位清單範圍
        var i = 1
        while (i < out.size && out[i].isWord("DISTINCT", "ALL", "DISTINCTROW")) i++
        val listStart = i
        var depth = 0
        var listEnd = out.size
        while (i < out.size) {
            val t = out[i]
            if (t.isOp("(")) depth++ else if (t.isOp(")")) depth--
            else if (depth == 0 && t.isWord("FROM", "INTO", "WHERE", "GROUP", "HAVING", "ORDER", "LIMIT", "UNION", "WINDOW", "EXCEPT", "INTERSECT")) { listEnd = i; break }
            i++
        }
        val head = out.subList(0, listStart).map { if (it.isWord("DISTINCTROW")) Tok(T.WORD, "DISTINCT", it.pre) else it }
        val items = splitTop(out.subList(listStart, listEnd), ",")
        val newItems = ArrayList<Tok>()
        for ((k, item) in items.withIndex()) {
            if (k > 0) newItems += Tok(T.OP, ",", "")
            val rewritten = rewrite(item, ctx)
            newItems += rewritten
            if (item.isEmpty() || hasAlias(item)) continue
            val before = render(item).trim()
            val after = render(rewritten).trim()
            val origText = originalText(item, orig)
            val single = item.singleOrNull()
            val alias = when {
                single != null && single.type == T.STRING && (origText.startsWith("'") || origText.startsWith("\"")) -> single.text
                single != null && origText.startsWith("@") -> origText
                before != after -> origText
                else -> null
            }
            if (alias != null && alias.isNotEmpty()) {
                newItems += Tok(T.WORD, "AS", " ")
                newItems += Tok(T.QIDENT, alias.take(255), " ")
            }
        }
        val tail = rewrite(out.subList(listEnd, out.size), ctx)
        return rewrite(head, ctx) + newItems + tail
    }

    private fun originalText(item: List<Tok>, orig: List<Tok>): String {
        // 用原始位置還原原文（如果 token 有位置資訊）
        val s = item.firstOrNull()?.start ?: -1
        val e = item.lastOrNull()?.end ?: -1
        if (s >= 0 && e > s) {
            val src = orig.firstOrNull()?.let { originalSource.get() }
            if (src != null && e <= src.length) return src.substring(s, e)
        }
        return render(item).trim()
    }

    /** 目前在翻譯的原始 SQL（給 originalText 用） */
    val originalSource = ThreadLocal<String?>()

    private fun hasAlias(item: List<Tok>): Boolean {
        if (item.size < 2) return false
        val last = item.last()
        val prev = item[item.size - 2]
        if (prev.isWord("AS")) return true
        if (!(last.isIdent || last.type == T.STRING)) return false
        if (last.type == T.WORD && last.up in reserved) return false
        if (prev.isOp(".")) return false
        return prev.isOp(")") || prev.isIdent && prev.up !in reserved || prev.type == T.NUMBER || prev.type == T.STRING
    }

    private val reserved = setOf(
        "NULL", "TRUE", "FALSE", "END", "ASC", "DESC", "AND", "OR", "NOT", "IS", "IN", "LIKE", "BETWEEN", "THEN", "ELSE",
        "WHEN", "CASE", "DISTINCT", "SELECT", "FROM", "BINARY", "INTERVAL", "DAY", "HOUR", "MINUTE", "SECOND", "MONTH", "YEAR", "WEEK",
        "UNKNOWN", "ESCAPE", "COLLATE", "DIV", "MOD", "XOR", "REGEXP", "RLIKE",
    )

    private fun removeTrailingLocks(toks: List<Tok>): List<Tok> {
        var t = toks
        // ... FOR UPDATE [NOWAIT|SKIP LOCKED] / FOR SHARE / LOCK IN SHARE MODE
        val idx = topLevelIndex(t) { tk, i -> (tk.isWord("FOR") && t.getOrNull(i + 1)?.isWord("UPDATE", "SHARE") == true) || (tk.isWord("LOCK") && t.getOrNull(i + 1)?.isWord("IN") == true) }
        if (idx >= 0) t = t.subList(0, idx)
        return t
    }

    private fun removeFromDual(toks: List<Tok>): List<Tok> {
        val out = ArrayList<Tok>()
        var i = 0
        while (i < toks.size) {
            if (toks[i].isWord("FROM") && toks.getOrNull(i + 1)?.isWord("DUAL") == true) { i += 2; continue }
            out += toks[i]; i++
        }
        return out
    }

    // ───────────────────────── INSERT / UPDATE / DELETE ─────────────────────────

    private fun insert(toks0: List<Tok>, ctx: TranslateContext): Plan {
        var toks = operatorPass(toks0, ctx).toMutableList()
        val isReplace = toks[0].isWord("REPLACE")
        // 修飾詞
        toks.removeAll { it.isWord("LOW_PRIORITY", "DELAYED", "HIGH_PRIORITY") }
        var ignore = false
        if (toks.getOrNull(1)?.isWord("IGNORE") == true) { ignore = true; toks.removeAt(1) }
        // 補 INTO
        if (toks.getOrNull(1)?.isWord("INTO") != true) toks.add(1, Tok(T.WORD, "INTO"))
        if (ignore) { toks[0] = Tok(T.WORD, "INSERT", toks[0].pre); toks.add(1, Tok(T.WORD, "OR")); toks.add(2, Tok(T.WORD, "IGNORE")) }
        val intoIdx = toks.indexOfFirst { it.isWord("INTO") }
        val (table, afterName) = tableName(toks, intoIdx + 1)

        // INSERT ... SET a=1, b=2
        if (toks.getOrNull(afterName)?.isWord("SET") == true) {
            var endIdx = topLevelIndex(toks) { t, i -> i > afterName && t.isWord("ON") && toks.getOrNull(i + 1)?.isWord("DUPLICATE") == true }
            if (endIdx < 0) endIdx = toks.size
            val assigns = splitTop(toks.subList(afterName + 1, endIdx), ",")
            val cols = ArrayList<Tok>(); val vals = ArrayList<Tok>()
            for ((k, a) in assigns.withIndex()) {
                val eq = a.indexOfFirst { it.isOp("=") }
                if (k > 0) { cols += Tok(T.OP, ",", ""); vals += Tok(T.OP, ",", "") }
                cols += a.subList(0, eq); vals += a.subList(eq + 1, a.size)
            }
            toks = (toks.subList(0, afterName) + listOf(Tok(T.OP, "(")) + cols + listOf(Tok(T.OP, ")", ""), Tok(T.WORD, "VALUES"), Tok(T.OP, "(")) +
                vals + listOf(Tok(T.OP, ")", "")) + toks.subList(endIdx, toks.size)).toMutableList()
        }
        // VALUE → VALUES
        for (i in toks.indices) if (toks[i].isWord("VALUE")) toks[i] = Tok(T.WORD, "VALUES", toks[i].pre)
        // INSERT INTO t () VALUES () → DEFAULT VALUES
        if (toks.getOrNull(afterName)?.isOp("(") == true && toks.getOrNull(afterName + 1)?.isOp(")") == true &&
            toks.getOrNull(afterName + 2)?.isWord("VALUES") == true && toks.getOrNull(afterName + 3)?.isOp("(") == true && toks.getOrNull(afterName + 4)?.isOp(")") == true
        ) {
            toks = (toks.subList(0, afterName) + listOf(Tok(T.WORD, "DEFAULT"), Tok(T.WORD, "VALUES")) + toks.subList(afterName + 5, toks.size)).toMutableList()
        }

        // ON DUPLICATE KEY UPDATE → ON CONFLICT (...) DO UPDATE SET
        var upsert: String? = null
        val dupIdx = topLevelIndex(toks) { t, i -> t.isWord("ON") && toks.getOrNull(i + 1)?.isWord("DUPLICATE") == true }
        if (dupIdx >= 0) {
            upsert = table
            val head = toks.subList(0, dupIdx)
            val body = toks.subList(dupIdx + 4, toks.size)
            val fixed = ArrayList<Tok>()
            var i = 0
            while (i < body.size) {
                val t = body[i]
                if (t.isWord("VALUES") && body.getOrNull(i + 1)?.isOp("(") == true && body.getOrNull(i + 3)?.isOp(")") == true) {
                    fixed += Tok(T.WORD, "excluded", t.pre); fixed += Tok(T.OP, ".", ""); fixed += body[i + 2].copy(pre = "")
                    i += 4; continue
                }
                fixed += t; i++
            }
            // 「INSERT ... SELECT ... ON CONFLICT」要求 SELECT 有 WHERE
            val needWhere = head.any { it.isWord("SELECT") } && head.none { it.isWord("WHERE") }
            toks = (head + (if (needWhere) SqlLexer.lex(" WHERE 1") else emptyList()) +
                SqlLexer.lex(" ON CONFLICT") + listOf(Tok(T.OP, CONFLICT_TARGET, " ")) + SqlLexer.lex(" DO UPDATE SET") + fixed).toMutableList()
        }
        val sql = render(rewrite(toks, ctx))
        return Plan.Exec(listOf(sql), dml = true, isInsert = true, upsertTable = upsert).also { if (isReplace) Unit }
    }

    private fun updateDelete(toks0: List<Tok>, ctx: TranslateContext): Plan {
        val toks = operatorPass(toks0, ctx).filterNot { it.isWord("LOW_PRIORITY", "QUICK") }.toMutableList()
        val isDelete = toks[0].isWord("DELETE")
        if (toks.getOrNull(1)?.isWord("IGNORE") == true) {
            if (isDelete) toks.removeAt(1) else { toks[1] = Tok(T.WORD, "OR"); toks.add(2, Tok(T.WORD, "IGNORE")) }
        }
        val orderIdx = topLevelIndex(toks) { t, i -> t.isWord("ORDER") && toks.getOrNull(i + 1)?.isWord("BY") == true }
        val limitIdx = topLevelIndex(toks) { t, _ -> t.isWord("LIMIT") }
        if (orderIdx < 0 && limitIdx < 0) return Plan.Exec(listOf(render(rewrite(toks, ctx))), dml = true)

        // 改寫成 WHERE rowid IN (SELECT rowid FROM t WHERE ... ORDER BY ... LIMIT ...)
        val whereIdx = topLevelIndex(toks) { t, _ -> t.isWord("WHERE") }
        val cut = listOf(orderIdx, limitIdx).filter { it >= 0 }.min()
        val tableStart: Int
        val headEnd: Int
        if (isDelete) {
            val fromIdx = toks.indexOfFirst { it.isWord("FROM") }
            tableStart = fromIdx + 1
            headEnd = if (whereIdx >= 0) whereIdx else cut
        } else {
            tableStart = if (toks.getOrNull(1)?.isWord("OR") == true) 3 else 1
            headEnd = if (whereIdx >= 0) whereIdx else cut
        }
        val (table, _) = tableName(toks, tableStart)
        val head = toks.subList(0, headEnd)
        val where = if (whereIdx >= 0) toks.subList(whereIdx, cut) else emptyList()
        val tail = toks.subList(cut, toks.size)
        val out = head + SqlLexer.lex(" WHERE rowid IN (SELECT rowid FROM") + listOf(Tok(T.QIDENT, table, " ")) + where + tail + listOf(Tok(T.OP, ")", ""))
        return Plan.Exec(listOf(render(rewrite(out, ctx))), dml = true)
    }

    // ───────────────────────── CREATE ─────────────────────────

    private fun create(toks: List<Tok>, ctx: TranslateContext): Plan {
        var i = 1
        if (toks.getOrNull(i)?.isWord("OR") == true) i += 2 // OR REPLACE
        var temp = false
        if (toks.getOrNull(i)?.isWord("TEMPORARY") == true) { temp = true; i++ }
        // ALGORITHM=..., DEFINER=..., SQL SECURITY ...（VIEW 前面的東西）
        while (i < toks.size && toks[i].isWord("ALGORITHM", "DEFINER", "SQL")) {
            if (toks[i].isWord("SQL")) i += 3
            else {
                i += 2 // ALGORITHM =
                i++ // value
                while (i < toks.size && (toks[i].isOp("@") || toks[i].type == T.USERVAR || toks.getOrNull(i - 1)?.isOp("@") == true)) i++
            }
        }
        val kind = toks.getOrNull(i)?.up ?: ""
        return when (kind) {
            "DATABASE", "SCHEMA" -> {
                var j = i + 1
                var ine = false
                if (toks.getOrNull(j)?.isWord("IF") == true) { ine = true; j += 3 }
                Plan.CreateDb(identText(toks[j]), ine)
            }
            "TABLE" -> createTable(toks, i + 1, temp, ctx)
            "UNIQUE", "INDEX", "FULLTEXT", "SPATIAL" -> createIndex(toks, i, ctx)
            "VIEW" -> {
                val asIdx = toks.indexOfFirst { it.isWord("AS") }
                val (name, _) = tableName(toks, i + 1)
                val body = toks.subList(asIdx + 1, toks.size)
                val inner = query(body, ctx)
                if (inner !is Plan.Query) return inner
                val drop = toks.getOrNull(1)?.isWord("OR") == true
                Plan.Exec(
                    (if (drop) listOf("DROP VIEW IF EXISTS ${SqlLexer.quoteIdent(name)}") else emptyList()) +
                        "CREATE VIEW ${SqlLexer.quoteIdent(name)} AS ${inner.sql}", dml = false,
                )
            }
            "USER", "ROLE" -> Plan.Ok()
            else -> Plan.Fail(1235, "42000", "DbServer does not support CREATE $kind")
        }
    }

    private fun createIndex(toks: List<Tok>, at: Int, ctx: TranslateContext): Plan {
        var i = at
        var unique = false
        if (toks[i].isWord("FULLTEXT", "SPATIAL")) return Plan.Ok("FULLTEXT/SPATIAL index ignored")
        if (toks[i].isWord("UNIQUE")) { unique = true; i++ }
        i++ // INDEX
        var ine = ""
        if (toks.getOrNull(i)?.isWord("IF") == true) { ine = " IF NOT EXISTS"; i += 3 }
        val name = identText(toks[i]); i++
        while (toks.getOrNull(i)?.isWord("USING") == true) i += 2
        if (!toks[i].isWord("ON")) return Plan.Fail(1064, "42000", "Expected ON in CREATE INDEX")
        val (table, j) = tableName(toks, i + 1)
        val colsEnd = matchParen(toks, j)
        val cols = indexCols(toks.subList(j + 1, colsEnd))
        return Plan.Exec(listOf(
            "CREATE ${if (unique) "UNIQUE " else ""}INDEX$ine ${SqlLexer.quoteIdent(indexName(table, name))} ON ${SqlLexer.quoteIdent(table)} ($cols)"
        ), dml = false)
    }

    private fun indexCols(inner: List<Tok>): String = splitTop(inner, ",").joinToString(", ") { c ->
        // 去掉前綴長度 col(10)
        val name = c.first()
        val dir = c.lastOrNull()?.takeIf { it.isWord("ASC", "DESC") }?.up
        SqlLexer.quoteIdent(identText(name)) + (dir?.let { " $it" } ?: "")
    }

    private fun createTable(toks: List<Tok>, at: Int, temp: Boolean, ctx: TranslateContext): Plan {
        var i = at
        var ine = false
        if (toks.getOrNull(i)?.isWord("IF") == true) { ine = true; i += 3 }
        val (table, afterName) = tableName(toks, i)
        val qt = SqlLexer.quoteIdent(table)
        val head = "CREATE ${if (temp) "TEMP " else ""}TABLE ${if (ine) "IF NOT EXISTS " else ""}$qt"

        // CREATE TABLE a LIKE b
        if (toks.getOrNull(afterName)?.isWord("LIKE") == true || (toks.getOrNull(afterName)?.isOp("(") == true && toks.getOrNull(afterName + 1)?.isWord("LIKE") == true)) {
            val k = if (toks[afterName].isOp("(")) afterName + 2 else afterName + 1
            val (src, _) = tableName(toks, k)
            return Plan.Exec(listOf("$CREATE_LIKE$table\u0000$src\u0000${if (ine) 1 else 0}"), dml = false)
        }
        // CREATE TABLE a AS SELECT / CREATE TABLE a SELECT
        if (toks.getOrNull(afterName)?.isOp("(") != true) {
            var k = afterName
            while (k < toks.size && !toks[k].isWord("SELECT", "WITH")) k++
            val q = query(toks.subList(k, toks.size), ctx)
            return if (q is Plan.Query) Plan.Exec(listOf("$head AS ${q.sql}"), dml = false) else q
        }
        val close = matchParen(toks, afterName)
        val defs = splitTop(toks.subList(afterName + 1, close), ",")

        val cols = ArrayList<String>()
        val constraints = ArrayList<String>()
        val post = ArrayList<String>()
        var autoCol: String? = null
        val colOut = LinkedHashMap<String, ColDef>()

        for (d in defs) {
            if (d.isEmpty()) continue
            var k = 0
            var cname: String? = null
            if (d[0].isWord("CONSTRAINT")) { k = 1; if (d.getOrNull(1)?.isIdent == true && !d[1].isWord("PRIMARY", "UNIQUE", "FOREIGN", "CHECK")) { cname = identText(d[1]); k = 2 } }
            val first = d[k]
            when {
                first.isWord("PRIMARY") && d.getOrNull(k + 1)?.isWord("KEY") == true -> {
                    val p = d.indexOfFirst { it.isOp("(") }
                    val pcols = splitTop(d.subList(p + 1, matchParen(d, p)), ",").map { identText(it.first()) }
                    constraints += "PRIMARY KEY (" + pcols.joinToString(", ") { SqlLexer.quoteIdent(it) } + ")"
                }
                first.isWord("UNIQUE") -> {
                    val p = d.indexOfFirst { it.isOp("(") }
                    constraints += "UNIQUE (" + indexCols(d.subList(p + 1, matchParen(d, p))) + ")"
                }
                first.isWord("KEY", "INDEX") -> {
                    val p = d.indexOfFirst { it.isOp("(") }
                    val iname = if (p > k + 1 && d[k + 1].isIdent && !d[k + 1].isWord("USING")) identText(d[k + 1]) else identText(d[p + 1])
                    post += "CREATE INDEX ${if (ine) "IF NOT EXISTS " else ""}${SqlLexer.quoteIdent(indexName(table, iname))} ON $qt (" + indexCols(d.subList(p + 1, matchParen(d, p))) + ")"
                }
                first.isWord("FULLTEXT", "SPATIAL") -> { /* 不支援，略過 */ }
                first.isWord("FOREIGN", "CHECK") -> {
                    constraints += (if (cname != null) "CONSTRAINT ${SqlLexer.quoteIdent(cname)} " else "") + render(rewrite(operatorPass(d.subList(k, d.size), ctx), ctx)).trim()
                }
                else -> {
                    val cd = columnDef(d, ctx, inCreate = true)
                    if (cd.autoInc) autoCol = cd.name
                    colOut[cd.name] = cd
                }
            }
        }
        // 如果自動遞增欄位同時被另外宣告成 PRIMARY KEY (id)，移除那條
        val ac = autoCol
        if (ac != null) {
            val single = "PRIMARY KEY (${SqlLexer.quoteIdent(ac)})"
            val composite = constraints.firstOrNull { it.startsWith("PRIMARY KEY") && it != single }
            if (composite != null) {
                colOut[ac] = colOut[ac]!!.copy(autoInc = false) // 複合主鍵就無法自動遞增
            } else constraints.remove(single)
        }
        for (cd in colOut.values) cols += cd.render()
        val body = (cols + constraints).joinToString(",\n  ")
        return Plan.Exec(listOf("$head (\n  $body\n)") + post, dml = false)
    }

    const val CREATE_LIKE = "\u0000CREATE_LIKE\u0000"

    data class ColDef(val name: String, val type: String, val mods: String, val autoInc: Boolean) {
        fun render(): String = if (autoInc) "${SqlLexer.quoteIdent(name)} INTEGER PRIMARY KEY AUTOINCREMENT$mods"
        else "${SqlLexer.quoteIdent(name)}${if (type.isNotEmpty()) " $type" else ""}$mods"
    }

    /** 欄位定義：name type [modifiers] */
    fun columnDef(d: List<Tok>, ctx: TranslateContext, inCreate: Boolean): ColDef {
        val name = identText(d[0])
        var i = 1
        val type = StringBuilder()
        var autoInc = false
        if (i < d.size && d[i].type == T.WORD && !isModifierStart(d[i])) {
            val tw = d[i].up
            i++
            var params: List<Tok>? = null
            if (d.getOrNull(i)?.isOp("(") == true) { val e = matchParen(d, i); params = d.subList(i + 1, e); i = e + 1 }
            // DOUBLE PRECISION、CHARACTER VARYING 等
            val extra = ArrayList<String>()
            while (i < d.size && d[i].isWord("PRECISION", "VARYING")) { extra += d[i].up; i++ }
            when (tw) {
                "ENUM", "SET" -> type.append("TEXT")
                "SERIAL" -> { type.append("INTEGER"); autoInc = true }
                "JSON" -> type.append("TEXT")
                "BOOL", "BOOLEAN" -> type.append("BOOLEAN")
                else -> {
                    type.append(tw)
                    extra.forEach { type.append(' ').append(it) }
                    if (params != null && params.all { it.type == T.NUMBER || it.isOp(",") }) type.append("(").append(params.filter { it.type == T.NUMBER }.joinToString(",") { it.text }).append(")")
                }
            }
        }
        val mods = StringBuilder()
        while (i < d.size) {
            val t = d[i]
            when {
                t.isWord("AUTO_INCREMENT", "AUTOINCREMENT") -> { autoInc = true; i++ }
                t.isWord("UNSIGNED", "SIGNED", "ZEROFILL", "BINARY", "ASCII", "UNICODE", "INVISIBLE", "VISIBLE", "VIRTUAL", "STORED") && !(t.isWord("VIRTUAL", "STORED") && mods.contains(" AS ")) -> i++
                t.isWord("VIRTUAL", "STORED") -> { mods.append(" ").append(t.up); i++ }
                t.isWord("CHARACTER") && d.getOrNull(i + 1)?.isWord("SET") == true -> i += 3
                t.isWord("CHARSET") -> i += 2
                t.isWord("COLLATE") -> i += 2
                t.isWord("COMMENT") -> i += 2
                t.isWord("COLUMN_FORMAT", "STORAGE", "SRID", "ENGINE_ATTRIBUTE", "SECONDARY_ENGINE_ATTRIBUTE") -> { i += 2; if (d.getOrNull(i - 1)?.isOp("=") == true) i++ }
                t.isWord("ON") && d.getOrNull(i + 1)?.isWord("UPDATE") == true -> {
                    i += 2
                    i = skipSimpleExpr(d, i)
                }
                t.isWord("DEFAULT") -> {
                    i++
                    val e = skipSimpleExpr(d, i)
                    val expr = d.subList(i, e)
                    i = e
                    mods.append(" DEFAULT ").append(defaultExpr(expr, ctx))
                }
                t.isWord("KEY") -> { mods.append(" PRIMARY KEY"); i++ }
                t.isWord("PRIMARY") -> { if (!autoInc) mods.append(" PRIMARY KEY"); i += 2 }
                t.isWord("UNIQUE") -> { mods.append(" UNIQUE"); i++; if (d.getOrNull(i)?.isWord("KEY") == true) i++ }
                t.isWord("GENERATED") -> i += 2 // GENERATED ALWAYS
                t.isWord("AS") -> {
                    val e = matchParen(d, i + 1)
                    mods.append(" AS ").append(render(rewrite(operatorPass(d.subList(i + 1, e + 1), ctx), ctx)).trim())
                    i = e + 1
                }
                t.isWord("CHECK", "REFERENCES") -> {
                    mods.append(" ").append(render(rewrite(operatorPass(d.subList(i, d.size), ctx), ctx)).trim())
                    i = d.size
                }
                t.isWord("NOT") && d.getOrNull(i + 1)?.isWord("NULL") == true -> { mods.append(" NOT NULL"); i += 2 }
                t.isWord("NULL") -> { i++ }
                else -> { mods.append(" ").append(SqlLexer.sqliteText(t)); i++ }
            }
        }
        if (autoInc) {
            // INTEGER PRIMARY KEY AUTOINCREMENT 已包含主鍵，移除重複的
            var m = mods.toString().replace(" PRIMARY KEY", "").replace(" UNIQUE", "")
            m = m.replace(" NOT NULL", "")
            return ColDef(name, "INTEGER", m, true)
        }
        return ColDef(name, type.toString(), mods.toString(), false)
    }

    private fun isModifierStart(t: Tok) = t.isWord("NOT", "NULL", "DEFAULT", "PRIMARY", "UNIQUE", "AUTO_INCREMENT", "COMMENT", "REFERENCES", "CHECK", "COLLATE", "GENERATED", "AS")

    /** DEFAULT 後面的值：常數、函式（要加括號）、(運算式) */
    private fun skipSimpleExpr(d: List<Tok>, at: Int): Int {
        var i = at
        if (i >= d.size) return i
        if (d[i].isOp("-") || d[i].isOp("+")) i++
        if (d.getOrNull(i)?.isOp("(") == true) return matchParen(d, i) + 1
        i++
        if (d.getOrNull(i)?.isOp("(") == true) return matchParen(d, i) + 1
        return i
    }

    private fun defaultExpr(expr: List<Tok>, ctx: TranslateContext): String {
        if (expr.isEmpty()) return "NULL"
        val first = expr[0]
        val isConst = expr.size == 1 && (first.type == T.STRING || first.type == T.NUMBER || first.type == T.HEX || first.isWord("NULL"))
        if (isConst) return SqlLexer.sqliteText(first)
        if (expr.size == 2 && (first.isOp("-") || first.isOp("+")) && expr[1].type == T.NUMBER) return first.text + expr[1].text
        if (expr.size == 1 && first.isWord("TRUE")) return "1"
        if (expr.size == 1 && first.isWord("FALSE")) return "0"
        val r = render(rewrite(operatorPass(expr, ctx), ctx)).trim()
        return if (r.startsWith("(") && r.endsWith(")")) r else "($r)"
    }

    // ───────────────────────── DROP / ALTER ─────────────────────────

    private fun drop(toks: List<Tok>, ctx: TranslateContext): Plan {
        var i = 1
        if (toks.getOrNull(i)?.isWord("TEMPORARY") == true) i++
        val kind = toks.getOrNull(i)?.up ?: ""
        i++
        var ie = false
        if (toks.getOrNull(i)?.isWord("IF") == true) { ie = true; i += 2 }
        val ifx = if (ie) "IF EXISTS " else ""
        return when (kind) {
            "DATABASE", "SCHEMA" -> Plan.DropDb(identText(toks[i]), ie)
            "TABLE", "TABLES", "VIEW" -> {
                val names = splitTop(toks.subList(i, toks.size).filterNot { it.isWord("RESTRICT", "CASCADE") }, ",")
                Plan.Exec(names.map { "DROP ${if (kind == "VIEW") "VIEW" else "TABLE"} $ifx${SqlLexer.quoteIdent(tableName(it, 0).first)}" }, dml = false)
            }
            "INDEX" -> {
                val name = identText(toks[i])
                val onIdx = toks.indexOfFirst { it.isWord("ON") }
                if (onIdx < 0) return Plan.Exec(listOf("DROP INDEX $ifx${SqlLexer.quoteIdent(name)}"), dml = false)
                val (table, _) = tableName(toks, onIdx + 1)
                Plan.Exec(listOf("DROP INDEX $ifx${SqlLexer.quoteIdent(indexName(table, name))}"), dml = false)
            }
            "USER", "ROLE", "EVENT", "TRIGGER", "PROCEDURE", "FUNCTION" -> Plan.Ok()
            else -> Plan.Fail(1235, "42000", "DbServer does not support DROP $kind")
        }
    }

    private fun alter(toks: List<Tok>, ctx: TranslateContext): Plan {
        val kind = toks.getOrNull(1)?.up ?: ""
        if (kind != "TABLE") return Plan.Ok() // ALTER DATABASE / USER 等：忽略
        val (table, after) = tableName(toks, 2)
        val qt = SqlLexer.quoteIdent(table)
        val specs = splitTop(toks.subList(after, toks.size), ",")
        val out = ArrayList<String>()
        for (s in specs) {
            if (s.isEmpty()) continue
            val w = s[0].up
            when (w) {
                "ADD" -> {
                    var k = 1
                    if (s.getOrNull(k)?.isWord("CONSTRAINT") == true) { k++; if (s.getOrNull(k)?.isIdent == true && !s[k].isWord("UNIQUE", "PRIMARY", "FOREIGN", "CHECK")) k++ }
                    val t = s.getOrNull(k) ?: continue
                    when {
                        t.isWord("INDEX", "KEY", "UNIQUE", "FULLTEXT", "SPATIAL") -> {
                            if (t.isWord("FULLTEXT", "SPATIAL")) continue
                            val unique = t.isWord("UNIQUE")
                            val p = s.indexOfFirst { it.isOp("(") }
                            var nameTok = s.subList(k + 1, p).firstOrNull { it.isIdent && !it.isWord("INDEX", "KEY", "USING", "BTREE", "HASH") }
                            val cols = s.subList(p + 1, matchParen(s, p))
                            val iname = nameTok?.let { identText(it) } ?: identText(cols.first())
                            out += "CREATE ${if (unique) "UNIQUE " else ""}INDEX ${SqlLexer.quoteIdent(indexName(table, iname))} ON $qt (${indexCols(cols)})"
                        }
                        t.isWord("PRIMARY", "FOREIGN", "CHECK") -> return Plan.Fail(1235, "42000", "SQLite cannot add ${t.up} constraints to an existing table")
                        else -> {
                            if (t.isWord("COLUMN")) k++
                            val rest = s.subList(k, s.size)
                            val colDefs = if (rest.firstOrNull()?.isOp("(") == true) splitTop(rest.subList(1, matchParen(rest, 0)), ",") else listOf(rest)
                            for (cdT in colDefs) {
                                val cleaned = stripPosition(cdT)
                                val cd = columnDef(cleaned, ctx, inCreate = false)
                                if (cd.autoInc) return Plan.Fail(1235, "42000", "SQLite cannot add an AUTO_INCREMENT column to an existing table")
                                out += "ALTER TABLE $qt ADD COLUMN ${cd.render()}"
                            }
                        }
                    }
                }
                "DROP" -> {
                    val t = s.getOrNull(1) ?: continue
                    when {
                        t.isWord("INDEX", "KEY") -> out += "DROP INDEX ${SqlLexer.quoteIdent(indexName(table, identText(s[2])))}"
                        t.isWord("PRIMARY", "FOREIGN", "CHECK", "CONSTRAINT") -> {}
                        else -> {
                            val c = if (t.isWord("COLUMN")) s[2] else t
                            out += "ALTER TABLE $qt DROP COLUMN ${SqlLexer.quoteIdent(identText(c))}"
                        }
                    }
                }
                "RENAME" -> {
                    val t = s.getOrNull(1) ?: continue
                    when {
                        t.isWord("COLUMN") -> out += "ALTER TABLE $qt RENAME COLUMN ${SqlLexer.quoteIdent(identText(s[2]))} TO ${SqlLexer.quoteIdent(identText(s[4]))}"
                        t.isWord("INDEX", "KEY") -> return Plan.Fail(1235, "42000", "RENAME INDEX is not supported")
                        else -> {
                            val k = if (t.isWord("TO", "AS")) 2 else 1
                            out += "ALTER TABLE $qt RENAME TO ${SqlLexer.quoteIdent(tableName(s, k).first)}"
                        }
                    }
                }
                "CHANGE" -> {
                    // CHANGE [COLUMN] old new type ...：SQLite 欄位型別是動態的，只處理改名
                    val k = if (s.getOrNull(1)?.isWord("COLUMN") == true) 2 else 1
                    val old = identText(s[k]); val new = identText(s[k + 1])
                    if (old != new) out += "ALTER TABLE $qt RENAME COLUMN ${SqlLexer.quoteIdent(old)} TO ${SqlLexer.quoteIdent(new)}"
                }
                "MODIFY", "ALTER", "ENGINE", "AUTO_INCREMENT", "DEFAULT", "CHARACTER", "CHARSET", "COLLATE", "COMMENT",
                "CONVERT", "ROW_FORMAT", "ALGORITHM", "LOCK", "FORCE", "ORDER", "ENABLE", "DISABLE", "PACK_KEYS" -> {
                    // SQLite 欄位型別是動態的，這些變更不影響資料；直接當作成功
                }
                else -> return Plan.Fail(1064, "42000", "Unsupported ALTER TABLE clause near '${s[0].text}'")
            }
        }
        return if (out.isEmpty()) Plan.Ok() else Plan.Exec(out, dml = false)
    }

    private fun stripPosition(d: List<Tok>): List<Tok> {
        val i = d.indexOfFirst { it.isWord("FIRST", "AFTER") }
        return if (i > 0) d.subList(0, i) else d
    }

    // ───────────────────────── SET ─────────────────────────

    private fun set(toks: List<Tok>): Plan {
        val t1 = toks.getOrNull(1) ?: return Plan.Ok()
        if (t1.isWord("NAMES", "CHARACTER", "CHARSET", "PASSWORD", "ROLE", "DEFAULT")) return Plan.Ok()
        if (t1.isWord("TRANSACTION") || (t1.isWord("GLOBAL", "SESSION", "LOCAL") && toks.getOrNull(2)?.isWord("TRANSACTION") == true)) return Plan.Ok()
        val items = ArrayList<SetItem>()
        for (part in splitTop(toks.drop(1), ",")) {
            var p = part
            if (p.firstOrNull()?.isWord("GLOBAL", "SESSION", "LOCAL", "PERSIST", "PERSIST_ONLY") == true) p = p.drop(1)
            if (p.isEmpty()) continue
            val eq = p.indexOfFirst { it.isOp("=") || it.isOp(":=") }
            if (eq < 1) continue
            val target = p[0]
            val value = p.subList(eq + 1, p.size)
            when (target.type) {
                T.USERVAR -> items += SetItem(true, target.text, value)
                T.SYSVAR -> items += SetItem(false, target.text, value)
                else -> items += SetItem(false, p.subList(0, eq).joinToString("") { it.text }.lowercase().removePrefix("session.").removePrefix("global."), value)
            }
        }
        return Plan.SetVars(items)
    }

    // ───────────────────────── 運算式改寫 ─────────────────────────

    /** 第一輪：運算子、TRUE/FALSE、變數、去掉目前資料庫前綴、COLLATE、BINARY */
    fun operatorPass(toks: List<Tok>, ctx: TranslateContext): List<Tok> {
        val out = ArrayList<Tok>(toks.size)
        var i = 0
        while (i < toks.size) {
            val t = toks[i]
            when {
                t.isOp("||") -> out += Tok(T.WORD, "OR", t.pre.ifEmpty { " " })
                t.isOp("&&") -> out += Tok(T.WORD, "AND", t.pre.ifEmpty { " " })
                t.isOp("<=>") -> out += Tok(T.WORD, "IS", t.pre.ifEmpty { " " })
                t.isWord("XOR") -> out += Tok(T.OP, "!=", t.pre)
                t.isWord("DIV") -> out += Tok(T.OP, "/", t.pre)
                t.isWord("MOD") && toks.getOrNull(i + 1)?.isOp("(") != true -> out += Tok(T.OP, "%", t.pre)
                t.isWord("TRUE") -> out += Tok(T.NUMBER, "1", t.pre, t.start, t.end)
                t.isWord("FALSE") -> out += Tok(T.NUMBER, "0", t.pre, t.start, t.end)
                t.isWord("RLIKE") -> out += Tok(T.WORD, "REGEXP", t.pre)
                t.isWord("BINARY") && toks.getOrNull(i + 1)?.isOp("(") != true && (out.isEmpty() || out.last().type == T.OP || out.last().isWord("WHERE", "AND", "OR", "ON", "SELECT", "NOT", "BY")) -> {}
                t.isWord("COLLATE") -> {
                    val c = toks.getOrNull(i + 1)
                    if (c != null && c.isWord("BINARY", "NOCASE", "RTRIM")) { out += t; out += c }
                    i += 2; continue
                }
                t.type == T.SYSVAR -> out += lit(ctx.sysVar(t.text), t.pre, t.start, t.end)
                t.type == T.USERVAR -> out += lit(ctx.userVar(t.text), t.pre, t.start, t.end)
                t.isIdent && ctx.currentDb != null && t.text.equals(ctx.currentDb, true) &&
                    toks.getOrNull(i + 1)?.isOp(".") == true && toks.getOrNull(i + 2)?.let { it.isIdent || it.isOp("*") } == true &&
                    (i == 0 || !toks[i - 1].isOp(".")) -> {
                    val next = toks[i + 2]
                    out += next.copy(pre = t.pre)
                    i += 3; continue
                }
                else -> out += t
            }
            i++
        }
        return out
    }

    private fun stripQualifier(toks: List<Tok>, db: String): List<Tok> {
        val out = ArrayList<Tok>()
        var i = 0
        while (i < toks.size) {
            val t = toks[i]
            if (t.isIdent && t.text.equals(db, true) && toks.getOrNull(i + 1)?.isOp(".") == true) {
                val n = toks.getOrNull(i + 2)
                if (n != null) { out += Tok(n.type, n.text.uppercase(), t.pre, n.start, n.end); i += 3; continue }
            }
            out += t; i++
        }
        return out
    }

    fun lit(v: Any?, pre: String = " ", start: Int = -1, end: Int = -1): Tok = when (v) {
        null -> Tok(T.WORD, "NULL", pre, start, end)
        is Boolean -> Tok(T.NUMBER, if (v) "1" else "0", pre, start, end)
        is Long, is Int, is Short, is Byte -> Tok(T.NUMBER, v.toString(), pre, start, end)
        is Double -> Tok(T.NUMBER, if (v.isFinite()) v.toString() else "NULL", pre, start, end)
        is Float -> Tok(T.NUMBER, v.toString(), pre, start, end)
        is ByteArray -> Tok(T.HEX, com.bittyferrari.dbserver.core.hex(v), pre, start, end)
        else -> Tok(T.STRING, v.toString(), pre, start, end)
    }

    /** 第二輪：函式改寫（遞迴處理括號） */
    fun rewrite(toks: List<Tok>, ctx: TranslateContext): List<Tok> {
        val out = ArrayList<Tok>()
        var i = 0
        while (i < toks.size) {
            val t = toks[i]
            // 函式呼叫
            if (t.type == T.WORD && toks.getOrNull(i + 1)?.isOp("(") == true) {
                val close = matchParen(toks, i + 1)
                val inner = rewrite(toks.subList(i + 2, close), ctx)
                val repl = function(t.up, inner, ctx)
                if (repl != null) {
                    if (repl.isNotEmpty()) { repl[0].pre = t.pre; out += repl }
                } else {
                    out += t; out += toks[i + 1]; out += inner; out += toks[close]
                }
                i = close + 1
                continue
            }
            // 不帶括號的 CURRENT_TIMESTAMP 等
            if (t.type == T.WORD && t.up in bareTime) {
                val r = function(t.up, emptyList(), ctx)!!
                r[0].pre = t.pre
                out += r; i++; continue
            }
            if (t.isOp("(")) {
                val close = matchParen(toks, i)
                out += t; out += rewrite(toks.subList(i + 1, close), ctx); out += toks[close]
                i = close + 1; continue
            }
            out += t; i++
        }
        return out
    }

    private val bareTime = setOf("CURRENT_TIMESTAMP", "CURRENT_DATE", "CURRENT_TIME", "LOCALTIME", "LOCALTIMESTAMP", "UTC_TIMESTAMP", "UTC_DATE", "UTC_TIME")

    private fun L(s: String): List<Tok> = SqlLexer.lex(s).also { if (it.isNotEmpty()) it[0].pre = "" }

    private fun build(vararg parts: Any): MutableList<Tok> {
        val out = ArrayList<Tok>()
        for (p in parts) {
            @Suppress("UNCHECKED_CAST")
            when (p) {
                is String -> out += SqlLexer.lex(p).also { if (it.isNotEmpty() && !p.startsWith(" ")) it[0].pre = "" }
                is Tok -> out += p
                is List<*> -> out += (p as List<Tok>).map { it }
            }
        }
        return out
    }

    private fun paren(a: List<Tok>) = build("(", a, ")")

    private fun function(name: String, inner: List<Tok>, ctx: TranslateContext): MutableList<Tok>? {
        val args = if (inner.isEmpty()) emptyList() else splitTop(inner, ",")
        fun a(k: Int) = args.getOrElse(k) { emptyList() }
        return when (name) {
            "NOW", "CURRENT_TIMESTAMP", "LOCALTIME", "LOCALTIMESTAMP", "SYSDATE" -> build("datetime('now','localtime')")
            "UTC_TIMESTAMP" -> build("datetime('now')")
            "CURDATE", "CURRENT_DATE" -> build("date('now','localtime')")
            "UTC_DATE" -> build("date('now')")
            "CURTIME", "CURRENT_TIME" -> build("time('now','localtime')")
            "UTC_TIME" -> build("time('now')")
            "UNIX_TIMESTAMP" -> if (args.isEmpty()) build("CAST(strftime('%s','now') AS INTEGER)") else build("CAST(strftime('%s',", a(0), ",'utc') AS INTEGER)")
            "FROM_UNIXTIME" -> build("datetime(", a(0), ",'unixepoch','localtime')")
            "YEAR" -> build("CAST(strftime('%Y',", a(0), ") AS INTEGER)")
            "MONTH" -> build("CAST(strftime('%m',", a(0), ") AS INTEGER)")
            "DAY", "DAYOFMONTH" -> build("CAST(strftime('%d',", a(0), ") AS INTEGER)")
            "HOUR" -> build("CAST(strftime('%H',", a(0), ") AS INTEGER)")
            "MINUTE" -> build("CAST(strftime('%M',", a(0), ") AS INTEGER)")
            "SECOND" -> build("CAST(strftime('%S',", a(0), ") AS INTEGER)")
            "DAYOFWEEK" -> build("(CAST(strftime('%w',", a(0), ") AS INTEGER) + 1)")
            "WEEKDAY" -> build("((CAST(strftime('%w',", a(0), ") AS INTEGER) + 6) % 7)")
            "DAYOFYEAR" -> build("CAST(strftime('%j',", a(0), ") AS INTEGER)")
            "DATE_FORMAT", "TIME_FORMAT" -> {
                val f = a(1).singleOrNull()
                if (f?.type == T.STRING) build("strftime(", Tok(T.STRING, convertDateFormat(f.text), ""), ",", a(0), ")")
                else build("strftime('%Y-%m-%d %H:%M:%S',", a(0), ")")
            }
            "DATE_ADD", "ADDDATE", "DATE_SUB", "SUBDATE" -> {
                val sign = if (name == "DATE_SUB" || name == "SUBDATE") "-" else "+"
                val iv = a(1)
                if (iv.firstOrNull()?.isWord("INTERVAL") == true && iv.size >= 3) {
                    var unit = iv.last().up.removeSuffix("S")
                    var amount: List<Tok> = iv.subList(1, iv.size - 1)
                    if (unit == "WEEK") { unit = "DAY"; amount = build("(", amount, ")*7") }
                    if (unit == "QUARTER") { unit = "MONTH"; amount = build("(", amount, ")*3") }
                    val modifier = build("'$sign' || (", amount, ") || ' ${unit.lowercase()}'")
                    build("datetime(", a(0), ",", modifier, ")")
                } else build("date(", a(0), ",'$sign' || (", iv, ") || ' day')")
            }
            "DATEDIFF" -> build("CAST(julianday(date(", a(0), ")) - julianday(date(", a(1), ")) AS INTEGER)")
            "TIMESTAMPDIFF" -> {
                val unit = a(0).firstOrNull()?.up ?: "SECOND"
                val mul = when (unit) { "SECOND" -> "86400"; "MINUTE" -> "1440"; "HOUR" -> "24"; "DAY" -> "1"; "WEEK" -> "1.0/7"; "MONTH" -> "1.0/30.4375"; "YEAR" -> "1.0/365.25"; else -> "86400" }
                build("CAST((julianday(", a(2), ") - julianday(", a(1), ")) * $mul AS INTEGER)")
            }
            "LAST_INSERT_ID" -> if (args.isEmpty()) build(lit(ctx.lastInsertId, "")) else paren(a(0))
            "FOUND_ROWS" -> build(lit(ctx.foundRows, ""))
            "ROW_COUNT" -> build(lit(ctx.rowCount, ""))
            "DATABASE", "SCHEMA" -> build(lit(ctx.sessionDb, ""))
            "VERSION" -> build(lit(ctx.sysVar("version"), ""))
            "USER", "CURRENT_USER", "SESSION_USER", "SYSTEM_USER" -> build(lit(ctx.userAtHost, ""))
            "CONNECTION_ID" -> build(lit(ctx.connectionId, ""))
            "CONCAT" -> {
                val out = build("(")
                args.forEachIndexed { k, x -> if (k > 0) out += build(" || "); out += build("(", x, ")") }
                out += build(")"); out
            }
            "CONCAT_WS" -> {
                val out = build("(")
                args.drop(1).forEachIndexed { k, x -> if (k > 0) out += build(" || (", a(0), ") || "); out += build("COALESCE(", x, ",'')") }
                out += build(")"); out
            }
            "IF" -> build("(CASE WHEN ", a(0), " THEN ", a(1), " ELSE ", a(2), " END)")
            "ISNULL" -> build("((", a(0), ") IS NULL)")
            "LCASE" -> build("lower(", inner, ")")
            "UCASE" -> build("upper(", inner, ")")
            "CHAR_LENGTH", "CHARACTER_LENGTH" -> build("length(", inner, ")")
            "OCTET_LENGTH" -> build("length(CAST(", inner, " AS BLOB))")
            "SUBSTRING", "SUBSTR", "MID" -> {
                val fromIdx = inner.indexOfFirst { it.isWord("FROM") }
                if (fromIdx > 0) {
                    val forIdx = inner.indexOfFirst { it.isWord("FOR") }
                    if (forIdx > 0) build("substr(", inner.subList(0, fromIdx), ",", inner.subList(fromIdx + 1, forIdx), ",", inner.subList(forIdx + 1, inner.size), ")")
                    else build("substr(", inner.subList(0, fromIdx), ",", inner.subList(fromIdx + 1, inner.size), ")")
                } else build("substr(", inner, ")")
            }
            "LOCATE" -> build("instr(", a(1), ",", a(0), ")")
            "POSITION" -> {
                val inIdx = inner.indexOfFirst { it.isWord("IN") }
                if (inIdx > 0) build("instr(", inner.subList(inIdx + 1, inner.size), ",", inner.subList(0, inIdx), ")") else null
            }
            "LEFT" -> build("substr(", a(0), ", 1, ", a(1), ")")
            "RIGHT" -> build("substr(", a(0), ", -(", a(1), "))")
            "REPEAT" -> build("replace(hex(zeroblob(", a(1), ")), '00', ", a(0), ")")
            "SPACE" -> build("replace(hex(zeroblob(", a(0), ")), '00', ' ')")
            "LPAD" -> build("substr(replace(hex(zeroblob(", a(1), ")), '00', ", a(2), ") || (", a(0), "), -(", a(1), "))")
            "RPAD" -> build("substr((", a(0), ") || replace(hex(zeroblob(", a(1), ")), '00', ", a(2), "), 1, ", a(1), ")")
            "TRIM" -> {
                val fromIdx = inner.indexOfFirst { it.isWord("FROM") }
                if (fromIdx >= 0) {
                    var spec = inner.subList(0, fromIdx)
                    val src = inner.subList(fromIdx + 1, inner.size)
                    var fn = "trim"
                    if (spec.firstOrNull()?.isWord("LEADING") == true) { fn = "ltrim"; spec = spec.drop(1) }
                    else if (spec.firstOrNull()?.isWord("TRAILING") == true) { fn = "rtrim"; spec = spec.drop(1) }
                    else if (spec.firstOrNull()?.isWord("BOTH") == true) spec = spec.drop(1)
                    if (spec.isEmpty()) build("$fn(", src, ")") else build("$fn(", src, ",", spec, ")")
                } else null
            }
            "GREATEST" -> build("max(", inner, ")")
            "LEAST" -> build("min(", inner, ")")
            "RAND" -> build("(abs(random()) / 9223372036854775807.0)")
            "FLOOR" -> build("(CAST((", a(0), ") AS INTEGER) - ((", a(0), ") < CAST((", a(0), ") AS INTEGER)))")
            "CEIL", "CEILING" -> build("(CAST((", a(0), ") AS INTEGER) + ((", a(0), ") > CAST((", a(0), ") AS INTEGER)))")
            "TRUNCATE" -> build("round(", a(0), ",", a(1), ")")
            "MOD" -> build("((", a(0), ") % (", a(1), "))")
            "UUID" -> build("lower(hex(randomblob(4)) || '-' || hex(randomblob(2)) || '-4' || substr(hex(randomblob(2)),2) || '-' || substr('89ab', 1 + (abs(random()) % 4), 1) || substr(hex(randomblob(2)),2) || '-' || hex(randomblob(6)))")
            "ASCII", "ORD" -> build("unicode(", inner, ")")
            "FIELD" -> {
                val out = build("(CASE ", a(0))
                args.drop(1).forEachIndexed { k, x -> out += build(" WHEN ", x, " THEN ${k + 1}") }
                out += build(" ELSE 0 END)"); out
            }
            "FIND_IN_SET" -> build("(CASE WHEN instr(',' || (", a(1), ") || ',', ',' || (", a(0), ") || ',') > 0 THEN 1 ELSE 0 END)")
            "GROUP_CONCAT" -> {
                var body = inner
                var sep: List<Tok>? = null
                val sepIdx = topLevelIndex(body) { t, _ -> t.isWord("SEPARATOR") }
                if (sepIdx >= 0) { sep = body.subList(sepIdx + 1, body.size); body = body.subList(0, sepIdx) }
                val ordIdx = topLevelIndex(body) { t, k -> t.isWord("ORDER") && body.getOrNull(k + 1)?.isWord("BY") == true }
                if (ordIdx >= 0) body = body.subList(0, ordIdx)
                if (sep != null && body.firstOrNull()?.isWord("DISTINCT") != true) build("group_concat(", body, ",", sep, ")")
                else build("group_concat(", body, ")")
            }
            "CAST" -> {
                val asIdx = topLevelIndex(inner) { t, _ -> t.isWord("AS") }
                if (asIdx < 0) return null
                castTo(inner.subList(0, asIdx), inner.subList(asIdx + 1, inner.size))
            }
            "CONVERT" -> {
                val usingIdx = topLevelIndex(inner) { t, _ -> t.isWord("USING") }
                if (usingIdx >= 0) return paren(inner.subList(0, usingIdx))
                if (args.size == 2) castTo(a(0), a(1)) else null
            }
            "VALUES" -> null
            else -> null
        }
    }

    private fun castTo(expr: List<Tok>, type: List<Tok>): MutableList<Tok> {
        val t = type.firstOrNull()?.up ?: "TEXT"
        return when (t) {
            "SIGNED", "UNSIGNED", "INT", "INTEGER", "BIGINT" -> build("CAST(", expr, " AS INTEGER)")
            "CHAR", "NCHAR", "VARCHAR", "TEXT", "JSON" -> build("CAST(", expr, " AS TEXT)")
            "BINARY" -> build("CAST(", expr, " AS BLOB)")
            "DECIMAL", "DOUBLE", "FLOAT", "REAL", "NUMERIC" -> build("CAST(", expr, " AS REAL)")
            "DATE" -> build("date(", expr, ")")
            "DATETIME", "TIMESTAMP" -> build("datetime(", expr, ")")
            "TIME" -> build("time(", expr, ")")
            else -> build("CAST(", expr, " AS TEXT)")
        }
    }

    private fun convertDateFormat(f: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < f.length) {
            val c = f[i]
            if (c == '%' && i + 1 < f.length) {
                sb.append(when (f[i + 1]) {
                    'Y' -> "%Y"; 'm' -> "%m"; 'c' -> "%m"; 'd' -> "%d"; 'e' -> "%d"; 'H' -> "%H"; 'k' -> "%H"
                    'i' -> "%M"; 's', 'S' -> "%S"; 'f' -> "%f"; 'j' -> "%j"; 'w' -> "%w"; 'T' -> "%H:%M:%S"
                    'y' -> "%Y"; 'h', 'I', 'l' -> "%H"; 'M', 'b' -> "%m"; 'D' -> "%d"; 'p' -> ""; 'r' -> "%H:%M:%S"
                    '%' -> "%%"; else -> f.substring(i, i + 2)
                })
                i += 2
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }

    // ───────────────────────── 小工具 ─────────────────────────

    fun matchParen(toks: List<Tok>, open: Int): Int {
        var depth = 0
        for (i in open until toks.size) {
            if (toks[i].isOp("(")) depth++
            else if (toks[i].isOp(")")) { depth--; if (depth == 0) return i }
        }
        throw SqlSyntaxError("Unbalanced parentheses")
    }

    fun splitTop(toks: List<Tok>, sep: String): List<List<Tok>> {
        val out = ArrayList<List<Tok>>()
        var depth = 0
        var cur = ArrayList<Tok>()
        for (t in toks) {
            if (t.isOp("(")) depth++ else if (t.isOp(")")) depth--
            if (depth == 0 && t.isOp(sep)) { out += cur; cur = ArrayList(); continue }
            cur += t
        }
        if (cur.isNotEmpty() || out.isNotEmpty()) out += cur
        return out
    }

    inline fun topLevelIndex(toks: List<Tok>, pred: (Tok, Int) -> Boolean): Int {
        var depth = 0
        for (i in toks.indices) {
            val t = toks[i]
            if (t.isOp("(")) depth++ else if (t.isOp(")")) depth--
            else if (depth == 0 && pred(t, i)) return i
        }
        return -1
    }

    fun identText(t: Tok): String = t.text

    /** 讀 [db.]table，回傳 (table, 下一個位置) */
    fun tableName(toks: List<Tok>, at: Int): Pair<String, Int> {
        val (n, i, _) = tableNameDb(toks, at)
        return n to i
    }

    fun tableNameDb(toks: List<Tok>, at: Int): Triple<String, Int, String?> {
        val a = toks.getOrNull(at) ?: throw SqlSyntaxError("Expected a table name")
        if (toks.getOrNull(at + 1)?.isOp(".") == true && toks.getOrNull(at + 2) != null) {
            return Triple(toks[at + 2].text, at + 3, a.text)
        }
        return Triple(a.text, at + 1, null)
    }
}
