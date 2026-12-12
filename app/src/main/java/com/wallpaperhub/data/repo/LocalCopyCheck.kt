package com.wallpaperhub.data.repo

import android.content.Context
import android.net.Uri
import com.wallpaperhub.data.db.AppDatabase
import com.wallpaperhub.data.db.CopyRecord
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A read-only, opt-in availability check. No decode, provider, repair, grants or telemetry. */
internal object LocalCopyCheck {
    enum class Status { AVAILABLE, OUTSIDE, UNMOUNTED, MISSING, EMPTY, CANNOT_READ, UNSAFE }
    data class Issue(val id: String, val title: String, val favorite: Boolean, val playing: Boolean,
        val status: Status, val baseName: String?)
    data class Report(val readable: Int, val skipped: Int, val issues: List<Issue>) {
        val checked get() = readable + issues.size
    }

    internal fun probe(roots: List<File>, file: File?): Status {
        if (file == null) return Status.OUTSIDE
        val root = roots.firstOrNull { file.absolutePath.startsWith(it.absolutePath + File.separator) }
            ?: return Status.OUTSIDE
        return try {
            when {
                !root.isDirectory || !root.canRead() -> Status.UNMOUNTED
                !LocalMediaGuard.ownsWithoutAliases(root, file) -> Status.UNSAFE
                !file.exists() -> Status.MISSING
                !file.isFile || !file.canRead() -> Status.CANNOT_READ
                file.length() == 0L -> Status.EMPTY
                file.inputStream().use { it.read() } < 0 -> Status.CANNOT_READ
                else -> Status.AVAILABLE
            }
        } catch (_: Exception) { Status.CANNOT_READ }
    }

    internal suspend fun inspect(
        rows: List<CopyRecord>, roots: List<File>, resolve: (String) -> File?,
        progress: suspend (Int, Int) -> Unit,
    ): Report {
        val issues = mutableListOf<Issue>()
        var good = 0
        var skipped = 0
        for ((i, row) in rows.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (i % 64 == 0) progress(i, rows.size)
            val file = resolve(row.uri)
            when (val outcome = probe(roots, file)) {
                Status.AVAILABLE -> good++
                Status.OUTSIDE -> skipped++
                else -> issues += Issue(row.id, row.name, row.isFavorite, row.inPlaylist, outcome,
                    file?.name?.takeUnless { outcome == Status.UNSAFE })
            }
        }
        progress(rows.size, rows.size)
        return Report(good, skipped, issues.sortedWith(compareByDescending<Issue> { it.playing }
            .thenByDescending { it.favorite }.thenBy { it.title }))
    }

    suspend fun scan(context: Context, progress: suspend (Int, Int) -> Unit): Report =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            // Release the read transaction before touching storage. No ContentResolver fallback:
            // even an innocuous open of an arbitrary document provider might cause a remote fetch.
            val rows = AppDatabase.getInstance(app).wallpaperDao().copyRecords()
            val roots = listOfNotNull(app.getExternalFilesDir(null), app.filesDir)
                .map { File(it, "wallpapers") }
            inspect(rows, roots, { value ->
                val uri = Uri.parse(value)
                if (uri.scheme == "file" && uri.authority.isNullOrEmpty()) uri.path?.let(::File) else null
            }, progress)
        }
}
