package com.bittyferrari.dbserver.core.mongo

import com.bittyferrari.dbserver.core.EventSink
import com.bittyferrari.dbserver.core.LogEvent
import com.bittyferrari.dbserver.core.LogText
import com.bittyferrari.dbserver.core.NetCheck
import com.bittyferrari.dbserver.core.ServerConfig
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** MongoDB 相容伺服器（OP_MSG / OP_QUERY）。 */
class MongoServer(
    val store: MongoStore,
    @Volatile var config: ServerConfig,
    private val sink: EventSink,
    private val onDataChanged: () -> Unit = {},
) {
    private var server: ServerSocket? = null
    internal val sessions = ConcurrentHashMap<Long, MongoSession>()
    private val nextConn = AtomicLong(1)
    internal val nextRequest = AtomicInteger(1)
    internal val cursors = ConcurrentHashMap<Long, Cursor>()
    private val nextCursor = AtomicLong(System.nanoTime() and 0xffffffffL)
    val startedAt = System.currentTimeMillis()
    val opCount = AtomicLong(0)
    internal val commands = MongoCommands(this)

    val isRunning get() = server?.isClosed == false
    val port get() = server?.localPort ?: config.mongoPort
    val connectionCount get() = sessions.size

    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(config.mongoPort), 50)
        server = ss
        Thread({ acceptLoop(ss) }, "mongo-accept").apply { isDaemon = true; start() }
        log(LogEvent.Kind.INFO, LogText.SERVER_STARTED, ss.localPort.toString())
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        for (s in sessions.values) s.kill()
        sessions.clear()
        cursors.clear()
        store.closeAll()
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val sock = try { ss.accept() } catch (e: SocketException) { break } catch (e: Exception) { continue }
            if (config.lanOnly && !NetCheck.isLocal(sock.inetAddress)) {
                log(LogEvent.Kind.DENIED, LogText.DENIED_NOT_LAN, remote = sock.inetAddress.hostAddress ?: "")
                runCatching { sock.close() }
                continue
            }
            if (sessions.size >= MAX_CONNECTIONS) { runCatching { sock.close() }; continue }
            val id = nextConn.getAndIncrement()
            val s = MongoSession(this, sock, id)
            sessions[id] = s
            Thread({ try { s.run() } finally { sessions.remove(id) } }, "mongo-conn-$id").apply { isDaemon = true; start() }
        }
    }

    internal fun log(kind: LogEvent.Kind, text: LogText, vararg args: String?, remote: String = "") =
        sink.emit(LogEvent(System.currentTimeMillis(), kind, "MongoDB", text, args.toList(), remote))

    internal fun dataChanged() = onDataChanged()

    internal fun newCursor(ns: String, rest: List<Doc>): Long {
        val now = System.currentTimeMillis()
        cursors.entries.removeIf { now - it.value.lastUsed > 10 * 60 * 1000 }
        val id = nextCursor.incrementAndGet()
        cursors[id] = Cursor(ns, ArrayDeque(rest), now)
        return id
    }

    companion object {
        const val MAX_CONNECTIONS = 64
        const val VERSION = "7.0.0"
        const val MAX_WIRE = 21
    }
}

class Cursor(val ns: String, val docs: ArrayDeque<Doc>, var lastUsed: Long)

internal class MongoSession(val srv: MongoServer, private val sock: Socket, val id: Long) {
    val remote = (sock.remoteSocketAddress as? InetSocketAddress)?.let { "${it.address.hostAddress}:${it.port}" } ?: ""
    private val inp = DataInputStream(BufferedInputStream(sock.getInputStream(), 65536))
    private val out: OutputStream = BufferedOutputStream(sock.getOutputStream(), 65536)
    var authenticated = srv.config.mongoPassword.isEmpty()
    var user: String? = null
    var scram: ScramServer? = null
    var clientName: String? = null
    private var greeted = false
    private var announced = false

    fun kill() = runCatching { sock.close() }

    fun run() {
        try {
            sock.tcpNoDelay = true
            while (true) {
                val header = ByteArray(16)
                try { inp.readFully(header) } catch (e: EOFException) { return }
                val len = le32(header, 0)
                val reqId = le32(header, 4)
                val op = le32(header, 12)
                if (len < 16 || len > 48 * 1024 * 1024) return
                val body = ByteArray(len - 16)
                inp.readFully(body)
                srv.opCount.incrementAndGet()
                when (op) {
                    2013 -> handleMsg(reqId, body)
                    2004 -> handleQuery(reqId, body)
                    else -> return // OP_COMPRESSED 等：沒有宣告支援，不應該收到
                }
            }
        } catch (_: SocketException) {
        } catch (_: EOFException) {
        } catch (e: Exception) {
            srv.log(LogEvent.Kind.ERROR, LogText.CONNECTION_ERROR, e.message ?: e.toString(), remote = remote)
        } finally {
            runCatching { sock.close() }
            if (announced) srv.log(LogEvent.Kind.DISCONNECT, LogText.DISCONNECTED, user, remote = remote)
        }
    }

    private fun le32(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or ((b[o + 2].toInt() and 0xff) shl 16) or ((b[o + 3].toInt() and 0xff) shl 24)

    private fun handleMsg(reqId: Int, body: ByteArray) {
        val flags = le32(body, 0)
        val end = body.size - (if (flags and 1 != 0) 4 else 0)
        var pos = 4
        var cmd: Doc? = null
        val seqs = LinkedHashMap<String, MutableList<Any?>>()
        while (pos < end) {
            val kind = body[pos++].toInt()
            if (kind == 0) {
                val r = Bson.Reader(body, pos)
                cmd = r.readDoc()
                pos = r.pos
            } else if (kind == 1) {
                val size = le32(body, pos)
                val sEnd = pos + size
                val r = Bson.Reader(body, pos + 4)
                val ident = r.cstr()
                val list = ArrayList<Any?>()
                while (r.pos < sEnd) list += r.readDoc()
                seqs[ident] = list
                pos = sEnd
            } else return
        }
        val c = cmd ?: return
        for ((k, v) in seqs) c[k] = v
        val reply = dispatch(c, c["\$db"] as? String ?: "admin", legacyHello = false)
        if (flags and 2 != 0) return // moreToCome：不回覆
        writeMsg(reqId, reply)
    }

    private fun handleQuery(reqId: Int, body: ByteArray) {
        val r = Bson.Reader(body, 4)
        val ns = r.cstr()
        r.i32(); r.i32()
        var q = r.readDoc()
        val inner = q["\$query"]
        @Suppress("UNCHECKED_CAST") if (inner is Map<*, *>) q = inner as Doc
        val db = ns.substringBefore('.')
        val reply = if (ns.endsWith(".\$cmd")) dispatch(q, db, legacyHello = true)
        else doc("ok" to 0.0, "errmsg" to "OP_QUERY for find is not supported; please upgrade your driver", "code" to 352, "codeName" to "UnsupportedOpQueryCommand")
        val bytes = Bson.encode(reply)
        val msg = ByteArrayOutputStream()
        header(msg, 16 + 20 + bytes.size, reqId, 1)
        w32(msg, 0); w64(msg, 0); w32(msg, 0); w32(msg, 1)
        msg.write(bytes)
        msg.writeTo(out); out.flush()
    }

    private fun writeMsg(respTo: Int, reply: Doc) {
        val bytes = Bson.encode(reply)
        val msg = ByteArrayOutputStream(bytes.size + 32)
        header(msg, 16 + 4 + 1 + bytes.size, respTo, 2013)
        w32(msg, 0)
        msg.write(0)
        msg.write(bytes)
        msg.writeTo(out); out.flush()
    }

    private fun header(o: ByteArrayOutputStream, len: Int, respTo: Int, op: Int) {
        w32(o, len); w32(o, srv.nextRequest.getAndIncrement()); w32(o, respTo); w32(o, op)
    }

    private fun w32(o: ByteArrayOutputStream, v: Int) { o.write(v); o.write(v ushr 8); o.write(v ushr 16); o.write(v ushr 24) }
    private fun w64(o: ByteArrayOutputStream, v: Long) { w32(o, v.toInt()); w32(o, (v ushr 32).toInt()) }

    private fun dispatch(cmd: Doc, db: String, legacyHello: Boolean): Doc {
        val name = cmd.keys.firstOrNull() ?: return err(MongoError(59, "CommandNotFound", "empty command"))
        if (!greeted && name.lowercase() in setOf("hello", "ismaster")) {
            greeted = true
            @Suppress("UNCHECKED_CAST")
            clientName = ((cmd["client"] as? Map<String, Any?>)?.get("application") as? Map<String, Any?>)?.get("name") as? String
        }
        if (!announced && authenticated && name.lowercase() !in quietCommands) {
            announced = true
            val client = clientName
            if (client == null) srv.log(LogEvent.Kind.CONNECT, LogText.CONNECTED, user, remote = remote)
            else srv.log(LogEvent.Kind.CONNECT, LogText.CONNECTED_DETAIL, user, client, remote = remote)
        }
        return try {
            srv.commands.run(this, name, cmd, db, legacyHello)
        } catch (e: MongoError) {
            err(e)
        } catch (e: DuplicateKey) {
            doc("ok" to 0.0, "errmsg" to e.message, "code" to 11000, "codeName" to "DuplicateKey", "keyPattern" to e.keyPattern, "keyValue" to e.keyValue)
        } catch (e: ClassCastException) {
            err(MongoError(14, "TypeMismatch", "Bad argument type in '$name': ${e.message}"))
        } catch (e: NullPointerException) {
            err(MongoError(9, "FailedToParse", "Missing a required field in '$name'"))
        } catch (e: Exception) {
            srv.log(LogEvent.Kind.ERROR, LogText.COMMAND_FAILED, name, e.message ?: e.toString(), remote = remote)
            err(MongoError(1, "InternalError", e.message ?: e.toString()))
        }
    }

    private val quietCommands = setOf("hello", "ismaster", "ping", "buildinfo", "saslstart", "saslcontinue", "endsessions", "getparameter")

    fun err(e: MongoError) = doc("ok" to 0.0, "errmsg" to (e.message ?: ""), "code" to e.code, "codeName" to e.codeName)
}
