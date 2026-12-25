package com.bittyferrari.dbserver.core.mongo

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.pow

/** 聚合運算式（$project、$group、$addFields、$expr 用） */
object Expr {
    private val utc = TimeZone.getTimeZone("UTC")

    fun eval(e: Any?, root: Map<String, Any?>, vars: Map<String, Any?> = emptyMap()): Any? = ev(e, root, vars)

    @Suppress("UNCHECKED_CAST")
    private fun ev(e: Any?, root: Map<String, Any?>, vars: Map<String, Any?>): Any? {
        when (e) {
            is String -> {
                if (e.startsWith("$$")) {
                    val name = e.substring(2).substringBefore('.')
                    val rest = e.substring(2).substringAfter('.', "")
                    val base: Any? = when (name) {
                        "ROOT", "CURRENT" -> root
                        "NOW" -> BsonDate(System.currentTimeMillis())
                        "REMOVE" -> Missing
                        else -> if (vars.containsKey(name)) vars[name] else throw MongoError(17276, "Location17276", "Use of undefined variable: $name")
                    }
                    return if (rest.isEmpty()) base else Values.get(base, rest)
                }
                if (e.startsWith("$")) return Values.get(root, e.substring(1))
                return e
            }
            is Map<*, *> -> {
                val m = e as Map<String, Any?>
                if (m.size == 1 && m.keys.first().startsWith("$")) {
                    val (op, arg) = m.entries.first()
                    return op(op, arg, root, vars)
                }
                val out = Doc()
                for ((k, v) in m) {
                    val r = ev(v, root, vars)
                    if (r !== Missing) out[k] = r
                }
                return out
            }
            is List<*> -> return e.map { ev(it, root, vars).let { x -> if (x === Missing) null else x } }.toMutableList()
            else -> return e
        }
    }

    private fun args(arg: Any?, root: Map<String, Any?>, vars: Map<String, Any?>): List<Any?> =
        if (arg is List<*>) arg.map { ev(it, root, vars) } else listOf(ev(arg, root, vars))

    private fun n(v: Any?) = if (v === Missing) null else v

    private fun cal(v: Any?): Calendar? {
        val ms = (v as? BsonDate)?.millis ?: (v as? ObjectId)?.timestampSeconds?.times(1000) ?: return null
        return Calendar.getInstance(utc).apply { timeInMillis = ms }
    }

    @Suppress("UNCHECKED_CAST")
    private fun op(op: String, arg: Any?, root: Map<String, Any?>, vars: Map<String, Any?>): Any? {
        fun a() = args(arg, root, vars)
        return when (op) {
            "\$literal" -> arg
            // ── 算術 ──
            "\$add" -> {
                val xs = a().map { n(it) }
                if (xs.any { it == null }) return null
                val date = xs.firstOrNull { it is BsonDate } as BsonDate?
                if (date != null) BsonDate(date.millis + xs.filter { it !is BsonDate }.sumOf { Values.toLong(it) })
                else xs.fold(0 as Any?) { acc, x -> Values.add(acc, x) }
            }
            "\$subtract" -> {
                val (x, y) = a().map { n(it) }
                when {
                    x == null || y == null -> null
                    x is BsonDate && y is BsonDate -> x.millis - y.millis
                    x is BsonDate -> BsonDate(x.millis - Values.toLong(y))
                    else -> Values.add(x, Values.mul(y, -1))
                }
            }
            "\$multiply" -> a().map { n(it) }.let { xs -> if (xs.any { it == null }) null else xs.fold(1 as Any?) { acc, x -> Values.mul(acc, x) } }
            "\$divide" -> {
                val (x, y) = a().map { n(it) }
                if (x == null || y == null) null else {
                    val d = Values.toDouble(y)
                    if (d == 0.0) throw MongoError(2, "BadValue", "can't \$divide by zero")
                    Values.toDouble(x) / d
                }
            }
            "\$mod" -> {
                val (x, y) = a().map { n(it) }
                if (x == null || y == null) null
                else if (x is Double || y is Double) Values.toDouble(x) % Values.toDouble(y)
                else Values.toLong(x) % Values.toLong(y)
            }
            "\$abs" -> n(a()[0])?.let { if (it is Int) Math.abs(it) else if (it is Long) Math.abs(it) else Math.abs(Values.toDouble(it)) }
            "\$ceil" -> n(a()[0])?.let { Math.ceil(Values.toDouble(it)) }
            "\$floor" -> n(a()[0])?.let { Math.floor(Values.toDouble(it)) }
            "\$sqrt" -> n(a()[0])?.let { Math.sqrt(Values.toDouble(it)) }
            "\$pow" -> a().let { (x, y) -> if (n(x) == null || n(y) == null) null else Values.toDouble(x).pow(Values.toDouble(y)) }
            "\$exp" -> n(a()[0])?.let { Math.exp(Values.toDouble(it)) }
            "\$ln" -> n(a()[0])?.let { Math.log(Values.toDouble(it)) }
            "\$log10" -> n(a()[0])?.let { Math.log10(Values.toDouble(it)) }
            "\$round", "\$trunc" -> {
                val xs = a()
                val x = n(xs[0]) ?: return null
                val place = if (xs.size > 1) Values.toLong(xs[1]).toInt() else 0
                val f = 10.0.pow(place)
                val r = if (op == "\$round") Math.rint(Values.toDouble(x) * f) / f else (Values.toDouble(x) * f).toLong() / f
                if ((x is Int || x is Long) && place >= 0) x else if (place <= 0 && x !is Double) r.toLong() else r
            }
            // ── 比較 ──
            "\$eq", "\$ne", "\$gt", "\$gte", "\$lt", "\$lte", "\$cmp" -> {
                val (x, y) = a().map { n(it) }
                val c = Values.compare(x, y)
                when (op) { "\$eq" -> c == 0; "\$ne" -> c != 0; "\$gt" -> c > 0; "\$gte" -> c >= 0; "\$lt" -> c < 0; "\$lte" -> c <= 0; else -> Integer.signum(c) }
            }
            // ── 邏輯 ──
            "\$and" -> (arg as? List<*> ?: listOf(arg)).all { Values.truthy(ev(it, root, vars)) }
            "\$or" -> (arg as? List<*> ?: listOf(arg)).any { Values.truthy(ev(it, root, vars)) }
            "\$not" -> !Values.truthy(a()[0])
            "\$cond" -> {
                val (c, t, f) = if (arg is List<*>) Triple(arg[0], arg[1], arg[2])
                else (arg as Map<String, Any?>).let { Triple(it["if"], it["then"], it["else"]) }
                if (Values.truthy(ev(c, root, vars))) ev(t, root, vars) else ev(f, root, vars)
            }
            "\$ifNull" -> {
                val l = arg as List<*>
                for (x in l.dropLast(1)) { val v = n(ev(x, root, vars)); if (v != null) return v }
                ev(l.last(), root, vars)
            }
            "\$switch" -> {
                val m = arg as Map<String, Any?>
                for (b in m["branches"] as List<*>) {
                    val bm = b as Map<String, Any?>
                    if (Values.truthy(ev(bm["case"], root, vars))) return ev(bm["then"], root, vars)
                }
                if (m.containsKey("default")) ev(m["default"], root, vars) else throw MongoError(40066, "Location40066", "\$switch could not find a matching branch")
            }
            // ── 字串 ──
            "\$concat" -> a().map { n(it) }.let { xs -> if (xs.any { it == null }) null else xs.joinToString("") { it.toString() } }
            "\$toUpper" -> n(a()[0])?.toString()?.uppercase() ?: ""
            "\$toLower" -> n(a()[0])?.toString()?.lowercase() ?: ""
            "\$substr", "\$substrCP", "\$substrBytes" -> {
                val (s, st, len) = a()
                val str = n(s)?.toString() ?: return ""
                val start = Values.toLong(st).toInt().coerceIn(0, str.length)
                val l = Values.toLong(len).toInt()
                val end = if (l < 0) str.length else minOf(str.length, start + l)
                str.substring(start, end)
            }
            "\$strLenCP", "\$strLenBytes" -> (n(a()[0]) as? String)?.let { if (op == "\$strLenCP") it.codePointCount(0, it.length) else it.toByteArray().size }
            "\$split" -> { val (s, d) = a(); (n(s) as? String)?.split(d.toString())?.toMutableList() }
            "\$trim", "\$ltrim", "\$rtrim" -> {
                val m = arg as Map<String, Any?>
                val s = n(ev(m["input"], root, vars))?.toString() ?: return null
                val chars = (ev(m["chars"], root, vars) as? String)
                val pred: (Char) -> Boolean = if (chars != null) { c -> c in chars } else { c -> c.isWhitespace() }
                when (op) { "\$ltrim" -> s.trimStart(pred); "\$rtrim" -> s.trimEnd(pred); else -> s.trim(pred) }
            }
            "\$indexOfBytes", "\$indexOfCP" -> { val xs = a(); (n(xs[0]) as? String)?.indexOf(xs[1].toString()) }
            "\$strcasecmp" -> { val (x, y) = a(); Integer.signum(x.toString().lowercase().compareTo(y.toString().lowercase())) }
            "\$regexMatch" -> {
                val m = arg as Map<String, Any?>
                val input = n(ev(m["input"], root, vars)) as? String ?: return false
                val re = when (val r = ev(m["regex"], root, vars)) { is BsonRegex -> BsonRegex(r.pattern, r.options + (m["options"] ?: "")); else -> BsonRegex(r.toString(), (m["options"] ?: "").toString()) }
                re.toRegex().containsMatchIn(input)
            }
            // ── 陣列 ──
            "\$size" -> (n(a()[0]) as? List<*>)?.size ?: throw MongoError(17124, "Location17124", "The argument to \$size must be an array")
            "\$arrayElemAt" -> {
                val (l, i) = a()
                val list = n(l) as? List<*> ?: return null
                var idx = Values.toLong(i).toInt()
                if (idx < 0) idx += list.size
                if (idx in list.indices) list[idx] else Missing
            }
            "\$first" -> (n(a()[0]) as? List<*>)?.firstOrNull() ?: Missing
            "\$last" -> (n(a()[0]) as? List<*>)?.lastOrNull() ?: Missing
            "\$slice" -> {
                val xs = a()
                val list = n(xs[0]) as? List<*> ?: return null
                if (xs.size == 2) {
                    val k = Values.toLong(xs[1]).toInt()
                    (if (k >= 0) list.take(k) else list.takeLast(-k)).toMutableList()
                } else {
                    var p = Values.toLong(xs[1]).toInt(); if (p < 0) p = maxOf(0, list.size + p)
                    list.drop(p).take(Values.toLong(xs[2]).toInt()).toMutableList()
                }
            }
            "\$concatArrays" -> a().map { n(it) }.let { xs -> if (xs.any { it == null }) null else xs.flatMap { it as List<*> }.toMutableList() }
            "\$isArray" -> a()[0] is List<*>
            "\$in" -> { val (x, l) = a(); (l as? List<*>)?.any { Values.eq(it, x) } ?: throw MongoError(40081, "Location40081", "\$in requires an array") }
            "\$indexOfArray" -> { val xs = a(); (n(xs[0]) as? List<*>)?.indexOfFirst { Values.eq(it, xs[1]) } }
            "\$reverseArray" -> (n(a()[0]) as? List<*>)?.reversed()?.toMutableList()
            "\$range" -> { val xs = a(); val st = Values.toLong(xs[0]); val en = Values.toLong(xs[1]); val step = if (xs.size > 2) Values.toLong(xs[2]) else 1L
                (if (step > 0) (st until en step step) else (st downTo en + 1 step -step)).map { it.toInt() }.toMutableList() }
            "\$map" -> {
                val m = arg as Map<String, Any?>
                val input = n(ev(m["input"], root, vars)) as? List<*> ?: return null
                val name = (m["as"] as? String) ?: "this"
                input.map { x -> ev(m["in"], root, vars + (name to x)) }.toMutableList()
            }
            "\$filter" -> {
                val m = arg as Map<String, Any?>
                val input = n(ev(m["input"], root, vars)) as? List<*> ?: return null
                val name = (m["as"] as? String) ?: "this"
                input.filter { x -> Values.truthy(ev(m["cond"], root, vars + (name to x))) }.toMutableList()
            }
            "\$reduce" -> {
                val m = arg as Map<String, Any?>
                val input = n(ev(m["input"], root, vars)) as? List<*> ?: return null
                var acc = ev(m["initialValue"], root, vars)
                for (x in input) acc = ev(m["in"], root, vars + mapOf("this" to x, "value" to acc))
                acc
            }
            "\$let" -> {
                val m = arg as Map<String, Any?>
                val nv = HashMap(vars)
                for ((k, v) in m["vars"] as Map<String, Any?>) nv[k] = ev(v, root, vars)
                ev(m["in"], root, nv)
            }
            "\$sum", "\$avg", "\$min", "\$max" -> {
                val xs = a().let { if (it.size == 1 && it[0] is List<*>) it[0] as List<*> else it }
                Acc.reduce(op, xs)
            }
            "\$mergeObjects" -> { val out = Doc(); for (x in a()) if (x is Map<*, *>) out.putAll(x as Map<String, Any?>); out }
            "\$objectToArray" -> (n(a()[0]) as? Map<String, Any?>)?.map { doc("k" to it.key, "v" to it.value) }?.toMutableList()
            "\$arrayToObject" -> {
                val l = n(a()[0]) as? List<*> ?: return null
                val out = Doc()
                for (x in l) when (x) {
                    is Map<*, *> -> out[x["k"].toString()] = x["v"]
                    is List<*> -> out[x[0].toString()] = x[1]
                }
                out
            }
            "\$getField" -> {
                val m = arg as? Map<String, Any?>
                if (m == null) Values.get(root, arg.toString()) else {
                    val input = if (m.containsKey("input")) ev(m["input"], root, vars) else root
                    (input as? Map<String, Any?>)?.get(ev(m["field"], root, vars).toString()) ?: Missing
                }
            }
            "\$bsonSize" -> when (val v = n(a()[0])) {
                null -> null
                is Map<*, *> -> Bson.encode(v as Doc).size
                else -> throw MongoError(31393, "Location31393", "\$bsonSize requires a document input, found: ${Values.typeName(v)}")
            }
            // ── 型別轉換 ──
            "\$type" -> Values.typeName(a()[0])
            "\$toString" -> when (val v = n(a()[0])) { null -> null; is ObjectId -> v.hex; is BsonDate -> isoDate(v.millis); is Double -> if (v == Math.rint(v) && Math.abs(v) < 1e15) v.toLong().toString() else v.toString(); else -> v.toString() }
            "\$toInt" -> n(a()[0])?.let { if (it is String) it.trim().toInt() else Values.toLong(it).toInt() }
            "\$toLong" -> n(a()[0])?.let { if (it is String) it.trim().toLong() else Values.toLong(it) }
            "\$toDouble", "\$toDecimal" -> n(a()[0])?.let { if (it is String) it.trim().toDouble() else if (it is BsonDate) it.millis.toDouble() else Values.toDouble(it) }
            "\$toBool" -> n(a()[0])?.let { Values.truthy(it) }
            "\$toObjectId" -> n(a()[0])?.let { if (it is ObjectId) it else ObjectId.parse(it.toString()) }
            "\$toDate" -> n(a()[0])?.let { v ->
                when (v) {
                    is BsonDate -> v
                    is ObjectId -> BsonDate(v.timestampSeconds * 1000)
                    is String -> BsonDate(parseIso(v))
                    else -> BsonDate(Values.toLong(v))
                }
            }
            // ── 日期（UTC） ──
            "\$year" -> cal(dateArg(arg, root, vars))?.get(Calendar.YEAR)
            "\$month" -> cal(dateArg(arg, root, vars))?.get(Calendar.MONTH)?.plus(1)
            "\$dayOfMonth" -> cal(dateArg(arg, root, vars))?.get(Calendar.DAY_OF_MONTH)
            "\$hour" -> cal(dateArg(arg, root, vars))?.get(Calendar.HOUR_OF_DAY)
            "\$minute" -> cal(dateArg(arg, root, vars))?.get(Calendar.MINUTE)
            "\$second" -> cal(dateArg(arg, root, vars))?.get(Calendar.SECOND)
            "\$millisecond" -> cal(dateArg(arg, root, vars))?.get(Calendar.MILLISECOND)
            "\$dayOfWeek" -> cal(dateArg(arg, root, vars))?.get(Calendar.DAY_OF_WEEK)
            "\$dayOfYear" -> cal(dateArg(arg, root, vars))?.get(Calendar.DAY_OF_YEAR)
            "\$dateToString" -> {
                val m = arg as Map<String, Any?>
                val d = n(ev(m["date"], root, vars)) as? BsonDate ?: return null
                val fmt = (m["format"] as? String) ?: "%Y-%m-%dT%H:%M:%S.%LZ"
                formatDate(d.millis, fmt)
            }
            else -> throw MongoError(168, "InvalidPipelineOperator", "Unrecognized expression '$op' (not supported by DbServer)")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun dateArg(arg: Any?, root: Map<String, Any?>, vars: Map<String, Any?>): Any? {
        val x = if (arg is Map<*, *> && arg.containsKey("date")) (arg as Map<String, Any?>)["date"] else if (arg is List<*>) arg[0] else arg
        return n(ev(x, root, vars))
    }

    fun isoDate(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = utc }.format(Date(ms))

    private fun parseIso(s: String): Long {
        for (p in listOf("yyyy-MM-dd'T'HH:mm:ss.SSSX", "yyyy-MM-dd'T'HH:mm:ssX", "yyyy-MM-dd'T'HH:mm:ss.SSS", "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd")) {
            runCatching { return SimpleDateFormat(p, Locale.US).apply { timeZone = utc }.parse(s)!!.time }
        }
        throw MongoError(241, "ConversionFailure", "Error parsing date string '$s'")
    }

    private fun formatDate(ms: Long, fmt: String): String {
        val c = Calendar.getInstance(utc).apply { timeInMillis = ms }
        val sb = StringBuilder()
        var i = 0
        while (i < fmt.length) {
            if (fmt[i] == '%' && i + 1 < fmt.length) {
                sb.append(when (fmt[i + 1]) {
                    'Y' -> "%04d".format(c.get(Calendar.YEAR)); 'm' -> "%02d".format(c.get(Calendar.MONTH) + 1)
                    'd' -> "%02d".format(c.get(Calendar.DAY_OF_MONTH)); 'H' -> "%02d".format(c.get(Calendar.HOUR_OF_DAY))
                    'M' -> "%02d".format(c.get(Calendar.MINUTE)); 'S' -> "%02d".format(c.get(Calendar.SECOND))
                    'L' -> "%03d".format(c.get(Calendar.MILLISECOND)); 'j' -> "%03d".format(c.get(Calendar.DAY_OF_YEAR))
                    'u' -> ((c.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1).toString(); 'w' -> c.get(Calendar.DAY_OF_WEEK).toString()
                    'Z' -> "+0000"; 'z' -> "+0000"; '%' -> "%"; else -> fmt.substring(i, i + 2)
                })
                i += 2
            } else { sb.append(fmt[i]); i++ }
        }
        return sb.toString()
    }
}

/** $group 的累加器 */
object Acc {
    fun reduce(op: String, xs: List<Any?>): Any? {
        val nums = xs.filter { Values.isNumber(it) }
        return when (op) {
            "\$sum" -> nums.fold(0 as Any?) { a, b -> Values.add(a, b) }
            "\$avg" -> if (nums.isEmpty()) null else nums.sumOf { Values.toDouble(it) } / nums.size
            "\$min" -> xs.filter { it != null && it !== Missing }.minWithOrNull { a, b -> Values.compare(a, b) }
            "\$max" -> xs.filter { it != null && it !== Missing }.maxWithOrNull { a, b -> Values.compare(a, b) }
            else -> null
        }
    }
}

/** 聚合管線 */
class Pipeline(private val lookup: (String) -> List<Doc>) {

    @Suppress("UNCHECKED_CAST")
    fun run(input: List<Doc>, stages: List<Any?>): List<Doc> {
        var docs = input
        for (s in stages) {
            val st = s as? Map<String, Any?> ?: throw MongoError(40323, "Location40323", "A pipeline stage specification object must contain exactly one field.")
            val (name, arg) = st.entries.first()
            docs = when (name) {
                "\$match" -> docs.filter { Matcher.matches(it, arg as Map<String, Any?>) }
                "\$project" -> docs.map { project(it, arg as Map<String, Any?>) }
                "\$addFields", "\$set" -> docs.map { d ->
                    val out = Values.copyDoc(d)
                    for ((k, v) in arg as Map<String, Any?>) {
                        val r = Expr.eval(v, d)
                        if (r === Missing) Values.unset(out, k) else Values.set(out, k, r)
                    }
                    out
                }
                "\$unset" -> {
                    val fields = if (arg is List<*>) arg.map { it.toString() } else listOf(arg.toString())
                    docs.map { d -> Values.copyDoc(d).also { o -> fields.forEach { Values.unset(o, it) } } }
                }
                "\$sort" -> docs.sortedWith(Sorter.comparator(arg as Map<String, Any?>))
                "\$skip" -> docs.drop(Values.toLong(arg).toInt())
                "\$limit" -> docs.take(Values.toLong(arg).toInt())
                "\$count" -> listOf(doc(arg.toString() to docs.size)).filter { docs.isNotEmpty() }
                "\$group" -> group(docs, arg as Map<String, Any?>)
                "\$unwind" -> unwind(docs, arg)
                "\$lookup" -> docs.map { lookupStage(it, arg as Map<String, Any?>) }
                "\$replaceRoot", "\$replaceWith" -> docs.map { d ->
                    val e = if (name == "\$replaceRoot") (arg as Map<String, Any?>)["newRoot"] else arg
                    Expr.eval(e, d) as? Doc ?: throw MongoError(40228, "Location40228", "'newRoot' expression must evaluate to an object")
                }
                "\$sortByCount" -> group(docs, doc("_id" to arg, "count" to doc("\$sum" to 1))).sortedByDescending { Values.toLong(it["count"]) }
                "\$sample" -> docs.shuffled().take(Values.toLong((arg as Map<String, Any?>)["size"]).toInt())
                "\$facet" -> listOf(Doc().also { out -> for ((k, sub) in arg as Map<String, Any?>) out[k] = run(docs, sub as List<Any?>).toMutableList() })
                "\$bucket" -> bucket(docs, arg as Map<String, Any?>)
                "\$collStats", "\$indexStats", "\$currentOp", "\$listSessions", "\$planCacheStats" -> emptyList()
                else -> throw MongoError(40324, "Location40324", "Unrecognized pipeline stage name: '$name' (not supported by DbServer)")
            }
        }
        return docs
    }

    @Suppress("UNCHECKED_CAST")
    private fun project(d: Doc, spec: Map<String, Any?>): Doc {
        // 純粹 0/1 的投影交給 Projector；有運算式就自己算
        val hasExpr = spec.any { (k, v) -> !(v is Boolean || Values.isNumber(v)) }
        if (!hasExpr) return Projector.apply(d, spec)
        val out = Doc()
        val idFlag = spec["_id"]
        if (idFlag == null || ((idFlag is Boolean || Values.isNumber(idFlag)) && Values.truthy(idFlag))) d["_id"]?.let { out["_id"] = it }
        for ((k, v) in spec) {
            if (k == "_id" && (v is Boolean || Values.isNumber(v))) continue
            if (v is Boolean || Values.isNumber(v)) {
                if (Values.truthy(v)) { val x = Values.get(d, k); if (x !== Missing) Values.set(out, k, x) }
            } else {
                val r = Expr.eval(v, d)
                if (r !== Missing) Values.set(out, k, r)
            }
        }
        return out
    }

    @Suppress("UNCHECKED_CAST")
    private fun group(docs: List<Doc>, spec: Map<String, Any?>): List<Doc> {
        val idExpr = spec["_id"]
        val groups = LinkedHashMap<String, Pair<Any?, MutableList<Doc>>>()
        for (d in docs) {
            val key = Expr.eval(idExpr, d).let { if (it === Missing) null else it }
            groups.getOrPut(Values.canon(key)) { key to ArrayList() }.second += d
        }
        if (docs.isEmpty() && idExpr == null) return emptyList()
        return groups.values.map { (key, members) ->
            val out = doc("_id" to key)
            for ((field, accRaw) in spec) {
                if (field == "_id") continue
                val acc = accRaw as Map<String, Any?>
                val (op, e) = acc.entries.first()
                val vals by lazy { members.map { Expr.eval(e, it) } }
                out[field] = when (op) {
                    "\$sum" -> Acc.reduce("\$sum", vals)
                    "\$avg" -> Acc.reduce("\$avg", vals)
                    "\$min" -> Acc.reduce("\$min", vals)
                    "\$max" -> Acc.reduce("\$max", vals)
                    "\$first" -> vals.firstOrNull().let { if (it === Missing) null else it }
                    "\$last" -> vals.lastOrNull().let { if (it === Missing) null else it }
                    "\$push" -> vals.filter { it !== Missing }.toMutableList()
                    "\$addToSet" -> { val seen = LinkedHashMap<String, Any?>(); vals.filter { it !== Missing }.forEach { seen.putIfAbsent(Values.canon(it), it) }; seen.values.toMutableList() }
                    "\$count" -> members.size
                    "\$mergeObjects" -> Doc().also { o -> vals.forEach { if (it is Map<*, *>) o.putAll(it as Map<String, Any?>) } }
                    else -> throw MongoError(15952, "Location15952", "unknown group operator '$op'")
                }
            }
            out
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun unwind(docs: List<Doc>, arg: Any?): List<Doc> {
        val m = arg as? Map<String, Any?>
        val path = ((m?.get("path") ?: arg) as String).removePrefix("$")
        val keepEmpty = m?.get("preserveNullAndEmptyArrays") == true
        val indexField = m?.get("includeArrayIndex") as? String
        val out = ArrayList<Doc>()
        for (d in docs) {
            val v = Values.get(d, path)
            if (v is List<*> && v.isNotEmpty()) {
                for ((i, e) in v.withIndex()) {
                    val c = Values.copyDoc(d)
                    Values.set(c, path, Values.deepCopy(e))
                    if (indexField != null) c[indexField] = i.toLong()
                    out += c
                }
            } else if (v != null && v !== Missing && v !is List<*>) {
                val c = Values.copyDoc(d)
                if (indexField != null) c[indexField] = null
                out += c
            } else if (keepEmpty) {
                val c = Values.copyDoc(d)
                if (v is List<*>) Values.unset(c, path)
                if (indexField != null) c[indexField] = null
                out += c
            }
        }
        return out
    }

    @Suppress("UNCHECKED_CAST")
    private fun lookupStage(d: Doc, spec: Map<String, Any?>): Doc {
        val from = spec["from"] as String
        val asField = spec["as"] as String
        val foreign = lookup(from)
        val out = Values.copyDoc(d)
        val matched: List<Doc> = if (spec.containsKey("localField")) {
            val local = Values.get(d, spec["localField"] as String).let { if (it === Missing) null else it }
            val locals = if (local is List<*>) local else listOf(local)
            val ff = spec["foreignField"] as String
            foreign.filter { f -> locals.any { l -> Matcher.eqMatch(Values.candidates(f, ff), l) } }
        } else foreign
        val pipe = spec["pipeline"] as? List<Any?>
        val result = if (pipe != null) {
            val letVars = (spec["let"] as? Map<String, Any?>)?.mapValues { Expr.eval(it.value, d) } ?: emptyMap()
            // 把 $$var 換成實際值後再跑子管線
            run(matched, substituteVars(pipe, letVars) as List<Any?>)
        } else matched
        out[asField] = result.map { Values.copyDoc(it) }.toMutableList()
        return out
    }

    @Suppress("UNCHECKED_CAST")
    private fun substituteVars(v: Any?, vars: Map<String, Any?>): Any? = when (v) {
        is String -> if (v.startsWith("$$") && vars.containsKey(v.substring(2).substringBefore('.'))) {
            val name = v.substring(2).substringBefore('.'); val rest = v.substring(2).substringAfter('.', "")
            doc("\$literal" to (if (rest.isEmpty()) vars[name] else Values.get(vars[name], rest)))
        } else v
        is Map<*, *> -> Doc().also { o -> for ((k, x) in v as Map<String, Any?>) o[k] = substituteVars(x, vars) }
        is List<*> -> v.map { substituteVars(it, vars) }
        else -> v
    }

    @Suppress("UNCHECKED_CAST")
    private fun bucket(docs: List<Doc>, spec: Map<String, Any?>): List<Doc> {
        val bounds = spec["boundaries"] as List<Any?>
        val def = spec["default"]
        val output = (spec["output"] as? Map<String, Any?>) ?: doc("count" to doc("\$sum" to 1))
        val byBucket = LinkedHashMap<String, Pair<Any?, MutableList<Doc>>>()
        for (d in docs) {
            val v = Expr.eval(spec["groupBy"], d)
            var key: Any? = def
            for (i in 0 until bounds.size - 1) if (Values.compare(v, bounds[i]) >= 0 && Values.compare(v, bounds[i + 1]) < 0) { key = bounds[i]; break }
            if (key == null && !spec.containsKey("default")) throw MongoError(40066, "Location40066", "\$bucket could not find a matching branch for an input, and no default was specified.")
            byBucket.getOrPut(Values.canon(key)) { key to ArrayList() }.second += d
        }
        val groupSpec = Doc().also { it["_id"] = null; it.putAll(output) }
        return byBucket.values.sortedWith { a, b -> Values.compare(a.first, b.first) }.map { (k, members) ->
            group(members, groupSpec).first().also { it["_id"] = k }
        }
    }
}
