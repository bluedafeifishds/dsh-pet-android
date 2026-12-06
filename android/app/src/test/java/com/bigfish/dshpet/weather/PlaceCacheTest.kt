package com.bigfish.dshpet.weather

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** dsh246：地点缓存（`files/weather/place.json`，24h、最多 20 条、不进 pet.json）。 */
class PlaceCacheTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun putAndFindUsesNormalizedNameAndExpires() {
        val now = 1_800_000_000_000L
        PlaceCache.put(
            tmp.root,
            PlaceEntry(
                key = PlaceResolver.normalize("连州市"),
                lat = 24.78, lon = 112.37, displayName = "连州", at = now,
            ),
            now = now,
        )
        assertNotNull("「连州市」应命中缓存", PlaceCache.find(tmp.root, "连州市", now))
        assertEquals("连州", PlaceCache.find(tmp.root, "连州市", now)!!.displayName)
        assertNull("超过 24h 视为过期", PlaceCache.find(tmp.root, "连州市", now + PlaceCache.MAX_AGE_MS + 1))
    }

    @Test
    fun cacheKeepsAtMostTwentyEntriesAndPrefersNewest() {
        val now = 1_700_000_000_000L
        for (i in 1..25) {
            PlaceCache.put(
                tmp.root,
                PlaceEntry("city$i", 20.0 + i, 110.0 + i, "城市$i", now + i * 1000L),
                now = now + i * 1000L,
            )
        }
        val all = PlaceCache.load(tmp.root)
        assertEquals(PlaceCache.MAX, all.size)
        assertEquals("city25", all.first().key)
        assertEquals("最新的 20 条", 20, all.size)
        assertNull("最旧的被淘汰", PlaceCache.find(tmp.root, "city1", now + 25_000L))
    }

    @Test
    fun cacheFileLivesUnderWeatherDirNotPetJson() {
        val file = PlaceCache.fileOf(File("/tmp/files"))
        assertEquals(File("/tmp/files/weather/place.json").path, file.path)
    }
}
