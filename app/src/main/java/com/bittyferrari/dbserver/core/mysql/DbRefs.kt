package com.bittyferrari.dbserver.core.mysql

/**
 * 找出語句用到的資料表，分辨哪些有寫資料庫名稱（`db`.`table`）。
 *
 * 每個 MySQL 資料庫是獨立的 SQLite 檔，SQLite 看不懂 "db"."table"，
 * 所以要先知道語句屬於哪個資料庫，再到那個檔案執行。
 * 只看「資料表的位置」（FROM / JOIN / INTO…後面），才不會把 t.id 這種欄位誤認成資料庫。
 */
class DbRefs(
    /** 有指定的資料庫名稱（原文，去掉重複） */
    val dbs: List<String>,
    /** 有沒有資料表沒寫資料庫名稱（也就是要用目前的資料庫） */
    val hasUnqualified: Boolean,
) {
    private class Frame(var select: Boolean, var expect: Boolean, var list: Boolean = false)

    companion object {
        private val modifiers = arrayOf("IF", "NOT", "EXISTS", "IGNORE", "LOW_PRIORITY", "HIGH_PRIORITY", "DELAYED", "QUICK", "LATERAL")
        private val listEnd = arrayOf("WHERE", "SET", "GROUP", "ORDER", "HAVING", "LIMIT", "WINDOW", "UNION", "EXCEPT", "INTERSECT", "VALUES", "VALUE")

        fun find(toks0: List<Tok>): DbRefs {
            val none = DbRefs(emptyList(), false)
            var toks = toks0
            if (toks.firstOrNull()?.isWord("EXPLAIN", "DESCRIBE", "DESC") == true) {
                // DESCRIBE t 由 Plan.Describe 處理；這裡只管 EXPLAIN SELECT ...
                val k = toks.indexOfFirst { it.isWord("SELECT", "WITH", "INSERT", "UPDATE", "DELETE", "REPLACE") }
                if (k < 0) return none
                toks = toks.drop(k)
            }
            val first = toks.firstOrNull() ?: return none
            val w0 = first.up
            if (!first.isOp("(") && !first.isWord("SELECT", "WITH", "TABLE", "VALUES", "INSERT", "REPLACE", "UPDATE", "DELETE", "CREATE", "DROP", "ALTER", "TRUNCATE", "RENAME")) return none

            val ctes = cteNames(toks)
            val dbs = LinkedHashMap<String, String>()
            var unqualified = false
            val stack = ArrayList<Frame>()
            var f = Frame(select = w0 == "DELETE", expect = w0 in setOf("INSERT", "REPLACE", "UPDATE", "TRUNCATE"))
            var onlyQualified = false // REFERENCES / ALTER ... RENAME TO：沒寫資料庫時視為同一個資料庫
            var i = 1
            if (first.isOp("(")) { stack += f; f = Frame(select = false, expect = false) }
            if (first.isWord("SELECT")) f.select = true
            if (first.isWord("TABLE")) f.expect = true

            while (i < toks.size) {
                val t = toks[i]
                val prev = toks[i - 1]
                when {
                    t.isOp("(") -> { stack += f; f = Frame(select = f.expect, expect = f.expect, list = f.expect); stack.last().expect = false }
                    t.isOp(")") -> if (stack.isNotEmpty()) f = stack.removeAt(stack.size - 1)
                    t.isOp(",") -> { f.expect = f.list; onlyQualified = false }
                    prev.isOp(".") -> {} // a.from 這種欄位名稱，不是關鍵字
                    t.isWord("SELECT") -> { f.select = true; f.expect = false; f.list = false }
                    t.isWord("FROM") && f.select && !prev.isWord("DISTINCT") -> { f.expect = true; f.list = true }
                    t.isWord("JOIN", "INTO") -> f.expect = true
                    t.isWord("TABLE", "TABLES", "VIEW") && stack.isEmpty() && w0 in setOf("CREATE", "DROP", "ALTER", "TRUNCATE", "RENAME") ->
                        { f.expect = true; f.list = w0 == "DROP" || w0 == "RENAME" }
                    t.isWord("ON") && stack.isEmpty() && !f.select && (w0 == "CREATE" || w0 == "DROP") -> f.expect = true // CREATE / DROP INDEX i ON t
                    t.isWord("TO") && w0 == "RENAME" -> f.expect = true
                    t.isWord("TO", "AS") && w0 == "ALTER" && prev.isWord("RENAME") -> { f.expect = true; onlyQualified = true }
                    t.isWord("REFERENCES") -> { f.expect = true; onlyQualified = true }
                    t.isWord("LIKE") && w0 == "CREATE" && !f.select -> { // CREATE TABLE a LIKE b
                        if (stack.isEmpty() || prev.isOp("(") && stack.size == 1) f.expect = true
                    }
                    t.isWord(*listEnd) -> { f.expect = false; f.list = false }
                    f.expect && t.isWord(*modifiers) -> {}
                    f.expect && t.isIdent -> {
                        if (toks.getOrNull(i + 1)?.isOp(".") == true && toks.getOrNull(i + 2)?.isIdent == true) {
                            dbs.getOrPut(t.text.lowercase()) { t.text }
                            i += 2
                        } else if (!onlyQualified && !t.isWord("DUAL") && t.text.lowercase() !in ctes) unqualified = true
                        f.expect = false; onlyQualified = false
                    }
                    else -> f.expect = false
                }
                i++
            }
            return DbRefs(dbs.values.toList(), unqualified)
        }

        /** WITH a AS (...), b (x, y) AS (...) → {a, b} */
        private fun cteNames(toks: List<Tok>): Set<String> {
            if (toks.none { it.isWord("WITH") }) return emptySet()
            val out = HashSet<String>()
            for (i in 1 until toks.size - 1) {
                if (!toks[i].isWord("AS") || !toks[i + 1].isOp("(")) continue
                var k = i - 1
                if (toks[k].isOp(")")) { while (k > 0 && !toks[k].isOp("(")) k--; k-- }
                toks.getOrNull(k)?.takeIf { it.isIdent }?.let { out += it.text.lowercase() }
            }
            return out
        }
    }
}
