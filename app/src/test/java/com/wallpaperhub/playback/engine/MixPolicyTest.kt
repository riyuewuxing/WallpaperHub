package com.wallpaperhub.playback.engine

import com.wallpaperhub.data.db.MixSummary
import com.wallpaperhub.data.db.PlanRules
import com.wallpaperhub.data.db.WallpaperEntity
import com.wallpaperhub.data.model.WallpaperType
import org.junit.Assert.*
import org.junit.Test

class MixPolicyTest {
    private val summary = MixSummary("set", "Evening", "v1", 9)
    private val members = List(8) { i ->
        WallpaperEntity("id$i", "content://example.invalid/$i",
            if (i == 2) WallpaperType.VIDEO else WallpaperType.STATIC, "pic$i", i.toLong(),
            isFavorite = i < 2)
    }
    private val rules = PlanRules(mode = "shuffle", reversed = false, weighted = true, weight = 3)

    @Test fun previewMatchesRealQuotaAndRemovedItemsCannotInheritMembership() {
        val offer = MixPolicy.offer(summary, members, rules, 7)
        assertEquals(1, offer.missing)
        assertEquals(1, offer.videos)
        assertEquals(12L, offer.positions)
        assertEquals(6L, offer.favoritePositions)
        for (weight in 1..10) {
            val proposed = MixPolicy.offer(summary, members, rules.copy(weight = weight), 7)
            val likes = members.filter { it.isFavorite }.map { it.uri }.toSet()
            val real = WeightedShuffle.round(members.map { it.uri }, likes, weight, null)
            assertEquals(real.size.toLong(), proposed.positions)
            assertEquals(real.count { it in likes }.toLong(), proposed.favoritePositions)
        }
        assertEquals(8L, MixPolicy.offer(summary, members, rules.copy(mode = "random"), 7).positions)
        assertEquals(8L, MixPolicy.offer(summary, members, rules.copy(weighted = false), 7).positions)
        assertEquals(0L, MixPolicy.offer(summary, emptyList(), rules, 7).positions)
    }

    @Test fun equalCountsCannotConcealChangesPastTheVisibleCovers() {
        val original = members.mapIndexed { index, row -> row.copy(isFavorite = index == 6) }
        val a = MixPolicy.offer(summary, original, rules, 1)
        val b = MixPolicy.offer(summary, original.mapIndexed { index, row ->
            row.copy(isFavorite = index == 7)
        }, rules, 1)
        val c = MixPolicy.offer(summary, original.dropLast(1) + original.last().copy(uri = "changed"), rules, 1)
        assertEquals(a.covers, b.covers)
        assertEquals(a.positions, b.positions)
        assertNotEquals(a, b)
        assertNotEquals(a, c)
        assertNotEquals(a, a.copy(sourceRevision = 0))
        assertNotEquals(a, a.copy(mix = summary.copy(token = "old")))
    }

    @Test fun titlesUseCodePointsNotUtf16Units() {
        val title = "🎞".repeat(48)
        assertEquals(title, MixPolicy.label(" $title "))
        for (bad in listOf(" ", "a\nb", MixPolicy.PREVIOUS_NAME, title + "a")) {
            assertTrue(runCatching { MixPolicy.label(bad) }.isFailure)
        }
    }
}
