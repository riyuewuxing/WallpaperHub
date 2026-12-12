package com.wallpaperhub.data.repo

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.io.IOException

class LocalMediaGuardTest {
    @Test fun stemRespectsFilesystemByteLimitAndUnicode() {
        for (s in listOf("爱".repeat(99), "a"+"🚀".repeat(80), "", "hello")) {
            val name = LocalMediaGuard.shortStem(s)
            check(name.toByteArray().size <= 180 && name.isNotBlank())
            check(!name.last().isHighSurrogate())
        }
    }

    @get:Rule val temp = TemporaryFolder()

    @Test fun siblingPrefixTraversalAndRootAreNotOwned() {
        val root = temp.newFolder("wallpapers")
        assertFalse(LocalMediaGuard.owns(root, root))
        assertTrue(LocalMediaGuard.owns(root, File(root, "tile.png")))
        assertFalse(LocalMediaGuard.owns(root, File(root, "../wallpapers-old/test.jpg")))
        assertFalse(LocalMediaGuard.owns(root, File(root, "../private.png")))
    }

    @Test fun partialCopyAndCollisionsNeverReplaceData() {
        val dir = temp.newFolder()
        val file = File(dir, "x.png")
        assertFalse(LocalMediaGuard.copy(byteArrayOf().inputStream(), file))
        val broken = object : InputStream() { override fun read(): Int = throw IOException("provider unavailable") }
        assertTrue(runCatching { LocalMediaGuard.copy(broken, file) }.isFailure)
        assertTrue(dir.listFiles()!!.isEmpty())
        assertTrue(LocalMediaGuard.copy("original".byteInputStream(), file))
        assertFalse(LocalMediaGuard.copy("collision".byteInputStream(), file))
        assertEquals("original", file.readText())
    }
}
