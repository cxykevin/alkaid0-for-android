package top.cxykevin.alkaid0.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.cxykevin.alkaid0.android.AppGraph
import top.cxykevin.alkaid0.android.core.ProotCommand
import top.cxykevin.alkaid0.android.core.TerminalSession

@Composable
fun TerminalScreen(graph: AppGraph) {
    val context = LocalContext.current
    val sessionResult = remember {
        runCatching {
            TerminalSession(
                spec = ProotCommand.shell(
                    context = context,
                    paths = graph.paths,
                    prefs = graph.prefs,
                ),
                workingDir = graph.paths.filesDir,
            )
        }
    }
    val session = sessionResult.getOrNull()
    val error = sessionResult.exceptionOrNull()?.message

    var text by remember { mutableStateOf("") }
    var input by remember { mutableStateOf("") }
    val running by (session?.runningFlow?.collectAsState() ?: mutableStateOf(false))
    val scroll = rememberScrollState()

    LaunchedEffect(session) {
        session?.start()
        session?.outputFlow?.collect { chunk ->
            text = (text + chunk).takeLast(MAX_OUTPUT_CHARS)
        }
    }
    LaunchedEffect(text) {
        scroll.scrollTo(scroll.maxValue)
    }
    DisposableEffect(session) {
        onDispose { session?.close() }
    }

    fun submit() {
        val command = input.trim()
        if (command.isEmpty()) return
        text = (text + "# $command\n").takeLast(MAX_OUTPUT_CHARS)
        input = ""
        session?.send(command)
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(Modifier.fillMaxSize().padding(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("终端", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (running) "Alpine · /workspace" else "Alpine · 已停止",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { text = "" }) { Text("清屏") }
                TextButton(onClick = {
                    text = ""
                    session?.restart()
                }) { Text("重启") }
            }
            Text(
                "提示：这里是普通管道 shell，不支持 vim 等全屏 TUI；cd/环境变量会保持。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 6.dp),
            )

            Surface(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                if (session == null) {
                    Text(
                        "终端不可用: ${error ?: "rootfs 未安装"}",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                } else {
                    SelectionContainer {
                        Text(
                            text = text.ifEmpty { "正在连接 /bin/sh…" },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(scroll)
                                .padding(8.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("输入命令") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submit() }),
                )
                Button(onClick = { submit() }, enabled = running) { Text("发送") }
            }
        }
    }
}

private const val MAX_OUTPUT_CHARS = 120_000
