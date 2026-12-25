package com.bittyferrari.dbserver.core

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

data class LogEvent(
    val time: Long,
    val kind: Kind,
    /** "MySQL" 或 "MongoDB" */
    val server: String,
    val text: LogText,
    /** text 的參數；null 代表沒有名稱的客戶端 */
    val args: List<String?> = emptyList(),
    val remote: String = "",
) {
    enum class Kind { CONNECT, DISCONNECT, AUTH_FAIL, DENIED, WRITE, ERROR, INFO }
}

/** 紀錄的內容。core 不依賴 Android，所以只記是哪一種訊息，顯示時（LogScreen）才轉成目前語言的文字。 */
enum class LogText {
    /** 不用翻譯的原文，例如 SQL */
    RAW,
    /** port */
    SERVER_STARTED,
    DENIED_NOT_LAN,
    /** 帳號 */
    CONNECTED,
    /** 帳號、資料庫或客戶端名稱 */
    CONNECTED_DETAIL,
    /** 帳號 */
    DISCONNECTED,
    /** 錯誤訊息 */
    CONNECTION_ERROR,
    /** 帳號 */
    AUTH_FAILED,
    /** 指令、錯誤訊息 */
    COMMAND_FAILED,
    /** 資料庫 */
    DB_CREATED,
    /** 資料庫 */
    DB_DROPPED,
    /** 資料庫.集合 */
    COLLECTION_DROPPED,
}

fun interface EventSink {
    fun emit(e: LogEvent)
}

data class ServerConfig(
    val mysqlEnabled: Boolean = true,
    val mysqlPort: Int = 3306,
    val mysqlUser: String = "root",
    val mysqlPassword: String = "",
    val mongoEnabled: Boolean = true,
    val mongoPort: Int = 27017,
    val mongoUser: String = "admin",
    val mongoPassword: String = "",
    /** 只接受區網（私有 IP）來的連線 */
    val lanOnly: Boolean = true,
    /** 把每一條寫入語句記到紀錄裡 */
    val logWrites: Boolean = false,
)

object NetCheck {
    /** 是否是區網 / 本機位址：10.x、172.16-31.x、192.168.x、127.x、169.254.x、100.64/10、IPv6 ULA / link-local */
    fun isLocal(a: InetAddress): Boolean {
        if (a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress) return true
        if (a is Inet4Address) {
            val b = a.address
            val b0 = b[0].toInt() and 0xff
            val b1 = b[1].toInt() and 0xff
            if (b0 == 100 && b1 in 64..127) return true // CGNAT，例如 Tailscale
        }
        if (a is Inet6Address) {
            val b0 = a.address[0].toInt() and 0xff
            if (b0 and 0xfe == 0xfc) return true // fc00::/7
            if (a.isIPv4CompatibleAddress) return true
        }
        return false
    }
}

fun hex(b: ByteArray): String {
    val sb = StringBuilder(b.size * 2)
    for (x in b) {
        val v = x.toInt() and 0xff
        sb.append("0123456789abcdef"[v shr 4]).append("0123456789abcdef"[v and 15])
    }
    return sb.toString()
}

fun unhex(s: String): ByteArray {
    val t = if (s.length % 2 == 1) "0$s" else s
    return ByteArray(t.length / 2) { i -> t.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}

/** 資料庫名稱只允許英數字、底線、連字號、$，避免奇怪的檔名。 */
fun validDbName(name: String): Boolean =
    name.isNotEmpty() && name.length <= 64 && name.all { it.isLetterOrDigit() && it.code < 128 || it == '_' || it == '-' || it == '$' }
