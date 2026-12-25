package com.bittyferrari.dbserver.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bittyferrari.dbserver.R
import com.bittyferrari.dbserver.ServerManager
import com.bittyferrari.dbserver.core.LogEvent
import com.bittyferrari.dbserver.core.LogText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LogScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val logs by ServerManager.logs.collectAsState()
    val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = MAX_WIDTH).fillMaxSize().padding(horizontal = 16.dp)) {
            ScreenTitle(stringResource(R.string.nav_log)) {
                if (logs.isNotEmpty()) TextButton(onClick = { ServerManager.clearLogs() }) { Text(stringResource(R.string.clear)) }
            }
            if (logs.isEmpty()) {
                Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
                    AppIcon(R.drawable.ic_log, size = 48.dp, tint = MaterialTheme.colorScheme.outline)
                    Text(stringResource(R.string.log_empty), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
            } else Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = PanelShape.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp))) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
                    items(logs) { e -> LogRow(logText(ctx, e), listOf(fmt.format(Date(e.time)), e.server, e.remote).filter { it.isNotEmpty() }.joinToString(" · "), e.kind) }
                }
            }
        }
    }
}

@Composable
private fun LogRow(text: String, detail: String, kind: LogEvent.Kind) {
    val c = MaterialTheme.colorScheme
    val (icon, container, tint) = when (kind) {
        LogEvent.Kind.CONNECT -> Triple(R.drawable.ic_connect, c.primaryContainer, c.onPrimaryContainer)
        LogEvent.Kind.DISCONNECT -> Triple(R.drawable.ic_disconnect, c.surfaceContainerHigh, c.onSurfaceVariant)
        LogEvent.Kind.WRITE -> Triple(R.drawable.ic_write, c.secondaryContainer, c.onSecondaryContainer)
        LogEvent.Kind.AUTH_FAIL -> Triple(R.drawable.ic_lock, c.tertiaryContainer, c.onTertiaryContainer)
        LogEvent.Kind.DENIED -> Triple(R.drawable.ic_block, c.tertiaryContainer, c.onTertiaryContainer)
        LogEvent.Kind.ERROR -> Triple(R.drawable.ic_error, c.errorContainer, c.onErrorContainer)
        LogEvent.Kind.INFO -> Triple(R.drawable.ic_info, c.surfaceContainerHigh, c.onSurfaceVariant)
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        BadgeIcon(icon, container, tint)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        }
    }
}

/** 紀錄 → 目前語言的文字 */
private fun logText(ctx: Context, e: LogEvent): String {
    val id = when (e.text) {
        LogText.RAW -> return e.args.firstOrNull() ?: ""
        LogText.SERVER_STARTED -> R.string.log_server_started
        LogText.DENIED_NOT_LAN -> R.string.log_denied_not_lan
        LogText.CONNECTED -> R.string.log_connected
        LogText.CONNECTED_DETAIL -> R.string.log_connected_detail
        LogText.DISCONNECTED -> R.string.log_disconnected
        LogText.CONNECTION_ERROR -> R.string.log_connection_error
        LogText.AUTH_FAILED -> R.string.log_auth_failed
        LogText.COMMAND_FAILED -> R.string.log_command_failed
        LogText.DB_CREATED -> R.string.log_db_created
        LogText.DB_DROPPED -> R.string.log_db_dropped
        LogText.COLLECTION_DROPPED -> R.string.log_collection_dropped
    }
    val args = e.args.map { it ?: ctx.getString(R.string.log_client) }
    return ctx.getString(id, *args.toTypedArray())
}
