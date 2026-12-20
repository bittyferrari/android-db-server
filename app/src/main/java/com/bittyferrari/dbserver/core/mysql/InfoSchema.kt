package com.bittyferrari.dbserver.core.mysql

import com.bittyferrari.dbserver.core.sql.SqlBackend
import com.bittyferrari.dbserver.core.sql.SqlDb
import com.bittyferrari.dbserver.core.sql.tx

/**
 * 模擬 information_schema：每次查詢時，在記憶體資料庫建好需要的表再查。
 * DBeaver、Workbench、各種 ORM 都靠它讀結構。
 */
object InfoSchema {
    private val tables = linkedMapOf(
        "SCHEMATA" to "CATALOG_NAME, SCHEMA_NAME, DEFAULT_CHARACTER_SET_NAME, DEFAULT_COLLATION_NAME, SQL_PATH, DEFAULT_ENCRYPTION",
        "TABLES" to "TABLE_CATALOG, TABLE_SCHEMA, TABLE_NAME, TABLE_TYPE, ENGINE, VERSION, ROW_FORMAT, TABLE_ROWS, AVG_ROW_LENGTH, DATA_LENGTH, MAX_DATA_LENGTH, INDEX_LENGTH, DATA_FREE, AUTO_INCREMENT, CREATE_TIME, UPDATE_TIME, CHECK_TIME, TABLE_COLLATION, CHECKSUM, CREATE_OPTIONS, TABLE_COMMENT",
        "COLUMNS" to "TABLE_CATALOG, TABLE_SCHEMA, TABLE_NAME, COLUMN_NAME, ORDINAL_POSITION, COLUMN_DEFAULT, IS_NULLABLE, DATA_TYPE, CHARACTER_MAXIMUM_LENGTH, CHARACTER_OCTET_LENGTH, NUMERIC_PRECISION, NUMERIC_SCALE, DATETIME_PRECISION, CHARACTER_SET_NAME, COLLATION_NAME, COLUMN_TYPE, COLUMN_KEY, EXTRA, PRIVILEGES, COLUMN_COMMENT, GENERATION_EXPRESSION, SRS_ID",
        "STATISTICS" to "TABLE_CATALOG, TABLE_SCHEMA, TABLE_NAME, NON_UNIQUE, INDEX_SCHEMA, INDEX_NAME, SEQ_IN_INDEX, COLUMN_NAME, COLLATION, CARDINALITY, SUB_PART, PACKED, NULLABLE, INDEX_TYPE, COMMENT, INDEX_COMMENT, IS_VISIBLE, EXPRESSION",
        "KEY_COLUMN_USAGE" to "CONSTRAINT_CATALOG, CONSTRAINT_SCHEMA, CONSTRAINT_NAME, TABLE_CATALOG, TABLE_SCHEMA, TABLE_NAME, COLUMN_NAME, ORDINAL_POSITION, POSITION_IN_UNIQUE_CONSTRAINT, REFERENCED_TABLE_SCHEMA, REFERENCED_TABLE_NAME, REFERENCED_COLUMN_NAME",
        "TABLE_CONSTRAINTS" to "CONSTRAINT_CATALOG, CONSTRAINT_SCHEMA, CONSTRAINT_NAME, TABLE_SCHEMA, TABLE_NAME, CONSTRAINT_TYPE, ENFORCED",
        "REFERENTIAL_CONSTRAINTS" to "CONSTRAINT_CATALOG, CONSTRAINT_SCHEMA, CONSTRAINT_NAME, UNIQUE_CONSTRAINT_CATALOG, UNIQUE_CONSTRAINT_SCHEMA, UNIQUE_CONSTRAINT_NAME, MATCH_OPTION, UPDATE_RULE, DELETE_RULE, TABLE_NAME, REFERENCED_TABLE_NAME",
        "VIEWS" to "TABLE_CATALOG, TABLE_SCHEMA, TABLE_NAME, VIEW_DEFINITION, CHECK_OPTION, IS_UPDATABLE, DEFINER, SECURITY_TYPE, CHARACTER_SET_CLIENT, COLLATION_CONNECTION",
        "ROUTINES" to "SPECIFIC_NAME, ROUTINE_CATALOG, ROUTINE_SCHEMA, ROUTINE_NAME, ROUTINE_TYPE, DATA_TYPE, ROUTINE_BODY, ROUTINE_DEFINITION, EXTERNAL_LANGUAGE, IS_DETERMINISTIC, SQL_DATA_ACCESS, SECURITY_TYPE, CREATED, LAST_ALTERED, SQL_MODE, ROUTINE_COMMENT, DEFINER",
        "PARAMETERS" to "SPECIFIC_CATALOG, SPECIFIC_SCHEMA, SPECIFIC_NAME, ORDINAL_POSITION, PARAMETER_MODE, PARAMETER_NAME, DATA_TYPE, DTD_IDENTIFIER, ROUTINE_TYPE",
        "TRIGGERS" to "TRIGGER_CATALOG, TRIGGER_SCHEMA, TRIGGER_NAME, EVENT_MANIPULATION, EVENT_OBJECT_CATALOG, EVENT_OBJECT_SCHEMA, EVENT_OBJECT_TABLE, ACTION_ORDER, ACTION_STATEMENT, ACTION_TIMING, CREATED, DEFINER",
        "EVENTS" to "EVENT_CATALOG, EVENT_SCHEMA, EVENT_NAME, DEFINER, EVENT_TYPE, STATUS",
        "PARTITIONS" to "TABLE_CATALOG, TABLE_SCHEMA, TABLE_NAME, PARTITION_NAME, SUBPARTITION_NAME, PARTITION_ORDINAL_POSITION, PARTITION_METHOD, PARTITION_EXPRESSION, TABLE_ROWS",
        "ENGINES" to "ENGINE, SUPPORT, COMMENT, TRANSACTIONS, XA, SAVEPOINTS",
        "CHARACTER_SETS" to "CHARACTER_SET_NAME, DEFAULT_COLLATE_NAME, DESCRIPTION, MAXLEN",
        "COLLATIONS" to "COLLATION_NAME, CHARACTER_SET_NAME, ID, IS_DEFAULT, IS_COMPILED, SORTLEN, PAD_ATTRIBUTE",
        "USER_PRIVILEGES" to "GRANTEE, TABLE_CATALOG, PRIVILEGE_TYPE, IS_GRANTABLE",
        "SCHEMA_PRIVILEGES" to "GRANTEE, TABLE_CATALOG, TABLE_SCHEMA, PRIVILEGE_TYPE, IS_GRANTABLE",
        "PROCESSLIST" to "ID, USER, HOST, DB, COMMAND, TIME, STATE, INFO",
        "GLOBAL_VARIABLES" to "VARIABLE_NAME, VARIABLE_VALUE",
        "SESSION_VARIABLES" to "VARIABLE_NAME, VARIABLE_VALUE",
        "PLUGINS" to "PLUGIN_NAME, PLUGIN_VERSION, PLUGIN_STATUS, PLUGIN_TYPE, PLUGIN_LIBRARY, PLUGIN_LICENSE",
    )

    val TABLE_NAMES: List<String> get() = tables.keys.toList()

    fun build(srv: MySqlServer, backend: SqlBackend): SqlDb {
        val m = backend.openMemory()
        for ((name, cols) in tables) m.execute("CREATE TABLE $name ($cols)")
        m.tx {
            fun ins(table: String, vararg v: Any?) {
                m.execute("INSERT INTO $table VALUES (${v.joinToString(",") { "?" }})", v.toList())
            }
            ins("SCHEMATA", "def", "information_schema", "utf8mb3", "utf8mb3_general_ci", null, "NO")
            for (d in srv.catalog.list()) {
                ins("SCHEMATA", "def", d, "utf8mb4", "utf8mb4_general_ci", null, "NO")
                val db = runCatching { srv.catalog.open(d) }.getOrNull() ?: continue
                try {
                    for ((t, type) in Schema.tables(db)) {
                        val isView = type == "view"
                        val count = if (isView) null else runCatching { db.query("SELECT COUNT(*) FROM ${SqlLexer.quoteIdent(t)}").rows[0][0] }.getOrNull()
                        val ai = if (isView) null else runCatching { db.query("SELECT seq FROM sqlite_sequence WHERE name = ?", listOf(t)).rows.firstOrNull()?.get(0) }.getOrNull()
                        ins("TABLES", "def", d, t, if (isView) "VIEW" else "BASE TABLE", if (isView) null else "InnoDB", 10L, "Dynamic", count, 0L, 0L, 0L, 0L, 0L,
                            (ai as? Number)?.toLong()?.plus(1), null, null, null, if (isView) null else "utf8mb4_general_ci", null, "", "")
                        if (isView) ins("VIEWS", "def", d, t, Schema.tableSql(db, t), "NONE", "NO", "root@%", "DEFINER", "utf8mb4", "utf8mb4_general_ci")
                        val cols = runCatching { Schema.columns(db, t) }.getOrDefault(emptyList())
                        for (c in cols) {
                            val type = c.type.ifEmpty { "text" }
                            val dt = Schema.dataType(type)
                            val len = Regex("""\((\d+)""").find(type)?.groupValues?.get(1)?.toLongOrNull()
                            val text = dt.contains("char") || dt.contains("text")
                            ins("COLUMNS", "def", d, t, c.name, c.position.toLong(), c.default, if (c.notNull) "NO" else "YES", dt,
                                if (text) (len ?: 65535L) else null, if (text) (len ?: 65535L) * 4 else null,
                                if (dt.contains("int")) 19L else if (dt == "double" || dt == "decimal" || dt == "float") 22L else null,
                                if (dt.contains("int")) 0L else null, null,
                                if (text) "utf8mb4" else null, if (text) "utf8mb4_general_ci" else null,
                                if (type.equals("integer", true)) "int" else type, c.key, if (c.autoInc) "auto_increment" else "",
                                "select,insert,update,references", "", "", null)
                        }
                        if (isView) continue
                        val idx = runCatching { Schema.indexes(db, t) }.getOrDefault(emptyList())
                        for (ix in idx) {
                            for ((seq, c) in ix.columns.withIndex()) {
                                ins("STATISTICS", "def", d, t, if (ix.unique) 0L else 1L, d, ix.displayName, (seq + 1).toLong(), c, "A", null, null, null,
                                    if (cols.firstOrNull { it.name == c }?.notNull == true) "" else "YES", "BTREE", "", "", "YES", null)
                                if (ix.unique) ins("KEY_COLUMN_USAGE", "def", d, ix.displayName, "def", d, t, c, (seq + 1).toLong(), null, null, null, null)
                            }
                            if (ix.unique) ins("TABLE_CONSTRAINTS", "def", d, ix.displayName, d, t, if (ix.primary) "PRIMARY KEY" else "UNIQUE", "YES")
                        }
                        // 外鍵
                        val fks = runCatching { db.query("PRAGMA foreign_key_list(${SqlLexer.quoteIdent(t)})") }.getOrNull()
                        if (fks != null) {
                            val byId = fks.rows.groupBy { (it[0] as Number).toLong() }
                            for ((fid, rs) in byId) {
                                val cname = "${t}_ibfk_${fid + 1}"
                                for ((k, r) in rs.withIndex()) {
                                    ins("KEY_COLUMN_USAGE", "def", d, cname, "def", d, t, r[3]?.toString(), (k + 1).toLong(), (k + 1).toLong(), d, r[2]?.toString(), r[4]?.toString())
                                }
                                ins("TABLE_CONSTRAINTS", "def", d, cname, d, t, "FOREIGN KEY", "YES")
                                ins("REFERENTIAL_CONSTRAINTS", "def", d, cname, "def", d, "PRIMARY", "NONE", rs[0][5]?.toString(), rs[0][6]?.toString(), t, rs[0][2]?.toString())
                            }
                        }
                    }
                } finally { db.close() }
            }
            ins("ENGINES", "SQLite", "DEFAULT", "DBServer stores every database in an SQLite file", "YES", "NO", "YES")
            ins("ENGINES", "InnoDB", "YES", "Alias of SQLite", "YES", "NO", "YES")
            ins("CHARACTER_SETS", "utf8mb4", "utf8mb4_general_ci", "UTF-8 Unicode", 4L)
            ins("CHARACTER_SETS", "utf8mb3", "utf8mb3_general_ci", "UTF-8 Unicode", 3L)
            ins("CHARACTER_SETS", "binary", "binary", "Binary pseudo charset", 1L)
            ins("COLLATIONS", "utf8mb4_general_ci", "utf8mb4", 45L, "Yes", "Yes", 1L, "PAD SPACE")
            ins("COLLATIONS", "utf8mb4_bin", "utf8mb4", 46L, "", "Yes", 1L, "PAD SPACE")
            ins("COLLATIONS", "utf8mb4_0900_ai_ci", "utf8mb4", 255L, "", "Yes", 0L, "NO PAD")
            ins("COLLATIONS", "binary", "binary", 63L, "Yes", "Yes", 1L, "NO PAD")
            ins("USER_PRIVILEGES", "'${srv.config.mysqlUser}'@'%'", "def", "ALL PRIVILEGES", "YES")
            for (s in srv.sessions.values) ins("PROCESSLIST", s.id, s.user, s.host, s.exec.currentDb, s.command, (System.currentTimeMillis() - s.connectedAt) / 1000, "", s.info)
            for ((k, v) in srv.globalVars) {
                ins("GLOBAL_VARIABLES", k.uppercase(), v?.toString() ?: "")
                ins("SESSION_VARIABLES", k.uppercase(), v?.toString() ?: "")
            }
            ins("PLUGINS", Auth.CACHING_SHA2, "1.0", "ACTIVE", "AUTHENTICATION", null, "N/A")
            ins("PLUGINS", Auth.NATIVE, "1.1", "ACTIVE", "AUTHENTICATION", null, "N/A")
        }
        return m
    }
}
