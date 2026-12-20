package com.bittyferrari.dbserver.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bittyferrari.dbserver.ServerManager
import com.bittyferrari.dbserver.core.LogEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LogScreen(modifier: Modifier = Modifier) {
    val logs by ServerManager.logs.collectAsState()
    val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())

    Column(modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 16.dp, 8.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("紀錄", fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (logs.isNotEmpty()) TextButton(onClick = { ServerManager.clearLogs() }) { Text("清除") }
        }
        if (logs.isEmpty()) {
            Box(Modifier.fillMaxSize()) {
                Text("還沒有紀錄。有人連線、登入失敗或發生錯誤時會顯示在這裡。",
                    Modifier.align(Alignment.Center).padding(32.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return
        }
        LazyColumn {
            items(logs) { e ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Dot(colorFor(e.kind), Modifier.padding(top = 5.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("${e.server} · ${e.message}", fontWeight = if (e.kind == LogEvent.Kind.WRITE) FontWeight.Medium else FontWeight.Normal)
                        Text(fmt.format(Date(e.time)) + (if (e.remote.isNotEmpty()) " · ${e.remote}" else ""),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

private fun colorFor(k: LogEvent.Kind) = when (k) {
    LogEvent.Kind.CONNECT -> Color(0xFF3B7DD8)
    LogEvent.Kind.DISCONNECT -> Color(0xFF9AA0A6)
    LogEvent.Kind.WRITE -> Color(0xFF2E9E6B)
    LogEvent.Kind.AUTH_FAIL, LogEvent.Kind.DENIED -> Color(0xFFE0A100)
    LogEvent.Kind.ERROR -> Color(0xFFD93025)
    LogEvent.Kind.INFO -> Color(0xFF8E5BD0)
}
