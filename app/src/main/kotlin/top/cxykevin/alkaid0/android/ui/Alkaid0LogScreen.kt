package top.cxykevin.alkaid0.android.ui

import android.content.ClipData
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.cxykevin.alkaid0.android.AppGraph

/**
 * Shows the log written by alkaid0 itself, not the launcher/container log.
 *
 * Inside the container the file is /var/log/alkaid0/log.log; the app reads the
 * same file through its bind-mount source in the app sandbox.
 */
@Composable
fun Alkaid0LogScreen(graph: AppGraph) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lines = remember { mutableStateListOf<String>() }
    val listState = rememberLazyListState()

    var autoRefresh by remember { mutableStateOf(true) }
    var emptyHint by remember { mutableStateOf<String?>(null) }
    var readError by remember { mutableStateOf<String?>(null) }

    suspend fun reload() {
        val file = graph.paths.alkaid0Log
        val result = withContext(Dispatchers.IO) {
            runCatching { readTail(file, maxLines = 2000, maxBytes = 1024L * 1024) }
        }
        result.onSuccess { fresh ->
            readError = null
            if (fresh.isEmpty()) {
                lines.clear()
                emptyHint = "还没有 alkaid0 日志，先启动一次容器。"
            } else {
                emptyHint = null
                if (fresh != lines.toList()) {
                    lines.clear()
                    lines.addAll(fresh)
                }
            }
        }.onFailure {
            readError = it.message ?: it.javaClass.simpleName
        }
    }

    LaunchedEffect(autoRefresh) {
        while (autoRefresh) {
            reload()
            delay(1500)
        }
    }

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.scrollToItem(lines.lastIndex)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("alkaid0 日志", style = MaterialTheme.typography.titleMedium)
                Text(
                    "/var/log/alkaid0/log.log",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { scope.launch { reload() } }) { Text("刷新") }
            TextButton(onClick = {
                if (lines.isEmpty()) {
                    Toast.makeText(context, "暂无日志", Toast.LENGTH_SHORT).show()
                } else {
                    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("alkaid0 log", lines.joinToString("\n")))
                    Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                }
            }) { Text("复制") }
            IconButton(onClick = {
                val file = graph.paths.alkaid0Log
                if (!file.isFile) {
                    Toast.makeText(context, "日志文件还不存在", Toast.LENGTH_SHORT).show()
                } else {
                    runCatching {
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, "分享 alkaid0 日志"))
                    }.onFailure {
                        Toast.makeText(context, "分享失败: ${it.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }) {
                Icon(Icons.Default.Share, contentDescription = "分享日志")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "自动刷新",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Switch(checked = autoRefresh, onCheckedChange = { autoRefresh = it })
        }

        readError?.let {
            Text(
                "读取失败: $it",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        Surface(
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxSize(),
        ) {
            if (lines.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        emptyHint ?: "加载中…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                ) {
                    items(lines.size) { index ->
                        Text(
                            text = lines[index],
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = when {
                                lines[index].contains("[ERROR]") -> MaterialTheme.colorScheme.error
                                lines[index].contains("[WARN]") -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                        )
                    }
                }
            }
        }
    }
}

private fun readTail(file: File, maxLines: Int, maxBytes: Long): List<String> {
    if (!file.isFile) return emptyList()
    RandomAccessFile(file, "r").use { raf ->
        val length = raf.length()
        val start = (length - maxBytes).coerceAtLeast(0)
        val size = (length - start).toInt()
        if (size == 0) return emptyList()
        raf.seek(start)
        val bytes = ByteArray(size)
        raf.readFully(bytes)
        var text = String(bytes, Charsets.UTF_8)
        if (start > 0) {
            text = text.substringAfter('\n', "")
        }
        return text.lineSequence().filter { it.isNotEmpty() }.toList().takeLast(maxLines)
    }
}
