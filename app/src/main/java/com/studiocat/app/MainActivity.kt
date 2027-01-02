package com.studiocat.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        setContent {
            MaterialTheme(colorScheme = StudioColors) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.safeDrawingPadding()) { App() }
                    }
                }
            }
        }
    }
}

@Composable
private fun App() {
    val context = LocalContext.current
    val store = remember { Store(context.applicationContext) }
    var openId by remember { mutableStateOf<String?>(null) }
    var projects by remember { mutableStateOf(store.list()) }
    var toDelete by remember { mutableStateOf<Project?>(null) }
    var crash by remember { mutableStateOf(CrashLog.take(context)) }
    val clipboard = LocalClipboardManager.current
    crash?.let { report ->
        AlertDialog(
            onDismissRequest = { crash = null },
            title = { Text("التطبيق توقف آخر مرة") },
            text = { Text("انسخ التقرير ودزه حتى نعرف السبب.") },
            confirmButton = {
                TextButton(onClick = { clipboard.setText(AnnotatedString(report)); crash = null }) { Text("نسخ التقرير") }
            },
            dismissButton = { TextButton(onClick = { crash = null }) { Text("إغلاق") } },
        )
    }
    val open = remember(openId) { openId?.let { store.load(it) } }

    if (open != null) {
        val close = { openId = null; projects = store.list() }
        key(open.id) { Editor(store, open, close) }
        return
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        var about by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "ستوديو كات", Modifier.weight(1f),
                style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
            )
            FilledTonalIconButton(onClick = { about = true }, Modifier.testTag("about")) {
                Text("!", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
        }
        if (about) AboutDialog { about = false }
        Spacer(Modifier.height(16.dp))
        Row(
            Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(20.dp)).background(AccentGradient)
                .clickable { openId = store.create("مشروع ${projects.size + 1}").id },
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.add, null, Modifier.size(28.dp))
            Spacer(Modifier.width(8.dp))
            Text("مشروع جديد", style = MaterialTheme.typography.titleLarge)
        }
        Spacer(Modifier.height(12.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(projects, key = { it.id }) { p ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Panel)
                        .clickable { openId = p.id }.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = MaterialTheme.typography.titleMedium)
                        Text("${p.clips.size} مقطع · ${ltr(time(p.durationMs))}", style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton(onClick = { toDelete = p }) { Icon(Icons.delete, "حذف") }
                }
            }
        }
    }
    toDelete?.let { p ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("حذف ${p.name}؟") },
            text = { Text("يُحذف المشروع وملفاته المستوردة.") },
            confirmButton = {
                TextButton(onClick = { store.delete(p.id); projects = store.list(); toDelete = null }) { Text("حذف") }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("إلغاء") } },
        )
    }
}

fun time(ms: Long): String =
    if (ms < 3_600_000) "%d:%02d.%d".format(java.util.Locale.US, ms / 60000, ms / 1000 % 60, ms / 100 % 10)
    else "%d:%02d:%02d.%d".format(java.util.Locale.US, ms / 3_600_000, ms / 60000 % 60, ms / 1000 % 60, ms / 100 % 10)

fun size(bytes: Long): String =
    if (bytes >= 1_000_000_000) "%.1f GB".format(java.util.Locale.US, bytes / 1e9)
    else "${maxOf(1, bytes / 1_000_000)} MB"

/** Keeps "a / b" and "a - b" in left to right order inside Arabic text. */
fun ltr(s: String) = "\u2066$s\u2069"
