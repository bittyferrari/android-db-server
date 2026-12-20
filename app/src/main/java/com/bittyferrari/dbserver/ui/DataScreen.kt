package com.bittyferrari.dbserver.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bittyferrari.dbserver.ServerManager
import com.bittyferrari.dbserver.core.mysql.Schema
import com.bittyferrari.dbserver.core.mysql.SqlLexer
import com.bittyferrari.dbserver.core.validDbName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class Item(val name: String, val count: Long)
private class DbInfo(val kind: String, val name: String, val size: Long, val items: List<Item>)
private class Preview(val title: String, val text: String)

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

    Column(
        modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("資料", fontSize = 26.sp, fontWeight = FontWeight.Bold)

        for ((kind, list) in listOf("MySQL" to mysql, "MongoDB" to mongo)) {
            Card {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(kind, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { creating = kind }) { Text("新增資料庫") }
                    }
                    when {
                        list == null -> Text("讀取中…")
                        list.isEmpty() -> Text(
                            if (kind == "MySQL") "還沒有資料庫。用 CREATE DATABASE 或上面的按鈕建立。" else "還沒有資料庫。第一次寫入資料時會自動建立。",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                        )
                        else -> for (d in list) {
                            val key = "$kind/${d.name}"
                            val open = key in expanded
                            HorizontalDivider()
                            Row(
                                Modifier.fillMaxWidth().clickable { expanded = if (open) expanded - key else expanded + key }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(d.name, fontWeight = FontWeight.Medium)
                                    Text("${d.items.size} 個${if (kind == "MySQL") "資料表" else "集合"} · ${formatBytes(d.size)}",
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(if (open) "▲" else "▼", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (open) {
                                for (item in d.items) {
                                    Row(
                                        Modifier.fillMaxWidth().clickable {
                                            scope.launch {
                                                preview = withContext(Dispatchers.IO) { runCatching { loadPreview(kind, d.name, item.name) }.getOrElse { e -> Preview(item.name, e.message ?: "讀取失敗") } }
                                            }
                                        }.padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
                                    ) {
                                        Text(item.name, modifier = Modifier.weight(1f), fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                                        Text(if (item.count < 0) "" else "${item.count} 筆", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                TextButton(onClick = { confirmDrop = d }) { Text("刪除這個資料庫", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
            }
        }
        Text("點資料表 / 集合可以預覽前 50 筆。要編輯資料，請用電腦上的資料庫工具連線。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    confirmDrop?.let { d ->
        AlertDialog(
            onDismissRequest = { confirmDrop = null },
            title = { Text("刪除 ${d.name}？") },
            text = { Text("${d.kind} 資料庫「${d.name}」和裡面所有資料都會刪除，而且無法復原。") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        if (d.kind == "MySQL") ServerManager.mysqlCatalog.drop(d.name) else ServerManager.mongoStore.drop(d.name)
                        ServerManager.dataChanged()
                    }
                    confirmDrop = null
                }) { Text("刪除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDrop = null }) { Text("取消") } },
        )
    }

    creating?.let { kind ->
        var name by remember { mutableStateOf("") }
        val ok = validDbName(name)
        AlertDialog(
            onDismissRequest = { creating = null },
            title = { Text("新增 $kind 資料庫") },
            text = {
                OutlinedTextField(value = name, onValueChange = { name = it.trim() }, label = { Text("名稱") }, singleLine = true,
                    supportingText = { Text("英文字母、數字、_ 或 -") }, isError = name.isNotEmpty() && !ok)
            },
            confirmButton = {
                TextButton(enabled = ok, onClick = {
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            if (kind == "MySQL") {
                                if (ServerManager.mysqlCatalog.resolve(name) == null) ServerManager.mysqlCatalog.create(name)
                            } else ServerManager.mongoStore.db(name, true)
                        }.onFailure { e -> withContext(Dispatchers.Main) { toast(ctx, e.message ?: "建立失敗") } }
                        ServerManager.dataChanged()
                    }
                    creating = null
                }) { Text("建立") }
            },
            dismissButton = { TextButton(onClick = { creating = null }) { Text("取消") } },
        )
    }

    preview?.let { p ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(p.title, fontFamily = FontFamily.Monospace) },
            text = {
                SelectionContainer {
                    Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                        Text(p.text, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { preview = null }) { Text("關閉") } },
        )
    }
}

private fun loadMySql(): List<DbInfo> {
    val cat = ServerManager.mysqlCatalog
    return cat.list().map { name ->
        val items = runCatching {
            cat.open(name).use { db ->
                Schema.tables(db).map { (t, type) ->
                    val n = if (type == "view") -1L else (db.query("SELECT COUNT(*) FROM ${SqlLexer.quoteIdent(t)}").rows[0][0] as Number).toLong()
                    Item(if (type == "view") "$t（view）" else t, n)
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

private fun loadPreview(kind: String, db: String, item: String): Preview {
    if (kind == "MySQL") {
        val table = item.removeSuffix("（view）")
        ServerManager.mysqlCatalog.open(db).use { d ->
            val r = d.query("SELECT * FROM ${SqlLexer.quoteIdent(table)} LIMIT 50")
            val cells = listOf(r.columns) + r.rows.map { row -> row.map { v -> cell(v) } }
            val widths = r.columns.indices.map { c -> minOf(40, cells.maxOf { it[c].length }) }
            val text = cells.joinToString("\n") { row -> row.mapIndexed { c, s -> s.take(40).padEnd(widths[c]) }.joinToString(" │ ") }
            return Preview("$db.$table", if (r.rows.isEmpty()) "${r.columns.joinToString(" │ ")}\n（沒有資料）" else text)
        }
    }
    val d = ServerManager.mongoStore.db(db, false) ?: return Preview(item, "找不到資料庫")
    val docs = d.locked { d.all(item).take(50) }
    return Preview("$db.$item", if (docs.isEmpty()) "（沒有文件）" else docs.joinToString("\n\n") { toShellText(it) })
}

private fun cell(v: Any?): String = when (v) {
    null -> "NULL"
    is ByteArray -> "<${v.size} bytes>"
    is Double -> if (v == Math.floor(v) && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()
    else -> v.toString().replace("\n", "↵")
}
