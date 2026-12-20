package com.bittyferrari.dbserver.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** ⚠️ 上架前把這裡改成你的 GitHub 專案網址 */
const val SOURCE_URL = "https://github.com/YOUR_GITHUB_NAME/DBServer"

private val thirdParty = listOf(
    Triple("Kotlin 標準函式庫", "JetBrains", "Apache License 2.0"),
    Triple("Kotlin Coroutines", "JetBrains", "Apache License 2.0"),
    Triple("AndroidX Core、Activity", "Google / AOSP", "Apache License 2.0"),
    Triple("Jetpack Compose、Material 3", "Google / AOSP", "Apache License 2.0"),
    Triple("SQLite（Android 內建）", "SQLite 開發團隊", "Public Domain"),
)

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← 返回") }
        }
        Text("DBServer $version", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text("把手機變成區網裡的資料庫伺服器。電腦和其他裝置可以用一般的 MySQL 或 MongoDB 客戶端連線。")

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("原始碼", fontWeight = FontWeight.SemiBold)
                Text("DBServer 是開源軟體，以 MIT 授權釋出。", style = MaterialTheme.typography.bodyMedium)
                CopyRow(SOURCE_URL)
                TextButton(onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_URL))) } }) { Text("在瀏覽器開啟") }
            }
        }

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("運作方式與限制", fontWeight = FontWeight.SemiBold)
                Text(
                    "• 資料存放在手機內建的 SQLite。\n" +
                        "• 自己實作了 MySQL 與 MongoDB 的連線協定，不含 MySQL 或 MongoDB 的任何程式碼。\n" +
                        "• 支援常用的 SQL 語法與 MongoDB 查詢、更新、聚合；預存程序、觸發程序、全文檢索、地理查詢、複寫、分片等不支援。\n" +
                        "• MySQL 的交易等級相當於 SERIALIZABLE；同一時間只有一個連線能寫入。\n" +
                        "• 連線沒有加密，請只在信任的網路使用。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("商標", fontWeight = FontWeight.SemiBold)
                Text(
                    "MySQL 是 Oracle 及其關係企業的商標；MongoDB 是 MongoDB, Inc. 的商標。" +
                        "DBServer 與 Oracle、MongoDB, Inc. 沒有任何關係，也沒有經過它們的認可或贊助；" +
                        "文中提到這些名稱只是為了說明相容的連線協定。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("使用的開源元件", fontWeight = FontWeight.SemiBold)
                for ((name, by, lic) in thirdParty) {
                    Column {
                        Text(name, fontWeight = FontWeight.Medium)
                        Text("$by · $lic", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                TextButton(onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.apache.org/licenses/LICENSE-2.0"))) } }) {
                    Text("Apache License 2.0 全文")
                }
            }
        }
    }
}
