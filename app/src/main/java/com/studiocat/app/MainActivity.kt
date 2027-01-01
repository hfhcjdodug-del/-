package com.studiocat.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val colors = darkColorScheme(
                primary = Color(0xFFFF8A3D),
                background = Color(0xFF17151F),
                surface = Color(0xFF221F2E),
            )
            MaterialTheme(colorScheme = colors) {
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
    val open = openId?.let { store.load(it) }

    if (open != null) {
        val close = { openId = null; projects = store.list() }
        BackHandler(onBack = close)
        key(open.id) { Editor(store, open, close) }
        return
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("ستوديو كات", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        Button(onClick = { openId = store.create("مشروع ${projects.size + 1}").id }) { Text("مشروع جديد") }
        LazyColumn {
            items(projects, key = { it.id }) { p ->
                Row(
                    Modifier.fillMaxWidth().clickable { openId = p.id }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name)
                        Text("${p.clips.size} مقطع · ${ltr(time(p.durationMs))}", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { toDelete = p }) { Text("حذف") }
                }
                HorizontalDivider()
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

fun time(ms: Long) = "%d:%02d.%d".format(java.util.Locale.US, ms / 60000, ms / 1000 % 60, ms / 100 % 10)

/** Keeps "a / b" and "a - b" in left to right order inside Arabic text. */
fun ltr(s: String) = "\u2066$s\u2069"
