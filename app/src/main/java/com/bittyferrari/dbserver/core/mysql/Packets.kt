package com.bittyferrari.dbserver.core.mysql

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/** MySQL 封包：3 bytes 長度 + 1 byte 序號 + 內容 */
class PacketIO(private val inp: InputStream, private val out: OutputStream) {
    var seq = 0

    fun read(): ByteArray? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val h = ByteArray(4)
            if (!readFully(h, allowEof = buf.size() == 0)) return null
            val len = (h[0].toInt() and 0xff) or ((h[1].toInt() and 0xff) shl 8) or ((h[2].toInt() and 0xff) shl 16)
            seq = ((h[3].toInt() and 0xff) + 1) and 0xff
            val body = ByteArray(len)
            readFully(body, allowEof = false)
            buf.write(body)
            if (len < 0xFFFFFF) break
        }
        return buf.toByteArray()
    }

    private fun readFully(b: ByteArray, allowEof: Boolean): Boolean {
        var off = 0
        while (off < b.size) {
            val r = inp.read(b, off, b.size - off)
            if (r < 0) {
                if (off == 0 && allowEof) return false
                throw EOFException()
            }
            off += r
        }
        return true
    }

    fun write(payload: ByteArray) {
        var off = 0
        while (true) {
            val len = minOf(0xFFFFFF, payload.size - off)
            out.write(len and 0xff); out.write((len shr 8) and 0xff); out.write((len shr 16) and 0xff)
            out.write(seq); seq = (seq + 1) and 0xff
            out.write(payload, off, len)
            off += len
            if (len < 0xFFFFFF) break
        }
    }

    fun flush() = out.flush()
}

class Buf {
    private val b = ByteArrayOutputStream()
    fun i1(v: Int) = apply { b.write(v and 0xff) }
    fun i2(v: Int) = apply { i1(v); i1(v shr 8) }
    fun i3(v: Int) = apply { i1(v); i1(v shr 8); i1(v shr 16) }
    fun i4(v: Int) = apply { i2(v); i2(v shr 16) }
    fun i4(v: Long) = apply { i4(v.toInt()) }
    fun i8(v: Long) = apply { i4((v and 0xffffffffL).toInt()); i4((v ushr 32).toInt()) }
    fun lenenc(v: Long) = apply {
        when {
            v < 0 -> { i1(0xfe); i8(v) }
            v < 251 -> i1(v.toInt())
            v < 0x10000 -> { i1(0xfc); i2(v.toInt()) }
            v < 0x1000000 -> { i1(0xfd); i3(v.toInt()) }
            else -> { i1(0xfe); i8(v) }
        }
    }
    fun lenencStr(s: String) = lenencBytes(s.toByteArray(Charsets.UTF_8))
    fun lenencBytes(x: ByteArray) = apply { lenenc(x.size.toLong()); b.write(x) }
    fun nul(s: String) = apply { b.write(s.toByteArray(Charsets.UTF_8)); i1(0) }
    fun bytes(x: ByteArray) = apply { b.write(x) }
    fun str(s: String) = apply { b.write(s.toByteArray(Charsets.UTF_8)) }
    fun zeros(n: Int) = apply { repeat(n) { i1(0) } }
    fun toBytes(): ByteArray = b.toByteArray()
}

class Rd(val b: ByteArray, var pos: Int = 0) {
    val remaining get() = b.size - pos
    fun i1() = b[pos++].toInt() and 0xff
    fun i2() = i1() or (i1() shl 8)
    fun i3() = i1() or (i1() shl 8) or (i1() shl 16)
    fun i4() = i2() or (i2() shl 16)
    fun i8(): Long = (i4().toLong() and 0xffffffffL) or (i4().toLong() shl 32)
    fun lenenc(): Long {
        val f = i1()
        return when (f) {
            0xfb -> -1
            0xfc -> i2().toLong()
            0xfd -> i3().toLong()
            0xfe -> i8()
            else -> f.toLong()
        }
    }
    fun bytes(n: Int): ByteArray { val r = b.copyOfRange(pos, pos + n); pos += n; return r }
    fun lenencBytes(): ByteArray { val n = lenenc(); return if (n < 0) ByteArray(0) else bytes(n.toInt()) }
    fun nul(): String {
        var e = pos
        while (e < b.size && b[e] != 0.toByte()) e++
        val s = String(b, pos, e - pos, Charsets.UTF_8)
        pos = minOf(e + 1, b.size)
        return s
    }
    fun nulBytes(): ByteArray {
        var e = pos
        while (e < b.size && b[e] != 0.toByte()) e++
        val r = b.copyOfRange(pos, e)
        pos = minOf(e + 1, b.size)
        return r
    }
    fun rest(): ByteArray = bytes(remaining)
}

object Cap {
    const val LONG_PASSWORD = 1
    const val FOUND_ROWS = 2
    const val LONG_FLAG = 4
    const val CONNECT_WITH_DB = 8
    const val PROTOCOL_41 = 0x200
    const val SSL = 0x800
    const val TRANSACTIONS = 0x2000
    const val SECURE_CONNECTION = 0x8000
    const val MULTI_STATEMENTS = 0x10000
    const val MULTI_RESULTS = 0x20000
    const val PS_MULTI_RESULTS = 0x40000
    const val PLUGIN_AUTH = 0x80000
    const val CONNECT_ATTRS = 0x100000
    const val PLUGIN_AUTH_LENENC = 0x200000
    const val DEPRECATE_EOF = 0x1000000
}

object Status {
    const val IN_TRANS = 1
    const val AUTOCOMMIT = 2
    const val MORE_RESULTS = 8
}

object ColType {
    const val DOUBLE = 5
    const val NULL = 6
    const val LONGLONG = 8
    const val VAR_STRING = 253
    const val BLOB = 252
}
