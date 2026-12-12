package com.wallpaperhub.ui.viewmodel

import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.withLock
import android.app.Application
import androidx.room.withTransaction
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wallpaperhub.WallpaperHubApp
import com.wallpaperhub.data.db.AppDatabase
import com.wallpaperhub.data.db.WallpaperEntity
import com.wallpaperhub.data.repo.ImportBatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Round 4 grouping metadata; does not write playback session/crop state. */
class LibraryGroupingViewModel(app: Application) : AndroidViewModel(app) {
    private val appContext = app.applicationContext
    private val database = AppDatabase.getInstance(app)
    private val dao = database.wallpaperDao()
    private val repository = (app as WallpaperHubApp).repository
    private val imports = ImportBatch(appContext, repository)

    val wallpapers: StateFlow<List<WallpaperEntity>> = dao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val groupTags = wallpapers
        .map { items ->
            items.asSequence()
                .mapNotNull { it.groupTag?.trim()?.takeIf(String::isNotBlank) }
                .distinctBy { it.lowercase() }
                .sortedWith(String.CASE_INSENSITIVE_ORDER)
                .toList()
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _importMessage = MutableStateFlow<String?>(null)
    val importMessage: StateFlow<String?> = _importMessage.asStateFlow()

    fun assignGroup(wallpaperIds: Set<String>, rawTag: String?) {
        if (wallpaperIds.isEmpty()) return
        val normalized = rawTag?.trim()?.takeIf { it.isNotBlank() }?.take(48)
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                database.withTransaction {
                    wallpaperIds.chunked(800).forEach { dao.assignGroup(it, normalized) }
                }
            }
        }
    }

    fun importIntoGroup(uris: List<Uri>, rawTag: String) {
        if (uris.isEmpty()) return
        val group = rawTag.trim().take(48)
        if (group.isBlank()) {
            _importMessage.value = "请先输入或选择目标分组"
            return
        }
        viewModelScope.launch {
            val message = try {
                val batch = withContext(Dispatchers.IO) {
                    repository.importMutex.withLock { imports.collect(uris, group) }
                }
                buildString {
                    append("导入到「").append(group).append("」：新增 ").append(batch.result.total).append(" 项")
                    if (batch.duplicates > 0) append("，完全重复 ").append(batch.duplicates).append(" 项")
                    val other = batch.result.skipped - batch.duplicates
                    if (other > 0) append("，其他跳过 ").append(other).append(" 项")
                    if (batch.queued > 0) append("，加入轮播 ").append(batch.queued).append(" 项")
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (_: Exception) {
                "未能完成导入，请先检查图库、文件权限和剩余空间。"
            }
            _importMessage.value = message
        }
    }
}
