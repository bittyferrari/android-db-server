package com.bittyferrari.dbserver

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import com.bittyferrari.dbserver.core.LogEvent
import com.bittyferrari.dbserver.core.ServerConfig
import com.bittyferrari.dbserver.core.mongo.MongoServer
import com.bittyferrari.dbserver.core.mongo.MongoStore
import com.bittyferrari.dbserver.core.mysql.MySqlCatalog
import com.bittyferrari.dbserver.core.mysql.MySqlServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

data class NetAddress(val iface: String, val ip: String)

/** 之後才依目前語言轉成文字的訊息 */
class UiMessage(@StringRes private val id: Int, private vararg val args: Any) {
    fun text(context: Context): String = context.getString(id, *args)
}

data class ServerState(
    val running: Boolean = false,
    val mysqlRunning: Boolean = false,
    val mongoRunning: Boolean = false,
    val errors: List<UiMessage> = emptyList(),
    val addresses: List<NetAddress> = emptyList(),
)

/** App 全域狀態：設定、兩個伺服器、紀錄。 */
object ServerManager {
    private lateinit var prefs: SharedPreferences
    lateinit var mysqlCatalog: MySqlCatalog
        private set
    lateinit var mongoStore: MongoStore
        private set
    lateinit var dataDir: File
        private set

    private val _config = MutableStateFlow(ServerConfig())
    val config: StateFlow<ServerConfig> = _config.asStateFlow()

    private val _state = MutableStateFlow(ServerState())
    val state: StateFlow<ServerState> = _state.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEvent>>(emptyList())
    val logs: StateFlow<List<LogEvent>> = _logs.asStateFlow()

    /** 資料庫 / 表格有增減時 +1，讓「資料」頁重新讀取 */
    private val _dataVersion = MutableStateFlow(0)
    val dataVersion: StateFlow<Int> = _dataVersion.asStateFlow()

    @Volatile var mysql: MySqlServer? = null
        private set
    @Volatile var mongo: MongoServer? = null
        private set

    fun init(context: Context) {
        val app = context.applicationContext
        AppLocale.migrate(app)
        prefs = app.getSharedPreferences("dbserver", Context.MODE_PRIVATE)
        dataDir = File(app.filesDir, "databases-dbserver")
        mysqlCatalog = MySqlCatalog(File(dataDir, "mysql"), AndroidSqlite)
        mongoStore = MongoStore(File(dataDir, "mongo"), AndroidSqlite)
        // 第一次開啟時產生隨機密碼，避免同網路的人直接連進來
        if (!prefs.contains("mysqlPassword")) {
            prefs.edit().putString("mysqlPassword", randomPassword()).putString("mongoPassword", randomPassword()).apply()
        }
        _config.value = loadConfig()
        refreshAddresses()
    }

    private fun randomPassword(): String {
        val chars = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val r = SecureRandom()
        return (1..10).map { chars[r.nextInt(chars.length)] }.joinToString("")
    }

    private fun loadConfig() = ServerConfig(
        mysqlEnabled = prefs.getBoolean("mysqlEnabled", true),
        mysqlPort = prefs.getInt("mysqlPort", 3306),
        mysqlUser = prefs.getString("mysqlUser", "root") ?: "root",
        mysqlPassword = prefs.getString("mysqlPassword", "") ?: "",
        mongoEnabled = prefs.getBoolean("mongoEnabled", true),
        mongoPort = prefs.getInt("mongoPort", 27017),
        mongoUser = prefs.getString("mongoUser", "admin") ?: "admin",
        mongoPassword = prefs.getString("mongoPassword", "") ?: "",
        lanOnly = prefs.getBoolean("lanOnly", true),
        logWrites = prefs.getBoolean("logWrites", false),
    )

    /** 存設定；port 或開關變了而伺服器正在跑，就重新啟動。 */
    fun saveConfig(context: Context, c: ServerConfig) {
        val old = _config.value
        prefs.edit()
            .putBoolean("mysqlEnabled", c.mysqlEnabled).putInt("mysqlPort", c.mysqlPort)
            .putString("mysqlUser", c.mysqlUser).putString("mysqlPassword", c.mysqlPassword)
            .putBoolean("mongoEnabled", c.mongoEnabled).putInt("mongoPort", c.mongoPort)
            .putString("mongoUser", c.mongoUser).putString("mongoPassword", c.mongoPassword)
            .putBoolean("lanOnly", c.lanOnly).putBoolean("logWrites", c.logWrites)
            .apply()
        _config.value = c
        mysql?.config = c
        mongo?.config = c
        val restart = old.mysqlPort != c.mysqlPort || old.mongoPort != c.mongoPort ||
            old.mysqlEnabled != c.mysqlEnabled || old.mongoEnabled != c.mongoEnabled
        if (restart && _state.value.running) {
            stopServersNow()
            if (startServersNow().isFailure) stop(context)
        }
    }

    fun start(context: Context) {
        _state.update { it.copy(errors = emptyList()) }
        ContextCompat.startForegroundService(context, Intent(context, DbServerService::class.java).setAction(DbServerService.ACTION_START))
    }

    fun stop(context: Context) {
        context.startService(Intent(context, DbServerService::class.java).setAction(DbServerService.ACTION_STOP))
    }

    // ── 給 Service 用 ─────────────────────────────

    @Synchronized
    internal fun startServersNow(): Result<Unit> {
        if (_state.value.running) return Result.success(Unit)
        val c = _config.value
        if (!c.mysqlEnabled && !c.mongoEnabled) {
            _state.update { it.copy(errors = listOf(UiMessage(R.string.err_none_enabled))) }
            return Result.failure(IllegalStateException("nothing enabled"))
        }
        val errors = ArrayList<UiMessage>()
        if (c.mysqlEnabled) {
            val s = MySqlServer(mysqlCatalog, c, ::addLog, ::dataChanged)
            try { s.start(); mysql = s } catch (e: Exception) { errors += portError("MySQL", c.mysqlPort, e) }
        }
        if (c.mongoEnabled) {
            val s = MongoServer(mongoStore, c, ::addLog, ::dataChanged)
            try { s.start(); mongo = s } catch (e: Exception) { errors += portError("MongoDB", c.mongoPort, e) }
        }
        val any = mysql != null || mongo != null
        refreshAddresses()
        _state.update {
            it.copy(running = any, mysqlRunning = mysql != null, mongoRunning = mongo != null, errors = errors)
        }
        return if (any) Result.success(Unit) else Result.failure(IllegalStateException("start failed"))
    }

    private fun portError(name: String, port: Int, e: Exception) =
        if (e is java.net.BindException) UiMessage(R.string.err_port_in_use, name, port.toString())
        else UiMessage(R.string.err_start_failed, name, e.message ?: e.toString())

    @Synchronized
    internal fun stopServersNow() {
        mysql?.stop(); mysql = null
        mongo?.stop(); mongo = null
        _state.update { it.copy(running = false, mysqlRunning = false, mongoRunning = false) }
    }

    // ── 其他 ─────────────────────────────────────

    fun dataChanged() { _dataVersion.update { it + 1 } }

    fun addLog(e: LogEvent) {
        _logs.update { (listOf(e) + it).take(500) }
    }

    fun clearLogs() { _logs.value = emptyList() }

    fun refreshAddresses() {
        val list = ArrayList<NetAddress>()
        runCatching {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        list += NetAddress(ni.name, addr.hostAddress ?: continue)
                    }
                }
            }
        }
        list.sortBy {
            when {
                it.iface.startsWith("wlan") -> 0
                it.iface.startsWith("ap") || it.iface.startsWith("swlan") -> 1
                it.iface.startsWith("eth") || it.iface.startsWith("tun") -> 2
                it.iface.startsWith("rmnet") || it.iface.startsWith("ccmni") -> 9
                else -> 5
            }
        }
        _state.update { it.copy(addresses = list) }
    }

    fun primaryIp(): String? = _state.value.addresses.firstOrNull()?.ip

    fun interfaceLabel(context: Context, iface: String) = when {
        iface.startsWith("wlan") -> "Wi-Fi"
        iface.startsWith("ap") || iface.startsWith("swlan") -> context.getString(R.string.iface_hotspot)
        iface.startsWith("tun") -> "VPN"
        iface.startsWith("eth") -> context.getString(R.string.iface_ethernet)
        iface.startsWith("rmnet") || iface.startsWith("ccmni") -> context.getString(R.string.iface_mobile)
        else -> iface
    }

    fun mysqlConnections() = mysql?.connectionCount ?: 0
    fun mongoConnections() = mongo?.connectionCount ?: 0
}
