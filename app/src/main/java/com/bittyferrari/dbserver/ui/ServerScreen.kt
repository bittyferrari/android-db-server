package com.bittyferrari.dbserver.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bittyferrari.dbserver.ServerManager
import kotlinx.coroutines.delay
import java.net.URLEncoder

@Composable
fun ServerScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val state by ServerManager.state.collectAsState()
    val config by ServerManager.config.collectAsState()
    var showPass by remember { mutableStateOf(false) }

    // 連線數每兩秒更新
    var myConn by remember { mutableIntStateOf(0) }
    var mgConn by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.running) {
        while (state.running) {
            myConn = ServerManager.mysqlConnections(); mgConn = ServerManager.mongoConnections()
            delay(2000)
        }
    }

    Column(
        modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("DBServer", fontSize = 26.sp, fontWeight = FontWeight.Bold)

        // ── 狀態 ──
        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (state.running) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            ),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(if (state.running) Color(0xFF2E9E6B) else Color(0xFF9AA0A6))
                    Spacer(Modifier.width(8.dp))
                    Text(if (state.running) "執行中" else "已停止", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (state.running) {
                        Button(onClick = { ServerManager.stop(ctx) }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("停止") }
                    } else {
                        Button(onClick = { ServerManager.start(ctx) }) { Text("啟動") }
                    }
                }
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (config.mysqlEnabled) ServerLine("MySQL", config.mysqlPort, state.mysqlRunning, myConn)
                if (config.mongoEnabled) ServerLine("MongoDB", config.mongoPort, state.mongoRunning, mgConn)
                if (state.addresses.isEmpty()) {
                    Text("找不到網路連線。請連上 Wi-Fi 或開啟熱點。")
                } else {
                    Text("手機的位址：", style = MaterialTheme.typography.bodyMedium)
                    for (a in state.addresses) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(ServerManager.interfaceLabel(a.iface), style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(72.dp))
                            CopyRow(a.ip, Modifier.weight(1f))
                        }
                    }
                }
                Text("電腦和手機要連在同一個 Wi-Fi（或電腦連手機的熱點）。", style = MaterialTheme.typography.bodySmall)
            }
        }

        val ip = ServerManager.primaryIp() ?: "手機IP"
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        fun mask(s: String) = if (showPass) s else "•".repeat(minOf(s.length, 8))

        // ── MySQL ──
        if (config.mysqlEnabled) {
            Card {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("MySQL 連線方式", fontWeight = FontWeight.SemiBold)
                    InfoLine("主機", ip); InfoLine("Port", config.mysqlPort.toString()); InfoLine("帳號", config.mysqlUser)
                    PasswordLine(config.mysqlPassword, showPass) { showPass = !showPass }
                    Spacer(Modifier.height(4.dp))
                    Text("命令列", style = MaterialTheme.typography.labelMedium)
                    CopyRow("mysql -h $ip -P ${config.mysqlPort} -u ${config.mysqlUser} -p")
                    Text("連線網址（Node.js、Prisma、DBeaver…）", style = MaterialTheme.typography.labelMedium)
                    val url = "mysql://${enc(config.mysqlUser)}:${enc(config.mysqlPassword)}@$ip:${config.mysqlPort}/"
                    CopyRow(url, display = "mysql://${config.mysqlUser}:${mask(config.mysqlPassword)}@$ip:${config.mysqlPort}/")
                    Text("JDBC（Java / Android Studio）", style = MaterialTheme.typography.labelMedium)
                    CopyRow("jdbc:mysql://$ip:${config.mysqlPort}/?useSSL=false&allowPublicKeyRetrieval=true")
                    Text("不支援 SSL：客戶端若預設要求加密，請設定 ssl-mode=DISABLED 或 useSSL=false。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        // ── MongoDB ──
        if (config.mongoEnabled) {
            Card {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("MongoDB 連線方式", fontWeight = FontWeight.SemiBold)
                    InfoLine("主機", ip); InfoLine("Port", config.mongoPort.toString()); InfoLine("帳號", config.mongoUser)
                    PasswordLine(config.mongoPassword, showPass) { showPass = !showPass }
                    Spacer(Modifier.height(4.dp))
                    val cred = if (config.mongoPassword.isEmpty()) "" else "${enc(config.mongoUser)}:${enc(config.mongoPassword)}@"
                    val credShown = if (config.mongoPassword.isEmpty()) "" else "${config.mongoUser}:${mask(config.mongoPassword)}@"
                    Text("連線字串（Compass、Node.js、Python…）", style = MaterialTheme.typography.labelMedium)
                    CopyRow("mongodb://$cred$ip:${config.mongoPort}/", display = "mongodb://$credShown$ip:${config.mongoPort}/")
                    Text("mongosh", style = MaterialTheme.typography.labelMedium)
                    CopyRow("mongosh \"mongodb://$cred$ip:${config.mongoPort}/\"", display = "mongosh \"mongodb://$credShown$ip:${config.mongoPort}/\"")
                }
            }
        }

        TextButton(onClick = {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }) { Text("背景常被系統關掉？到電池最佳化設定把 DBServer 設為「不限制」") }

        Text(
            "資料存在 App 內部空間。解除安裝 App 會一起刪除，重要資料請記得備份（例如用 mysqldump 或 mongodump）。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ServerLine(name: String, port: Int, running: Boolean, conns: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Dot(if (running) Color(0xFF2E9E6B) else Color(0xFF9AA0A6))
        Spacer(Modifier.width(8.dp))
        Text("$name  ·  port $port", modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
        if (running) Text("$conns 個連線", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row {
        Text(label, modifier = Modifier.width(64.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun PasswordLine(pass: String, show: Boolean, toggle: () -> Unit) {
    val ctx = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("密碼", modifier = Modifier.width(64.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            when { pass.isEmpty() -> "（未設定，任何人都能連）"; show -> pass; else -> "•".repeat(8) },
            fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f),
            color = if (pass.isEmpty()) MaterialTheme.colorScheme.error else Color.Unspecified,
        )
        if (pass.isNotEmpty()) {
            TextButton(onClick = toggle) { Text(if (show) "隱藏" else "顯示") }
            TextButton(onClick = { copyText(ctx, pass) }) { Text("複製") }
        }
    }
}
