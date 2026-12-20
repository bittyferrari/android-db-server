package com.bittyferrari.dbserver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** 前景服務：讓資料庫在 App 切到背景、螢幕關掉時繼續跑。 */
class DbServerService : Service() {

    companion object {
        const val ACTION_START = "com.bittyferrari.dbserver.START"
        const val ACTION_STOP = "com.bittyferrari.dbserver.STOP"
        private const val CHANNEL = "server"
        private const val NOTIF_ID = 1
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var scope: CoroutineScope? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }

        createChannel()
        try {
            ServiceCompat.startForeground(
                this, NOTIF_ID, buildNotification(),
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
            )
        } catch (e: Exception) {
            ServerManager.stopServersNow()
            stopSelf()
            return START_NOT_STICKY
        }

        if (ServerManager.startServersNow().isFailure) {
            shutdown()
            return START_NOT_STICKY
        }
        acquireLocks()

        if (scope == null) {
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { s ->
                s.launch { ServerManager.state.collectLatest { updateNotification() } }
                // 連線數每隔幾秒更新一次
                s.launch { while (true) { delay(5000); updateNotification() } }
            }
        }
        return START_STICKY
    }

    private fun shutdown() {
        ServerManager.stopServersNow()
        releaseLocks()
        scope?.cancel()
        scope = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        ServerManager.stopServersNow()
        releaseLocks()
        scope?.cancel()
        scope = null
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        if (wakeLock == null) {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DBServer::server").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "DBServer::wifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        wifiLock = null
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "伺服器運作中", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "DBServer 在背景執行時顯示"
                    setShowBadge(false)
                }
            )
        }
    }

    private fun updateNotification() {
        if (!ServerManager.state.value.running) return
        val nm = getSystemService(NotificationManager::class.java)
        runCatching { nm.notify(NOTIF_ID, buildNotification()) }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, DbServerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val c = ServerManager.config.value
        val st = ServerManager.state.value
        val ip = ServerManager.primaryIp() ?: "沒有網路連線"
        val parts = ArrayList<String>()
        if (st.mysqlRunning) parts += "MySQL :${c.mysqlPort}（${ServerManager.mysqlConnections()} 連線）"
        if (st.mongoRunning) parts += "MongoDB :${c.mongoPort}（${ServerManager.mongoConnections()} 連線）"
        val text = "$ip\n" + parts.joinToString("\n")
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("DBServer 執行中")
            .setContentText(ip)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .addAction(0, "停止", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
