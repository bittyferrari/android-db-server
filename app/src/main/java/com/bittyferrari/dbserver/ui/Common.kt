package com.bittyferrari.dbserver.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bittyferrari.dbserver.core.mongo.BsonBinary
import com.bittyferrari.dbserver.core.mongo.BsonDate
import com.bittyferrari.dbserver.core.mongo.Decimal128
import com.bittyferrari.dbserver.core.mongo.Expr
import com.bittyferrari.dbserver.core.mongo.ObjectId

fun copyText(context: Context, text: String, label: String = "已複製") {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("DBServer", text))
    if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
}

fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

fun formatBytes(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "%.1f KB".format(b / 1024.0)
    b < 1024L * 1024 * 1024 -> "%.1f MB".format(b / 1024.0 / 1024.0)
    else -> "%.2f GB".format(b / 1024.0 / 1024.0 / 1024.0)
}

/** 一行可複製的程式碼（連線字串等）。 */
@Composable
fun CopyRow(text: String, modifier: Modifier = Modifier, display: String = text) {
    val ctx = LocalContext.current
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(start = 12.dp),
        ) {
            Text(
                display, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { copyText(ctx, text) }) { Text("複製") }
        }
    }
}

@Composable
fun Dot(color: Color, modifier: Modifier = Modifier) {
    Surface(color = color, shape = RoundedCornerShape(50), modifier = modifier.size(10.dp)) {}
}

@Composable
fun SwitchRow(label: String, checked: Boolean, sub: String? = null, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            Text(label)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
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
