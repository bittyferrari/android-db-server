package com.bittyferrari.dbserver

import com.bittyferrari.dbserver.core.mongo.Bson
import com.bittyferrari.dbserver.core.mongo.Matcher
import com.bittyferrari.dbserver.core.mongo.Updater
import com.bittyferrari.dbserver.core.mongo.doc
import com.bittyferrari.dbserver.core.mysql.MySqlTranslator
import com.bittyferrari.dbserver.core.mysql.Plan
import com.bittyferrari.dbserver.core.mysql.SqlLexer
import com.bittyferrari.dbserver.core.mysql.TranslateContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 在電腦上跑：Android Studio 右鍵 → Run 'TranslatorTest' */
class TranslatorTest {
    private val ctx = object : TranslateContext {
        override val currentDb: String? = "shop"
        override val lastInsertId = 7L
        override val foundRows = 0L
        override val rowCount = 0L
        override val userAtHost = "root@localhost"
        override val connectionId = 1L
        override fun sysVar(name: String): Any? = if (name == "version") "8.0.36" else null
        override fun userVar(name: String): Any? = null
    }

    private fun tr(sql: String): Plan {
        MySqlTranslator.originalSource.set(sql)
        return MySqlTranslator.translate(SqlLexer.lex(sql), ctx)
    }

    @Test fun autoIncrementTable() {
        val p = tr("CREATE TABLE `t` (`id` int unsigned NOT NULL AUTO_INCREMENT, `n` varchar(20), PRIMARY KEY (`id`), KEY `ix` (`n`)) ENGINE=InnoDB") as Plan.Exec
        assertTrue(p.sqls[0].contains("\"id\" INTEGER PRIMARY KEY AUTOINCREMENT"))
        assertTrue(p.sqls[1].startsWith("CREATE INDEX \"t__ix\""))
    }

    @Test fun functions() {
        val p = tr("SELECT CONCAT(a, 'x'), IF(b > 1, 1, 0) FROM t LIMIT 2, 5") as Plan.Query
        assertTrue(p.sql.contains("||"))
        assertTrue(p.sql.contains("CASE WHEN"))
    }

    @Test fun mongoMatchAndUpdate() {
        val d = doc("a" to 5, "tags" to mutableListOf("x", "y"))
        assertTrue(Matcher.matches(d, doc("a" to doc("\$gte" to 5), "tags" to "y")))
        val u = Updater.apply(d, doc("\$inc" to doc("a" to 1), "\$push" to doc("tags" to "z")), null, false)
        assertEquals(6, u["a"])
        assertEquals(3, (u["tags"] as List<*>).size)
        assertEquals(u, Bson.decode(Bson.encode(u)))
    }
}
