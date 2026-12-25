package com.bittyferrari.dbserver

import com.bittyferrari.dbserver.core.mysql.DbRefs
import com.bittyferrari.dbserver.core.mysql.SqlLexer
import org.junit.Assert.assertEquals
import org.junit.Test

/** `db`.`table` 的判斷 */
class DbRefsTest {
    private fun check(sql: String, dbs: List<String>, unqualified: Boolean) {
        val r = DbRefs.find(SqlLexer.lex(sql))
        assertEquals(sql, dbs, r.dbs)
        assertEquals(sql, unqualified, r.hasUnqualified)
    }

    @Test fun select() {
        check("SELECT * FROM `aaa`.`android_metadata` LIMIT 50 OFFSET 0", listOf("aaa"), false)
        check("SELECT t.id FROM t WHERE t.id = 1", emptyList(), true)
        check("SELECT x.id FROM aaa.t x, bbb.u y WHERE x.id = y.id", listOf("aaa", "bbb"), false)
        check("SELECT * FROM aaa.t JOIN u ON t.id = u.id", listOf("aaa"), true)
        check("SELECT * FROM (SELECT * FROM aaa.t) s ORDER BY s.id", listOf("aaa"), false)
        check("SELECT 1 WHERE EXISTS (SELECT 1 FROM aaa.t)", listOf("aaa"), false)
        check("(SELECT id FROM aaa.t) UNION (SELECT id FROM AAA.u)", listOf("aaa"), false)
        check("WITH c AS (SELECT * FROM aaa.t) SELECT * FROM c", listOf("aaa"), false)
        check("SELECT TRIM(LEADING 'x' FROM t.n), t.from FROM aaa.t FOR UPDATE", listOf("aaa"), false)
        check("SELECT 1 FROM DUAL", emptyList(), false)
        check("EXPLAIN SELECT * FROM aaa.t", listOf("aaa"), false)
    }

    @Test fun write() {
        check("INSERT INTO aaa.t (id) VALUES (1) ON DUPLICATE KEY UPDATE t.n = 2", listOf("aaa"), false)
        check("INSERT IGNORE INTO aaa.t SELECT * FROM u", listOf("aaa"), true)
        check("UPDATE aaa.t SET t.n = 1 WHERE t.id = 2", listOf("aaa"), false)
        check("DELETE FROM aaa.t WHERE t.id = 1 LIMIT 1", listOf("aaa"), false)
        check("REPLACE aaa.t VALUES (1)", listOf("aaa"), false)
    }

    @Test fun ddl() {
        check("CREATE TABLE IF NOT EXISTS aaa.t (id int, p int, FOREIGN KEY (p) REFERENCES u (id) ON DELETE CASCADE)", listOf("aaa"), false)
        check("CREATE TABLE aaa.t LIKE aaa.u", listOf("aaa"), false)
        check("CREATE UNIQUE INDEX i ON aaa.t (n)", listOf("aaa"), false)
        check("CREATE OR REPLACE VIEW aaa.v AS SELECT * FROM aaa.t JOIN aaa.u ON t.id = u.id WHERE t.n LIKE 'x'", listOf("aaa"), false)
        check("DROP TABLE IF EXISTS aaa.t, bbb.u", listOf("aaa", "bbb"), false)
        check("DROP INDEX i ON aaa.t", listOf("aaa"), false)
        check("ALTER TABLE aaa.t ADD COLUMN x int AFTER id", listOf("aaa"), false)
        check("ALTER TABLE aaa.t RENAME TO aaa.u", listOf("aaa"), false)
        check("RENAME TABLE aaa.t TO aaa.u, aaa.x TO aaa.y", listOf("aaa"), false)
        check("TRUNCATE TABLE aaa.t", listOf("aaa"), false)
        check("TRUNCATE aaa.t", listOf("aaa"), false)
        check("CREATE DATABASE aaa", emptyList(), false)
    }
}
