package com.bittyferrari.dbserver.core.mongo

import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/**
 * 最小的 BSON 實作。
 * 文件 = LinkedHashMap<String, Any?>，陣列 = MutableList<Any?>。
 * 其他型別：Double、String、Int、Long、Boolean、null、ObjectId、BsonDate、BsonBinary、BsonRegex、
 * BsonTimestamp、Decimal128、MinKey、MaxKey、BsonJs、BsonUndefined。
 */
typealias Doc = LinkedHashMap<String, Any?>

fun doc(vararg pairs: Pair<String, Any?>): Doc = linkedMapOf(*pairs)

class ObjectId(val bytes: ByteArray) : Comparable<ObjectId> {
    init { require(bytes.size == 12) }
    val hex: String get() = com.bittyferrari.dbserver.core.hex(bytes)
    val timestampSeconds: Long get() = ((bytes[0].toLong() and 0xff) shl 24) or ((bytes[1].toLong() and 0xff) shl 16) or ((bytes[2].toLong() and 0xff) shl 8) or (bytes[3].toLong() and 0xff)
    override fun equals(other: Any?) = other is ObjectId && other.bytes.contentEquals(bytes)
    override fun hashCode() = bytes.contentHashCode()
    override fun toString() = "ObjectId('$hex')"
    override fun compareTo(other: ObjectId): Int {
        for (i in 0 until 12) {
            val a = bytes[i].toInt() and 0xff; val b = other.bytes[i].toInt() and 0xff
            if (a != b) return a.compareTo(b)
        }
        return 0
    }

    companion object {
        private val rnd = SecureRandom()
        private val process = ByteArray(5).also { rnd.nextBytes(it) }
        private val counter = AtomicInteger(rnd.nextInt())
        fun new(): ObjectId {
            val b = ByteArray(12)
            val t = (System.currentTimeMillis() / 1000).toInt()
            b[0] = (t ushr 24).toByte(); b[1] = (t ushr 16).toByte(); b[2] = (t ushr 8).toByte(); b[3] = t.toByte()
            System.arraycopy(process, 0, b, 4, 5)
            val c = counter.incrementAndGet()
            b[9] = (c ushr 16).toByte(); b[10] = (c ushr 8).toByte(); b[11] = c.toByte()
            return ObjectId(b)
        }
        fun parse(hex: String) = ObjectId(com.bittyferrari.dbserver.core.unhex(hex))
    }
}

data class BsonDate(val millis: Long)
class BsonBinary(val subtype: Int, val data: ByteArray) {
    override fun equals(other: Any?) = other is BsonBinary && other.subtype == subtype && other.data.contentEquals(data)
    override fun hashCode() = data.contentHashCode() * 31 + subtype
}
data class BsonRegex(val pattern: String, val options: String) {
    fun toRegex(): Regex {
        val opts = HashSet<RegexOption>()
        if ('i' in options) opts += RegexOption.IGNORE_CASE
        if ('m' in options) opts += RegexOption.MULTILINE
        if ('s' in options) opts += RegexOption.DOT_MATCHES_ALL
        if ('x' in options) opts += RegexOption.COMMENTS
        return Regex(pattern, opts)
    }
}
data class BsonTimestamp(val value: Long)
data class BsonJs(val code: String)
object MinKey
object MaxKey
object BsonUndefined

class Decimal128(val high: Long, val low: Long) {
    override fun equals(other: Any?) = other is Decimal128 && other.high == high && other.low == low
    override fun hashCode() = (high xor low).hashCode()

    fun toBigDecimal(): BigDecimal? {
        val combination = (high ushr 58) and 0x1f
        if (combination >= 0x1e) return null // Inf / NaN
        val neg = high < 0
        val exponent: Int
        val coeffHigh: Long
        if ((high ushr 61) and 3 == 3L) {
            exponent = ((high ushr 47) and 0x3fff).toInt()
            coeffHigh = (high and 0x7fffffffffffL) or 0x2000000000000L
        } else {
            exponent = ((high ushr 49) and 0x3fff).toInt()
            coeffHigh = high and 0x1ffffffffffffL
        }
        var coeff = BigInteger.valueOf(coeffHigh).shiftLeft(64).add(BigInteger(1, ByteBuffer.allocate(8).putLong(low).array()))
        if (neg) coeff = coeff.negate()
        return BigDecimal(coeff, -(exponent - 6176))
    }

    override fun toString() = "NumberDecimal(\"${toBigDecimal()?.toPlainString() ?: "NaN"}\")"

    companion object {
        fun from(bd: BigDecimal): Decimal128 {
            var unscaled = bd.unscaledValue()
            val neg = unscaled.signum() < 0
            unscaled = unscaled.abs()
            val exp = -bd.scale() + 6176
            val bytes = unscaled.toByteArray()
            val buf = ByteArray(16)
            for (i in bytes.indices) {
                val j = 16 - bytes.size + i
                if (j >= 0) buf[j] = bytes[i]
            }
            val bb = ByteBuffer.wrap(buf)
            var hi = bb.long
            val lo = bb.long
            hi = hi or (exp.toLong() shl 49)
            if (neg) hi = hi or Long.MIN_VALUE
            return Decimal128(hi, lo)
        }
    }
}

class BsonException(msg: String) : Exception(msg)

object Bson {
    fun encode(d: Map<String, Any?>): ByteArray {
        val out = ByteArrayOutputStream(256)
        writeDoc(out, d)
        return out.toByteArray()
    }

    private fun i32(out: ByteArrayOutputStream, v: Int) {
        out.write(v); out.write(v ushr 8); out.write(v ushr 16); out.write(v ushr 24)
    }

    private fun i64(out: ByteArrayOutputStream, v: Long) {
        i32(out, v.toInt()); i32(out, (v ushr 32).toInt())
    }

    private fun cstr(out: ByteArrayOutputStream, s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        if (b.contains(0)) throw BsonException("Key contains a null byte")
        out.write(b); out.write(0)
    }

    private fun str(out: ByteArrayOutputStream, s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        i32(out, b.size + 1); out.write(b); out.write(0)
    }

    private fun writeDoc(out: ByteArrayOutputStream, d: Map<String, Any?>) {
        val body = ByteArrayOutputStream(128)
        for ((k, v) in d) writeElem(body, k, v)
        i32(out, body.size() + 5)
        body.writeTo(out)
        out.write(0)
    }

    private fun writeArr(out: ByteArrayOutputStream, l: List<Any?>) {
        val body = ByteArrayOutputStream(128)
        for ((i, v) in l.withIndex()) writeElem(body, i.toString(), v)
        i32(out, body.size() + 5)
        body.writeTo(out)
        out.write(0)
    }

    @Suppress("UNCHECKED_CAST")
    private fun writeElem(out: ByteArrayOutputStream, k: String, v: Any?) {
        when (v) {
            is Double -> { out.write(0x01); cstr(out, k); i64(out, java.lang.Double.doubleToRawLongBits(v)) }
            is Float -> writeElem(out, k, v.toDouble())
            is String -> { out.write(0x02); cstr(out, k); str(out, v) }
            is Map<*, *> -> { out.write(0x03); cstr(out, k); writeDoc(out, v as Map<String, Any?>) }
            is List<*> -> { out.write(0x04); cstr(out, k); writeArr(out, v) }
            is BsonBinary -> { out.write(0x05); cstr(out, k); i32(out, v.data.size); out.write(v.subtype); out.write(v.data) }
            is ByteArray -> writeElem(out, k, BsonBinary(0, v))
            BsonUndefined -> { out.write(0x06); cstr(out, k) }
            is ObjectId -> { out.write(0x07); cstr(out, k); out.write(v.bytes) }
            is Boolean -> { out.write(0x08); cstr(out, k); out.write(if (v) 1 else 0) }
            is BsonDate -> { out.write(0x09); cstr(out, k); i64(out, v.millis) }
            null -> { out.write(0x0A); cstr(out, k) }
            is BsonRegex -> { out.write(0x0B); cstr(out, k); cstr(out, v.pattern); cstr(out, v.options.toCharArray().sorted().joinToString("")) }
            is BsonJs -> { out.write(0x0D); cstr(out, k); str(out, v.code) }
            is Int -> { out.write(0x10); cstr(out, k); i32(out, v) }
            is Short -> writeElem(out, k, v.toInt())
            is Byte -> writeElem(out, k, v.toInt())
            is BsonTimestamp -> { out.write(0x11); cstr(out, k); i64(out, v.value) }
            is Long -> { out.write(0x12); cstr(out, k); i64(out, v) }
            is Decimal128 -> { out.write(0x13); cstr(out, k); i64(out, v.low); i64(out, v.high) }
            MinKey -> { out.write(0xFF); cstr(out, k) }
            MaxKey -> { out.write(0x7F); cstr(out, k) }
            else -> { out.write(0x02); cstr(out, k); str(out, v.toString()) }
        }
    }

    fun decode(b: ByteArray, offset: Int = 0): Doc = Reader(b, offset).readDoc()

    class Reader(private val b: ByteArray, var pos: Int) {
        private val bb: ByteBuffer = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)

        fun i32(): Int { val v = bb.getInt(pos); pos += 4; return v }
        fun i64(): Long { val v = bb.getLong(pos); pos += 8; return v }

        fun cstr(): String {
            var e = pos
            while (b[e] != 0.toByte()) e++
            val s = String(b, pos, e - pos, Charsets.UTF_8)
            pos = e + 1
            return s
        }

        private fun str(): String {
            val n = i32()
            if (n < 1 || pos + n > b.size) throw BsonException("Invalid string length")
            val s = String(b, pos, n - 1, Charsets.UTF_8)
            pos += n
            return s
        }

        fun readDoc(): Doc {
            val start = pos
            val len = i32()
            if (len < 5 || start + len > b.size) throw BsonException("Invalid document length")
            val end = start + len - 1
            val d = Doc()
            while (pos < end) {
                val t = b[pos++].toInt() and 0xff
                val k = cstr()
                d[k] = readValue(t)
            }
            pos = end + 1
            return d
        }

        private fun readArr(): MutableList<Any?> = readDoc().values.toMutableList()

        private fun readValue(t: Int): Any? = when (t) {
            0x01 -> java.lang.Double.longBitsToDouble(i64())
            0x02 -> str()
            0x03 -> readDoc()
            0x04 -> readArr()
            0x05 -> { val n = i32(); val st = b[pos++].toInt() and 0xff; val d = b.copyOfRange(pos, pos + n); pos += n; BsonBinary(st, d) }
            0x06 -> BsonUndefined
            0x07 -> { val o = ObjectId(b.copyOfRange(pos, pos + 12)); pos += 12; o }
            0x08 -> b[pos++] != 0.toByte()
            0x09 -> BsonDate(i64())
            0x0A -> null
            0x0B -> BsonRegex(cstr(), cstr())
            0x0C -> { str(); pos += 12; null } // DBPointer（已棄用）
            0x0D -> BsonJs(str())
            0x0E -> str() // Symbol
            0x0F -> { i32(); val c = str(); readDoc(); BsonJs(c) }
            0x10 -> i32()
            0x11 -> BsonTimestamp(i64())
            0x12 -> i64()
            0x13 -> { val lo = i64(); val hi = i64(); Decimal128(hi, lo) }
            0xFF -> MinKey
            0x7F -> MaxKey
            else -> throw BsonException("Unknown BSON type 0x${t.toString(16)}")
        }
    }
}
