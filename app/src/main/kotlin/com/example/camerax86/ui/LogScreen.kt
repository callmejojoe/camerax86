package com.example.camerax86.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.camerax86.logging.AppLog
import com.example.camerax86.logging.LogEntry
import com.example.camerax86.logging.LogLevel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

/** The clipboard goes through a system call that fails somewhere under 1 MB. */
private const val MAX_COPY_CHARS = 200_000

@Composable
fun LogScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val changes by AppLog.changes.collectAsStateWithLifecycle()
    var minLevel by remember { mutableStateOf(LogLevel.DEBUG) }
    var search by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf(emptyList<LogEntry>()) }
    var copied by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    BackHandler(onBack = onClose)
    LaunchedEffect(changes, minLevel, search) {
        entries = AppLog.read(minLevel, search.trim())
        copied = false
    }

    Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
        Column(Modifier.safeDrawingPadding().padding(horizontal = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose) { Text("Back") }
                Text("${entries.size} logs", Modifier.weight(1f).padding(start = 8.dp))
                TextButton(
                    enabled = entries.isNotEmpty(),
                    onClick = {
                        copyToClipboard(context, entries)
                        copied = true
                    }
                ) { Text(if (copied) "Copied" else "Copy") }
                TextButton(onClick = { confirmClear = true }) { Text("Clear") }
            }
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Filter by text or tag") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LogLevel.entries.forEach { level ->
                    FilterChip(
                        selected = level == minLevel,
                        onClick = { minLevel = level },
                        label = { Text(if (level == LogLevel.DEBUG) "All" else "${level.name}+") }
                    )
                }
            }
            LazyColumn(Modifier.weight(1f)) {
                items(entries, key = { it.id }) { LogRow(it) }
            }
        }
    }

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Delete all logs?") },
        confirmButton = {
            TextButton(onClick = {
                confirmClear = false
                scope.launch { AppLog.clear() }
            }) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
    )
}

@Composable
private fun LogRow(entry: LogEntry) {
    val color = when (entry.level) {
        LogLevel.DEBUG -> Color.Gray
        LogLevel.INFO -> Color.White
        LogLevel.WARN -> Color(0xFFFFD60A)
        LogLevel.ERROR -> Color(0xFFFF6961)
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(entry.header(), color = color, fontSize = 11.sp, lineHeight = 14.sp)
        Text(
            entry.message, color = color, fontSize = 12.sp, lineHeight = 16.sp,
            fontFamily = FontFamily.Monospace
        )
        entry.settings?.let { Text(it, color = Color.Gray, fontSize = 10.sp, lineHeight = 13.sp) }
    }
    HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
}

private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

private fun LogEntry.header() =
    "${timeFormat.format(Date(time))}  $level  $tag" + cameraId?.let { "  camera $it" }.orEmpty()

private fun copyToClipboard(context: Context, entries: List<LogEntry>) {
    val text = buildString {
        for (entry in entries) {
            val block = listOfNotNull(entry.header(), entry.message, entry.settings).joinToString("\n")
            if (length + block.length > MAX_COPY_CHARS) {
                append("(older logs left out)")
                break
            }
            append(block).append("\n\n")
        }
    }
    context.getSystemService(ClipboardManager::class.java)
        .setPrimaryClip(ClipData.newPlainText("camerax86 logs", text))
}
