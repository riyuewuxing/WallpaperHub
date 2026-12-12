package com.wallpaperhub.ui.flow

import com.wallpaperhub.data.db.WallpaperEntity
import com.wallpaperhub.data.model.WallpaperType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QueueIndexTest {
    private val video = WallpaperEntity("A", "a", WallpaperType.VIDEO, "星海", 1L,
        isFavorite = true, groupTag = "Night")
    private val image = WallpaperEntity("B", "b", WallpaperType.STATIC, "cloud", 2L)
    private val index = QueueIndex(listOf(video, image, video))

    @Test fun positionNotUri() = runBlocking {
        assertEquals(3, index.size)
        assertEquals(2, index.distinct)
        assertEquals(2, index.favoriteSlots)
        assertEquals(2, index.locate("a", 2))
        assertEquals(0, index.locate("a", 1))
        assertEquals(-1, index.locate(null, 1))
        assertNull(index.item("missing", 0))
        assertArrayEquals(intArrayOf(0, 2), index.find("nigHT", false, false))
        assertArrayEquals(intArrayOf(0, 2), index.find("星", true, true))
        assertArrayEquals(intArrayOf(2), index.find(" #3 ", true, true))
        assertArrayEquals(intArrayOf(), index.find("#2", true, false))
        assertArrayEquals(intArrayOf(), index.find("#4", false, false))
        assertArrayEquals(intArrayOf(1), index.find("CLO", false, false))
        assertArrayEquals(intArrayOf(0,1,2), index.find("", false, false))
    }

    @Test fun deepLookupsStayIndependentOfQuota() = runBlocking {
        val members = List(10_000) { image.copy(id = "id$it", uri = "uri$it") }
        val plan = QueueIndex(List(100_000) { members[it % members.size] })
        assertEquals(100_000, plan.size)
        assertEquals(10_000, plan.distinct)
        for (i in 0 until plan.size) {
            assertEquals(i, plan.locate(plan.slots[i].uri, i))
        }
        assertArrayEquals(intArrayOf(99_999), plan.find("#100000", false, false))
        assertArrayEquals(intArrayOf(), plan.find("#100001", false, false))
    }
}
