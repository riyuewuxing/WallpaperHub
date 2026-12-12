package com.wallpaperhub.data.db

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperPageReaderTest {

    @Test fun seekAgreesWithOrderedOracleIncludingDenseTiesAndMixedBoundaries() = runBlocking {
        for (n in listOf(0, 1, 255, 256, 257, 512, 4099, 10_000)) {
            for (tie in listOf(1, 3, 256, 511, 10000)) {
                for (width in listOf(64, 256)) {
                    val source = (0 until n).map { (it / tie) to it }
                    var returned = 0
                    var queries = 0
                    fun slice(values: Sequence<Pair<Int, Int>>, limit: Int): List<Pair<Int, Int>> {
                        queries++
                        assertTrue(limit in 1..width)
                        return values.take(limit).toList().also { returned += it.size }
                    }
                    val result = WallpaperPageReader.seek(
                        width, { slice(source.asSequence(), it) },
                        { last, limit -> slice(source.asSequence().drop(last.second + 1)
                            .takeWhile { it.first == last.first }, limit) },
                        { last, limit -> slice(source.asSequence().drop((last.first + 1) * tie), limit) },
                    )
                    assertEquals(source, result)
                    assertEquals(n, returned)
                    assertTrue(queries <= 1 + n / width * 2)
                }
            }
        }
    }

    @Test(expected = IllegalArgumentException::class) fun seekRejectsBadPage() {
        runBlocking {
            WallpaperPageReader.seek<Int>(0, { emptyList() }, { _, _ -> emptyList() },
                { _, _ -> emptyList() })
        }
    }


    @Test
    fun `assembles library larger than cursor window from bounded pages`() = runBlocking {
        val source = (0 until 8_000).toList()
        val requestedLimits = mutableListOf<Int>()
        val requestedOffsets = mutableListOf<Int>()

        val result = WallpaperPageReader.readAll(pageSize = 256) { limit, offset ->
            requestedLimits += limit
            requestedOffsets += offset
            source.drop(offset).take(limit)
        }

        assertEquals(source, result)
        assertTrue(requestedLimits.size > 20)
        assertTrue(requestedLimits.all { it == 256 })
        assertEquals(0, requestedOffsets.first())
        assertEquals(7_936, requestedOffsets.last())
    }

    @Test
    fun `exact page boundary performs final empty sentinel read`() = runBlocking {
        val source = (0 until 512).toList()
        val offsets = mutableListOf<Int>()

        val result = WallpaperPageReader.readAll(pageSize = 256) { limit, offset ->
            offsets += offset
            source.drop(offset).take(limit)
        }

        assertEquals(source, result)
        assertEquals(listOf(0, 256, 512), offsets)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects non positive page size`() {
        runBlocking {
            WallpaperPageReader.readAll<Int>(pageSize = 0) { _, _ -> emptyList() }
        }
    }
}
