package com.bittyferrari.dbserver.core.mysql

import com.bittyferrari.dbserver.core.EventSink
import com.bittyferrari.dbserver.core.LogEvent
import com.bittyferrari.dbserver.core.LogText
import com.bittyferrari.dbserver.core.NetCheck
import com.bittyferrari.dbserver.core.ServerConfig
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** MySQL 相容伺服器：一個連線一條執行緒。 */
class MySqlServer(
    val catalog: MySqlCatalog,
    @Volatile var config: ServerConfig,
    private val sink: EventSink,
    private val onDataChanged: () -> Unit = {},
) {
    private var server: ServerSocket? = null
    private var acceptThread: Thread? = null
    internal val sessions = ConcurrentHashMap<Long, MySqlSession>()
    private val nextId = AtomicLong(1)
    val startedAt = System.currentTimeMillis()
    val queries = AtomicLong(0)

    val isRunning get() = server?.isClosed == false
    val port get() = server?.localPort ?: config.mysqlPort
    val connectionCount get() = sessions.size

    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(config.mysqlPort), 50)
        server = ss
        acceptThread = Thread({ acceptLoop(ss) }, "mysql-accept").apply { isDaemon = true; start() }
        log(LogEvent.Kind.INFO, LogText.SERVER_STARTED, ss.localPort.toString())
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        for (s in sessions.values) s.kill()
        sessions.clear()
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val sock = try { ss.accept() } catch (e: SocketException) { break } catch (e: Exception) { continue }
            val remote = sock.inetAddress
            if (config.lanOnly && !NetCheck.isLocal(remote)) {
                log(LogEvent.Kind.DENIED, LogText.DENIED_NOT_LAN, remote = remote.hostAddress ?: "")
                runCatching { sock.close() }
                continue
            }
            if (sessions.size >= MAX_CONNECTIONS) {
                runCatching { sock.close() }
                continue
            }
            val id = nextId.getAndIncrement()
            val session = MySqlSession(this, sock, id)
            sessions[id] = session
            Thread({
                try { session.run() } finally { sessions.remove(id) }
            }, "mysql-conn-$id").apply { isDaemon = true; start() }
        }
    }

    internal fun log(kind: LogEvent.Kind, text: LogText, vararg args: String?, remote: String = "") =
        sink.emit(LogEvent(System.currentTimeMillis(), kind, "MySQL", text, args.toList(), remote))

    internal fun dataChanged() = onDataChanged()

    // ── 系統變數 ──
    internal val globalVars: Map<String, Any?> by lazy {
        mapOf(
            "version" to VERSION,
            "version_comment" to "DbServer (SQLite backend)",
            "version_compile_os" to "Android",
            "version_compile_machine" to (System.getProperty("os.arch") ?: "aarch64"),
            "innodb_version" to "8.0.36",
            "protocol_version" to 10L,
            "max_allowed_packet" to 67108864L,
            "net_buffer_length" to 16384L,
            "net_write_timeout" to 60L,
            "net_read_timeout" to 30L,
            "interactive_timeout" to 28800L,
            "wait_timeout" to 28800L,
            "connect_timeout" to 10L,
            "character_set_client" to "utf8mb4",
            "character_set_connection" to "utf8mb4",
            "character_set_results" to "utf8mb4",
            "character_set_server" to "utf8mb4",
            "character_set_database" to "utf8mb4",
            "character_set_system" to "utf8mb3",
            "character_set_filesystem" to "binary",
            "collation_connection" to "utf8mb4_general_ci",
            "collation_server" to "utf8mb4_general_ci",
            "collation_database" to "utf8mb4_general_ci",
            "default_collation_for_utf8mb4" to "utf8mb4_general_ci",
            "auto_increment_increment" to 1L,
            "auto_increment_offset" to 1L,
            "autocommit" to 1L,
            "sql_mode" to "",
            "time_zone" to "SYSTEM",
            "system_time_zone" to java.util.TimeZone.getDefault().getDisplayName(false, java.util.TimeZone.SHORT),
            "transaction_isolation" to "SERIALIZABLE",
            "tx_isolation" to "SERIALIZABLE",
            "transaction_read_only" to 0L,
            "tx_read_only" to 0L,
            "lower_case_table_names" to 0L,
            "license" to "N/A",
            "init_connect" to "",
            "query_cache_size" to 0L,
            "query_cache_type" to "OFF",
            "performance_schema" to 0L,
            "have_ssl" to "DISABLED",
            "have_openssl" to "DISABLED",
            "default_storage_engine" to "SQLite",
            "storage_engine" to "SQLite",
            "sql_select_limit" to "18446744073709551615",
            "sql_auto_is_null" to 0L,
            "sql_safe_updates" to 0L,
            "max_execution_time" to 0L,
            "div_precision_increment" to 4L,
            "explicit_defaults_for_timestamp" to 1L,
            "foreign_key_checks" to 1L,
            "unique_checks" to 1L,
            "warning_count" to 0L,
            "error_count" to 0L,
            "max_connections" to MAX_CONNECTIONS.toLong(),
            "default_authentication_plugin" to "caching_sha2_password",
            "session_track_schema" to 1L,
            "session_track_system_variables" to "",
            "group_concat_max_len" to 1024L,
            "binlog_format" to "ROW",
            "log_bin" to 0L,
            "read_only" to 0L,
            "super_read_only" to 0L,
            "server_id" to 1L,
            "datadir" to catalog.dir.absolutePath + "/",
            "basedir" to "/",
            "socket" to "",
            "secure_file_priv" to "NULL",
            "hostname" to (runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrNull() ?: "android"),
        )
    }

    companion object {
        const val VERSION = "8.0.36-DbServer"
        const val MAX_CONNECTIONS = 64
    }
}

internal class MySqlSession(private val srv: MySqlServer, private val sock: Socket, val id: Long) {
    private val remote = (sock.remoteSocketAddress as? InetSocketAddress)?.let { "${it.address.hostAddress}:${it.port}" } ?: ""
    private val io = PacketIO(BufferedInputStream(sock.getInputStream()), BufferedOutputStream(sock.getOutputStream(), 65536))
    private var clientCaps = 0
    var user = ""
    val host = (sock.remoteSocketAddress as? InetSocketAddress)?.address?.hostAddress ?: ""
    @Volatile var command = "Sleep"
    @Volatile var info: String? = null
    val connectedAt = System.currentTimeMillis()
    val exec by lazy { SqlExecutor(srv, this) }

    private val deprecateEof get() = clientCaps and Cap.DEPRECATE_EOF != 0

    fun kill() = runCatching { sock.close() }

    fun run() {
        try {
            sock.tcpNoDelay = true
            sock.soTimeout = 0
            if (!handshake()) return
            val db = exec.currentDb
            if (db == null) srv.log(LogEvent.Kind.CONNECT, LogText.CONNECTED, user, remote = remote)
            else srv.log(LogEvent.Kind.CONNECT, LogText.CONNECTED_DETAIL, user, db, remote = remote)
            loop()
        } catch (_: java.io.EOFException) {
        } catch (_: SocketException) {
        } catch (e: Exception) {
            srv.log(LogEvent.Kind.ERROR, LogText.CONNECTION_ERROR, e.message ?: e.toString(), remote = remote)
        } finally {
            exec.close()
            runCatching { sock.close() }
            if (user.isNotEmpty()) srv.log(LogEvent.Kind.DISCONNECT, LogText.DISCONNECTED, user, remote = remote)
        }
    }

    // ───────────────────────── 握手與驗證 ─────────────────────────

    private fun handshake(): Boolean {
        val nonce = Auth.nonce()
        val serverCaps = Cap.LONG_PASSWORD or Cap.FOUND_ROWS or Cap.LONG_FLAG or Cap.CONNECT_WITH_DB or Cap.PROTOCOL_41 or
            Cap.TRANSACTIONS or Cap.SECURE_CONNECTION or Cap.MULTI_STATEMENTS or Cap.MULTI_RESULTS or Cap.PS_MULTI_RESULTS or
            Cap.PLUGIN_AUTH or Cap.CONNECT_ATTRS or Cap.PLUGIN_AUTH_LENENC or Cap.DEPRECATE_EOF
        val hs = Buf().i1(10).nul(MySqlServer.VERSION).i4(id.toInt())
            .bytes(nonce.copyOfRange(0, 8)).i1(0)
            .i2(serverCaps and 0xffff).i1(255).i2(Status.AUTOCOMMIT).i2(serverCaps ushr 16)
            .i1(21).zeros(10)
            .bytes(nonce.copyOfRange(8, 20)).i1(0)
            .nul(Auth.CACHING_SHA2)
        io.seq = 0
        io.write(hs.toBytes()); io.flush()

        val resp = io.read() ?: return false
        val r = Rd(resp)
        clientCaps = r.i4()
        if (clientCaps and Cap.PROTOCOL_41 == 0) {
            sendErr(1251, "08004", "Client does not support authentication protocol requested by server; consider upgrading MySQL client")
            return false
        }
        if (resp.size == 32 && clientCaps and Cap.SSL != 0) {
            sendErr(2026, "HY000", "SSL is not supported by DbServer. Use ssl-mode=DISABLED (or useSSL=false)")
            return false
        }
        clientCaps = clientCaps and serverCaps
        r.i4(); r.i1(); r.bytes(23)
        user = r.nul()
        val authResp = when {
            clientCaps and Cap.PLUGIN_AUTH_LENENC != 0 -> r.lenencBytes()
            clientCaps and Cap.SECURE_CONNECTION != 0 -> r.bytes(r.i1())
            else -> r.nulBytes()
        }
        var db: String? = null
        if (clientCaps and Cap.CONNECT_WITH_DB != 0 && r.remaining > 0) db = r.nul().ifEmpty { null }
        var plugin = if (clientCaps and Cap.PLUGIN_AUTH != 0 && r.remaining > 0) r.nul() else Auth.NATIVE
        if (plugin.isEmpty()) plugin = Auth.NATIVE

        val cfg = srv.config
        val pass = cfg.mysqlPassword
        val userOk = user == cfg.mysqlUser
        var data = authResp
        if (plugin != Auth.CACHING_SHA2 && plugin != Auth.NATIVE) {
            // 要求改用 caching_sha2_password
            io.write(Buf().i1(0xfe).nul(Auth.CACHING_SHA2).bytes(nonce).i1(0).toBytes()); io.flush()
            data = io.read() ?: return false
            plugin = Auth.CACHING_SHA2
        }
        val ok = userOk && when (plugin) {
            Auth.NATIVE -> Auth.checkNative(pass, nonce, data)
            else -> Auth.checkCachingSha2(pass, nonce, data)
        }
        if (!ok) {
            srv.log(LogEvent.Kind.AUTH_FAIL, LogText.AUTH_FAILED, user, remote = remote)
            sendErr(1045, "28000", "Access denied for user '$user'@'$host' (using password: ${if (data.isNotEmpty()) "YES" else "NO"})")
            return false
        }
        if (plugin == Auth.CACHING_SHA2 && pass.isNotEmpty()) {
            io.write(byteArrayOf(0x01, 0x03)) // fast_auth_success
        }
        if (db != null) {
            val p = exec.use(db)
            if (p != null) { sendErr(p.code, p.state, p.msg); return false }
        }
        sendOk(0, 0)
        io.flush()
        return true
    }

    // ───────────────────────── 指令迴圈 ─────────────────────────

    private fun loop() {
        while (true) {
            command = "Sleep"; info = null
            val p = io.read() ?: return
            if (p.isEmpty()) continue
            val r = Rd(p, 1)
            when (p[0].toInt() and 0xff) {
                0x01 -> return // COM_QUIT
                0x02 -> { // COM_INIT_DB
                    val err = exec.use(String(r.rest(), Charsets.UTF_8))
                    if (err != null) sendErr(err.code, err.state, err.msg) else sendOk(0, 0)
                }
                0x03 -> { // COM_QUERY
                    command = "Query"
                    val sql = String(r.rest(), Charsets.UTF_8)
                    info = sql.take(200)
                    srv.queries.incrementAndGet()
                    runQuery(sql)
                }
                0x04 -> { // COM_FIELD_LIST：回空清單
                    if (deprecateEof) sendOkEof(0) else sendEof(0)
                }
                0x0e -> sendOk(0, 0) // COM_PING
                0x11 -> sendErr(1047, "08S01", "COM_CHANGE_USER is not supported")
                0x1f -> sendOk(0, 0) // COM_RESET_CONNECTION
                0x09 -> sendText("Uptime: ${(System.currentTimeMillis() - srv.startedAt) / 1000}  Threads: ${srv.connectionCount}  Questions: ${srv.queries.get()}") // COM_STATISTICS
                0x16 -> stmtPrepare(String(r.rest(), Charsets.UTF_8))
                0x17 -> { srv.queries.incrementAndGet(); stmtExecute(r) }
                0x18 -> stmtLongData(r)
                0x19 -> exec.stmts.remove(r.i4()) // COM_STMT_CLOSE：不回應
                0x1a -> { exec.stmts[r.i4()]?.longData?.clear(); sendOk(0, 0) } // COM_STMT_RESET
                0x1b -> sendEof(0) // COM_SET_OPTION
                else -> sendErr(1047, "08S01", "Unknown command")
            }
            io.flush()
        }
    }

    private fun runQuery(sql: String) {
        val results = exec.runText(sql)
        for ((k, res) in results.withIndex()) {
            val more = k < results.size - 1
            send(res, more, binary = false)
            if (res is Res.Err) break
        }
    }

    private fun send(res: Res, more: Boolean, binary: Boolean) {
        when (res) {
            is Res.Ok -> sendOk(res.affected, res.lastId, more, res.info)
            is Res.Err -> sendErr(res.code, res.state, res.msg)
            is Res.Rows -> sendRows(res, more, binary)
        }
    }

    // ───────────────────────── 預備語句 ─────────────────────────

    private fun stmtPrepare(sql: String) {
        val st = try { exec.prepare(sql) } catch (e: Exception) {
            sendErr(1064, "42000", e.message ?: "Syntax error"); return
        }
        io.write(Buf().i1(0).i4(st.id).i2(0).i2(st.nParams).i1(0).i2(0).toBytes())
        if (st.nParams > 0) {
            repeat(st.nParams) { io.write(columnDef("?", ColType.VAR_STRING, "")) }
            if (!deprecateEof) sendEof(0)
        }
    }

    private fun stmtLongData(r: Rd) {
        val st = exec.stmts[r.i4()] ?: return
        val param = r.i2()
        st.longData.getOrPut(param) { java.io.ByteArrayOutputStream() }.write(r.rest())
    }

    private fun stmtExecute(r: Rd) {
        val st = exec.stmts[r.i4()] ?: run { sendErr(1243, "HY000", "Unknown prepared statement handler"); return }
        r.i1(); r.i4() // flags, iteration count
        val values = arrayOfNulls<Any?>(st.nParams)
        if (st.nParams > 0) {
            val nullMap = r.bytes((st.nParams + 7) / 8)
            val bound = r.i1()
            if (bound == 1) for (k in 0 until st.nParams) st.types[k] = r.i2()
            for (k in 0 until st.nParams) {
                val isNull = (nullMap[k / 8].toInt() shr (k % 8)) and 1 == 1
                val ld = st.longData[k]
                values[k] = when {
                    ld != null -> {
                        val bytes = ld.toByteArray()
                        val t = st.types[k] and 0xff
                        if (t in 249..252) bytes else String(bytes, Charsets.UTF_8)
                    }
                    isNull -> null
                    else -> readBinaryValue(r, st.types[k])
                }
            }
        }
        st.longData.clear()
        val res = exec.runPrepared(st, values.toList())
        send(res, more = false, binary = true)
    }

    private fun readBinaryValue(r: Rd, typeFlags: Int): Any? {
        val t = typeFlags and 0xff
        val unsigned = typeFlags and 0x8000 != 0
        return when (t) {
            1 -> { val v = r.i1(); if (unsigned) v.toLong() else v.toByte().toLong() }
            2, 13 -> { val v = r.i2(); if (unsigned) v.toLong() else v.toShort().toLong() }
            3, 9 -> { val v = r.i4(); if (unsigned) v.toLong() and 0xffffffffL else v.toLong() }
            8 -> { val v = r.i8(); if (unsigned && v < 0) java.math.BigInteger.valueOf(v).add(java.math.BigInteger.ONE.shiftLeft(64)).toString() else v }
            4 -> java.lang.Float.intBitsToFloat(r.i4()).toDouble()
            5 -> java.lang.Double.longBitsToDouble(r.i8())
            6 -> null
            7, 10, 12 -> {
                val len = r.i1()
                var y = 0; var mo = 0; var d = 0; var h = 0; var mi = 0; var s = 0; var us = 0
                if (len >= 4) { y = r.i2(); mo = r.i1(); d = r.i1() }
                if (len >= 7) { h = r.i1(); mi = r.i1(); s = r.i1() }
                if (len >= 11) us = r.i4()
                if (t == 10) "%04d-%02d-%02d".format(y, mo, d)
                else "%04d-%02d-%02d %02d:%02d:%02d".format(y, mo, d, h, mi, s) + (if (us > 0) ".%06d".format(us) else "")
            }
            11 -> {
                val len = r.i1()
                var neg = false; var days = 0L; var h = 0; var mi = 0; var s = 0
                if (len >= 8) { neg = r.i1() == 1; days = r.i4().toLong(); h = r.i1(); mi = r.i1(); s = r.i1() }
                if (len >= 12) r.i4()
                (if (neg) "-" else "") + "%02d:%02d:%02d".format(days * 24 + h, mi, s)
            }
            249, 250, 251, 252 -> r.lenencBytes().let { b -> if (b.all { it >= 0 }) String(b, Charsets.UTF_8) else b }
            else -> String(r.lenencBytes(), Charsets.UTF_8) // 字串、DECIMAL、JSON…
        }
    }

    // ───────────────────────── 輸出 ─────────────────────────

    private fun status(more: Boolean): Int {
        var s = 0
        if (exec.autocommit) s = s or Status.AUTOCOMMIT
        if (exec.inTransaction) s = s or Status.IN_TRANS
        if (more) s = s or Status.MORE_RESULTS
        return s
    }

    private fun sendOk(affected: Long, lastId: Long, more: Boolean = false, info: String? = null) {
        val b = Buf().i1(0).lenenc(affected).lenenc(lastId).i2(status(more)).i2(0)
        if (info != null) b.str(info)
        io.write(b.toBytes())
    }

    private fun sendOkEof(more: Int) {
        io.write(Buf().i1(0xfe).lenenc(0).lenenc(0).i2(status(more != 0)).i2(0).toBytes())
    }

    private fun sendEof(more: Int) {
        io.write(Buf().i1(0xfe).i2(0).i2(status(more != 0)).toBytes())
    }

    private fun sendErr(code: Int, state: String, msg: String) {
        io.write(Buf().i1(0xff).i2(code).str("#").str(state.padEnd(5, '0').take(5)).str(msg).toBytes())
        io.flush()
    }

    private fun sendText(s: String) = io.write(s.toByteArray(Charsets.UTF_8))

    private fun columnDef(name: String, type: Int, schema: String, table: String = ""): ByteArray {
        val (charset, len, flags, decimals) = when (type) {
            ColType.LONGLONG -> listOf(63, 20, 0x80, 0)
            ColType.DOUBLE -> listOf(63, 22, 0x80, 31)
            ColType.BLOB -> listOf(63, 65535, 0x90, 0)
            else -> listOf(255, 262140, 0, 0)
        }
        return Buf().lenencStr("def").lenencStr(schema).lenencStr(table).lenencStr(table).lenencStr(name).lenencStr(name)
            .lenenc(0x0c).i2(charset).i4(len).i1(type).i2(flags).i1(decimals).i2(0).toBytes()
    }

    private fun sendRows(res: Res.Rows, more: Boolean, binary: Boolean) {
        val n = res.columns.size
        val types = IntArray(n) { c -> columnType(res.rows, c) }
        io.write(Buf().lenenc(n.toLong()).toBytes())
        val schema = exec.currentDb ?: ""
        for (c in 0 until n) io.write(columnDef(res.columns[c], types[c], schema))
        if (!deprecateEof) sendEof(0)
        for (row in res.rows) {
            val b = Buf()
            if (!binary) {
                for (c in 0 until n) {
                    val v = row[c]
                    if (v == null) b.i1(0xfb) else b.lenencBytes(textValue(v))
                }
            } else {
                b.i1(0)
                val nb = ByteArray((n + 7 + 2) / 8)
                for (c in 0 until n) if (row[c] == null) { val bit = c + 2; nb[bit / 8] = (nb[bit / 8].toInt() or (1 shl (bit % 8))).toByte() }
                b.bytes(nb)
                for (c in 0 until n) {
                    val v = row[c] ?: continue
                    when (types[c]) {
                        ColType.LONGLONG -> b.i8((v as Number).toLong())
                        ColType.DOUBLE -> b.i8(java.lang.Double.doubleToLongBits((v as Number).toDouble()))
                        else -> b.lenencBytes(textValue(v))
                    }
                }
            }
            io.write(b.toBytes())
        }
        if (deprecateEof) sendOkEof(if (more) 1 else 0) else sendEof(if (more) 1 else 0)
    }

    private fun columnType(rows: List<Array<Any?>>, c: Int): Int {
        var sawLong = false; var sawDouble = false; var sawText = false; var sawBlob = false
        for (r in rows) {
            when (r[c]) {
                null -> {}
                is Long -> sawLong = true
                is Double -> sawDouble = true
                is ByteArray -> sawBlob = true
                else -> sawText = true
            }
        }
        return when {
            sawBlob -> ColType.BLOB
            sawText -> ColType.VAR_STRING
            sawDouble -> ColType.DOUBLE
            sawLong -> ColType.LONGLONG
            else -> ColType.VAR_STRING
        }
    }

    private fun textValue(v: Any): ByteArray = when (v) {
        is ByteArray -> v
        is Double -> formatDouble(v).toByteArray()
        else -> v.toString().toByteArray(Charsets.UTF_8)
    }

    private fun formatDouble(d: Double): String =
        if (d == Math.floor(d) && !d.isInfinite() && Math.abs(d) < 1e15) d.toLong().toString() else d.toString().replace("E", "e")
}
