package com.wallpaperhub.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.wallpaperhub.data.repo.LocalCopyCheck
import com.wallpaperhub.data.repo.LocalCopyCheck.Status
import com.wallpaperhub.ui.theme.MatchSheetSystemBars
import com.wallpaperhub.ui.theme.sheetContentInsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CopyCheckSheet(close: () -> Unit) {
    val context = LocalContext.current
    var run by remember { mutableIntStateOf(0) }
    var report by remember(run) { mutableStateOf<LocalCopyCheck.Report?>(null) }
    var failed by remember(run) { mutableStateOf(false) }
    var progress by remember(run) { mutableStateOf("正在读取副本清单") }
    LaunchedEffect(run) {
        try {
            report = LocalCopyCheck.scan(context) { i, count ->
                withContext(Dispatchers.Main) { progress = "正在核对 · $i / $count" }
            }
        } catch (c: CancellationException) { throw c }
        catch (_: Exception) { failed = true }
    }
    ModalBottomSheet(onDismissRequest = close,
        // A fast result can replace the short loading pane while its show animation is running.
        // Keep the expanded anchor stationary; the body scrolls, including above a visible IME.
        modifier = Modifier.fillMaxHeight(0.82f),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        contentWindowInsets = { sheetContentInsets() }) {
        MatchSheetSystemBars()
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(20.dp, 4.dp, 20.dp, 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val result = report
            item {
                Text("副本体检", style = MaterialTheme.typography.titleLarge)
                Text("只看应用内副本能否打开并读到首字节，不检查画质或完整性，不访问外部图库。不会删除或改动任何记录。",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                when {
                    failed -> Text("未能完成检查，请确认存储可用后重试。")
                    result == null -> {
                        Text(progress)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    else -> {
                        Text("可读 ${result.readable} · 待核对 ${result.issues.size}",
                            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        Text("副本 ${result.checked} 项，另有 ${result.skipped} 项不在当前可定位的副本目录，未检查。")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (failed || result != null) OutlinedButton(onClick = { run++ }) { Text("重新检查") }
                    TextButton(onClick = close) { Text(if (failed || result != null) "完成" else "取消检查") }
                }
            }
            if (result != null && result.issues.isNotEmpty()) {
                item { Text("请先确认存储已挂载，再复检。不要清除应用数据或用同名文件覆盖。轮播与收藏优先列出。", style = MaterialTheme.typography.bodyMedium) }
                items(result.issues, key = { it.id }) { item ->
                    ElevatedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(item.title, style = MaterialTheme.typography.titleMedium)
                            val label = when (item.status) {
                                Status.UNMOUNTED -> "目录暂不可用"
                                Status.MISSING -> "未找到文件"
                                Status.EMPTY -> "空文件"
                                Status.UNSAFE -> "路径异常，未读取"
                                else -> "暂时无法读取"
                            }
                            Text(label + (if (item.playing) " · 轮播" else "") +
                                (if (item.favorite) " · 收藏" else ""), color = MaterialTheme.colorScheme.primary)
                            item.baseName?.let { Text("副本名：$it", style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        }
    }
}
