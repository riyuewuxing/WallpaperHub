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
