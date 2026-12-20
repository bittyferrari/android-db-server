package com.bittyferrari.dbserver.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bittyferrari.dbserver.ServerManager

@Composable
fun SettingsScreen(modifier: Modifier = Modifier, onAbout: () -> Unit) {
    val ctx = LocalContext.current
    val config by ServerManager.config.collectAsState()

    var myOn by remember(config) { mutableStateOf(config.mysqlEnabled) }
    var myPort by remember(config) { mutableStateOf(config.mysqlPort.toString()) }
    var myUser by remember(config) { mutableStateOf(config.mysqlUser) }
    var myPass by remember(config) { mutableStateOf(config.mysqlPassword) }
    var mgOn by remember(config) { mutableStateOf(config.mongoEnabled) }
    var mgPort by remember(config) { mutableStateOf(config.mongoPort.toString()) }
    var mgUser by remember(config) { mutableStateOf(config.mongoUser) }
    var mgPass by remember(config) { mutableStateOf(config.mongoPassword) }
    var lanOnly by remember(config) { mutableStateOf(config.lanOnly) }
    var logWrites by remember(config) { mutableStateOf(config.logWrites) }
    var showPass by remember { mutableStateOf(false) }

    fun portOk(s: String) = s.toIntOrNull()?.let { it in 1024..65535 } == true
    val portsOk = portOk(myPort) && portOk(mgPort) && myPort != mgPort
    val usersOk = myUser.isNotBlank() && mgUser.isNotBlank()
    val changed = myOn != config.mysqlEnabled || myPort != config.mysqlPort.toString() || myUser != config.mysqlUser || myPass != config.mysqlPassword ||
        mgOn != config.mongoEnabled || mgPort != config.mongoPort.toString() || mgUser != config.mongoUser || mgPass != config.mongoPassword ||
        lanOnly != config.lanOnly || logWrites != config.logWrites

    Column(
        modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("設定", fontSize = 26.sp, fontWeight = FontWeight.Bold)

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SwitchRow("MySQL", myOn) { myOn = it }
                if (myOn) ServerFields(myPort, { myPort = it }, myUser, { myUser = it }, myPass, { myPass = it }, showPass, { showPass = !showPass }, portOk(myPort))
            }
        }
        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SwitchRow("MongoDB", mgOn) { mgOn = it }
                if (mgOn) ServerFields(mgPort, { mgPort = it }, mgUser, { mgUser = it }, mgPass, { mgPass = it }, showPass, { showPass = !showPass }, portOk(mgPort))
            }
        }
        if (myPort == mgPort) Text("兩個伺服器不能用同一個 port", color = MaterialTheme.colorScheme.error)

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SwitchRow("只允許區網連線", lanOnly, "拒絕不是 192.168.x.x、10.x.x.x 等私有位址的連線") { lanOnly = it }
                HorizontalDivider()
                SwitchRow("記錄每一次寫入", logWrites, "把 INSERT / UPDATE 等寫入記到「紀錄」頁（除錯用）") { logWrites = it }
            }
        }

        Text(
            "連線沒有加密（不支援 SSL/TLS），同一個網路裡的人理論上看得到傳輸內容。請只在信任的網路使用，並設定這裡專用的密碼。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = changed && portsOk && usersOk, onClick = {
                ServerManager.saveConfig(ctx, config.copy(
                    mysqlEnabled = myOn, mysqlPort = myPort.toInt(), mysqlUser = myUser.trim(), mysqlPassword = myPass,
                    mongoEnabled = mgOn, mongoPort = mgPort.toInt(), mongoUser = mgUser.trim(), mongoPassword = mgPass,
                    lanOnly = lanOnly, logWrites = logWrites,
                ))
                toast(ctx, "已儲存")
            }) { Text("儲存") }
            if (changed) TextButton(onClick = {
                myOn = config.mysqlEnabled; myPort = config.mysqlPort.toString(); myUser = config.mysqlUser; myPass = config.mysqlPassword
                mgOn = config.mongoEnabled; mgPort = config.mongoPort.toString(); mgUser = config.mongoUser; mgPass = config.mongoPassword
                lanOnly = config.lanOnly; logWrites = config.logWrites
            }) { Text("取消") }
        }

        OutlinedButton(onClick = onAbout, modifier = Modifier.fillMaxWidth()) { Text("關於與開源授權") }
    }
}

@Composable
private fun ServerFields(
    port: String, onPort: (String) -> Unit,
    user: String, onUser: (String) -> Unit,
    pass: String, onPass: (String) -> Unit,
    showPass: Boolean, togglePass: () -> Unit,
    portValid: Boolean,
) {
    OutlinedTextField(
        value = port, onValueChange = { onPort(it.filter(Char::isDigit).take(5)) }, label = { Text("Port") }, singleLine = true,
        isError = !portValid, supportingText = { if (!portValid) Text("請用 1024 到 65535") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(value = user, onValueChange = { onUser(it.trim()) }, label = { Text("帳號") }, singleLine = true, isError = user.isBlank(), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(
        value = pass, onValueChange = onPass, label = { Text("密碼") }, singleLine = true,
        supportingText = { if (pass.isEmpty()) Text("留空 = 不需要密碼（不建議）", color = MaterialTheme.colorScheme.error) },
        visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = { TextButton(onClick = togglePass) { Text(if (showPass) "隱藏" else "顯示") } },
        modifier = Modifier.fillMaxWidth(),
    )
}
