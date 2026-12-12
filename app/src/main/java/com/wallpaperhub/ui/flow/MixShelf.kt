package com.wallpaperhub.ui.flow

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wallpaperhub.data.db.MixSummary
import com.wallpaperhub.data.db.WallpaperEntity
import com.wallpaperhub.playback.engine.*
import com.wallpaperhub.ui.designsystem.CachedWallpaperTileImage
import com.wallpaperhub.ui.theme.MatchSheetSystemBars
import com.wallpaperhub.ui.theme.sheetContentInsets
import com.wallpaperhub.wallpaper.VideoWallpaperSettings.PlaybackMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun message(error: Exception): String = when (error) {
    is CancellationException -> throw error
    is MixChanged -> "片单、轮播或图库已有变化，请重新查看后再操作。"
    is NameTaken -> "已有同名片单，请换个名字。"
    is PlaybackBusy -> "正在切换壁纸，等画面稳定后再试。"
    is IllegalArgumentException -> "请输入 1 至 48 个字，不含控制字符或系统保留名称。"
    else -> "操作未完成。请检查可用空间后重试。"
}

@Composable
internal fun SaveMixDialog(
    selection: List<WallpaperEntity>, fromQueue: Boolean, onDismiss: () -> Unit,
    onSaving: (Boolean) -> Unit = {}, onSaved: () -> Unit,
) {
    val context = LocalContext.current
    val library = remember(context) { MixLibrary(context) }
    val scope = rememberCoroutineScope()
    // Freeze exactly the selection shown when the user opened the dialog.
    val captured = remember { selection }
    var total by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(captured) {
        total = withContext(Dispatchers.Default) { captured.mapTo(HashSet()) { it.id }.size }
    }
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val form: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("保存 ${total ?: "…"} 张壁纸的名单，不复制原文件。之后在「轮播 → 片单」切换。")
            OutlinedTextField(
                value = name, onValueChange = { name = it; error = null },
                label = { Text("片单名称") }, placeholder = { Text("例如：夜色与海") },
                modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !saving,
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
    val submit: () -> Unit = {
        if (!saving) {
            saving = true
            onSaving(true)
            scope.launch {
                try {
                    library.save(name, captured, fromQueue)
                    onSaved()
                } catch (e: Exception) {
                    error = message(e)
                } finally { saving = false; onSaving(false) }
            }
        }
    }
    val ready = !saving && name.isNotBlank() && (total ?: 0) > 0
    val action = if (saving) "保存中" else "保存片单"
    if (fromQueue) {
        ShelfPrompt("存为片单", action, ready, saving, onDismiss, submit, form)
    } else {
        AlertDialog(onDismissRequest = { if (!saving) onDismiss() },
            title = { Text("存为片单") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { form() } },
            confirmButton = { TextButton(enabled = ready, onClick = submit) { Text(action) } },
            dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text("取消") } })
    }
}

/** Keep focus in one accessible window when switching between list, review and confirmation. */
@Composable
private fun ShelfPrompt(
    title: String, action: String, ready: Boolean, busy: Boolean,
    cancel: () -> Unit, submit: () -> Unit, content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
        .padding(20.dp, 4.dp, 20.dp, 28.dp).semantics { paneTitle = title },
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
        content()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)) {
            TextButton(onClick = cancel, enabled = !busy) { Text("取消") }
            Button(onClick = submit, enabled = ready && !busy) { Text(action) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MixShelf(queue: List<WallpaperEntity>, onDismiss: () -> Unit, onActivated: (Int) -> Unit) {
    val context = LocalContext.current
    val library = remember(context) { MixLibrary(context) }
    val mixes by library.items.collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var forgetting by remember { mutableStateOf<MixSummary?>(null) }
    var offer by remember { mutableStateOf<MixOffer?>(null) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    fun runAction(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        feedback = null
        scope.launch {
            try { action() }
            catch (e: Exception) { feedback = message(e) }
            finally { busy = false }
        }
    }
    ModalBottomSheet(onDismissRequest = { if (!busy) onDismiss() },
        // A fast result can replace the short loading pane while its show animation is running.
        // Keep the expanded anchor stationary; the body scrolls, including above a visible IME.
        modifier = Modifier.fillMaxHeight(0.82f),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true,
            confirmValueChange = { it != SheetValue.Hidden || !busy }),
        contentWindowInsets = { sheetContentInsets() }) {
        MatchSheetSystemBars()
        val preview = offer
        val remove = forgetting
        if (saving) {
            SaveMixDialog(queue, true, { saving = false }, onSaving = { busy = it }) {
                saving = false
                feedback = "已保存当前片单"
            }
            return@ModalBottomSheet
        }
        if (preview != null) {
            ShelfPrompt(preview.mix.name, "替换轮播", preview.media > 0, busy,
                cancel = { offer = null },
                submit = {
                    offer = null
                    runAction {
                        val result = PlaybackOrderCoordinator.activateMix(context, preview)
                        onActivated(result.queueSize)
                    }
                }) { OfferBody(preview) }
            return@ModalBottomSheet
        }
        if (remove != null) {
            ShelfPrompt("移除这份片单？", "移除片单", true, busy,
                cancel = { forgetting = null },
                submit = {
                    forgetting = null
                    runAction { library.forget(remove); feedback = "已移除片单" }
                }) { Text("仅移除「${remove.name}」的名单。当前轮播、图库和原文件不变。") }
            return@ModalBottomSheet
        }
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(20.dp, 4.dp, 20.dp, 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text("我的片单", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text("切换收藏组合，不必清空再逐张添加。片单不复制文件，也不会恢复已删素材。",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp))
                if (queue.isNotEmpty()) {
                    Button(onClick = { saving = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("保存当前轮播")
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                feedback?.let { Text(it, modifier = Modifier.padding(top = 10.dp)) }
            }
            if (mixes.isEmpty()) item {
                Text("还没有片单。可在图库筛选或长按多选后保存。", style = MaterialTheme.typography.bodyMedium)
            }
            items(mixes, key = { it.id }) { mix ->
                val previous = mix.id == MixPolicy.PREVIOUS_ID
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(mix.name, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                            Text("${mix.total} 张" + if (previous) " · 最近一次自动保留" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(enabled = !busy, onClick = {
                            runAction { offer = PlaybackOrderCoordinator.previewMix(context, mix) }
                        }) { Text(if (previous) "找回" else "查看") }
                        IconButton(enabled = !busy, onClick = { forgetting = mix }) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = "移除片单：${mix.name}")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OfferBody(offer: MixOffer) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (offer.covers.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                offer.covers.forEach { item ->
                    CachedWallpaperTileImage(item, context,
                        Modifier.weight(1f).height(88.dp).clip(MaterialTheme.shapes.medium))
                }
            }
        }
        Text("图库中 ${offer.media} 张 · 视频 ${offer.videos} 张 · 收藏 ${offer.favorites} 张")
        if (offer.missing > 0) Text("有 ${offer.missing} 张已不在图库，将跳过。", color = MaterialTheme.colorScheme.error)
        if (offer.media > 0) {
            val mode = PlaybackMode.fromValue(offer.rules.mode)
            val label = if (mode == PlaybackMode.SEQUENTIAL && offer.rules.reversed) "逆序播放" else mode?.label
            Text("$label · ${offer.positions} 个位置，收藏占 ${offer.favoritePositions} 次", fontWeight = FontWeight.SemiBold)
            Text("按现在的规则重新排一轮。上方为部分成员，不代表顺序。若当前壁纸不在片单内，运行中的桌面将切换。")
            Text("替换或清空时保留上一份非空名单，可从「找回」恢复成员。不会恢复旧顺序或进度。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
