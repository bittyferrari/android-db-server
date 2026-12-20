package com.bittyferrari.dbserver.core.mysql

/**
 * MySQL 語法的 tokenizer。
 * 註解會被吃掉（當成空白），但 MySQL 的「可執行註解」/*! ... */ 會展開。
 */
enum class T { WORD, QIDENT, STRING, NUMBER, HEX, OP, PARAM, SYSVAR, USERVAR }

class Tok(
    val type: T,
    /** WORD/NUMBER/OP：原文；QIDENT/STRING：解碼後的內容；HEX：十六進位字串；SYSVAR/USERVAR：變數名稱 */
    val text: String,
    var pre: String = " ",
    val start: Int = -1,
    val end: Int = -1,
) {
    val up: String get() = text.uppercase()
    fun isWord(vararg w: String) = type == T.WORD && w.any { it.equals(text, ignoreCase = true) }
    fun isOp(o: String) = type == T.OP && text == o
    val isIdent get() = type == T.WORD || type == T.QIDENT
    override fun toString() = "$type($text)"

    fun copy(pre: String = this.pre) = Tok(type, text, pre, start, end)
}

class SqlSyntaxError(msg: String) : Exception(msg)

object SqlLexer {
    private val multiOps = listOf("<=>", "->>", "<=", ">=", "<>", "!=", "||", "&&", ":=", "<<", ">>", "->", "==")

    fun lex(sql: String): List<Tok> {
        val out = ArrayList<Tok>()
        var i = 0
        val n = sql.length
        val pre = StringBuilder()
        var inExecComment = 0

        fun add(t: T, text: String, s: Int, e: Int) {
            out += Tok(t, text, pre.toString(), s, e)
            pre.setLength(0)
        }

        while (i < n) {
            val c = sql[i]
            // 空白
            if (c.isWhitespace()) { pre.append(c); i++; continue }
            // 註解
            if (c == '#' || (c == '-' && i + 1 < n && sql[i + 1] == '-' && (i + 2 >= n || sql[i + 2].isWhitespace()))) {
                while (i < n && sql[i] != '\n') i++
                pre.append(' ')
                continue
            }
            if (c == '/' && i + 1 < n && sql[i + 1] == '*') {
                if (i + 2 < n && sql[i + 2] == '!') {
                    // /*!40101 SET ... */ → 展開內容
                    i += 3
                    while (i < n && sql[i].isDigit()) i++
                    inExecComment++
                    pre.append(' ')
                    continue
                }
                val endIdx = sql.indexOf("*/", i + 2)
                i = if (endIdx < 0) n else endIdx + 2
                pre.append(' ')
                continue
            }
            if (inExecComment > 0 && c == '*' && i + 1 < n && sql[i + 1] == '/') {
                inExecComment--
                i += 2
                pre.append(' ')
                continue
            }
            val start = i
            // 字串
            if (c == '\'' || c == '"') {
                val (s, e) = readString(sql, i, c)
                add(T.STRING, s, start, e)
                i = e
                continue
            }
            // N'..'、_utf8mb4'..'
            if ((c == 'N' || c == 'n') && i + 1 < n && sql[i + 1] == '\'') {
                val (s, e) = readString(sql, i + 1, '\'')
                add(T.STRING, s, start, e); i = e; continue
            }
            if (c == '_') {
                var j = i + 1
                while (j < n && (sql[j].isLetterOrDigit() || sql[j] == '_')) j++
                if (j < n && sql[j] == '\'' && j > i + 1) {
                    val (s, e) = readString(sql, j, '\'')
                    add(T.STRING, s, start, e); i = e; continue
                }
            }
            // X'ABCD'
            if ((c == 'x' || c == 'X') && i + 1 < n && sql[i + 1] == '\'') {
                val e = sql.indexOf('\'', i + 2)
                if (e < 0) throw SqlSyntaxError("Unterminated hex literal")
                add(T.HEX, sql.substring(i + 2, e).lowercase(), start, e + 1); i = e + 1; continue
            }
            // b'0101'
            if ((c == 'b' || c == 'B') && i + 1 < n && sql[i + 1] == '\'') {
                val e = sql.indexOf('\'', i + 2)
                if (e < 0) throw SqlSyntaxError("Unterminated bit literal")
                val bits = sql.substring(i + 2, e)
                add(T.NUMBER, (if (bits.isEmpty()) 0L else bits.toLong(2)).toString(), start, e + 1); i = e + 1; continue
            }
            // 反引號識別字
            if (c == '`') {
                val sb = StringBuilder()
                var j = i + 1
                while (true) {
                    if (j >= n) throw SqlSyntaxError("Unterminated identifier")
                    if (sql[j] == '`') {
                        if (j + 1 < n && sql[j + 1] == '`') { sb.append('`'); j += 2; continue }
                        break
                    }
                    sb.append(sql[j]); j++
                }
                add(T.QIDENT, sb.toString(), start, j + 1); i = j + 1; continue
            }
            // 數字
            if (c.isDigit() || (c == '.' && i + 1 < n && sql[i + 1].isDigit() && (out.isEmpty() || !out.last().isIdent || pre.isNotEmpty()))) {
                if (c == '0' && i + 1 < n && (sql[i + 1] == 'x' || sql[i + 1] == 'X')) {
                    var j = i + 2
                    while (j < n && sql[j].isLetterOrDigit()) j++
                    add(T.HEX, sql.substring(i + 2, j).lowercase(), start, j); i = j; continue
                }
                var j = i
                while (j < n && sql[j].isDigit()) j++
                if (j < n && sql[j] == '.') { j++; while (j < n && sql[j].isDigit()) j++ }
                if (j < n && (sql[j] == 'e' || sql[j] == 'E')) {
                    var k = j + 1
                    if (k < n && (sql[k] == '+' || sql[k] == '-')) k++
                    if (k < n && sql[k].isDigit()) { while (k < n && sql[k].isDigit()) k++; j = k }
                }
                // 123abc 是識別字
                if (j < n && (sql[j].isLetter() || sql[j] == '_' || sql[j] == '$')) {
                    while (j < n && isWordChar(sql[j])) j++
                    add(T.WORD, sql.substring(i, j), start, j); i = j; continue
                }
                add(T.NUMBER, sql.substring(i, j), start, j); i = j; continue
            }
            // 變數
            if (c == '@') {
                if (i + 1 < n && sql[i + 1] == '@') {
                    var j = i + 2
                    while (j < n && (isWordChar(sql[j]) || sql[j] == '.')) j++
                    var name = sql.substring(i + 2, j).lowercase()
                    for (p in listOf("global.", "session.", "local.", "persist.")) if (name.startsWith(p)) name = name.removePrefix(p)
                    add(T.SYSVAR, name, start, j); i = j; continue
                }
                if (i + 1 < n && (sql[i + 1] == '\'' || sql[i + 1] == '"' || sql[i + 1] == '`')) {
                    val q = sql[i + 1]
                    val e = sql.indexOf(q, i + 2)
                    if (e < 0) throw SqlSyntaxError("Unterminated variable name")
                    add(T.USERVAR, sql.substring(i + 2, e).lowercase(), start, e + 1); i = e + 1; continue
                }
                var j = i + 1
                while (j < n && (isWordChar(sql[j]) || sql[j] == '.')) j++
                add(T.USERVAR, sql.substring(i + 1, j).lowercase(), start, j); i = j; continue
            }
            if (c == '?') { add(T.PARAM, "?", start, i + 1); i++; continue }
            // 識別字 / 關鍵字
            if (isWordChar(c)) {
                var j = i
                while (j < n && isWordChar(sql[j])) j++
                add(T.WORD, sql.substring(i, j), start, j); i = j; continue
            }
            // 運算子
            val op = multiOps.firstOrNull { sql.startsWith(it, i) } ?: c.toString()
            add(T.OP, op, start, i + op.length)
            i += op.length
        }
        return out
    }

    private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '_' || c == '$' || c.code > 127 && !c.isWhitespace()

    /** 讀 MySQL 字串（支援 '' 與反斜線跳脫），回傳 (內容, 結束位置) */
    private fun readString(sql: String, at: Int, q: Char): Pair<String, Int> {
        val sb = StringBuilder()
        var j = at + 1
        val n = sql.length
        while (true) {
            if (j >= n) throw SqlSyntaxError("Unterminated string")
            val ch = sql[j]
            if (ch == '\\' && j + 1 < n) {
                when (val e = sql[j + 1]) {
                    'n' -> sb.append('\n'); 'r' -> sb.append('\r'); 't' -> sb.append('\t')
                    '0' -> sb.append('\u0000'); 'Z' -> sb.append('\u001a'); 'b' -> sb.append('\b')
                    '%', '_' -> sb.append('\\').append(e)
                    else -> sb.append(e)
                }
                j += 2; continue
            }
            if (ch == q) {
                if (j + 1 < n && sql[j + 1] == q) { sb.append(q); j += 2; continue }
                return sb.toString() to j + 1
            }
            sb.append(ch); j++
        }
    }

    // ── 輸出成 SQLite 語法 ──

    fun sqliteText(t: Tok): String = when (t.type) {
        T.WORD, T.NUMBER, T.OP -> t.text
        T.QIDENT -> quoteIdent(t.text)
        T.STRING -> quoteString(t.text)
        T.HEX -> "X'" + (if (t.text.length % 2 == 1) "0" + t.text else t.text) + "'"
        T.PARAM -> "?"
        T.SYSVAR -> "@@" + t.text
        T.USERVAR -> "@" + t.text
    }

    fun render(toks: List<Tok>): String {
        val sb = StringBuilder()
        for ((i, t) in toks.withIndex()) {
            if (i > 0) sb.append(if (t.pre.isEmpty() && needsSpace(toks[i - 1], t)) " " else t.pre)
            sb.append(sqliteText(t))
        }
        return sb.toString()
    }

    private fun needsSpace(a: Tok, b: Tok): Boolean {
        val aw = a.type != T.OP
        val bw = b.type != T.OP
        return aw && bw
    }

    fun quoteIdent(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
    fun quoteString(s: String) = "'" + s.replace("'", "''") + "'"
}
