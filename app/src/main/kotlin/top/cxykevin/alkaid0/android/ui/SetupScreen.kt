package top.cxykevin.alkaid0.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import top.cxykevin.alkaid0.android.AppGraph
import top.cxykevin.alkaid0.android.BuildConfig
import top.cxykevin.alkaid0.android.core.RootfsManager

/**
 * First-run installer. Nothing else in the app is reachable until a rootfs is
 * extracted and verified, which keeps every later screen free of "not ready"
 * special cases.
 */
@Composable
fun SetupScreen(graph: AppGraph, onInstalled: () -> Unit) {
    val scope = rememberCoroutineScope()
    val progressFlow = remember { MutableStateFlow<RootfsManager.Progress?>(null) }
    val progress by progressFlow.collectAsState()
    var error by remember { mutableStateOf<String?>(null) }
    var installing by remember { mutableStateOf(false) }

    val abi = remember { graph.rootfs.abi() }
    val info = remember { runCatching { graph.rootfs.assetInfo() }.getOrDefault(emptyMap()) }
    val hasAssets = remember {
        runCatching {
            val a = abi ?: return@runCatching false
            graph.rootfs.hasBundledRootfs(a)
        }.getOrDefault(false)
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Text(
                text = "Alkaid0",
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "Alkaid0 for Android",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text(
                text = "在手机里跑一个完整的 Linux：",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(top = 8.dp),
            )

            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    bullet("Alpine Linux ${info["alpine"] ?: "3.24"}（完整用户空间）")
                    bullet("Python ${info["python"] ?: "3.14"} + 预装 IPython / openai / dynworkflow")
                    bullet("alkaid0 ${info["alkaid0"] ?: BuildConfig.ALKAID0_VERSION} 服务端（GPL-3.0）")
                    bullet("proot 用户态容器，无需 root、无需解锁")
                    bullet("git / vim / curl / ripgrep 等常用工具")
                }
            }

            HorizontalDivider()

            InfoLine("设备 ABI", abi ?: "不支持（需要 arm64-v8a 或 x86_64）")
            if (info.isNotEmpty()) {
                InfoLine("rootfs 大小", (info["size"]?.toLongOrNull()?.div(1024 * 1024))?.let { "$it MB（压缩）" } ?: "未知")
            }
            InfoLine("运行方式", "proot + Alpine rootfs，仅在本应用私有目录内")

            if (!hasAssets) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("APK 中没有当前设备 ABI 的 rootfs 资源", fontWeight = FontWeight.SemiBold)
                        Text(
                            "请在源码目录运行：\n./toolchain/fetch-proot.sh\n./toolchain/build-rootfs.sh ${abi ?: "arm64"}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            if (error != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("安装失败", fontWeight = FontWeight.SemiBold)
                        Text(error ?: "", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { error = null }) { Text("知道了") }
                    }
                }
            }

            if (installing) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(modifier = Modifier.padding(2.dp), strokeWidth = 2.dp)
                        Text(
                            text = progress?.message ?: "正在准备…",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    if ((progress?.entries ?: 0) > 0) {
                        Text(
                            text = "已解压 ${progress?.entries} 个文件",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = "首次安装需要 1–3 分钟，请保持屏幕常亮；中途退出会从零开始。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Button(
                onClick = {
                    installing = true
                    error = null
                    scope.launch {
                        try {
                            graph.rootfs.install { p -> progressFlow.value = p }
                            progressFlow.value = null
                            onInstalled()
                        } catch (e: Exception) {
                            error = e.message ?: "未知错误"
                        } finally {
                            installing = false
                            progressFlow.value = null
                        }
                    }
                },
                enabled = hasAssets && !installing,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (installing) "正在安装…" else "开始安装")
            }

            Text(
                text = "rootfs 会解压到应用私有目录，不会占用 /sdcard，也不会修改系统。" +
                    "卸载应用即完全删除。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp,
            )
        }
    }
}

@Composable
private fun bullet(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("•", color = MaterialTheme.colorScheme.primary)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}
