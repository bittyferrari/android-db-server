package com.bittyferrari.dbserver.core.mongo

import com.bittyferrari.dbserver.core.mongo.Values.candidates
import com.bittyferrari.dbserver.core.mongo.Values.eq

/** find / update / delete 的查詢條件比對。 */
object Matcher {

    @Suppress("UNCHECKED_CAST")
    fun matches(doc: Map<String, Any?>, filter: Map<String, Any?>?): Boolean {
        if (filter == null) return true
        for ((k, cond) in filter) {
            val ok = when (k) {
                "\$and" -> (cond as? List<*> ?: throw MongoError.bad("\$and must be an array")).all { matches(doc, it as Map<String, Any?>) }
                "\$or" -> (cond as? List<*> ?: throw MongoError.bad("\$or must be an array")).any { matches(doc, it as Map<String, Any?>) }
                "\$nor" -> (cond as? List<*> ?: throw MongoError.bad("\$nor must be an array")).none { matches(doc, it as Map<String, Any?>) }
                "\$expr" -> Values.truthy(Expr.eval(cond, doc))
                "\$comment" -> true
                "\$where" -> throw MongoError(2, "BadValue", "\$where is not supported by DbServer")
                "\$text" -> throw MongoError(2, "BadValue", "\$text search is not supported by DbServer")
                else -> matchField(doc, k, cond)
            }
            if (!ok) return false
        }
        return true
    }

    private fun isOpDoc(v: Any?): Boolean = v is Map<*, *> && v.isNotEmpty() && (v.keys.first() as String).startsWith("$")

    @Suppress("UNCHECKED_CAST")
    fun matchField(doc: Map<String, Any?>, path: String, cond: Any?): Boolean {
        val cands = candidates(doc, path)
        if (isOpDoc(cond)) {
            val m = cond as Map<String, Any?>
            for ((op, arg) in m) if (!matchOp(cands, op, arg, m, doc, path)) return false
            return true
        }
        if (cond is BsonRegex) return regexMatch(cands, cond.toRegex())
        return eqMatch(cands, cond)
    }

    fun eqMatch(cands: List<Any?>, target: Any?): Boolean {
        for (c in cands) {
            if (c === Missing) { if (target == null) return true; continue }
            if (eq(c, target)) return true
            if (c is List<*> && target !is List<*>) for (e in c) if (eq(e, target)) return true
            if (c is List<*> && target is List<*>) for (e in c) if (e is List<*> && eq(e, target)) return true
        }
        return false
    }

    private fun regexMatch(cands: List<Any?>, re: Regex): Boolean {
        for (c in cands) {
            when (c) {
                is String -> if (re.containsMatchIn(c)) return true
                is BsonRegex -> if (c.pattern == re.pattern) return true
                is List<*> -> for (e in c) if (e is String && re.containsMatchIn(e)) return true
            }
        }
        return false
    }

    /** 每個候選值，加上陣列裡的每個元素 */
    private fun expanded(cands: List<Any?>): Sequence<Any?> = sequence {
        for (c in cands) {
            if (c === Missing) continue
            yield(c)
            if (c is List<*>) for (e in c) yield(e)
        }
    }

    private fun sameBracket(a: Any?, b: Any?): Boolean = Values.typeOrder(a) == Values.typeOrder(b)

    @Suppress("UNCHECKED_CAST")
    private fun matchOp(cands: List<Any?>, op: String, arg: Any?, all: Map<String, Any?>, doc: Map<String, Any?>, path: String): Boolean = when (op) {
        "\$eq" -> if (arg is BsonRegex) cands.any { it is BsonRegex && it == arg } else eqMatch(cands, arg)
        "\$ne" -> !eqMatch(cands, arg)
        "\$gt", "\$gte", "\$lt", "\$lte" -> {
            if (arg == null) {
                if (op == "\$gte" || op == "\$lte") eqMatch(cands, null) else false
            } else expanded(cands).any { c ->
                if (!sameBracket(c, arg)) return@any false
                val r = Values.compare(c, arg)
                when (op) { "\$gt" -> r > 0; "\$gte" -> r >= 0; "\$lt" -> r < 0; else -> r <= 0 }
            }
        }
        "\$in" -> (arg as? List<*> ?: throw MongoError.bad("\$in needs an array")).any { a ->
            if (a is BsonRegex) regexMatch(cands, a.toRegex()) else eqMatch(cands, a)
        }
        "\$nin" -> !(arg as? List<*> ?: throw MongoError.bad("\$nin needs an array")).any { a ->
            if (a is BsonRegex) regexMatch(cands, a.toRegex()) else eqMatch(cands, a)
        }
        "\$exists" -> cands.any { it !== Missing } == Values.truthy(arg)
        "\$type" -> {
            val wanted = if (arg is List<*>) arg else listOf(arg)
            expanded(cands).any { c -> wanted.any { w -> typeMatches(c, w) } } ||
                (wanted.any { it == "array" || it == 4 } && cands.any { it is List<*> })
        }
        "\$size" -> cands.any { it is List<*> && it.size.toLong() == Values.toLong(arg) }
        "\$all" -> {
            val l = arg as? List<*> ?: throw MongoError.bad("\$all needs an array")
            l.isNotEmpty() && l.all { a ->
                if (a is Map<*, *> && a.containsKey("\$elemMatch")) matchOp(cands, "\$elemMatch", a["\$elemMatch"], all, doc, path)
                else eqMatch(cands, a)
            }
        }
        "\$elemMatch" -> {
            val sub = arg as? Map<String, Any?> ?: throw MongoError.bad("\$elemMatch needs an object")
            val opStyle = sub.isNotEmpty() && sub.keys.all { it.startsWith("$") && it !in setOf("\$and", "\$or", "\$nor", "\$expr") }
            cands.any { c ->
                c is List<*> && c.any { e ->
                    if (opStyle) matchField(doc("v" to e), "v", sub)
                    else e is Map<*, *> && matches(e as Map<String, Any?>, sub)
                }
            }
        }
        "\$regex" -> {
            val opts = (all["\$options"] as? String) ?: ""
            val re = when (arg) {
                is BsonRegex -> BsonRegex(arg.pattern, arg.options + opts).toRegex()
                is String -> BsonRegex(arg, opts).toRegex()
                else -> throw MongoError.bad("\$regex has to be a string")
            }
            regexMatch(cands, re)
        }
        "\$options" -> true
        "\$not" -> when (arg) {
            is BsonRegex -> !regexMatch(cands, arg.toRegex())
            is Map<*, *> -> !matchField(doc, path, arg)
            else -> throw MongoError.bad("\$not needs a regex or a document")
        }
        "\$mod" -> {
            val l = arg as? List<*> ?: throw MongoError.bad("\$mod needs an array")
            val d = Values.toLong(l[0]); val r = Values.toLong(l[1])
            if (d == 0L) throw MongoError.bad("divisor cannot be 0")
            expanded(cands).any { Values.isNumber(it) && Values.toLong(it) % d == r }
        }
        "\$comment" -> true
        else -> throw MongoError(2, "BadValue", "unknown operator: $op")
    }

    private fun typeMatches(v: Any?, w: Any?): Boolean = when (w) {
        is String -> if (w == "number") Values.isNumber(v) else Values.typeName(v) == w
        is Number -> Values.typeNumber(v) == w.toInt()
        else -> false
    }

    /** 從查詢條件抓出等於條件，給 upsert 建新文件用 */
    @Suppress("UNCHECKED_CAST")
    fun equalityFields(filter: Map<String, Any?>?): Doc {
        val out = Doc()
        if (filter == null) return out
        for ((k, v) in filter) {
            when {
                k == "\$and" -> (v as? List<*>)?.forEach { sub -> for ((kk, vv) in equalityFields(sub as Map<String, Any?>)) Values.set(out, kk, vv) }
                k.startsWith("$") -> {}
                v is Map<*, *> && isOpDoc(v) -> if (v.containsKey("\$eq")) Values.set(out, k, Values.deepCopy(v["\$eq"]))
                    else if ((v["\$in"] as? List<*>)?.size == 1) Values.set(out, k, Values.deepCopy((v["\$in"] as List<*>)[0]))
                v is BsonRegex -> {}
                else -> Values.set(out, k, Values.deepCopy(v))
            }
        }
        return out
    }
}

/** 排序 */
object Sorter {
    @Suppress("UNCHECKED_CAST")
    fun comparator(spec: Map<String, Any?>): Comparator<Map<String, Any?>> = Comparator { a, b ->
        for ((k, dirRaw) in spec) {
            if (dirRaw is Map<*, *>) continue // { $meta: "textScore" }
            val dir = if (Values.toDouble(dirRaw) < 0) -1 else 1
            val va = sortKey(Values.get(a, k), dir)
            val vb = sortKey(Values.get(b, k), dir)
            val c = Values.compare(va, vb)
            if (c != 0) return@Comparator c * dir
        }
        0
    }

    /** 陣列欄位：升冪用最小元素、降冪用最大元素 */
    private fun sortKey(v: Any?, dir: Int): Any? {
        val x = if (v === Missing) null else v
        if (x is List<*>) {
            if (x.isEmpty()) return null // 空陣列排在 null 之後；近似處理
            return if (dir > 0) x.minWithOrNull { p, q -> Values.compare(p, q) } else x.maxWithOrNull { p, q -> Values.compare(p, q) }
        }
        return x
    }
}

/** find 的投影 */
object Projector {
    @Suppress("UNCHECKED_CAST")
    fun apply(doc: Doc, proj: Map<String, Any?>?): Doc {
        if (proj.isNullOrEmpty()) return doc
        var include: Boolean? = null
        var idSetting: Boolean? = null
        val computed = LinkedHashMap<String, Any?>()
        for ((k, v) in proj) {
            val isFlag = v is Boolean || Values.isNumber(v)
            if (k == "_id" && isFlag) { idSetting = Values.truthy(v); continue }
            if (v is Map<*, *> && (v.containsKey("\$slice") || v.containsKey("\$elemMatch"))) { computed[k] = v; continue }
            if (isFlag) {
                val inc = Values.truthy(v)
                if (include != null && include != inc) throw MongoError(31254, "Location31254", "Cannot do exclusion on field $k in inclusion projection")
                include = inc
            } else computed[k] = v
        }
        if (include == null && computed.isNotEmpty() && computed.values.any { !(it is Map<*, *> && (it.containsKey("\$slice") || it.containsKey("\$elemMatch"))) }) include = true
        val out: Doc
        if (include == true) {
            out = Doc()
            if (idSetting != false && doc.containsKey("_id")) out["_id"] = doc["_id"]
            for ((k, v) in proj) {
                if (k == "_id") continue
                if (v is Boolean || Values.isNumber(v)) { if (Values.truthy(v)) copyPath(doc, out, k) }
            }
        } else {
            out = Values.copyDoc(doc)
            for ((k, v) in proj) if ((v is Boolean || Values.isNumber(v)) && !Values.truthy(v) && k != "_id") Values.unset(out, k)
            if (idSetting == false) out.remove("_id")
        }
        for ((k, v) in computed) {
            val m = v as? Map<String, Any?>
            when {
                m != null && m.containsKey("\$slice") -> {
                    val arr = Values.get(doc, k) as? List<*> ?: continue
                    val s = m["\$slice"]
                    val sliced = if (s is List<*>) {
                        val skip = Values.toLong(s[0]).toInt(); val n = Values.toLong(s[1]).toInt()
                        val start = if (skip < 0) maxOf(0, arr.size + skip) else minOf(skip, arr.size)
                        arr.subList(start, minOf(arr.size, start + n))
                    } else {
                        val n = Values.toLong(s).toInt()
                        if (n >= 0) arr.take(n) else arr.takeLast(-n)
                    }
                    Values.set(out, k, sliced.toMutableList())
                }
                m != null && m.containsKey("\$elemMatch") -> {
                    val arr = Values.get(doc, k) as? List<*>
                    val hit = arr?.firstOrNull { e -> e is Map<*, *> && Matcher.matches(e as Map<String, Any?>, m["\$elemMatch"] as Map<String, Any?>) }
                    if (hit != null) out[k] = mutableListOf(hit) else out.remove(k)
                }
                else -> Values.set(out, k, Expr.eval(v, doc).let { if (it === Missing) null else it })
            }
        }
        return out
    }

    @Suppress("UNCHECKED_CAST")
    private fun copyPath(src: Map<String, Any?>, dst: MutableMap<String, Any?>, path: String) {
        val dot = path.indexOf('.')
        if (dot < 0) {
            if (src.containsKey(path)) dst[path] = Values.deepCopy(src[path])
            return
        }
        val head = path.substring(0, dot); val rest = path.substring(dot + 1)
        when (val v = src[head]) {
            is Map<*, *> -> {
                val sub = (dst[head] as? MutableMap<String, Any?>) ?: Doc().also { dst[head] = it }
                copyPath(v as Map<String, Any?>, sub, rest)
            }
            is List<*> -> {
                val existing = dst[head] as? MutableList<Any?>
                val out = existing ?: ArrayList<Any?>().also { l -> v.forEach { e -> if (e is Map<*, *>) l += Doc() } ; dst[head] = l }
                var j = 0
                for (e in v) if (e is Map<*, *>) { copyPath(e as Map<String, Any?>, out[j] as MutableMap<String, Any?>, rest); j++ }
            }
            else -> {}
        }
    }
}

/** 更新運算子 */
object Updater {
    fun isReplacement(u: Map<String, Any?>) = u.keys.none { it.startsWith("$") }

    /**
     * 套用更新，回傳新文件。
     * @param filter 用來處理位置運算子 "$"
     * @param inserting upsert 插入時為 true（$setOnInsert 才生效）
     */
    @Suppress("UNCHECKED_CAST")
    fun apply(old: Doc, update: Map<String, Any?>, filter: Map<String, Any?>?, inserting: Boolean): Doc {
        if (isReplacement(update)) {
            val d = Doc()
            if (old.containsKey("_id")) d["_id"] = old["_id"]
            for ((k, v) in update) {
                if (k == "_id" && old.containsKey("_id") && !Values.eq(v, old["_id"])) throw immutableId()
                d[k] = Values.deepCopy(v)
            }
            return d
        }
        val d = Values.copyDoc(old)
        for ((op, argRaw) in update) {
            val arg = argRaw as? Map<String, Any?> ?: throw MongoError(9, "FailedToParse", "Modifiers operate on fields but we found type ${Values.typeName(argRaw)} instead")
            for ((rawPath, v) in arg) {
                if (op == "\$setOnInsert" && !inserting) continue
                for (path in expandPositional(d, rawPath, filter, old)) applyOne(d, op, path, v)
            }
        }
        if (old.containsKey("_id") && !Values.eq(d["_id"], old["_id"])) throw immutableId()
        return d
    }

    private fun immutableId() = MongoError(66, "ImmutableField", "Performing an update on the path '_id' would modify the immutable field '_id'")

    /** "a.$.b" → 用查詢條件找出符合的元素索引；"a.$[].b" → 所有元素 */
    @Suppress("UNCHECKED_CAST")
    private fun expandPositional(d: Doc, path: String, filter: Map<String, Any?>?, old: Doc): List<String> {
        if (!path.contains("$")) return listOf(path)
        val parts = path.split('.')
        val i = parts.indexOfFirst { it.startsWith("$") }
        val prefix = parts.subList(0, i).joinToString(".")
        val rest = parts.subList(i + 1, parts.size)
        val arr = Values.get(d, prefix) as? List<*> ?: throw MongoError(2, "BadValue", "The positional operator did not find the match needed from the query.")
        val indices: List<Int> = when (parts[i]) {
            "$" -> {
                val idx = firstMatchingIndex(arr, prefix, filter ?: emptyMap())
                if (idx < 0) throw MongoError(2, "BadValue", "The positional operator did not find the match needed from the query.")
                listOf(idx)
            }
            "\$[]" -> arr.indices.toList()
            else -> throw MongoError(2, "BadValue", "arrayFilters (${parts[i]}) are not supported by DbServer")
        }
        return indices.flatMap { idx ->
            val p = (listOf(prefix, idx.toString()) + rest).filter { it.isNotEmpty() }.joinToString(".")
            expandPositional(d, p, filter, old)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun firstMatchingIndex(arr: List<*>, prefix: String, filter: Map<String, Any?>): Int {
        val conds = filter.filterKeys { it == prefix || it.startsWith("$prefix.") }
        if (conds.isEmpty()) return -1
        for ((i, e) in arr.withIndex()) {
            val ok = conds.all { (k, c) ->
                if (k == prefix) {
                    if (c is Map<*, *> && c.containsKey("\$elemMatch")) e is Map<*, *> && Matcher.matches(e as Map<String, Any?>, c["\$elemMatch"] as Map<String, Any?>)
                    else Matcher.matchField(doc("v" to e), "v", c)
                } else e is Map<*, *> && Matcher.matchField(e as Map<String, Any?>, k.removePrefix("$prefix."), c)
            }
            if (ok) return i
        }
        return -1
    }

    @Suppress("UNCHECKED_CAST")
    private fun applyOne(d: Doc, op: String, path: String, v: Any?) {
        when (op) {
            "\$set", "\$setOnInsert" -> Values.set(d, path, Values.deepCopy(v))
            "\$unset" -> Values.unset(d, path)
            "\$inc" -> {
                if (!Values.isNumber(v)) throw MongoError(14, "TypeMismatch", "Cannot increment with non-numeric argument")
                val cur = Values.get(d, path)
                if (cur !== Missing && cur != null && !Values.isNumber(cur)) throw MongoError(14, "TypeMismatch", "Cannot apply \$inc to a value of non-numeric type")
                Values.set(d, path, Values.add(if (cur === Missing || cur == null) 0 else cur, v))
            }
            "\$mul" -> {
                val cur = Values.get(d, path)
                Values.set(d, path, if (cur === Missing || cur == null) Values.mul(0, v) else Values.mul(cur, v))
            }
            "\$min", "\$max" -> {
                val cur = Values.get(d, path)
                val c = if (cur === Missing) null else Values.compare(v, cur)
                if (cur === Missing || (op == "\$min" && c!! < 0) || (op == "\$max" && c!! > 0)) Values.set(d, path, Values.deepCopy(v))
            }
            "\$rename" -> {
                val cur = Values.get(d, path)
                if (cur !== Missing) { Values.unset(d, path); Values.set(d, v as String, cur) }
            }
            "\$currentDate" -> {
                val isTs = v is Map<*, *> && v["\$type"] == "timestamp"
                Values.set(d, path, if (isTs) BsonTimestamp((System.currentTimeMillis() / 1000) shl 32) else BsonDate(System.currentTimeMillis()))
            }
            "\$push", "\$addToSet" -> {
                val cur = Values.get(d, path)
                val list: MutableList<Any?> = when (cur) {
                    Missing, null -> ArrayList<Any?>().also { Values.set(d, path, it) }
                    is MutableList<*> -> cur as MutableList<Any?>
                    else -> throw MongoError(2, "BadValue", "The field '$path' must be an array but is of type ${Values.typeName(cur)}")
                }
                val m = v as? Map<String, Any?>
                val items: List<Any?> = if (m != null && m.containsKey("\$each")) (m["\$each"] as List<Any?>) else listOf(v)
                if (op == "\$addToSet") {
                    for (it in items) if (list.none { e -> Values.eq(e, it) }) list += Values.deepCopy(it)
                } else {
                    val pos = (m?.get("\$position"))?.let { Values.toLong(it).toInt() }
                    if (pos != null) {
                        val p = if (pos < 0) maxOf(0, list.size + pos) else minOf(pos, list.size)
                        list.addAll(p, items.map { Values.deepCopy(it) })
                    } else list.addAll(items.map { Values.deepCopy(it) })
                    m?.get("\$sort")?.let { s ->
                        if (s is Map<*, *>) list.sortWith { a, b -> Sorter.comparator(s as Map<String, Any?>).compare(a as Map<String, Any?>, b as Map<String, Any?>) }
                        else { val dir = if (Values.toLong(s) < 0) -1 else 1; list.sortWith { a, b -> Values.compare(a, b) * dir } }
                    }
                    m?.get("\$slice")?.let { s ->
                        val n = Values.toLong(s).toInt()
                        val kept = if (n >= 0) list.take(n) else list.takeLast(-n)
                        list.clear(); list.addAll(kept)
                    }
                }
            }
            "\$pop" -> {
                val cur = Values.get(d, path) as? MutableList<Any?> ?: return
                if (cur.isEmpty()) return
                if (Values.toLong(v) < 0) cur.removeAt(0) else cur.removeAt(cur.size - 1)
            }
            "\$pull" -> {
                val cur = Values.get(d, path) as? MutableList<Any?> ?: return
                cur.removeAll { e ->
                    when {
                        v is Map<*, *> && v.isNotEmpty() && (v.keys.first() as String).startsWith("$") -> Matcher.matchField(doc("v" to e), "v", v)
                        v is Map<*, *> && e is Map<*, *> -> Matcher.matches(e as Map<String, Any?>, v as Map<String, Any?>)
                        v is BsonRegex -> e is String && v.toRegex().containsMatchIn(e)
                        else -> Values.eq(e, v)
                    }
                }
            }
            "\$pullAll" -> {
                val cur = Values.get(d, path) as? MutableList<Any?> ?: return
                val rm = v as List<*>
                cur.removeAll { e -> rm.any { Values.eq(it, e) } }
            }
            "\$bit" -> {
                val cur = Values.toLong(Values.get(d, path).takeIf { it !== Missing })
                val m = v as Map<String, Any?>
                var r = cur
                m["and"]?.let { r = r and Values.toLong(it) }
                m["or"]?.let { r = r or Values.toLong(it) }
                m["xor"]?.let { r = r xor Values.toLong(it) }
                Values.set(d, path, if (r in Int.MIN_VALUE..Int.MAX_VALUE) r.toInt() else r)
            }
            else -> throw MongoError(9, "FailedToParse", "Unknown modifier: $op")
        }
    }
}
