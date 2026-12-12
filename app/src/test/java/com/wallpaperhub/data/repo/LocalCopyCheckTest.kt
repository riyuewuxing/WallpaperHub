package com.wallpaperhub.data.repo

import com.wallpaperhub.data.db.CopyRecord
import com.wallpaperhub.data.repo.LocalCopyCheck.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class LocalCopyCheckTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun doesNotFollowAliasesOrEscapeToSiblings() {
        val root = temp.newFolder("wallpapers")
        val file = File(root, "good").apply { writeText("content") }
        val link = File(root, "alias")
        Files.createSymbolicLink(link.toPath(), file.toPath())
        try {
            fun probe(entry: File?) = LocalCopyCheck.probe(listOf(root), entry)
            assertEquals(Status.OUTSIDE, probe(null))
            assertEquals(Status.OUTSIDE, probe(File(root.parent, "wallpapers-alt/no")))
            assertEquals(Status.UNSAFE, probe(link))
            assertEquals(Status.UNSAFE, probe(File(root, "../good")))
            assertEquals(Status.AVAILABLE, probe(file))
            assertEquals(Status.MISSING, probe(File(root,"gone")))
            assertEquals(Status.EMPTY, probe(File(root,"zero").apply { createNewFile() }))
            assertEquals(Status.CANNOT_READ, probe(File(root,"directory").apply { mkdir() }))
            assertEquals("content", file.readText())
        } finally { link.delete() }
    }

    @Test fun retainedEntriesRecheckWithoutMutation() = runBlocking {
        val root = File(temp.root, "photos")
        val rows = listOf("aa", "bb", "cc", "ext").map {
            CopyRecord(it, it, it, it == "bb", it == "cc")
        }
        suspend fun run() = LocalCopyCheck.inspect(rows, listOf(root),
            { if (it == "ext") null else File(root, it) }) { _, _ -> }
        assertTrue(run().issues.all { it.status == Status.UNMOUNTED })
        root.mkdir()
        assertEquals(listOf("cc", "bb", "aa"), run().issues.map { it.id })
        File(root, "cc").writeText("returned")
        val result = run()
        assertEquals(1, result.readable)
        assertEquals(3, result.checked)
        assertEquals(1, result.skipped)
        assertEquals(4, rows.size)
        assertEquals(listOf("cc"), root.listFiles()!!.map { it.name })
    }

    @Test fun abortDoesNotPublishAShortSuccess() = runBlocking {
        var reads = 0
        val rows = List(300) { CopyRecord("$it","missing","$it",false,false) }
        val error = runCatching {
            LocalCopyCheck.inspect(rows, emptyList(), { reads++; null }) { i, _ ->
                if (i == 64) throw CancellationException("stop")
            }
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals(64, reads)
    }
}
