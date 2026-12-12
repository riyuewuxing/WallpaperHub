package com.wallpaperhub.data.repo

import java.io.File
import java.io.InputStream

/** Only canonical children of the designated media root are owned. A textual prefix is not enough. */
internal object LocalMediaGuard {
    fun owns(root: File, target: File): Boolean = try {
        val parent = root.canonicalFile
        val child = target.canonicalFile
        child != parent && child.path.startsWith(parent.path + File.separator)
    } catch (_: Exception) { false }

    /** A shortcut inside the media directory must never delete its referent. */
    fun ownsWithoutAliases(root: File, target: File): Boolean = try {
        val prefix = root.absolutePath + File.separator
        val relative = target.absolutePath.removePrefix(prefix)
        target.absolutePath.startsWith(prefix) && relative.isNotEmpty() &&
            relative.split(File.separatorChar).none { it == ".." || it == "." } &&
            owns(root, target) && File(root.canonicalFile, relative) == target.canonicalFile
    } catch (_: Exception) { false }

    /** Cache roots may contain aliases. Never follow one, even if it points back under the root. */
    fun inspectCache(root: File, evict: Boolean): Pair<Long, Boolean> {
        var size = 0L
        var complete = true
        fun visit(directory: File, depth: Int) {
            val entries = if (depth < 24) directory.listFiles() else null
            if (entries == null) { complete = false; return }
            for (child in entries) {
                if (evict && depth == 0 && child.name == "image_cache") continue
                if (child.canonicalFile != child.absoluteFile || !owns(root, child)) {
                    complete = false
                    continue
                }
                if (child.isDirectory) visit(child, depth + 1) else size += child.length()
                if (evict && !child.delete() && child.exists()) complete = false
            }
        }
        try {
            if (root.exists()) visit(root.canonicalFile, 0)
        } catch (_: Exception) { complete = false }
        return size to complete
    }

    /** Leave room for the millis/UUID prefix and extension on a 255-byte filesystem. */
    fun shortStem(stem: String): String {
        var end = stem.length.coerceAtMost(80)
        while (end > 0 && (stem[end-1].isHighSurrogate() || stem.take(end).toByteArray().size > 180)) end--
        return stem.take(end).ifBlank { "wallpaper" }
    }

    /** Never leave a partially copied URI discoverable by the library scanner. */
    fun copy(input: InputStream, target: File): Boolean {
        val root = target.parentFile ?: return false
        if (!owns(root, target) || target.exists()) return false
        val staging = File.createTempFile(".wph-", ".partial", root)
        try {
            val bytes = staging.outputStream().use { output ->
                val size = input.copyTo(output)
                output.fd.sync()
                size
            }
            return bytes > 0L && staging.length() == bytes && !target.exists() && staging.renameTo(target)
        } finally {
            if (staging.exists()) staging.delete()
        }
    }
}
