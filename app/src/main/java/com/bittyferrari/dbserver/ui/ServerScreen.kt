package com.bittyferrari.dbserver.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bittyferrari.dbserver.R
import com.bittyferrari.dbserver.ServerManager
import com.bittyferrari.dbserver.ServerState
import com.bittyferrari.dbserver.core.ServerConfig
import kotlinx.coroutines.delay
import java.net.URLEncoder

@Composable
fun ServerScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val state by ServerManager.state.collectAsState()
    val config by ServerManager.config.collectAsState()

    // 連線數每兩秒更新
    var myConn by remember { mutableIntStateOf(0) }
    var mgConn by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.running) {
        while (state.running) {
            myConn = ServerManager.mysqlConnections(); mgConn = ServerManager.mongoConnections()
            delay(2000)
        }
    }

    ScreenColumn(stringResource(R.string.app_name), modifier) {
        StatusPanel(state, config, myConn, mgConn, onStart = { ServerManager.start(ctx) }, onStop = { ServerManager.stop(ctx) })
        for (e in state.errors) ErrorPanel(e.text(ctx))
        if (config.mysqlEnabled || config.mongoEnabled) ConnectionPanel(config)
        Panel(spacing = 8.dp) {
            HintRow(R.drawable.ic_battery, stringResource(R.string.battery_hint)) {
                runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            HintRow(R.drawable.ic_info, stringResource(R.string.storage_hint))
        }
    }
}

// ───────────────────────── 狀態 ─────────────────────────

/** 最上面的大區塊：執行中用品牌漸層，停止時是中性色，遠遠看就知道狀態 */
@Composable
private fun StatusPanel(state: ServerState, config: ServerConfig, myConn: Int, mgConn: Int, onStart: () -> Unit, onStop: () -> Unit) {
    val on = state.running
    Surface(
        shape = RoundedCornerShape(28.dp), modifier = Modifier.fillMaxWidth(),
        color = if (on) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (on) Color.White else MaterialTheme.colorScheme.onSurface,
    ) {
        Column((if (on) Modifier.background(Brand.gradient) else Modifier).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(10.dp).background(if (on) Brand.amber else MaterialTheme.colorScheme.outline, CircleShape))
                Text(stringResource(if (on) R.string.status_running else R.string.status_stopped), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }

            Addresses(state)

            if (on) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.mysqlRunning) ServerTile("MySQL", config.mysqlPort, myConn, Modifier.weight(1f))
                if (state.mongoRunning) ServerTile("MongoDB", config.mongoPort, mgConn, Modifier.weight(1f))
            } else Text(stringResource(R.string.stopped_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

            Button(
                onClick = if (on) onStop else onStart, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                colors = if (on) ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = 0.16f), contentColor = Color.White) else ButtonDefaults.buttonColors(),
            ) {
                AppIcon(if (on) R.drawable.ic_stop else R.drawable.ic_start, size = 22.dp)
                Text(stringResource(if (on) R.string.stop else R.string.start), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

/** 第一個位址放大顯示，其他的（熱點、VPN…）列在下面 */
@Composable
private fun Addresses(state: ServerState) {
    val ctx = LocalContext.current
    val main = state.addresses.firstOrNull()
    if (main == null) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AppIcon(R.drawable.ic_wifi_off)
            Text(stringResource(R.string.no_network_hint), modifier = Modifier.weight(1f))
        }
        return
    }
    val soft = LocalContentColor.current.copy(alpha = 0.78f)
    Column {
        Text(ServerManager.interfaceLabel(ctx, main.iface), style = MaterialTheme.typography.labelLarge, color = soft)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(main.ip, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.weight(1f))
            IconButton(onClick = { copyText(ctx, main.ip) }) { AppIcon(R.drawable.ic_copy, description = stringResource(R.string.copy_address), size = 22.dp) }
        }
        for (a in state.addresses.drop(1)) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(ServerManager.interfaceLabel(ctx, a.iface), style = MaterialTheme.typography.bodyMedium, color = soft, modifier = Modifier.width(112.dp))
            Text(a.ip, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { copyText(ctx, a.ip) }) { AppIcon(R.drawable.ic_copy, description = stringResource(R.string.copy_address), size = 18.dp) }
        }
    }
}

@Composable
private fun ServerTile(name: String, port: Int, conns: Int, modifier: Modifier) {
    Column(modifier.background(Color.White.copy(alpha = 0.12f), RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 12.dp)) {
        Text(name, style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.85f))
        Text(port.toString(), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Text(pluralStringResource(R.plurals.connections, conns, conns), style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ───────────────────────── 連線資訊 ─────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConnectionPanel(config: ServerConfig) {
    var showPass by remember { mutableStateOf(false) }
    var choice by rememberSaveable { mutableStateOf("MySQL") }
    val engines = listOfNotNull("MySQL".takeIf { config.mysqlEnabled }, "MongoDB".takeIf { config.mongoEnabled })
    val engine = if (choice in engines) choice else engines.first()

    val ip = ServerManager.primaryIp() ?: stringResource(R.string.ip_placeholder)
    fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    fun mask(s: String) = if (showPass) s else "•".repeat(minOf(s.length, 8))

    Panel(spacing = 14.dp) {
        PanelTitle(stringResource(R.string.connection_info))
        if (engines.size > 1) SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            engines.forEachIndexed { i, name ->
                SegmentedButton(selected = name == engine, onClick = { choice = name }, shape = SegmentedButtonDefaults.itemShape(i, engines.size)) { Text(name) }
            }
        }

        if (engine == "MySQL") {
            Fields(ip, config.mysqlPort, config.mysqlUser, config.mysqlPassword, showPass) { showPass = !showPass }
            CopyBlock("mysql -h $ip -P ${config.mysqlPort} -u ${config.mysqlUser} -p", stringResource(R.string.label_cli))
            CopyBlock(
                "mysql://${enc(config.mysqlUser)}:${enc(config.mysqlPassword)}@$ip:${config.mysqlPort}/", stringResource(R.string.label_url),
                display = "mysql://${config.mysqlUser}:${mask(config.mysqlPassword)}@$ip:${config.mysqlPort}/",
            )
            CopyBlock("jdbc:mysql://$ip:${config.mysqlPort}/?useSSL=false&allowPublicKeyRetrieval=true", "JDBC (Java / Android Studio)")
            HintRow(R.drawable.ic_info, stringResource(R.string.ssl_hint))
        } else {
            Fields(ip, config.mongoPort, config.mongoUser, config.mongoPassword, showPass) { showPass = !showPass }
            val noPass = config.mongoPassword.isEmpty()
            val cred = if (noPass) "" else "${enc(config.mongoUser)}:${enc(config.mongoPassword)}@"
            val shown = if (noPass) "" else "${config.mongoUser}:${mask(config.mongoPassword)}@"
            CopyBlock("mongodb://$cred$ip:${config.mongoPort}/", stringResource(R.string.label_conn_string), display = "mongodb://$shown$ip:${config.mongoPort}/")
            CopyBlock("mongosh \"mongodb://$cred$ip:${config.mongoPort}/\"", "mongosh", display = "mongosh \"mongodb://$shown$ip:${config.mongoPort}/\"")
        }
        HintRow(R.drawable.ic_wifi, stringResource(R.string.same_wifi_hint))
    }
}

@Composable
private fun Fields(ip: String, port: Int, user: String, pass: String, showPass: Boolean, toggle: () -> Unit) {
    Column {
        FieldRow(stringResource(R.string.field_host), ip) { CopyButton(ip) }
        FieldRow(stringResource(R.string.field_port), port.toString()) { CopyButton(port.toString()) }
        FieldRow(stringResource(R.string.field_user), user) { CopyButton(user) }
        if (pass.isEmpty()) FieldRow(stringResource(R.string.field_password), stringResource(R.string.password_not_set), warning = true) {}
        else FieldRow(stringResource(R.string.field_password), if (showPass) pass else "•".repeat(8)) {
            IconButton(onClick = toggle) {
                AppIcon(if (showPass) R.drawable.ic_hide else R.drawable.ic_show, description = stringResource(if (showPass) R.string.hide else R.string.show), size = 20.dp, tint = MaterialTheme.colorScheme.primary)
            }
            CopyButton(pass)
        }
    }
}

@Composable
private fun FieldRow(label: String, value: String, warning: Boolean = false, actions: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(dimensionResource(R.dimen.info_label_width)))
        if (warning) Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        else Text(value, fontFamily = FontFamily.Monospace, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Row(Modifier.height(44.dp), verticalAlignment = Alignment.CenterVertically) { actions() }
    }
}
