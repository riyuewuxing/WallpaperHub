package com.wallpaperhub.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun MissingWallpaper(onBack: () -> Unit, retry: () -> Unit) {
    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("暂时无法加载这张壁纸", style = MaterialTheme.typography.titleMedium)
        Text("请检查文件是否已移动或移出图库。", style = MaterialTheme.typography.bodyMedium)
        Button(onClick = retry) { Text("重新加载") }
        TextButton(onClick = onBack) { Text("返回图库") }
    }
}
