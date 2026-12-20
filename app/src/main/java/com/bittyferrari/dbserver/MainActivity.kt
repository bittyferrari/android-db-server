package com.bittyferrari.dbserver

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.bittyferrari.dbserver.ui.AboutScreen
import com.bittyferrari.dbserver.ui.DataScreen
import com.bittyferrari.dbserver.ui.LogScreen
import com.bittyferrari.dbserver.ui.ServerScreen
import com.bittyferrari.dbserver.ui.SettingsScreen

class DbServerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ServerManager.init(this)
    }
}

class MainActivity : ComponentActivity() {

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { AppTheme { App() } }
    }

    override fun onResume() {
        super.onResume()
        ServerManager.refreshAddresses()
        ServerManager.dataChanged()
    }
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme(primary = Color(0xFF7FD1AE), secondary = Color(0xFF9DB7D8))
        else -> lightColorScheme(primary = Color(0xFF1F6F52), secondary = Color(0xFF23324A))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
fun App() {
    var tab by rememberSaveable { mutableStateOf(0) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    val state by ServerManager.state.collectAsState()
    val logs by ServerManager.logs.collectAsState()
    var seenLogs by rememberSaveable { mutableStateOf(0) }

    if (showAbout) {
        BackHandler { showAbout = false }
        AboutScreen(onBack = { showAbout = false })
        return
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0, onClick = { tab = 0 },
                    icon = {
                        BadgedBox(badge = { if (state.running) Badge(containerColor = Color(0xFF2E9E6B)) }) {
                            Icon(Icons.Default.Home, null)
                        }
                    },
                    label = { Text("伺服器") },
                )
                NavigationBarItem(
                    selected = tab == 1, onClick = { tab = 1 },
                    icon = { Icon(Icons.Default.List, null) },
                    label = { Text("資料") },
                )
                NavigationBarItem(
                    selected = tab == 2, onClick = { tab = 2; seenLogs = logs.size },
                    icon = {
                        BadgedBox(badge = {
                            val n = logs.size - seenLogs
                            if (tab != 2 && n > 0) Badge { Text(if (n > 99) "99+" else "$n") }
                        }) { Icon(Icons.Default.Notifications, null) }
                    },
                    label = { Text("紀錄") },
                )
                NavigationBarItem(
                    selected = tab == 3, onClick = { tab = 3 },
                    icon = { Icon(Icons.Default.Settings, null) },
                    label = { Text("設定") },
                )
            }
        },
    ) { pad ->
        val m = Modifier.padding(pad)
        when (tab) {
            0 -> ServerScreen(m)
            1 -> DataScreen(m)
            2 -> {
                LaunchedEffect(logs.size) { seenLogs = logs.size }
                LogScreen(m)
            }
            else -> SettingsScreen(m, onAbout = { showAbout = true })
        }
    }
}
