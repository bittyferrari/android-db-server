package com.bittyferrari.dbserver.core.mongo

import java.math.BigDecimal

/** 代表「欄位不存在」（和 null 不同） */
object Missing

class MongoError(val code: Int, val codeName: String, msg: String) : Exception(msg) {
    companion object {
        fun bad(msg: String) = MongoError(2, "BadValue", msg)
        fun failed(msg: String) = MongoError(9, "FailedToParse", msg)
        fun unsupported(msg: String) = MongoError(115, "CommandNotSupported", msg)
    }
}

/** 比較、相等、路徑存取等工具，照 MongoDB 的規則。 */
object Values {

    fun isNumber(v: Any?) = v is Int || v is Long || v is Double || v is Decimal128

    /** BSON 型別排序順序 */
    fun typeOrder(v: Any?): Int = when (v) {
        MinKey -> 1
        null, Missing, BsonUndefined -> 2
        is Int, is Long, is Double, is Decimal128 -> 3
        is String -> 4
        is Map<*, *> -> 5
        is List<*> -> 6
        is BsonBinary -> 7
        is ObjectId -> 8
        is Boolean -> 9
        is BsonDate -> 10
        is BsonTimestamp -> 11
        is BsonRegex -> 12
        is BsonJs -> 13
        MaxKey -> 100
        else -> 50
    }

    fun toDouble(v: Any?): Double = when (v) {
        is Int -> v.toDouble()
        is Long -> v.toDouble()
        is Double -> v
        is Decimal128 -> v.toBigDecimal()?.toDouble() ?: Double.NaN
        is Boolean -> if (v) 1.0 else 0.0
        else -> Double.NaN
    }

    fun toLong(v: Any?): Long = when (v) {
        is Int -> v.toLong()
        is Long -> v
        is Double -> v.toLong()
        is Decimal128 -> v.toBigDecimal()?.toLong() ?: 0L
        is Boolean -> if (v) 1L else 0L
        is BsonDate -> v.millis
        else -> 0L
    }

    private fun toBig(v: Any?): BigDecimal? = when (v) {
        is Int -> BigDecimal(v)
        is Long -> BigDecimal(v)
        is Double -> if (v.isFinite()) BigDecimal(v) else null
        is Decimal128 -> v.toBigDecimal()
        else -> null
    }

    fun compareNumbers(a: Any?, b: Any?): Int {
        if ((a is Int || a is Long) && (b is Int || b is Long)) return toLong(a).compareTo(toLong(b))
        if (a is Decimal128 || b is Decimal128) {
            val x = toBig(a); val y = toBig(b)
            if (x != null && y != null) return x.compareTo(y)
        }
        val x = toDouble(a); val y = toDouble(b)
        if (x.isNaN() || y.isNaN()) return if (x.isNaN() && y.isNaN()) 0 else if (x.isNaN()) -1 else 1
        // 精確比較 Long 和 Double
        if ((a is Long && b is Double) || (a is Double && b is Long)) {
            val bx = toBig(a); val by = toBig(b)
            if (bx != null && by != null) return bx.compareTo(by)
        }
        return x.compareTo(y)
    }

    @Suppress("UNCHECKED_CAST")
    fun compare(a: Any?, b: Any?): Int {
        val ta = typeOrder(a); val tb = typeOrder(b)
        if (ta != tb) return ta.compareTo(tb)
        return when (ta) {
            3 -> compareNumbers(a, b)
            4 -> (a as String).compareTo(b as String)
            5 -> {
                val ea = (a as Map<String, Any?>).entries.toList(); val eb = (b as Map<String, Any?>).entries.toList()
                for (i in 0 until minOf(ea.size, eb.size)) {
                    val t = typeOrder(ea[i].value).compareTo(typeOrder(eb[i].value)); if (t != 0) return t
                    val k = ea[i].key.compareTo(eb[i].key); if (k != 0) return k
                    val c = compare(ea[i].value, eb[i].value); if (c != 0) return c
                }
                ea.size.compareTo(eb.size)
            }
            6 -> {
                val la = a as List<Any?>; val lb = b as List<Any?>
                for (i in 0 until minOf(la.size, lb.size)) { val c = compare(la[i], lb[i]); if (c != 0) return c }
                la.size.compareTo(lb.size)
            }
            7 -> {
                val x = a as BsonBinary; val y = b as BsonBinary
                if (x.data.size != y.data.size) return x.data.size.compareTo(y.data.size)
                if (x.subtype != y.subtype) return x.subtype.compareTo(y.subtype)
                for (i in x.data.indices) { val c = (x.data[i].toInt() and 0xff).compareTo(y.data[i].toInt() and 0xff); if (c != 0) return c }
                0
            }
            8 -> (a as ObjectId).compareTo(b as ObjectId)
            9 -> (a as Boolean).compareTo(b as Boolean)
            10 -> (a as BsonDate).millis.compareTo((b as BsonDate).millis)
            11 -> java.lang.Long.compareUnsigned((a as BsonTimestamp).value, (b as BsonTimestamp).value)
            12 -> (a as BsonRegex).pattern.compareTo((b as BsonRegex).pattern).let { if (it != 0) it else a.options.compareTo((b as BsonRegex).options) }
            13 -> (a as BsonJs).code.compareTo((b as BsonJs).code)
            else -> 0
        }
    }

    fun eq(a: Any?, b: Any?): Boolean {
        val na = if (a === Missing || a === BsonUndefined) null else a
        val nb = if (b === Missing || b === BsonUndefined) null else b
        return typeOrder(na) == typeOrder(nb) && compare(na, nb) == 0
    }

    /** 和「相等」一致的字串鍵（用在 _id 主鍵與唯一索引） */
    @Suppress("UNCHECKED_CAST")
    fun canon(v: Any?): String = when (v) {
        null, Missing, BsonUndefined -> "z"
        is Int, is Long -> "n" + toLong(v)
        is Double -> if (v.isFinite() && v == Math.rint(v) && Math.abs(v) < 9.0E18) "n" + v.toLong() else "n" + v.toString()
        is Decimal128 -> v.toBigDecimal()?.stripTrailingZeros()?.let { bd ->
            if (bd.scale() <= 0 && bd.abs() < BigDecimal("9E18")) "n" + bd.toLong() else "n" + bd.toDouble().toString()
        } ?: "nNaN"
        is String -> "s" + v
        is ObjectId -> "o" + v.hex
        is Boolean -> if (v) "b1" else "b0"
        is BsonDate -> "d" + v.millis
        is Map<*, *> -> "{" + (v as Map<String, Any?>).entries.joinToString(",") { escapeKey(it.key) + ":" + canon(it.value) } + "}"
        is List<*> -> "[" + v.joinToString(",") { canon(it) } + "]"
        is BsonBinary -> "x" + v.subtype + ":" + com.bittyferrari.dbserver.core.hex(v.data)
        is BsonTimestamp -> "t" + v.value
        is BsonRegex -> "r/" + v.pattern + "/" + v.options
        MinKey -> "-"
        MaxKey -> "+"
        else -> "?" + v.toString()
    }

    private fun escapeKey(k: String) = k.replace("\\", "\\\\").replace(":", "\\:").replace(",", "\\,")

    fun truthy(v: Any?): Boolean = when (v) {
        null, Missing, BsonUndefined -> false
        is Boolean -> v
        is Int -> v != 0
        is Long -> v != 0L
        is Double -> v != 0.0
        is Decimal128 -> v.toBigDecimal()?.signum() != 0
        else -> true
    }

    // ───────────────────────── 路徑 ─────────────────────────

    /** 給查詢用：路徑經過陣列時展開，找不到的位置放 Missing。 */
    @Suppress("UNCHECKED_CAST")
    fun candidates(root: Any?, path: String): List<Any?> {
        val parts = path.split('.')
        val out = ArrayList<Any?>()
        fun walk(v: Any?, i: Int) {
            if (i == parts.size) { out += v; return }
            val p = parts[i]
            when (v) {
                is Map<*, *> -> {
                    val m = v as Map<String, Any?>
                    if (m.containsKey(p)) walk(m[p], i + 1) else out += Missing
                }
                is List<*> -> {
                    val idx = p.toIntOrNull()
                    var any = false
                    if (idx != null && idx >= 0 && idx < v.size) { walk(v[idx], i + 1); any = true }
                    for (e in v) if (e is Map<*, *>) { walk(e, i); any = true }
                    if (!any) out += Missing
                }
                else -> out += Missing
            }
        }
        walk(root, 0)
        return out
    }

    /** 給投影、排序、運算式用：取得欄位值（中途遇到陣列就對每個元素取值，回傳陣列）。 */
    @Suppress("UNCHECKED_CAST")
    fun get(root: Any?, path: String): Any? {
        var cur: Any? = root
        val parts = path.split('.')
        for ((i, p) in parts.withIndex()) {
            cur = when (cur) {
                is Map<*, *> -> if ((cur as Map<String, Any?>).containsKey(p)) cur[p] else return Missing
                is List<*> -> {
                    val idx = p.toIntOrNull()
                    if (idx != null) { if (idx >= 0 && idx < cur.size) cur[idx] else return Missing }
                    else {
                        val rest = parts.drop(i).joinToString(".")
                        return cur.mapNotNull { e -> if (e is Map<*, *>) get(e, rest).takeIf { it !== Missing } else null }.toMutableList()
                    }
                }
                else -> return Missing
            }
        }
        return cur
    }

    /** 設定路徑上的值；中間不存在就建立文件。陣列用數字索引。 */
    @Suppress("UNCHECKED_CAST")
    fun set(root: MutableMap<String, Any?>, path: String, value: Any?) {
        val parts = path.split('.')
        var cur: Any? = root
        for ((i, p) in parts.withIndex()) {
            val last = i == parts.size - 1
            when (cur) {
                is MutableMap<*, *> -> {
                    val m = cur as MutableMap<String, Any?>
                    if (last) { m[p] = value; return }
                    var next = m[p]
                    if (next == null || next !is Map<*, *> && next !is List<*>) {
                        if (next != null) throw MongoError(28, "PathNotViable", "Cannot create field '${parts[i + 1]}' in element {$p: ${next}}")
                        next = Doc(); m[p] = next
                    }
                    cur = next
                }
                is MutableList<*> -> {
                    val l = cur as MutableList<Any?>
                    val idx = p.toIntOrNull() ?: throw MongoError(28, "PathNotViable", "Cannot create field '$p' in an array")
                    while (l.size <= idx) l.add(null)
                    if (last) { l[idx] = value; return }
                    var next = l[idx]
                    if (next == null) { next = Doc(); l[idx] = next }
                    cur = next
                }
                else -> throw MongoError(28, "PathNotViable", "Cannot set '$path'")
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun unset(root: MutableMap<String, Any?>, path: String): Boolean {
        val parts = path.split('.')
        var cur: Any? = root
        for ((i, p) in parts.withIndex()) {
            val last = i == parts.size - 1
            when (cur) {
                is MutableMap<*, *> -> {
                    val m = cur as MutableMap<String, Any?>
                    if (last) return m.remove(p) != null || false
                    cur = m[p] ?: return false
                }
                is MutableList<*> -> {
                    val l = cur as MutableList<Any?>
                    val idx = p.toIntOrNull() ?: return false
                    if (idx >= l.size) return false
                    if (last) { l[idx] = null; return true }
                    cur = l[idx]
                }
                else -> return false
            }
        }
        return false
    }

    /** 深拷貝（文件、陣列） */
    @Suppress("UNCHECKED_CAST")
    fun deepCopy(v: Any?): Any? = when (v) {
        is Map<*, *> -> Doc().also { d -> for ((k, x) in v as Map<String, Any?>) d[k] = deepCopy(x) }
        is List<*> -> v.mapTo(ArrayList()) { deepCopy(it) }
        else -> v
    }

    fun copyDoc(d: Map<String, Any?>): Doc = deepCopy(d) as Doc

    fun typeName(v: Any?): String = when (v) {
        is Double -> "double"; is String -> "string"; is Map<*, *> -> "object"; is List<*> -> "array"
        is BsonBinary -> "binData"; BsonUndefined -> "undefined"; is ObjectId -> "objectId"; is Boolean -> "bool"
        is BsonDate -> "date"; null -> "null"; is BsonRegex -> "regex"; is BsonJs -> "javascript"; is Int -> "int"
        is BsonTimestamp -> "timestamp"; is Long -> "long"; is Decimal128 -> "decimal"; MinKey -> "minKey"; MaxKey -> "maxKey"
        Missing -> "missing"; else -> "unknown"
    }

    fun typeNumber(v: Any?): Int = when (v) {
        is Double -> 1; is String -> 2; is Map<*, *> -> 3; is List<*> -> 4; is BsonBinary -> 5; BsonUndefined -> 6
        is ObjectId -> 7; is Boolean -> 8; is BsonDate -> 9; null -> 10; is BsonRegex -> 11; is BsonJs -> 13; is Int -> 16
        is BsonTimestamp -> 17; is Long -> 18; is Decimal128 -> 19; MinKey -> -1; MaxKey -> 127; else -> 0
    }

    /** 數字運算：保持整數型別，溢位就升級 */
    fun add(a: Any?, b: Any?): Any? {
        if (a is Decimal128 || b is Decimal128) return Decimal128.from(toBigOrZero(a).add(toBigOrZero(b)))
        if (a is Double || b is Double) return toDouble(a) + toDouble(b)
        if (a is Int && b is Int) { val r = a.toLong() + b; return if (r in Int.MIN_VALUE..Int.MAX_VALUE) r.toInt() else r }
        val x = toLong(a); val y = toLong(b)
        val r = x + y
        if (((x xor r) and (y xor r)) < 0) return x.toDouble() + y.toDouble()
        return r
    }

    fun mul(a: Any?, b: Any?): Any? {
        if (a is Decimal128 || b is Decimal128) return Decimal128.from(toBigOrZero(a).multiply(toBigOrZero(b)))
        if (a is Double || b is Double) return toDouble(a) * toDouble(b)
        if (a is Int && b is Int) { val r = a.toLong() * b; return if (r in Int.MIN_VALUE..Int.MAX_VALUE) r.toInt() else r }
        return try { Math.multiplyExact(toLong(a), toLong(b)) } catch (e: ArithmeticException) { toDouble(a) * toDouble(b) }
    }

    private fun toBigOrZero(v: Any?) = toBig(v) ?: BigDecimal.ZERO
}
