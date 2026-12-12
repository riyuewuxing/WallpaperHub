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

    @Test fun cacheCleanupProtectsNestedAliasesAndLiveImageStore() {
        val cache = temp.newFolder()
        val nested = File(cache, "nested").apply { mkdirs() }
        val keep = temp.newFolder()
        File(keep, "original").writeText("protected")
        val store = File(cache, "image_cache").apply { mkdirs() }
        File(store, "live").writeText("123")
        File(nested, "regular").writeText("abcde")
        val ptr = File(nested, "alias")
        java.nio.file.Files.createSymbolicLink(ptr.toPath(), keep.toPath())
        try {
            assertEquals(8L, LocalMediaGuard.inspectCache(cache, false).first)
            assertFalse(LocalMediaGuard.inspectCache(cache, true).second)
            assertTrue(File(store, "live").exists())
            assertEquals("protected", File(keep, "original").readText())
            assertFalse(File(nested, "regular").exists())
        } finally { ptr.delete() }
    }

    @Test fun neverUnlinkAnotherEntryThroughAMediaAlias() {
        val dir = temp.newFolder()
        val original = File(dir, "primary.jpg").apply { writeText("photo") }
        val ptr = File(dir, "second.jpg")
        java.nio.file.Files.createSymbolicLink(ptr.toPath(), original.toPath())
        try {
            assertTrue(LocalMediaGuard.ownsWithoutAliases(dir, original))
            assertFalse(LocalMediaGuard.ownsWithoutAliases(dir, ptr))
            assertFalse(LocalMediaGuard.ownsWithoutAliases(dir, File(dir,"nested/../primary.jpg")))
        } finally { ptr.delete() }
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
