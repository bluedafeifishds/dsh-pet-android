package com.bigfish.dshpet.weather

import com.bigfish.dshpet.WeatherKind
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 联网天气缓存：30 分钟 TTL、城市隔离、失败不覆盖由调用方保证（这里验读写/过期）。 */
class WeatherCacheTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun snap(city: String = "1", kind: WeatherKind = WeatherKind.RAIN, at: Long = 1000L) =
        WeatherSnapshot(city, kind, 18.5, at)

    @Test
    fun roundTripsAndKeepsCity() {
        WeatherCache.save(tmp.root, snap())
        val loaded = WeatherCache.load(tmp.root, "1")!!
        assertEquals(WeatherKind.RAIN, loaded.kind)
        assertEquals(18.5, loaded.temperatureC!!, 0.001)
        assertEquals(1000L, loaded.fetchedAt)
    }

    @Test
    fun anotherCityDoesNotSeeThisCache() {
        WeatherCache.save(tmp.root, snap(city = "1"))
        assertNull(WeatherCache.load(tmp.root, "2"))
    }

    @Test
    fun ttlIsThirtyMinutes() {
        assertEquals(30L * 60L * 1000L, WeatherCache.TTL_MS)
        assertFalse(WeatherCache.isStale(snap(at = 0L), nowMs = WeatherCache.TTL_MS - 1))
        assertTrue(WeatherCache.isStale(snap(at = 0L), nowMs = WeatherCache.TTL_MS))
    }

    @Test
    fun missingTemperatureIsAllowedButBrokenFileIsNot() {
        WeatherCache.save(tmp.root, WeatherSnapshot("1", WeatherKind.CLEAR, null, 1000L))
        assertNull(WeatherCache.load(tmp.root, "1")!!.temperatureC)

        val f = WeatherCache.fileOf(tmp.root)
        f.writeText("{not json")
        assertNull(WeatherCache.load(tmp.root, "1"))
    }

    /** dsh264：毫秒时间戳 1.79e12 超出 Int ⇒ 曾用 intField 截断成"57 年前"。 */
    @Test
    fun epochMillisFetchedAtSurvivesParse() {
        val at = 1_796_551_981_888L
        val parsed = WeatherCache.parse(
            """{"schema":1,"cityId":"device","kind":"clear","temperatureC":24.5,"fetchedAt":$at}""",
        )
        assertNotNull(parsed)
        assertEquals("毫秒时间戳不许被截断", at, parsed!!.fetchedAt)
        assertFalse("刚取的时间不应 stale", WeatherCache.isStale(parsed, at + 60_000L))
    }

    @Test
    fun saveDoesNotWriteOutsideFilesDir() {
        WeatherCache.save(tmp.root, snap())
        assertTrue(WeatherCache.fileOf(tmp.root).isFile)
        assertEquals(File(tmp.root, "weather.json"), WeatherCache.fileOf(tmp.root))
    }
}
