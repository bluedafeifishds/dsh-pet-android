package com.bigfish.dshpet.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 城市表解析（坏行跳过）与查找。 */
class WeatherCitiesTest {

    @Test
    fun parsesValidRowsAndSkipsBrokenOnes() {
        val cities = WeatherCities.parse(
            arrayOf(
                "1|北京|39.9109|116.4134",
                "2|上海|31.2359|121.4805",
                "bad-line",
                "3|空坐标||",
                "4|超范围|91.0|0.0",
                "5|坏经度|30.0|181.0",
                "",
            ),
        )
        assertEquals(2, cities.size)
        assertEquals("北京", cities[0].name)
        assertEquals(39.9109, cities[0].lat, 0.0001)
        assertEquals(116.4134, cities[0].lon, 0.0001)
        assertEquals("上海", cities[1].name)
    }

    @Test
    fun findsByIdAndReturnsNullForUnknown() {
        val cities = WeatherCities.parse(arrayOf("7|杭州|30.2936|120.1614"))
        assertEquals("杭州", WeatherCities.find(cities, "7")?.name)
        assertNull(WeatherCities.find(cities, "404"))
    }

    @Test
    fun emptyTableIsSafe() {
        assertTrue(WeatherCities.parse(emptyArray()).isEmpty())
    }
}
