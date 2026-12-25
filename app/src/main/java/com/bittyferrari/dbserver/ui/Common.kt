package com.bittyferrari.dbserver.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bittyferrari.dbserver.R
import com.bittyferrari.dbserver.core.mongo.BsonBinary
import com.bittyferrari.dbserver.core.mongo.BsonDate
import com.bittyferrari.dbserver.core.mongo.Decimal128
import com.bittyferrari.dbserver.core.mongo.Expr
import com.bittyferrari.dbserver.core.mongo.ObjectId

fun copyText(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("DbServer", text))
    if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
}

fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

fun formatBytes(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "%.1f KB".format(b / 1024.0)
    b < 1024L * 1024 * 1024 -> "%.1f MB".format(b / 1024.0 / 1024.0)
    else -> "%.2f GB".format(b / 1024.0 / 1024.0 / 1024.0)
}

/** 每一頁共用的外框：大標題 + 可捲動的內容；平板和橫向時限制寬度並置中 */
@Composable
fun ScreenColumn(title: String, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = MAX_WIDTH).fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ScreenTitle(title, trailing)
            content()
        }
    }
}

val MAX_WIDTH = 640.dp

@Composable
fun ScreenTitle(title: String, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        trailing()
    }
}

/** 白底圓角區塊 */
@Composable
fun Panel(modifier: Modifier = Modifier, spacing: Dp = 12.dp, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = PanelShape, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(spacing), content = content)
    }
}

val PanelShape = RoundedCornerShape(20.dp)

@Composable
fun PanelTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = modifier)

@Composable
fun AppIcon(@DrawableRes id: Int, modifier: Modifier = Modifier, description: String? = null, size: Dp = 24.dp, tint: Color = LocalContentColor.current) =
    Icon(painterResource(id), description, modifier.size(size), tint = tint)

/** 圓底圖示 */
@Composable
fun BadgeIcon(@DrawableRes id: Int, container: Color = MaterialTheme.colorScheme.secondaryContainer, tint: Color = MaterialTheme.colorScheme.onSecondaryContainer) {
    Box(Modifier.size(36.dp).background(container, CircleShape), contentAlignment = Alignment.Center) { AppIcon(id, size = 20.dp, tint = tint) }
}

@Composable
fun CopyButton(text: String, tint: Color = MaterialTheme.colorScheme.primary) {
    val ctx = LocalContext.current
    IconButton(onClick = { copyText(ctx, text) }) { AppIcon(R.drawable.ic_copy, description = stringResource(R.string.copy), size = 20.dp, tint = tint) }
}

/** 說明 + 一行可複製的程式碼（連線字串等）。整塊都可以點。 */
@Composable
fun CopyBlock(text: String, label: String? = null, display: String = text) {
    val ctx = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (label != null) Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(onClick = { copyText(ctx, text) }, color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(display, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                AppIcon(R.drawable.ic_copy, description = stringResource(R.string.copy), size = 18.dp, tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** 圖示 + 說明文字；有 onClick 時整列可以點 */
@Composable
fun HintRow(@DrawableRes icon: Int, text: String, onClick: (() -> Unit)? = null) {
    Row(
        (if (onClick != null) Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick) else Modifier).fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = if (onClick != null) Alignment.CenterVertically else Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppIcon(icon, size = 20.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        if (onClick != null) AppIcon(R.drawable.ic_next, size = 20.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun ErrorPanel(text: String) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer, shape = PanelShape, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AppIcon(R.drawable.ic_error, size = 20.dp)
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, sub: String? = null, title: Boolean = false, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            if (title) PanelTitle(label) else Text(label)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** 把 BSON 值顯示成類似 mongosh 的文字 */
fun toShellText(v: Any?, indent: String = ""): String = when (v) {
    null -> "null"
    is String -> "'" + v.replace("'", "\\'") + "'"
    is ObjectId -> "ObjectId('${v.hex}')"
    is BsonDate -> "ISODate('${Expr.isoDate(v.millis)}')"
    is Long -> "Long($v)"
    is Decimal128 -> v.toString()
    is BsonBinary -> "Binary(${v.data.size} bytes)"
    is Map<*, *> -> if (v.isEmpty()) "{}" else v.entries.joinToString(",\n", "{\n", "\n$indent}") { "$indent  ${it.key}: ${toShellText(it.value, "$indent  ")}" }
    is List<*> -> if (v.isEmpty()) "[]" else v.joinToString(", ", "[ ", " ]") { toShellText(it, indent) }
    else -> v.toString()
}
