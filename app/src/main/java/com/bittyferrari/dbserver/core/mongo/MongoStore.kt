package com.bittyferrari.dbserver.core.mongo

import com.bittyferrari.dbserver.core.sql.SqlBackend
import com.bittyferrari.dbserver.core.sql.SqlDb
import com.bittyferrari.dbserver.core.sql.SqlException
import com.bittyferrari.dbserver.core.sql.tx
import com.bittyferrari.dbserver.core.validDbName
import java.io.File
import java.util.concurrent.locks.ReentrantLock

class DuplicateKey(val ns: String, val indexName: String, val keyPattern: Map<String, Any?>, val keyValue: Map<String, Any?>) :
    Exception("E11000 duplicate key error collection: $ns index: $indexName dup key: ${shortJson(keyValue)}")

internal fun shortJson(v: Any?): String = when (v) {
    is Map<*, *> -> v.entries.joinToString(", ", "{ ", " }") { "${it.key}: ${shortJson(it.value)}" }
    is List<*> -> v.joinToString(", ", "[ ", " ]") { shortJson(it) }
    is String -> "\"$v\""
    is ObjectId -> "ObjectId('${v.hex}')"
    else -> v.toString()
}

/** MongoDB 資料庫 = 一個 SQLite 檔：<dir>/<name>.sqlite */
class MongoStore(val dir: File, val backend: SqlBackend) {
    private val open = HashMap<String, MongoDatabase>()

    init { dir.mkdirs() }

    fun list(): List<String> = (dir.listFiles() ?: emptyArray())
        .filter { it.isFile && it.name.endsWith(EXT) }.map { it.name.removeSuffix(EXT) }.sorted()

    fun file(name: String) = File(dir, name + EXT)
    fun exists(name: String) = file(name).exists()

    @Synchronized
    fun db(name: String, create: Boolean): MongoDatabase? {
        open[name]?.let { return it }
        if (!exists(name)) {
            if (!create) return null
            if (!validDbName(name)) throw MongoError(73, "InvalidNamespace", "Invalid database name '$name'")
        }
        return MongoDatabase(name, backend.open(file(name))).also { open[name] = it }
    }

    @Synchronized
    fun drop(name: String): Boolean {
        open.remove(name)?.let { d -> d.lock.lock(); try { d.close() } finally { d.lock.unlock() } }
        val f = file(name)
        val ok = f.delete()
        for (s in listOf("-journal", "-wal", "-shm")) File(f.path + s).delete()
        return ok
    }

    @Synchronized
    fun closeAll() {
        for (d in open.values) runCatching { d.close() }
        open.clear()
    }

    companion object { const val EXT = ".sqlite" }
}

class CollInfo(val name: String, val options: Doc)

/**
 * 一個 Mongo 資料庫。所有操作都在 lock 內，寫入包在交易裡。
 * 每個集合一張表："c:<name>"(id TEXT UNIQUE, doc BLOB)，依 rowid 保持插入順序。
 */
class MongoDatabase(val name: String, private val sql: SqlDb) {
    val lock = ReentrantLock()

    init {
        sql.execute("CREATE TABLE IF NOT EXISTS _collections (name TEXT PRIMARY KEY, options BLOB)")
        sql.execute("CREATE TABLE IF NOT EXISTS _indexes (coll TEXT NOT NULL, name TEXT NOT NULL, spec BLOB NOT NULL, PRIMARY KEY (coll, name))")
        sql.execute("CREATE TABLE IF NOT EXISTS _ukeys (coll TEXT NOT NULL, idx TEXT NOT NULL, k TEXT NOT NULL, id TEXT NOT NULL, PRIMARY KEY (coll, idx, k))")
        sql.execute("CREATE INDEX IF NOT EXISTS _ukeys_id ON _ukeys (coll, id)")
    }

    fun close() = sql.close()

    inline fun <T> locked(block: () -> T): T { lock.lock(); try { return block() } finally { lock.unlock() } }

    private fun table(coll: String) = "\"c:" + coll.replace("\"", "\"\"") + "\""

    fun collections(): List<CollInfo> = sql.query("SELECT name, options FROM _collections ORDER BY name").rows.map {
        CollInfo(it[0].toString(), (it[1] as? ByteArray)?.let { b -> Bson.decode(b) } ?: Doc())
    }

    fun exists(coll: String) = sql.query("SELECT 1 FROM _collections WHERE name = ?", listOf(coll)).rows.isNotEmpty()

    fun create(coll: String, options: Doc = Doc()): Boolean {
        if (coll.isEmpty() || coll.startsWith("system.") && coll != "system.js" || coll.contains('\u0000') || coll.contains('$'))
            throw MongoError(73, "InvalidNamespace", "Invalid collection name: $coll")
        if (exists(coll)) return false
        sql.tx {
            sql.execute("CREATE TABLE ${table(coll)} (id TEXT NOT NULL UNIQUE, doc BLOB NOT NULL)")
            sql.execute("INSERT INTO _collections (name, options) VALUES (?, ?)", listOf(coll, Bson.encode(options)))
        }
        return true
    }

    fun ensure(coll: String): Boolean = if (exists(coll)) false else create(coll)

    fun drop(coll: String): Int {
        if (!exists(coll)) return -1
        val n = indexSpecs(coll).size
        sql.tx {
            sql.execute("DROP TABLE IF EXISTS ${table(coll)}")
            sql.execute("DELETE FROM _collections WHERE name = ?", listOf(coll))
            sql.execute("DELETE FROM _indexes WHERE coll = ?", listOf(coll))
            sql.execute("DELETE FROM _ukeys WHERE coll = ?", listOf(coll))
        }
        return n
    }

    fun rename(from: String, to: String, dropTarget: Boolean) {
        if (!exists(from)) throw MongoError(26, "NamespaceNotFound", "Source collection $name.$from does not exist")
        if (exists(to)) {
            if (!dropTarget) throw MongoError(48, "NamespaceExists", "Target namespace exists")
            drop(to)
        }
        sql.tx {
            sql.execute("ALTER TABLE ${table(from)} RENAME TO ${table(to)}")
            sql.execute("UPDATE _collections SET name = ? WHERE name = ?", listOf(to, from))
            sql.execute("UPDATE _indexes SET coll = ? WHERE coll = ?", listOf(to, from))
            sql.execute("UPDATE _ukeys SET coll = ? WHERE coll = ?", listOf(to, from))
        }
    }

    fun count(coll: String): Long = if (!exists(coll)) 0 else (sql.query("SELECT COUNT(*) FROM ${table(coll)}").rows[0][0] as Number).toLong()

    /** 全部文件（依插入順序） */
    fun all(coll: String): List<Doc> {
        if (!exists(coll)) return emptyList()
        return sql.query("SELECT doc FROM ${table(coll)} ORDER BY rowid").rows.map { Bson.decode(it[0] as ByteArray) }
    }

    fun byId(coll: String, id: Any?): Doc? {
        if (!exists(coll)) return null
        return sql.query("SELECT doc FROM ${table(coll)} WHERE id = ?", listOf(Values.canon(id))).rows.firstOrNull()?.let { Bson.decode(it[0] as ByteArray) }
    }

    /** 依查詢條件找文件；{_id: 值} 直接用主鍵 */
    fun find(coll: String, filter: Map<String, Any?>?): List<Doc> {
        if (filter != null && filter.size == 1 && filter.containsKey("_id")) {
            val v = filter["_id"]
            if (!(v is Map<*, *> && v.keys.any { (it as String).startsWith("$") }) && v !is BsonRegex) return listOfNotNull(byId(coll, v))
        }
        return all(coll).filter { Matcher.matches(it, filter) }
    }

    fun insert(coll: String, d: Doc) {
        val bytes = Bson.encode(d)
        if (bytes.size > 16 * 1024 * 1024) throw MongoError(10334, "BSONObjectTooLarge", "object to insert too large")
        val id = Values.canon(d["_id"])
        if (sql.query("SELECT 1 FROM ${table(coll)} WHERE id = ?", listOf(id)).rows.isNotEmpty())
            throw DuplicateKey("$name.$coll", "_id_", doc("_id" to 1), doc("_id" to d["_id"]))
        for (spec in uniqueSpecs(coll)) checkUnique(coll, id, d, spec)
        sql.tx {
            try {
                sql.execute("INSERT INTO ${table(coll)} (id, doc) VALUES (?, ?)", listOf(id, bytes))
            } catch (e: SqlException) {
                if (e.message?.contains("UNIQUE") == true) throw DuplicateKey("$name.$coll", "_id_", doc("_id" to 1), doc("_id" to d["_id"]))
                throw e
            }
            addUniqueKeys(coll, id, d)
        }
    }

    fun replace(coll: String, d: Doc) {
        val id = Values.canon(d["_id"])
        for (spec in uniqueSpecs(coll)) checkUnique(coll, id, d, spec)
        sql.tx {
            sql.execute("DELETE FROM _ukeys WHERE coll = ? AND id = ?", listOf(coll, id))
            sql.execute("UPDATE ${table(coll)} SET doc = ? WHERE id = ?", listOf(Bson.encode(d), id))
            addUniqueKeys(coll, id, d)
        }
    }

    fun delete(coll: String, idValue: Any?) {
        val id = Values.canon(idValue)
        sql.tx {
            sql.execute("DELETE FROM ${table(coll)} WHERE id = ?", listOf(id))
            sql.execute("DELETE FROM _ukeys WHERE coll = ? AND id = ?", listOf(coll, id))
        }
    }

    fun deleteAll(coll: String): Long {
        if (!exists(coll)) return 0
        return sql.tx {
            val n = sql.execute("DELETE FROM ${table(coll)}").changes
            sql.execute("DELETE FROM _ukeys WHERE coll = ?", listOf(coll))
            n
        }
    }

    /** 把一批操作包在同一個交易裡（大量寫入快很多） */
    fun <T> transaction(block: () -> T): T = sql.tx(block)

    fun sizeBytes(coll: String): Long = runCatching {
        (sql.query("SELECT COALESCE(SUM(length(doc)), 0) FROM ${table(coll)}").rows[0][0] as Number).toLong()
    }.getOrDefault(0)

    // ───────────────────────── 索引 ─────────────────────────

    fun indexSpecs(coll: String): List<Doc> {
        val out = ArrayList<Doc>()
        out += doc("v" to 2, "key" to doc("_id" to 1), "name" to "_id_")
        sql.query("SELECT spec FROM _indexes WHERE coll = ? ORDER BY rowid", listOf(coll)).rows.forEach { out += Bson.decode(it[0] as ByteArray) }
        return out
    }

    /** 建立索引；回傳 true 表示新建 */
    @Suppress("UNCHECKED_CAST")
    fun createIndex(coll: String, spec: Doc): Boolean {
        val key = spec["key"] as? Map<String, Any?> ?: throw MongoError(67, "CannotCreateIndex", "index key is required")
        val nameStr = (spec["name"] as? String) ?: key.entries.joinToString("_") { "${it.key}_${it.value}" }
        if (nameStr == "_id_" || key.keys == setOf("_id")) return false
        val existing = indexSpecs(coll).firstOrNull { it["name"] == nameStr }
        if (existing != null) {
            if (Values.eq(existing["key"], key)) return false
            throw MongoError(86, "IndexKeySpecsConflict", "An existing index has the same name as the requested index")
        }
        val full = doc("v" to 2, "key" to key, "name" to nameStr)
        for ((k, v) in spec) if (k !in setOf("v", "key", "name", "ns")) full[k] = v
        sql.tx {
            sql.execute("INSERT INTO _indexes (coll, name, spec) VALUES (?, ?, ?)", listOf(coll, nameStr, Bson.encode(full)))
            if (Values.truthy(full["unique"])) {
                val rows = sql.query("SELECT id, doc FROM ${table(coll)}").rows
                for (r in rows) addUniqueKey(coll, r[0].toString(), Bson.decode(r[1] as ByteArray), full)
            }
        }
        return true
    }

    fun dropIndex(coll: String, nameStr: String): Boolean {
        if (nameStr == "_id_") throw MongoError(72, "InvalidOptions", "cannot drop _id index")
        val n = sql.execute("DELETE FROM _indexes WHERE coll = ? AND name = ?", listOf(coll, nameStr)).changes
        sql.execute("DELETE FROM _ukeys WHERE coll = ? AND idx = ?", listOf(coll, nameStr))
        return n > 0
    }

    private fun uniqueSpecs(coll: String) = indexSpecs(coll).drop(1).filter { Values.truthy(it["unique"]) }

    private fun addUniqueKeys(coll: String, id: String, d: Doc) {
        for (spec in uniqueSpecs(coll)) addUniqueKey(coll, id, d, spec)
    }

    /** 寫入前先檢查唯一索引，避免交易中途失敗 */
    @Suppress("UNCHECKED_CAST")
    private fun checkUnique(coll: String, id: String, d: Doc, spec: Doc) {
        val key = spec["key"] as Map<String, Any?>
        val values = key.keys.map { Values.get(d, it) }
        if (Values.truthy(spec["sparse"]) && values.all { it === Missing }) return
        (spec["partialFilterExpression"] as? Map<String, Any?>)?.let { if (!Matcher.matches(d, it)) return }
        val k = Values.canon(values.map { if (it === Missing) null else it })
        val owner = sql.query("SELECT id FROM _ukeys WHERE coll = ? AND idx = ? AND k = ?", listOf(coll, spec["name"].toString(), k)).rows.firstOrNull()?.get(0)
        if (owner != null && owner != id) {
            val kv = Doc(); key.keys.forEachIndexed { i, f -> kv[f] = values[i].let { if (it === Missing) null else it } }
            throw DuplicateKey("$name.$coll", spec["name"].toString(), Doc(key), kv)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun addUniqueKey(coll: String, id: String, d: Doc, spec: Doc) {
        val key = spec["key"] as Map<String, Any?>
        val values = key.keys.map { Values.get(d, it) }
        if (Values.truthy(spec["sparse"]) && values.all { it === Missing }) return
        (spec["partialFilterExpression"] as? Map<String, Any?>)?.let { if (!Matcher.matches(d, it)) return }
        val k = Values.canon(values.map { if (it === Missing) null else it })
        try {
            sql.execute("INSERT INTO _ukeys (coll, idx, k, id) VALUES (?, ?, ?, ?)", listOf(coll, spec["name"].toString(), k, id))
        } catch (e: SqlException) {
            if (e.message?.contains("UNIQUE") == true || e.message?.contains("PRIMARY") == true) {
                val kv = Doc(); key.keys.forEachIndexed { i, f -> kv[f] = values[i].let { if (it === Missing) null else it } }
                throw DuplicateKey("$name.$coll", spec["name"].toString(), Doc(key), kv)
            }
            throw e
        }
    }
}
