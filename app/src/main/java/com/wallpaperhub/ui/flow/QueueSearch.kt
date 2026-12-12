package com.wallpaperhub.ui.flow

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wallpaperhub.ui.designsystem.CachedWallpaperTileImage
import com.wallpaperhub.ui.theme.MatchSheetSystemBars
import com.wallpaperhub.ui.theme.sheetContentInsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueueSearch(index: QueueIndex, onDismiss: () -> Unit, browse: (Int) -> Unit) {
    var query by remember { mutableStateOf("") }
    var liked by remember { mutableStateOf(false) }
    var video by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var matches by remember(index, query, liked, video) { mutableStateOf<IntArray?>(null) }
    LaunchedEffect(index, query, liked, video) {
        val text = query
        val favoriteOnly = liked
        val videoOnly = video
        matches = withContext(Dispatchers.Default) { index.find(text, favoriteOnly, videoOnly) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss,
        // A fast result can replace the short loading pane while its show animation is running.
        // Keep the expanded anchor stationary; the body scrolls, including above a visible IME.
        modifier = Modifier.fillMaxHeight(0.82f),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        contentWindowInsets = { sheetContentInsets() }) {
        MatchSheetSystemBars()
        // The whole sheet scrolls, including in landscape and with the keyboard open.
        LazyColumn(Modifier.fillMaxWidth().imePadding(),
            contentPadding = PaddingValues(18.dp, 4.dp, 18.dp, 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text("查找播放位置", style = MaterialTheme.typography.titleLarge)
                Text("${index.distinct} 张壁纸 · 收藏占 ${index.favoriteSlots}/${index.size} 次，按位置而非时长",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            item {
                OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                    label = { Text("名称、分组或 #序号") }, modifier = Modifier.fillMaxWidth(),
                    trailingIcon = if (query.isEmpty()) null else {
                        { TextButton(onClick = { query = "" }) { Text("清除") } }
                    })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(liked, { liked = !liked }, label = { Text("仅收藏") })
                    FilterChip(video, { video = !video }, label = { Text("仅视频") })
                }
            }
            item {
                Text("点击仅定位到下方卡片，不改变桌面或进度。", style = MaterialTheme.typography.bodySmall)
            }
            val hits = matches
            when {
                hits == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                hits.isEmpty() -> item { Text("没有匹配的位置，试试 #1 或取消筛选。") }
                else -> {
                    item { Text("共 ${hits.size} 个位置", color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                    items(hits.size, key = { hits[it] }) { row ->
                        val slot = hits[row]
                        val media = index.slots[slot]
                        ListItem(
                            headlineContent = { Text(media.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                Text("第 ${slot + 1} 个位置" + (if (media.isFavorite) " · 收藏" else "") +
                                    (media.groupTag?.let { " · $it" } ?: ""),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            leadingContent = {
                                Box(Modifier.size(50.dp).clip(MaterialTheme.shapes.small)) {
                                    CachedWallpaperTileImage(media, context)
                                }
                            },
                            modifier = Modifier.fillMaxWidth().clickable { browse(slot) },
                        )
                    }
                }
            }
        }
    }
}
