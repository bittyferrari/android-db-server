package com.bittyferrari.dbserver.ui

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bittyferrari.dbserver.R
import com.bittyferrari.dbserver.ServerManager
import com.bittyferrari.dbserver.core.mysql.Schema
import com.bittyferrari.dbserver.core.mysql.SqlLexer
import com.bittyferrari.dbserver.core.validDbName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class Item(val name: String, val count: Long, val isView: Boolean = false)
private class DbInfo(val kind: String, val name: String, val size: Long, val items: List<Item>)
/** 資料預覽：MySQL 是表格（columns + rows），MongoDB 或錯誤訊息是文字 */
private class Preview(val title: String, val text: String = "", val columns: List<String> = emptyList(), val rows: List<List<String>> = emptyList())

@Composable
fun DataScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val version by ServerManager.dataVersion.collectAsState()
    val scope = rememberCoroutineScope()
    var mysql by remember { mutableStateOf<List<DbInfo>?>(null) }
    var mongo by remember { mutableStateOf<List<DbInfo>?>(null) }
    var expanded by remember { mutableStateOf(setOf<String>()) }
    var confirmDrop by remember { mutableStateOf<DbInfo?>(null) }
    var creating by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<Preview?>(null) }

    LaunchedEffect(version) {
        withContext(Dispatchers.IO) {
            mysql = runCatching { loadMySql() }.getOrDefault(emptyList())
            mongo = runCatching { loadMongo() }.getOrDefault(emptyList())
        }
    }

    fun openPreview(kind: String, db: String, item: Item) {
        scope.launch {
            preview = withContext(Dispatchers.IO) {
                runCatching { loadPreview(ctx, kind, db, item.name) }.getOrElse { e -> Preview(item.name, e.message ?: ctx.getString(R.string.read_failed)) }
            }
        }
    }

    ScreenColumn(stringResource(R.string.nav_data), modifier) {
        for ((kind, list) in listOf("MySQL" to mysql, "MongoDB" to mongo)) {
            Panel(spacing = 4.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PanelTitle(kind, Modifier.weight(1f))
                    TextButton(onClick = { creating = kind }) {
                        AppIcon(R.drawable.ic_add, size = 20.dp)
                        Text(stringResource(R.string.new_database), modifier = Modifier.padding(start = 6.dp))
                    }
                }
                when {
                    list == null -> Text(stringResource(R.string.loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    list.isEmpty() -> Text(
                        stringResource(if (kind == "MySQL") R.string.empty_mysql else R.string.empty_mongo),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp),
                    )
                    else -> for (d in list) {
                        val key = "$kind/${d.name}"
                        DatabaseRow(
                            d, open = key in expanded,
                            onToggle = { expanded = if (key in expanded) expanded - key else expanded + key },
                            onItem = { openPreview(kind, d.name, it) },
                            onDrop = { confirmDrop = d },
                        )
                    }
                }
            }
        }
        HintRow(R.drawable.ic_info, stringResource(R.string.preview_hint))
    }

    confirmDrop?.let { d ->
        AlertDialog(
            onDismissRequest = { confirmDrop = null },
            title = { Text(stringResource(R.string.drop_title, d.name)) },
            text = { Text(stringResource(R.string.drop_message, d.kind, d.name)) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        if (d.kind == "MySQL") ServerManager.mysqlCatalog.drop(d.name) else ServerManager.mongoStore.drop(d.name)
                        ServerManager.dataChanged()
                    }
                    confirmDrop = null
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDrop = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    creating?.let { kind ->
        var name by remember { mutableStateOf("") }
        val ok = validDbName(name)
        AlertDialog(
            onDismissRequest = { creating = null },
            title = { Text(stringResource(R.string.create_title, kind)) },
            text = {
                OutlinedTextField(value = name, onValueChange = { name = it.trim() }, label = { Text(stringResource(R.string.field_name)) }, singleLine = true,
                    supportingText = { Text(stringResource(R.string.name_rule)) }, isError = name.isNotEmpty() && !ok)
            },
            confirmButton = {
                TextButton(enabled = ok, onClick = {
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            if (kind == "MySQL") {
                                if (ServerManager.mysqlCatalog.resolve(name) == null) ServerManager.mysqlCatalog.create(name)
                            } else ServerManager.mongoStore.db(name, true)
                        }.onFailure { e -> withContext(Dispatchers.Main) { toast(ctx, e.message ?: ctx.getString(R.string.create_failed)) } }
                        ServerManager.dataChanged()
                    }
                    creating = null
                }) { Text(stringResource(R.string.create)) }
            },
            dismissButton = { TextButton(onClick = { creating = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    preview?.let { p -> PreviewSheet(p) { preview = null } }
}

@Composable
private fun DatabaseRow(d: DbInfo, open: Boolean, onToggle: () -> Unit, onItem: (Item) -> Unit, onDrop: () -> Unit) {
    val mysql = d.kind == "MySQL"
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "expand")
    Column {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onToggle).padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            BadgeIcon(R.drawable.ic_database)
            Column(Modifier.weight(1f)) {
                Text(d.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    pluralStringResource(if (mysql) R.plurals.tables else R.plurals.collections, d.items.size, d.items.size) + " · " + formatBytes(d.size),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AppIcon(R.drawable.ic_expand, Modifier.rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 50.dp, bottom = 4.dp)) {
                for (item in d.items) Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onItem(item) }.heightIn(min = 44.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    AppIcon(if (!mysql) R.drawable.ic_collection else if (item.isView) R.drawable.ic_view else R.drawable.ic_table, size = 18.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(item.name, modifier = Modifier.weight(1f), fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                    Text(
                        if (item.isView) "view" else pluralStringResource(R.plurals.rows, item.count.toInt(), item.count),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onDrop, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error), contentPadding = PaddingValues(end = 12.dp)) {
                    AppIcon(R.drawable.ic_delete, size = 18.dp)
                    Text(stringResource(R.string.drop_this_database), modifier = Modifier.padding(start = 10.dp))
                }
            }
        }
    }
}

// ───────────────────────── 預覽 ─────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PreviewSheet(p: Preview, onClose: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 12.dp)) {
            Text(p.title, fontFamily = FontFamily.Monospace, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.preview_first_rows), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SelectionContainer {
            if (p.columns.isNotEmpty()) PreviewTable(p)
            else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
                Text(p.text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
            }
        }
    }
}

/** 欄位名稱固定在上面，內容可以上下左右捲動 */
@Composable
private fun PreviewTable(p: Preview) {
    val widths = remember(p) { p.columns.indices.map { c -> (maxOf(textCells(p.columns[c]), p.rows.maxOfOrNull { textCells(it[c]) } ?: 0).coerceIn(3, 28) * 8 + 24).dp } }
    val total = widths.fold(0.dp) { a, w -> a + w } + 16.dp

    @Composable
    fun Cells(values: List<String>, header: Boolean) {
        Row(Modifier.width(total).background(if (header) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent).padding(horizontal = 8.dp)) {
            values.forEachIndexed { c, v ->
                Text(
                    v, Modifier.width(widths[c]).padding(horizontal = 12.dp, vertical = 10.dp), fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                    fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (v == "NULL" && !header) MaterialTheme.colorScheme.outline else Color.Unspecified,
                )
            }
        }
    }

    Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Cells(p.columns, header = true)
        if (p.rows.isEmpty()) Text(stringResource(R.string.preview_no_rows), Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.width(total), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(p.rows) { row ->
                Cells(row, header = false)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

/** 等寬字型佔幾格：中日韓文字算兩格 */
private fun textCells(s: String) = s.sumOf { (if (it.code >= 0x1100) 2 else 1).toInt() }

private fun loadMySql(): List<DbInfo> {
    val cat = ServerManager.mysqlCatalog
    return cat.list().map { name ->
        val items = runCatching {
            cat.open(name).use { db ->
                Schema.tables(db).map { (t, type) ->
                    val isView = type == "view"
                    val n = if (isView) 0L else (db.query("SELECT COUNT(*) FROM ${SqlLexer.quoteIdent(t)}").rows[0][0] as Number).toLong()
                    Item(t, n, isView)
                }
            }
        }.getOrDefault(emptyList())
        DbInfo("MySQL", name, cat.sizeOf(name), items)
    }
}

private fun loadMongo(): List<DbInfo> {
    val store = ServerManager.mongoStore
    return store.list().map { name ->
        val d = store.db(name, false)
        val items = d?.locked { d.collections().map { Item(it.name, d.count(it.name)) } } ?: emptyList()
        DbInfo("MongoDB", name, store.file(name).length(), items)
    }
}

private fun loadPreview(ctx: Context, kind: String, db: String, item: String): Preview {
    if (kind == "MySQL") {
        ServerManager.mysqlCatalog.open(db).use { d ->
            val r = d.query("SELECT * FROM ${SqlLexer.quoteIdent(item)} LIMIT 50")
            return Preview("$db.$item", columns = r.columns, rows = r.rows.map { row -> row.map { v -> cell(v).take(200) } })
        }
    }
    val d = ServerManager.mongoStore.db(db, false) ?: return Preview(item, ctx.getString(R.string.db_not_found))
    val docs = d.locked { d.all(item).take(50) }
    return Preview("$db.$item", if (docs.isEmpty()) ctx.getString(R.string.preview_no_docs) else docs.joinToString("\n\n") { toShellText(it) })
}

private fun cell(v: Any?): String = when (v) {
    null -> "NULL"
    is ByteArray -> "<${v.size} bytes>"
    is Double -> if (v == Math.floor(v) && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()
    else -> v.toString().replace("\n", "↵")
}
