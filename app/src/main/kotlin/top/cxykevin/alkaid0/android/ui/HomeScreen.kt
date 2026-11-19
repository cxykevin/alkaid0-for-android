package top.cxykevin.alkaid0.android.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import top.cxykevin.alkaid0.android.AppGraph
import top.cxykevin.alkaid0.android.BuildConfig
import top.cxykevin.alkaid0.android.core.ContainerManager
import top.cxykevin.alkaid0.android.core.ProotCommand
import top.cxykevin.alkaid0.android.core.RootfsManager
import top.cxykevin.alkaid0.android.service.Alkaid0Service
import top.cxykevin.alkaid0.android.service.KeepAliveOverlay
import top.cxykevin.alkaid0.android.ui.components.InfoRow
import top.cxykevin.alkaid0.android.ui.components.SectionCard
import top.cxykevin.alkaid0.android.ui.components.StatusBadge

/**
 * The only screen the app exposes: container on/off, API key readout and a few
 * runtime switches. Chat/config/model editing intentionally live in alkaid0
 * itself and are not duplicated here.
 */
@Composable
fun HomeScreen(graph: AppGraph) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by graph.container.state.collectAsState()
    val running = state is ContainerManager.State.Running ||
        state is ContainerManager.State.Starting ||
        state is ContainerManager.State.Stopping

    var showLogs by remember { mutableStateOf(false) }
    var showAlkaid0Logs by remember { mutableStateOf(false) }
    var showTerminal by remember { mutableStateOf(false) }
    var showApiAccess by remember { mutableStateOf(false) }
    var showConfigDialog by remember { mutableStateOf(false) }
    var configText by remember { mutableStateOf<String?>(null) }
    var apiKey by remember { mutableStateOf("") }
    var keyHint by remember { mutableStateOf("配置文件还没生成，alkaid0 还未启动") }

    var busy by remember { mutableStateOf(false) }
    var installMessage by remember { mutableStateOf("") }
    val installProgress = remember { MutableStateFlow<RootfsManager.Progress?>(null) }
    val progress by installProgress.collectAsState()

    var confirmReinstall by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }

    var autoStart by remember { mutableStateOf(graph.prefs.autoStartOnBoot) }
    var keepAwake by remember { mutableStateOf(graph.prefs.keepAwake) }
    var autoRestart by remember { mutableStateOf(graph.prefs.autoRestart) }
    var bindSdcard by remember { mutableStateOf(graph.prefs.bindSharedStorage) }
    var noSeccomp by remember { mutableStateOf(graph.prefs.disableSeccomp) }
    var overlayKeepAlive by remember { mutableStateOf(graph.prefs.overlayKeepAlive) }

    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun refreshKey() {
        val file = graph.paths.configFile
        configText = if (file.isFile) runCatching { file.readText() }.getOrNull() else null
        val text = configText
        apiKey = if (text == null) {
            ""
        } else {
            runCatching { graph.config.server().key }
                .getOrDefault("")
                .takeUnless { it == "missing" }
                .orEmpty()
        }
        keyHint = when {
            text == null -> "配置文件还没生成，alkaid0 还未启动"
            apiKey.isBlank() -> "配置里还没有 API 密钥，alkaid0 还未生成"
            else -> ""
        }
    }

    fun openConfigExternally() {
        val uri = runCatching {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.files",
                graph.paths.configFile,
            )
        }.getOrElse {
            toast("无法共享配置: ${it.message}")
            return
        }
        fun launch(type: String): Boolean = try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, type)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "用外部应用打开 alkaid0 配置"))
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
        if (!launch("application/json") && !launch("text/plain")) {
            toast("没有可以打开 JSON 的应用")
        }
    }

    LaunchedEffect(Unit) { refreshKey() }
    LaunchedEffect(state) { refreshKey() }

    LifecycleResumeEffect(Unit) {
        val enabled = graph.prefs.overlayKeepAlive
        if (overlayKeepAlive != enabled) overlayKeepAlive = enabled
        if (enabled && Settings.canDrawOverlays(context)) {
            KeepAliveOverlay.show(context)
        }
        onPauseOrDispose { }
    }

    if (showLogs) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TextButton(
                onClick = { showLogs = false },
                modifier = Modifier.padding(start = 8.dp),
            ) { Text("← 返回") }
            LogsScreen(graph)
        }
        return
    }

    if (showAlkaid0Logs) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TextButton(
                onClick = { showAlkaid0Logs = false },
                modifier = Modifier.padding(start = 8.dp),
            ) { Text("← 返回") }
            Alkaid0LogScreen(graph)
        }
        return
    }

    if (showTerminal) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TextButton(
                onClick = { showTerminal = false },
                modifier = Modifier.padding(start = 8.dp),
            ) { Text("← 返回") }
            TerminalScreen(graph)
        }
        return
    }

    if (showApiAccess) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TextButton(
                onClick = { showApiAccess = false },
                modifier = Modifier.padding(start = 8.dp),
            ) { Text("← 返回") }
            ApiAccessScreen(graph)
        }
        return
    }

    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val columns = if (maxWidth >= 840.dp) GridCells.Fixed(2) else GridCells.Fixed(1)
        LazyVerticalGrid(
            columns = columns,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SectionCard(
                    title = "运行状态",
                    trailing = {
                        StatusBadge(
                            text = if (running) "运行中" else "已停止",
                            color = if (running) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outline,
                        )
                    },
                ) {
                    InfoRow("容器", stateText(state))
                    Button(
                        onClick = {
                            if (running) Alkaid0Service.stop(context)
                            else runCatching { Alkaid0Service.start(context) }
                                .onFailure { toast("启动失败: ${it.message}") }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                    ) {
                        Text(if (running) "停止 alkaid0" else "启动 alkaid0")
                    }
                    Text(
                        "容器在后台运行，退出界面不影响；关闭请点上面的停止。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                SectionCard(title = "API 密钥（只读）") {
                    if (apiKey.isBlank()) {
                        Text("—", style = MaterialTheme.typography.titleMedium)
                        Text(
                            keyHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        SelectionContainer {
                            Text(
                                apiKey,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { refreshKey() }) { Text("刷新") }
                        TextButton(onClick = {
                            refreshKey()
                            if (configText == null) {
                                toast("config.json 还不存在，先启动一次 alkaid0")
                            } else {
                                showConfigDialog = true
                            }
                        }) { Text("读取配置文件") }
                    }
                    Text(
                        "密钥由 alkaid0 自己生成并写入 /etc/alkaid0/config.json，这里只读取显示。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "内置 FTP：ftp://alkaid0@127.0.0.1:7421 · 密码 ${apiKey.ifBlank { "alkaid0" }} · 根目录 /workspace",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                SectionCard(title = "设置") {
                    SwitchRow(
                        title = "开机自启",
                        description = "设备启动后自动拉起 alkaid0 容器",
                        checked = autoStart,
                    ) {
                        autoStart = it
                        graph.prefs.autoStartOnBoot = it
                    }
                    SwitchRow(
                        title = "保持唤醒（WAKE_LOCK）",
                        description = "持有 partial wake lock，避免后台被休眠",
                        checked = keepAwake,
                    ) {
                        keepAwake = it
                        graph.prefs.keepAwake = it
                    }
                    SwitchRow(
                        title = "1px 悬浮窗保活",
                        description = "显示 1×1 透明悬浮窗，进一步降低后台被回收概率；需要悬浮窗权限",
                        checked = overlayKeepAlive,
                    ) { enabled ->
                        overlayKeepAlive = enabled
                        graph.prefs.overlayKeepAlive = enabled
                        if (enabled) {
                            if (Settings.canDrawOverlays(context)) {
                                if (!KeepAliveOverlay.show(context)) {
                                    toast("悬浮窗创建失败")
                                }
                            } else {
                                toast("请授予悬浮窗权限")
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:${context.packageName}"),
                                        ),
                                    )
                                }.onFailure { toast("请在系统设置中授予悬浮窗权限") }
                            }
                        } else {
                            KeepAliveOverlay.hide()
                        }
                    }
                    SwitchRow(
                        title = "崩溃后自动重启",
                        description = "容器异常退出时按退避间隔重启",
                        checked = autoRestart,
                    ) {
                        autoRestart = it
                        graph.prefs.autoRestart = it
                    }
                    SwitchRow(
                        title = "关闭 seccomp 兼容层",
                        description = "部分内核下 proot 需要 PROOT_NO_SECCOMP=1，重启容器生效",
                        checked = noSeccomp,
                    ) {
                        noSeccomp = it
                        graph.prefs.disableSeccomp = it
                    }
                    SwitchRow(
                        title = "挂载 /sdcard",
                        description = "把共享存储 bind 进容器；需要“所有文件访问”权限，重启容器生效",
                        checked = bindSdcard,
                    ) { enabled ->
                        bindSdcard = enabled
                        graph.prefs.bindSharedStorage = enabled
                        if (enabled && !ProotCommand.sharedStorageUsable(context)) {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                        Uri.parse("package:${context.packageName}"),
                                    ),
                                )
                            }.onFailure { toast("请在系统设置里授予所有文件访问权限") }
                        }
                    }
                    Text(
                        "前台服务使用 specialUse 类型；WAKE_LOCK 与 1px 悬浮窗可独立开关。修改后需停止/启动一次容器生效。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                SectionCard(title = "维护") {
                    TextButton(onClick = { showLogs = true }) { Text("查看系统日志") }
                    TextButton(onClick = { showAlkaid0Logs = true }) { Text("查看 alkaid0 日志") }
                    TextButton(onClick = { showTerminal = true }) { Text("打开终端") }
                    TextButton(onClick = { showApiAccess = true }) { Text("应用 API 授权") }
                    TextButton(onClick = { confirmReinstall = true }, enabled = !busy) {
                        Text("重新安装 rootfs")
                    }
                    TextButton(onClick = { confirmReset = true }, enabled = !busy) {
                        Text("清除 alkaid0 数据（配置/会话/venv）")
                    }
                    if (busy) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            installMessage.ifBlank { progress?.message ?: "处理中…" },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if ((progress?.entries ?: 0) > 0) {
                            Text(
                                "已解压 ${progress?.entries} 个文件",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    "alkaid0 ${BuildConfig.ALKAID0_VERSION} · rootfs ${graph.rootfs.installedTag() ?: "未安装"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (showConfigDialog) {
        AlertDialog(
            onDismissRequest = { showConfigDialog = false },
            title = { Text("config.json") },
            text = {
                Box(
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    SelectionContainer {
                        Text(
                            configText.orEmpty(),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showConfigDialog = false }) { Text("关闭") }
            },
            dismissButton = {
                TextButton(onClick = { openConfigExternally() }) { Text("用外部应用打开") }
            },
        )
    }

    if (confirmReinstall) {
        AlertDialog(
            onDismissRequest = { confirmReinstall = false },
            title = { Text("重新安装 rootfs？") },
            text = { Text("会停止容器并重新解压 APK 内置的系统镜像，配置和会话数据保留。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmReinstall = false
                    scope.launch {
                        busy = true
                        installMessage = "正在停止容器…"
                        runCatching {
                            graph.container.stopAndWait()
                            graph.rootfs.install { p ->
                                installProgress.value = p
                                installMessage = p.message
                            }
                        }.onFailure { toast("重装失败: ${it.message}") }
                        installProgress.value = null
                        busy = false
                        refreshKey()
                    }
                }) { Text("重装") }
            },
            dismissButton = {
                TextButton(onClick = { confirmReinstall = false }) { Text("取消") }
            },
        )
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("清除 alkaid0 数据？") },
            text = { Text("将删除配置、会话数据库和 venv，下次启动时由 alkaid0 重新生成。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    scope.launch {
                        busy = true
                        installMessage = "正在清除…"
                        runCatching {
                            graph.container.stopAndWait()
                            graph.rootfs.resetAlkaid0Data()
                        }.onFailure { toast("清除失败: ${it.message}") }
                        busy = false
                        refreshKey()
                    }
                }) { Text("清除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.fillMaxWidth(0.82f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun stateText(state: ContainerManager.State): String = when (state) {
    ContainerManager.State.Stopped -> "已停止"
    is ContainerManager.State.Starting -> state.message
    is ContainerManager.State.Running -> "运行中 · 127.0.0.1:${state.port}"
    is ContainerManager.State.Stopping -> state.message
    is ContainerManager.State.Failed -> state.message
}
