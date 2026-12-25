package com.bittyferrari.dbserver.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bittyferrari.dbserver.R

const val SOURCE_URL = "https://github.com/bittyferrari/android-db-server"

private val thirdParty = listOf(
    Triple("Kotlin Standard Library", "JetBrains", "Apache License 2.0"),
    Triple("Kotlin Coroutines", "JetBrains", "Apache License 2.0"),
    Triple("AndroidX Core, Activity", "Google / AOSP", "Apache License 2.0"),
    Triple("Jetpack Compose, Material 3", "Google / AOSP", "Apache License 2.0"),
    Triple("Material Symbols", "Google", "Apache License 2.0"),
    Triple("SQLite (Android)", "SQLite Development Team", "Public Domain"),
)

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
    fun open(url: String) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = MAX_WIDTH).fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                IconButton(onClick = onBack, modifier = Modifier.padding(top = 8.dp)) { AppIcon(R.drawable.ic_back, description = stringResource(R.string.back)) }

                Column(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    // 自適應圖示的前景是 108dp，露出中間 72dp
                    Box(Modifier.size(72.dp).clip(RoundedCornerShape(18.dp)).background(Brand.gradient), contentAlignment = Alignment.Center) {
                        Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.requiredSize(108.dp))
                    }
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                    Text(version, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.about_desc), textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 12.dp))
                }

                Panel {
                    PanelTitle(stringResource(R.string.about_source))
                    Text(stringResource(R.string.about_license), style = MaterialTheme.typography.bodyMedium)
                    CopyBlock(SOURCE_URL)
                    LinkButton(stringResource(R.string.open_in_browser)) { open(SOURCE_URL) }
                }
                Panel {
                    PanelTitle(stringResource(R.string.about_how))
                    Text(stringResource(R.string.about_how_body), style = MaterialTheme.typography.bodyMedium)
                }
                Panel {
                    PanelTitle(stringResource(R.string.about_trademark))
                    Text(stringResource(R.string.about_trademark_body), style = MaterialTheme.typography.bodyMedium)
                }
                Panel {
                    PanelTitle(stringResource(R.string.about_components))
                    for ((name, by, lic) in thirdParty) Column {
                        Text(name, fontWeight = FontWeight.Medium)
                        Text("$by · $lic", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    LinkButton(stringResource(R.string.about_apache_full)) { open("https://www.apache.org/licenses/LICENSE-2.0") }
                }
            }
        }
    }
}

@Composable
private fun LinkButton(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppIcon(R.drawable.ic_open, size = 18.dp)
            Text(text)
        }
    }
}
