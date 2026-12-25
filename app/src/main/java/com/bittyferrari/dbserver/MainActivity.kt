package com.bittyferrari.dbserver

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.ContextCompat
import com.bittyferrari.dbserver.ui.AboutScreen
import com.bittyferrari.dbserver.ui.AppTheme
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

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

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
                Tab(tab == 0, { tab = 0 }, stringResource(R.string.nav_server), R.drawable.ic_server, R.drawable.ic_server_fill) {
                    if (state.running) Badge(containerColor = MaterialTheme.colorScheme.tertiary)
                }
                Tab(tab == 1, { tab = 1 }, stringResource(R.string.nav_data), R.drawable.ic_database, R.drawable.ic_database_fill)
                Tab(tab == 2, { tab = 2; seenLogs = logs.size }, stringResource(R.string.nav_log), R.drawable.ic_log, R.drawable.ic_log_fill) {
                    val n = logs.size - seenLogs
                    if (tab != 2 && n > 0) Badge { Text(if (n > 99) "99+" else "$n") }
                }
                Tab(tab == 3, { tab = 3 }, stringResource(R.string.nav_settings), R.drawable.ic_settings, R.drawable.ic_settings_fill)
            }
        },
    ) { pad ->
        // consumeWindowInsets：避免狀態列的留白被算兩次；imePadding：鍵盤打開時內容往上推
        val m = Modifier.padding(pad).consumeWindowInsets(pad).imePadding()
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

@Composable
private fun RowScope.Tab(
    selected: Boolean, onClick: () -> Unit, label: String,
    @DrawableRes icon: Int, @DrawableRes selectedIcon: Int, badge: @Composable BoxScope.() -> Unit = {},
) {
    NavigationBarItem(
        selected = selected, onClick = onClick,
        icon = { BadgedBox(badge = badge) { Icon(painterResource(if (selected) selectedIcon else icon), null) } },
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    )
}
