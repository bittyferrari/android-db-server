package com.bittyferrari.dbserver.core.mongo

import com.bittyferrari.dbserver.core.LogEvent
import com.bittyferrari.dbserver.core.LogText
import java.util.Base64

/** 所有 MongoDB 指令 */
@Suppress("UNCHECKED_CAST")
internal class MongoCommands(private val srv: MongoServer) {
    private val store get() = srv.store

    private val noAuthNeeded = setOf("hello", "ismaster", "saslstart", "saslcontinue", "ping", "buildinfo", "endsessions", "logout", "getnonce", "whatsmyuri", "connectionstatus")

    fun run(s: MongoSession, name: String, cmd: Doc, db: String, legacyHello: Boolean): Doc {
        val lname = name.lowercase()
        if (!s.authenticated && lname !in noAuthNeeded)
            return s.err(MongoError(13, "Unauthorized", "Command $name requires authentication"))
        return when (lname) {
            "hello", "ismaster" -> hello(s, cmd, legacyHello || lname == "ismaster")
            "ping" -> ok()
            "buildinfo" -> ok("version" to MongoServer.VERSION, "gitVersion" to "dbserver", "versionArray" to mutableListOf(7, 0, 0, 0),
                "bits" to 64, "debug" to false, "maxBsonObjectSize" to 16 * 1024 * 1024, "storageEngines" to mutableListOf("sqlite"),
                "javascriptEngine" to "none", "modules" to mutableListOf<Any?>(), "openssl" to doc("running" to "disabled"))
            "saslstart" -> saslStart(s, cmd)
            "saslcontinue" -> saslContinue(s, cmd)
            "logout" -> { s.authenticated = srv.config.mongoPassword.isEmpty(); s.user = null; ok() }
            "connectionstatus" -> ok("authInfo" to doc(
                "authenticatedUsers" to (s.user?.let { mutableListOf<Any?>(doc("user" to it, "db" to "admin")) } ?: mutableListOf()),
                "authenticatedUserRoles" to (s.user?.let { mutableListOf<Any?>(doc("role" to "root", "db" to "admin")) } ?: mutableListOf()),
            ))
            "whatsmyuri" -> ok("you" to s.remote)
            "getparameter" -> ok("featureCompatibilityVersion" to doc("version" to "7.0"), "authenticationMechanisms" to mutableListOf("SCRAM-SHA-1", "SCRAM-SHA-256"))
            "getcmdlineopts" -> ok("argv" to mutableListOf("dbserver"), "parsed" to Doc())
            "getlog" -> ok("totalLinesWritten" to 0, "log" to mutableListOf<Any?>())
            "hostinfo" -> ok("system" to doc("hostname" to "android", "numCores" to Runtime.getRuntime().availableProcessors()), "os" to doc("type" to "Android", "name" to "Android"), "extra" to Doc())
            "serverstatus" -> ok("host" to "android", "version" to MongoServer.VERSION, "process" to "dbserver", "pid" to 1L,
                "uptime" to ((System.currentTimeMillis() - srv.startedAt) / 1000.0), "uptimeMillis" to (System.currentTimeMillis() - srv.startedAt),
                "localTime" to BsonDate(System.currentTimeMillis()),
                "connections" to doc("current" to srv.connectionCount, "available" to MongoServer.MAX_CONNECTIONS - srv.connectionCount),
                "opcounters" to doc("command" to srv.opCount.get()))
            "getfreemonitoringstatus" -> ok("state" to "disabled")
            "listcommands" -> ok("commands" to Doc())
            "endsessions", "killsessions", "refreshsessions", "killallsessions", "startsession", "committransaction", "aborttransaction",
            "setfeaturecompatibilityversion", "compact", "fsync", "reindex", "getlasterror", "resetError" -> ok()
            "currentop" -> ok("inprog" to mutableListOf<Any?>())
            "usersinfo" -> ok("users" to mutableListOf<Any?>(doc("user" to srv.config.mongoUser, "db" to "admin", "roles" to mutableListOf<Any?>(doc("role" to "root", "db" to "admin")))))
            "rolesinfo" -> ok("roles" to mutableListOf<Any?>())
            "createuser", "updateuser", "dropuser", "grantrolestouser" -> throw MongoError(115, "CommandNotSupported", "DbServer has a single user; set it in the app")
            "validate" -> ok("valid" to true, "ns" to "$db.${cmd[name]}")
            "listdatabases" -> listDatabases(cmd)
            "dropdatabase" -> {
                val existed = store.exists(db)
                store.drop(db)
                if (existed) { srv.log(LogEvent.Kind.WRITE, LogText.DB_DROPPED, db); srv.dataChanged() }
                ok("dropped" to db)
            }
            "listcollections" -> listCollections(cmd, db)
            "create" -> {
                val coll = cmd[name] as String
                val d = store.db(db, true)!!
                val created = d.locked { d.create(coll, Doc(cmd.filterKeys { it != name && !it.startsWith("$") && it != "lsid" })) }
                if (!created) throw MongoError(48, "NamespaceExists", "Collection $db.$coll already exists.")
                srv.dataChanged()
                ok()
            }
            "drop" -> {
                val coll = cmd[name] as String
                val d = store.db(db, false)
                val n = d?.locked { d.drop(coll) } ?: -1
                if (n >= 0) { srv.dataChanged(); srv.log(LogEvent.Kind.WRITE, LogText.COLLECTION_DROPPED, "$db.$coll") }
                ok("ns" to "$db.$coll", "nIndexesWas" to maxOf(n, 0))
            }
            "renamecollection" -> {
                val from = cmd[name] as String; val to = cmd["to"] as String
                val fromDb = from.substringBefore('.'); val toDb = to.substringBefore('.')
                if (fromDb != toDb) throw MongoError(20, "IllegalOperation", "Renaming across databases is not supported by DbServer")
                val d = store.db(fromDb, false) ?: throw MongoError(26, "NamespaceNotFound", "Source collection $from does not exist")
                d.locked { d.rename(from.substringAfter('.'), to.substringAfter('.'), cmd["dropTarget"] == true) }
                srv.dataChanged()
                ok()
            }
            "insert" -> insert(s, cmd, db)
            "find" -> find(cmd, db)
            "getmore" -> getMore(cmd, db)
            "killcursors" -> {
                val ids = (cmd["cursors"] as List<Any?>).map { Values.toLong(it) }
                val killed = ids.filter { srv.cursors.remove(it) != null }
                ok("cursorsKilled" to killed.toMutableList(), "cursorsNotFound" to ids.filter { it !in killed }.toMutableList(),
                    "cursorsAlive" to mutableListOf<Any?>(), "cursorsUnknown" to mutableListOf<Any?>())
            }
            "update" -> update(cmd, db)
            "delete" -> delete(cmd, db)
            "findandmodify" -> findAndModify(cmd, db, name)
            "count" -> {
                val coll = cmd[name] as String
                val d = store.db(db, false)
                var n = d?.locked { if (cmd["query"] == null || (cmd["query"] as Map<*, *>).isEmpty()) d.count(coll) else d.find(coll, cmd["query"] as Map<String, Any?>).size.toLong() } ?: 0L
                cmd["skip"]?.let { n = maxOf(0, n - Values.toLong(it)) }
                cmd["limit"]?.let { val l = Math.abs(Values.toLong(it)); if (l > 0) n = minOf(n, l) }
                ok("n" to n.toInt())
            }
            "distinct" -> {
                val coll = cmd[name] as String
                val key = cmd["key"] as String
                val d = store.db(db, false)
                val docs = d?.locked { d.find(coll, cmd["query"] as Map<String, Any?>?) } ?: emptyList()
                val seen = LinkedHashMap<String, Any?>()
                for (x in docs) {
                    val v = Values.get(x, key)
                    if (v === Missing) continue
                    if (v is List<*>) v.forEach { seen.putIfAbsent(Values.canon(it), it) } else seen.putIfAbsent(Values.canon(v), v)
                }
                ok("values" to seen.values.toMutableList())
            }
            "aggregate" -> aggregate(cmd, db, name)
            "createindexes" -> {
                val coll = cmd[name] as String
                val d = store.db(db, true)!!
                val (before, after, createdColl) = d.locked {
                    val created = d.ensure(coll)
                    val before = d.indexSpecs(coll).size
                    for (spec in cmd["indexes"] as List<Any?>) d.createIndex(coll, spec as Doc)
                    Triple(before, d.indexSpecs(coll).size, created)
                }
                if (createdColl) srv.dataChanged()
                ok("numIndexesBefore" to before, "numIndexesAfter" to after, "createdCollectionAutomatically" to createdColl)
            }
            "listindexes" -> {
                val coll = cmd[name] as String
                val d = store.db(db, false)
                if (d == null || !d.locked { d.exists(coll) }) throw MongoError(26, "NamespaceNotFound", "ns does not exist: $db.$coll")
                cursorReply("$db.$coll", d.locked { d.indexSpecs(coll) }, batchSize(cmd))
            }
            "dropindexes", "deleteindexes" -> {
                val coll = cmd[name] as String
                val d = store.db(db, false) ?: throw MongoError(26, "NamespaceNotFound", "ns not found $db.$coll")
                val n = d.locked {
                    val specs = d.indexSpecs(coll)
                    val target = cmd["index"]
                    val names: List<String> = when (target) {
                        "*" -> specs.drop(1).map { it["name"].toString() }
                        is String -> listOf(target)
                        is List<*> -> target.map { it.toString() }
                        is Map<*, *> -> specs.filter { Values.eq(it["key"], target) }.map { it["name"].toString() }.ifEmpty { throw MongoError(27, "IndexNotFound", "can't find index with key: $target") }
                        else -> emptyList()
                    }
                    for (n in names) if (!d.dropIndex(coll, n)) throw MongoError(27, "IndexNotFound", "index not found with name [$n]")
                    specs.size
                }
                ok("nIndexesWas" to n)
            }
            "collstats", "datasize" -> {
                val coll = cmd[name].toString()
                val d = store.db(db, false)
                val (count, size, nidx) = d?.locked { Triple(d.count(coll), d.sizeBytes(coll), d.indexSpecs(coll).size) } ?: Triple(0L, 0L, 1)
                ok("ns" to "$db.$coll", "count" to count, "size" to size, "storageSize" to size, "totalIndexSize" to 0, "nindexes" to nidx,
                    "avgObjSize" to (if (count > 0) size / count else 0))
            }
            "dbstats" -> {
                val d = store.db(db, false)
                val (colls, objects, size) = d?.locked {
                    val cs = d.collections()
                    Triple(cs.size, cs.sumOf { d.count(it.name) }, cs.sumOf { d.sizeBytes(it.name) })
                } ?: Triple(0, 0L, 0L)
                ok("db" to db, "collections" to colls, "views" to 0, "objects" to objects, "dataSize" to size.toDouble(), "storageSize" to store.file(db).length().toDouble(),
                    "indexes" to colls, "indexSize" to 0.0, "fsUsedSize" to 0.0, "fsTotalSize" to 0.0)
            }
            "explain" -> ok("queryPlanner" to doc("plannerVersion" to 1, "namespace" to db, "winningPlan" to doc("stage" to "COLLSCAN")), "note" to "DbServer always scans collections")
            else -> throw MongoError(59, "CommandNotFound", "no such command: '$name'")
        }
    }

    private fun ok(vararg extra: Pair<String, Any?>): Doc = Doc().also { d -> extra.forEach { d[it.first] = it.second }; d["ok"] = 1.0 }

    // ───────────────────────── 握手 / 驗證 ─────────────────────────

    private fun hello(s: MongoSession, cmd: Doc, legacy: Boolean): Doc {
        val r = Doc()
        if (cmd["helloOk"] == true) r["helloOk"] = true
        if (legacy) r["ismaster"] = true else r["isWritablePrimary"] = true
        r["topologyVersion"] = doc("processId" to ObjectId(ByteArray(12) { 1 }), "counter" to 0L)
        r["maxBsonObjectSize"] = 16 * 1024 * 1024
        r["maxMessageSizeBytes"] = 48000000
        r["maxWriteBatchSize"] = 100000
        r["localTime"] = BsonDate(System.currentTimeMillis())
        r["logicalSessionTimeoutMinutes"] = 30
        r["connectionId"] = s.id.toInt()
        r["minWireVersion"] = 0
        r["maxWireVersion"] = MongoServer.MAX_WIRE
        r["readOnly"] = false
        if (cmd.containsKey("saslSupportedMechs")) r["saslSupportedMechs"] = mutableListOf("SCRAM-SHA-1", "SCRAM-SHA-256")
        // 推測驗證（speculativeAuthenticate）
        (cmd["speculativeAuthenticate"] as? Doc)?.let { spec ->
            runCatching { r["speculativeAuthenticate"] = saslStart(s, spec).also { it.remove("ok") } }
        }
        r["ok"] = 1.0
        return r
    }

    private fun payload(cmd: Doc): String = when (val p = cmd["payload"]) {
        is BsonBinary -> String(p.data, Charsets.UTF_8)
        is String -> String(Base64.getDecoder().decode(p), Charsets.UTF_8)
        else -> ""
    }

    private fun bin(s: String) = BsonBinary(0, s.toByteArray(Charsets.UTF_8))

    private fun saslStart(s: MongoSession, cmd: Doc): Doc {
        val mech = cmd["mechanism"] as? String ?: "SCRAM-SHA-256"
        if (mech != "SCRAM-SHA-1" && mech != "SCRAM-SHA-256") throw MongoError(334, "MechanismUnavailable", "Unsupported mechanism $mech")
        val sc = ScramServer(mech, srv.config.mongoUser, srv.config.mongoPassword)
        val first = sc.start(payload(cmd))
        s.scram = sc
        return ok("conversationId" to 1, "done" to false, "payload" to bin(first))
    }

    private fun saslContinue(s: MongoSession, cmd: Doc): Doc {
        val sc = s.scram ?: throw MongoError(17, "ProtocolError", "No SASL session state found")
        if (sc.done) {
            s.scram = null
            return ok("conversationId" to 1, "done" to true, "payload" to bin(""))
        }
        val final = try { sc.finish(payload(cmd)) } catch (e: MongoError) {
            srv.log(LogEvent.Kind.AUTH_FAIL, LogText.AUTH_FAILED, sc.username, remote = s.remote)
            s.scram = null
            throw e
        }
        s.authenticated = true
        s.user = sc.username
        // skipEmptyExchange：一次完成
        return ok("conversationId" to 1, "done" to true, "payload" to bin(final))
    }

    // ───────────────────────── 資料庫 / 集合清單 ─────────────────────────

    private fun listDatabases(cmd: Doc): Doc {
        val nameOnly = cmd["nameOnly"] == true
        val filter = cmd["filter"] as Map<String, Any?>?
        val list = store.list().map { n ->
            if (nameOnly) doc("name" to n) else doc("name" to n, "sizeOnDisk" to store.file(n).length(), "empty" to false)
        }.filter { Matcher.matches(it, filter) }
        val r = ok()
        r.remove("ok")
        r["databases"] = list.toMutableList()
        if (!nameOnly) r["totalSize"] = list.sumOf { (it["sizeOnDisk"] as Long) }
        r["ok"] = 1.0
        return r
    }

    private fun listCollections(cmd: Doc, db: String): Doc {
        val d = store.db(db, false)
        val nameOnly = cmd["nameOnly"] == true
        val infos = d?.locked { d.collections() } ?: emptyList()
        val docs = infos.map { c ->
            if (nameOnly) doc("name" to c.name, "type" to "collection")
            else doc("name" to c.name, "type" to "collection", "options" to c.options, "info" to doc("readOnly" to false),
                "idIndex" to doc("v" to 2, "key" to doc("_id" to 1), "name" to "_id_"))
        }.filter { Matcher.matches(it, cmd["filter"] as Map<String, Any?>?) }
        return cursorReply("$db.\$cmd.listCollections", docs, batchSize(cmd))
    }

    // ───────────────────────── 查詢 ─────────────────────────

    private fun batchSize(cmd: Doc): Int = ((cmd["cursor"] as? Map<String, Any?>)?.get("batchSize") ?: cmd["batchSize"])?.let { Values.toLong(it).toInt() } ?: 101

    /** 第一批最多 batchSize 筆，而且不超過約 15MB */
    private fun cursorReply(ns: String, docs: List<Doc>, batchSize: Int, single: Boolean = false): Doc {
        val first = ArrayList<Any?>()
        var bytes = 0
        var i = 0
        val limit = if (batchSize <= 0) Int.MAX_VALUE else batchSize
        while (i < docs.size && first.size < limit) {
            bytes += Bson.encode(docs[i]).size
            if (bytes > 15 * 1024 * 1024 && first.isNotEmpty()) break
            first += docs[i]; i++
        }
        val cursorId = if (i < docs.size && !single) srv.newCursor(ns, docs.subList(i, docs.size).toList()) else 0L
        return ok("cursor" to doc("firstBatch" to first, "id" to cursorId, "ns" to ns))
    }

    private fun find(cmd: Doc, db: String): Doc {
        val coll = cmd["find"] as String
        val filter = cmd["filter"] as Map<String, Any?>?
        val d = store.db(db, false)
        var docs = d?.locked { d.find(coll, filter) } ?: emptyList()
        (cmd["sort"] as? Map<String, Any?>)?.takeIf { it.isNotEmpty() }?.let { docs = docs.sortedWith(Sorter.comparator(it)) }
        cmd["skip"]?.let { docs = docs.drop(Values.toLong(it).toInt()) }
        var single = cmd["singleBatch"] == true
        cmd["limit"]?.let {
            val l = Values.toLong(it)
            if (l < 0) single = true
            if (l != 0L) docs = docs.take(Math.abs(l).toInt())
        }
        val proj = cmd["projection"] as Map<String, Any?>?
        if (!proj.isNullOrEmpty()) docs = docs.map { Projector.apply(it, proj) }
        return cursorReply("$db.$coll", docs, batchSize(cmd), single)
    }

    private fun getMore(cmd: Doc, db: String): Doc {
        val id = Values.toLong(cmd["getMore"])
        val c = srv.cursors[id] ?: throw MongoError(43, "CursorNotFound", "cursor id $id not found")
        c.lastUsed = System.currentTimeMillis()
        val n = (cmd["batchSize"]?.let { Values.toLong(it).toInt() } ?: Int.MAX_VALUE).let { if (it <= 0) Int.MAX_VALUE else it }
        val batch = ArrayList<Any?>()
        var bytes = 0
        while (c.docs.isNotEmpty() && batch.size < n) {
            val d = c.docs.first()
            bytes += Bson.encode(d).size
            if (bytes > 15 * 1024 * 1024 && batch.isNotEmpty()) break
            batch += c.docs.removeFirst()
        }
        val alive = c.docs.isNotEmpty()
        if (!alive) srv.cursors.remove(id)
        return ok("cursor" to doc("nextBatch" to batch, "id" to (if (alive) id else 0L), "ns" to c.ns))
    }

    private fun aggregate(cmd: Doc, db: String, name: String): Doc {
        val collArg = cmd[name]
        val pipeline = (cmd["pipeline"] as List<Any?>).toMutableList()
        val d = store.db(db, false)
        // $out 只能在最後
        val last = pipeline.lastOrNull() as? Map<String, Any?>
        val out = last?.get("\$out") ?: last?.get("\$merge")
        if (out != null) pipeline.removeAt(pipeline.size - 1)
        // $collStats 只能是第一個階段；它的輸入是統計資料，不是集合的文件
        val stats = (pipeline.firstOrNull() as? Map<String, Any?>)?.get("\$collStats") as? Map<String, Any?>
        if (stats != null) {
            pipeline.removeAt(0)
            if (d == null) throw MongoError(26, "NamespaceNotFound", "Database [$db] not found.")
        }
        val result = if (d == null) Pipeline { emptyList() }.run(emptyList(), pipeline) else d.locked {
            val input = if (stats != null) listOf(collStats(d, db, collArg.toString(), stats)) else if (collArg is String) d.all(collArg) else emptyList()
            Pipeline { other -> d.all(other) }.run(input, pipeline)
        }
        if (out != null) {
            val target = when (out) { is String -> out; is Map<*, *> -> (out["into"] ?: out["coll"]).let { if (it is Map<*, *>) it["coll"] else it }.toString(); else -> throw MongoError.bad("bad \$out") }
            val td = store.db(db, true)!!
            td.locked {
                td.transaction {
                    if (last!!.containsKey("\$out")) { td.drop(target); td.create(target) } else td.ensure(target)
                    for (doc in result) {
                        val x = if (doc.containsKey("_id")) doc else withId(doc)
                        if (last.containsKey("\$merge") && td.byId(target, x["_id"]) != null) td.replace(target, x) else td.insert(target, x)
                    }
                }
            }
            srv.dataChanged()
            return cursorReply("$db.$collArg", emptyList(), 0)
        }
        if (cmd["explain"] == true) return ok("stages" to pipeline)
        return cursorReply("$db.$collArg", result, batchSize(cmd))
    }

    /** $collStats 的輸出。Compass 打開集合時一定會查這個，查不到就不會開啟集合分頁 */
    private fun collStats(d: MongoDatabase, db: String, coll: String, spec: Map<String, Any?>): Doc {
        if (!d.exists(coll)) throw MongoError(26, "NamespaceNotFound", "Collection [$db.$coll] not found.")
        val count = d.count(coll)
        val r = doc("ns" to "$db.$coll", "host" to "android", "localTime" to BsonDate(System.currentTimeMillis()))
        if (spec.containsKey("storageStats")) {
            val size = d.sizeBytes(coll)
            val indexes = d.indexSpecs(coll)
            r["storageStats"] = doc("size" to size, "count" to count, "avgObjSize" to (if (count > 0) size / count else 0L),
                "storageSize" to size, "freeStorageSize" to 0L, "capped" to false, "nindexes" to indexes.size,
                "indexSizes" to Doc().also { o -> indexes.forEach { o[it["name"].toString()] = 0L } },
                "totalIndexSize" to 0L, "totalSize" to size, "scaleFactor" to 1)
        }
        if (spec.containsKey("count")) r["count"] = count
        return r
    }

    // ───────────────────────── 寫入 ─────────────────────────

    private fun withId(d: Doc): Doc {
        if (d.containsKey("_id")) {
            if (d.keys.first() == "_id") return d
            val o = doc("_id" to d["_id"]); for ((k, v) in d) if (k != "_id") o[k] = v; return o
        }
        val o = doc("_id" to ObjectId.new()); o.putAll(d); return o
    }

    private fun writeError(index: Int, e: Throwable): Doc = when (e) {
        is DuplicateKey -> doc("index" to index, "code" to 11000, "errmsg" to e.message, "keyPattern" to e.keyPattern, "keyValue" to e.keyValue)
        is MongoError -> doc("index" to index, "code" to e.code, "errmsg" to e.message)
        else -> doc("index" to index, "code" to 1, "errmsg" to (e.message ?: e.toString()))
    }

    private fun insert(s: MongoSession, cmd: Doc, db: String): Doc {
        val coll = cmd["insert"] as String
        val docs = cmd["documents"] as List<Any?>
        val ordered = cmd["ordered"] != false
        val d = store.db(db, true)!!
        var n = 0
        val errors = ArrayList<Any?>()
        val created = d.locked {
            val created = d.ensure(coll)
            d.transaction {
                for ((i, raw) in docs.withIndex()) {
                    try {
                        d.insert(coll, withId(raw as Doc)); n++
                    } catch (e: Exception) {
                        if (e !is DuplicateKey && e !is MongoError) throw e
                        errors += writeError(i, e)
                        if (ordered) break
                    }
                }
            }
            created
        }
        if (created) srv.dataChanged()
        if (srv.config.logWrites) srv.log(LogEvent.Kind.WRITE, LogText.RAW, "insert $db.$coll ($n)", remote = s.remote)
        return ok("n" to n).also { if (errors.isNotEmpty()) it["writeErrors"] = errors }
    }

    private fun applyUpdate(old: Doc, u: Any?, q: Map<String, Any?>?, inserting: Boolean, d: MongoDatabase): Doc = when (u) {
        is Map<*, *> -> Updater.apply(old, u as Map<String, Any?>, q, inserting)
        is List<*> -> {
            val r = Pipeline { d.all(it) }.run(listOf(Values.copyDoc(old)), u).firstOrNull() ?: old
            if (old.containsKey("_id") && !Values.eq(r["_id"], old["_id"])) throw MongoError(66, "ImmutableField", "Performing an update on the path '_id' would modify the immutable field '_id'")
            r
        }
        else -> throw MongoError(9, "FailedToParse", "Update argument must be either an object or an array")
    }

    /** 回傳 (matched, modified, upsertedId?) */
    private fun updateOne(d: MongoDatabase, coll: String, q: Map<String, Any?>?, u: Any?, multi: Boolean, upsert: Boolean): Triple<Int, Int, Any?> {
        if (multi && u is Map<*, *> && Updater.isReplacement(u as Map<String, Any?>)) throw MongoError(9, "FailedToParse", "multi update is not supported for replacement-style update")
        val matched = d.find(coll, q).let { if (multi) it else it.take(1) }
        var modified = 0
        for (old in matched) {
            val nd = applyUpdate(old, u, q, false, d)
            if (Values.canon(nd) != Values.canon(old)) { d.replace(coll, nd); modified++ }
        }
        if (matched.isEmpty() && upsert) {
            val base = Matcher.equalityFields(q)
            val nd = if (u is Map<*, *> && Updater.isReplacement(u as Map<String, Any?>)) {
                val x = Doc(); base["_id"]?.let { x["_id"] = it }; for ((k, v) in u) x[k] = Values.deepCopy(v); x
            } else applyUpdate(base, u, q, true, d)
            val withId = withId(nd)
            d.insert(coll, withId)
            return Triple(0, 0, withId["_id"])
        }
        return Triple(matched.size, modified, null)
    }

    private fun update(cmd: Doc, db: String): Doc {
        val coll = cmd["update"] as String
        val ordered = cmd["ordered"] != false
        val d = store.db(db, true)!!
        var n = 0; var nModified = 0
        val upserted = ArrayList<Any?>()
        val errors = ArrayList<Any?>()
        d.locked {
            val created = d.ensure(coll)
            d.transaction {
                for ((i, raw) in (cmd["updates"] as List<Any?>).withIndex()) {
                    val spec = raw as Doc
                    try {
                        val (m, mod, upId) = updateOne(d, coll, spec["q"] as Map<String, Any?>?, spec["u"], spec["multi"] == true, spec["upsert"] == true)
                        n += m; nModified += mod
                        if (upId != null) { n++; upserted += doc("index" to i, "_id" to upId) }
                    } catch (e: Exception) {
                        if (e !is DuplicateKey && e !is MongoError) throw e
                        errors += writeError(i, e)
                        if (ordered) break
                    }
                }
            }
            if (created) srv.dataChanged()
        }
        return ok("n" to n, "nModified" to nModified).also {
            if (upserted.isNotEmpty()) it["upserted"] = upserted
            if (errors.isNotEmpty()) it["writeErrors"] = errors
        }
    }

    private fun delete(cmd: Doc, db: String): Doc {
        val coll = cmd["delete"] as String
        val d = store.db(db, false) ?: return ok("n" to 0)
        var n = 0
        d.locked {
            d.transaction {
                for (raw in cmd["deletes"] as List<Any?>) {
                    val spec = raw as Doc
                    val q = spec["q"] as Map<String, Any?>?
                    val limit = Values.toLong(spec["limit"] ?: 0)
                    if (q.isNullOrEmpty() && limit == 0L) { n += d.deleteAll(coll).toInt(); continue }
                    val docs = d.find(coll, q).let { if (limit == 1L) it.take(1) else it }
                    for (x in docs) { d.delete(coll, x["_id"]); n++ }
                }
            }
        }
        return ok("n" to n)
    }

    private fun findAndModify(cmd: Doc, db: String, name: String): Doc {
        val coll = cmd[name] as String
        val q = cmd["query"] as Map<String, Any?>?
        val sort = cmd["sort"] as Map<String, Any?>?
        val remove = cmd["remove"] == true
        val returnNew = cmd["new"] == true
        val upsert = cmd["upsert"] == true
        val fields = cmd["fields"] as Map<String, Any?>?
        val d = store.db(db, true)!!
        return d.locked {
            d.ensure(coll)
            d.transaction {
                var cands = d.find(coll, q)
                if (!sort.isNullOrEmpty()) cands = cands.sortedWith(Sorter.comparator(sort))
                val target = cands.firstOrNull()
                val last = Doc()
                var value: Doc? = null
                if (remove) {
                    if (target != null) { d.delete(coll, target["_id"]); value = target }
                    last["n"] = if (target != null) 1 else 0
                } else {
                    val u = cmd["update"] ?: throw MongoError(9, "FailedToParse", "Either an update or remove=true must be specified")
                    if (target != null) {
                        val nd = applyUpdate(target, u, q, false, d)
                        if (Values.canon(nd) != Values.canon(target)) d.replace(coll, nd)
                        value = if (returnNew) nd else target
                        last["n"] = 1; last["updatedExisting"] = true
                    } else if (upsert) {
                        val base = Matcher.equalityFields(q)
                        val nd = withId(if (u is Map<*, *> && Updater.isReplacement(u as Map<String, Any?>)) {
                            val x = Doc(); base["_id"]?.let { x["_id"] = it }; x.putAll(u as Map<String, Any?>); x
                        } else applyUpdate(base, u, q, true, d))
                        d.insert(coll, nd)
                        value = if (returnNew) nd else null
                        last["n"] = 1; last["updatedExisting"] = false; last["upserted"] = nd["_id"]
                    } else { last["n"] = 0; last["updatedExisting"] = false }
                }
                ok("lastErrorObject" to last, "value" to value?.let { Projector.apply(it, fields) })
            }
        }
    }
}
