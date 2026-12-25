package com.bittyferrari.dbserver.ui

import android.app.Activity
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.bittyferrari.dbserver.AppLocale
import com.bittyferrari.dbserver.R
import com.bittyferrari.dbserver.ServerManager

@Composable
fun SettingsScreen(modifier: Modifier = Modifier, onAbout: () -> Unit) {
    val ctx = LocalContext.current
    val config by ServerManager.config.collectAsState()

    // rememberSaveable：換語言會重建畫面，還沒儲存的修改要留著
    var myOn by rememberSaveable(config) { mutableStateOf(config.mysqlEnabled) }
    var myPort by rememberSaveable(config) { mutableStateOf(config.mysqlPort.toString()) }
    var myUser by rememberSaveable(config) { mutableStateOf(config.mysqlUser) }
    var myPass by rememberSaveable(config) { mutableStateOf(config.mysqlPassword) }
    var mgOn by rememberSaveable(config) { mutableStateOf(config.mongoEnabled) }
    var mgPort by rememberSaveable(config) { mutableStateOf(config.mongoPort.toString()) }
    var mgUser by rememberSaveable(config) { mutableStateOf(config.mongoUser) }
    var mgPass by rememberSaveable(config) { mutableStateOf(config.mongoPassword) }
    var lanOnly by rememberSaveable(config) { mutableStateOf(config.lanOnly) }
    var logWrites by rememberSaveable(config) { mutableStateOf(config.logWrites) }
    var showPass by remember { mutableStateOf(false) }

    fun portOk(s: String) = s.toIntOrNull()?.let { it in 1024..65535 } == true
    val portsOk = portOk(myPort) && portOk(mgPort) && myPort != mgPort
    val usersOk = myUser.isNotBlank() && mgUser.isNotBlank()
    val changed = myOn != config.mysqlEnabled || myPort != config.mysqlPort.toString() || myUser != config.mysqlUser || myPass != config.mysqlPassword ||
        mgOn != config.mongoEnabled || mgPort != config.mongoPort.toString() || mgUser != config.mongoUser || mgPass != config.mongoPassword ||
        lanOnly != config.lanOnly || logWrites != config.logWrites

    fun save() {
        ServerManager.saveConfig(ctx, config.copy(
            mysqlEnabled = myOn, mysqlPort = myPort.toInt(), mysqlUser = myUser.trim(), mysqlPassword = myPass,
            mongoEnabled = mgOn, mongoPort = mgPort.toInt(), mongoUser = mgUser.trim(), mongoPassword = mgPass,
            lanOnly = lanOnly, logWrites = logWrites,
        ))
        toast(ctx, ctx.getString(R.string.saved))
    }
    fun discard() {
        myOn = config.mysqlEnabled; myPort = config.mysqlPort.toString(); myUser = config.mysqlUser; myPass = config.mysqlPassword
        mgOn = config.mongoEnabled; mgPort = config.mongoPort.toString(); mgUser = config.mongoUser; mgPass = config.mongoPassword
        lanOnly = config.lanOnly; logWrites = config.logWrites
    }

    Column(modifier.fillMaxSize()) {
        ScreenColumn(stringResource(R.string.nav_settings), Modifier.weight(1f)) {
            LanguageCard()
            Panel {
                SwitchRow("MySQL", myOn, title = true) { myOn = it }
                AnimatedVisibility(myOn) { ServerFields(myPort, { myPort = it }, myUser, { myUser = it }, myPass, { myPass = it }, showPass, { showPass = !showPass }, portOk(myPort)) }
            }
            Panel {
                SwitchRow("MongoDB", mgOn, title = true) { mgOn = it }
                AnimatedVisibility(mgOn) { ServerFields(mgPort, { mgPort = it }, mgUser, { mgUser = it }, mgPass, { mgPass = it }, showPass, { showPass = !showPass }, portOk(mgPort)) }
            }
            if (myPort == mgPort) ErrorPanel(stringResource(R.string.error_same_port))
            Panel(spacing = 16.dp) {
                PanelTitle(stringResource(R.string.section_security))
                SwitchRow(stringResource(R.string.lan_only), lanOnly, stringResource(R.string.lan_only_sub)) { lanOnly = it }
                SwitchRow(stringResource(R.string.log_writes), logWrites, stringResource(R.string.log_writes_sub)) { logWrites = it }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                HintRow(R.drawable.ic_lock, stringResource(R.string.no_encryption_hint))
            }
            NavRow(R.drawable.ic_info, stringResource(R.string.about_button), onClick = onAbout)
        }
        AnimatedVisibility(changed) { SaveBar(enabled = portsOk && usersOk, onSave = ::save, onDiscard = ::discard) }
    }
}

/** 有修改時才從底部出現，不用捲到最下面找「儲存」 */
@Composable
private fun SaveBar(enabled: Boolean, onSave: () -> Unit, onDiscard: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.unsaved_changes), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onDiscard) { Text(stringResource(R.string.cancel)) }
            Button(enabled = enabled, onClick = onSave) { Text(stringResource(R.string.save)) }
        }
    }
}

/** 可以點進去的一列 */
@Composable
private fun NavRow(@DrawableRes icon: Int, label: String, value: String? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, color = MaterialTheme.colorScheme.surfaceContainerLow, shape = PanelShape, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            AppIcon(icon, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(label)
                if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AppIcon(R.drawable.ic_next, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun LanguageCard() {
    val ctx = LocalContext.current
    val current = AppLocale.current(ctx)
    var choosing by rememberSaveable { mutableStateOf(false) }
    val system = stringResource(R.string.language_system)
    val currentName = if (current.isEmpty()) system else AppLocale.languages.firstOrNull { it.first == current }?.second ?: current

    NavRow(R.drawable.ic_language, stringResource(R.string.language), currentName) { choosing = true }

    if (choosing) AlertDialog(
        onDismissRequest = { choosing = false },
        title = { Text(stringResource(R.string.language)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for ((tag, name) in listOf("" to system) + AppLocale.languages) {
                    val pick = {
                        choosing = false
                        if (tag != current) (ctx as? Activity)?.let { AppLocale.set(it, tag) }
                    }
                    Row(Modifier.fillMaxWidth().clickable { pick() }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = tag == current, onClick = { pick() })
                        Text(name)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ServerFields(
    port: String, onPort: (String) -> Unit,
    user: String, onUser: (String) -> Unit,
    pass: String, onPass: (String) -> Unit,
    showPass: Boolean, togglePass: () -> Unit,
    portValid: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = port, onValueChange = { onPort(it.filter(Char::isDigit).take(5)) }, label = { Text(stringResource(R.string.field_port)) }, singleLine = true,
            isError = !portValid, supportingText = if (portValid) null else ({ Text(stringResource(R.string.port_range)) }),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(value = user, onValueChange = { onUser(it.trim()) }, label = { Text(stringResource(R.string.field_user)) }, singleLine = true, isError = user.isBlank(), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            value = pass, onValueChange = onPass, label = { Text(stringResource(R.string.field_password)) }, singleLine = true,
            supportingText = if (pass.isNotEmpty()) null else ({ Text(stringResource(R.string.password_empty_hint), color = MaterialTheme.colorScheme.error) }),
            visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton(onClick = togglePass) { AppIcon(if (showPass) R.drawable.ic_hide else R.drawable.ic_show, description = stringResource(if (showPass) R.string.hide else R.string.show), size = 22.dp) }
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
