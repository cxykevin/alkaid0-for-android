package top.cxykevin.alkaid0.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import top.cxykevin.alkaid0.android.AppGraph

@Composable
fun ApiAccessScreen(graph: AppGraph) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(graph.prefs.apiAllowedPackages) }
    var denied by remember { mutableStateOf(graph.prefs.apiDeniedPackages) }

    fun refresh() {
        allowed = graph.prefs.apiAllowedPackages
        denied = graph.prefs.apiDeniedPackages
    }

    LaunchedEffect(Unit) { refresh() }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("应用 API 授权", style = MaterialTheme.typography.titleMedium)
                Text(
                    "已批准：${allowed.size} 个 · 已拒绝：${denied.size} 个",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { refresh() }) { Text("刷新") }
        }
        Text(
            "已批准的应用请求 API 时会静默放行；吊销后，该应用下次请求会重新弹窗。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )

        if (allowed.isEmpty() && denied.isEmpty()) {
            Text(
                "还没有应用请求过 API。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp),
            )
            return@Column
        }

        LazyColumn(Modifier.fillMaxSize()) {
            items(allowed.sorted()) { pkg ->
                AccessRow(
                    pkg = pkg,
                    label = appLabel(context, pkg),
                    status = "已允许",
                    action = "吊销",
                ) {
                    graph.prefs.revokeApiPackage(pkg)
                    refresh()
                }
            }
            items(denied.sorted()) { pkg ->
                AccessRow(
                    pkg = pkg,
                    label = appLabel(context, pkg),
                    status = "已拒绝",
                    action = "解除",
                ) {
                    graph.prefs.revokeApiPackage(pkg)
                    refresh()
                }
            }
        }
    }
}

@Composable
private fun AccessRow(
    pkg: String,
    label: String,
    status: String,
    action: String,
    onAction: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyMedium)
                Text(
                    "$pkg · $status",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onAction) { Text(action) }
        }
        HorizontalDivider(Modifier.fillMaxWidth().padding(top = 8.dp))
    }
}

private fun appLabel(context: android.content.Context, pkg: String): String = runCatching {
    val info = context.packageManager.getApplicationInfo(pkg, 0)
    context.packageManager.getApplicationLabel(info).toString()
}.getOrDefault(pkg)
