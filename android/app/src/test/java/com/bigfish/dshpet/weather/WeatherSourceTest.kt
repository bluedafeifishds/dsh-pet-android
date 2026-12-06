package com.bigfish.dshpet.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** dsh246 数据源路由 / 城市匹配 / geocoding 解析（纯函数）。 */
class WeatherSourceTest {

    // ---- 路由 ---------------------------------------------------------------

    @Test
    fun onlineFirstRoutesToNetworkAndLocalRoutesToSystem() {
        assertEquals(WeatherSource.ONLINE, WeatherRouting.route(onlineFirst = true))
        assertEquals(WeatherSource.SYSTEM, WeatherRouting.route(onlineFirst = false))
        assertFalse("联网失败必须按失败台词播，不许静默回退系统", WeatherRouting.fallbackToSystemOnFailure())
    }

    // ---- 城市名匹配 ---------------------------------------------------------

    private val cities = listOf(
        WeatherCity("lz", "连州", 24.78, 112.37),
        WeatherCity("bj", "北京", 39.90, 116.40),
        WeatherCity("zs", "中山", 22.52, 113.39),
    )

    @Test
    fun tableMatchStripsAdministrativeSuffix() {
        assertEquals("连州", PlaceResolver.fromTable(cities, "连州市")?.displayName)
        assertEquals("中山", PlaceResolver.fromTable(cities, "中山市")?.displayName)
        assertEquals("北京", PlaceResolver.fromTable(cities, "北京市")?.displayName)
        assertNull(PlaceResolver.fromTable(cities, "不存在的城市"))
    }

    @Test
    fun resolveFallsBackToGeocodeOnlyWhenTableMisses() {
        var calls = 0
        val hit = PlaceResolver.resolve("连州市", cities) { calls++; null }
        assertNotNull(hit)
        assertEquals("连州", hit!!.displayName)
        assertEquals("表命中就不该 geocode", 0, calls)

        val geocoded = PlaceResolver.resolve("连县", listOf<WeatherCity>()) {
            calls++
            NetworkClient.Geocode(24.78, 112.37, "连州")
        }
        assertNotNull(geocoded)
        assertEquals(Place.Source.GEOCODE, geocoded!!.source)
        assertEquals("连州", geocoded.displayName)
        assertEquals(1, calls)
    }

    @Test
    fun geocodeParseHandlesEmptyAndBadJson() {
        assertNull(NetworkClient.parseGeocode("{}"))
        assertNull(NetworkClient.parseGeocode("{\"results\":[]}"))
        assertNull(NetworkClient.parseGeocode("not json"))
        assertEquals(
            NetworkClient.Geocode(24.5, 112.5, "连州"),
            NetworkClient.parseGeocode(
                """{"results":[{"latitude":24.5,"longitude":112.5,"name":"连州"}]}""",
            ),
        )
    }

    @Test
    fun geocodeUrlIsFixedHttpsEndpoint() {
        val url = NetworkClient.buildGeocodeUrl("连州市")
        assertTrue(url.startsWith("https://geocoding-api.open-meteo.com/v1/search?name="))
        assertFalse("不许引 OkHttp", url.contains("OkHttp"))
    }
}
