package com.bigfish.dshpet.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ColorOS `oplus_weather_info` 解析：正常串 / 字段不足 / 空串（不抛）。 */
class WeatherProbeTest {

    private val sample = "15::2::多云::℃::00247790112380::连州市::连州市::8.0::null::null::false"

    @Test
    fun parsesNormalColorOsString() {
        val w = WeatherProbe.parse(sample)!!
        assertEquals(15, w.hour)
        assertEquals(2, w.minute)
        assertEquals("多云", w.text)
        assertEquals("℃", w.unit)
        assertEquals("00247790112380", w.cityCode)
        assertEquals("连州市", w.city)
        assertEquals(8.0, w.temperatureC!!, 0.001)
        assertTrue(WeatherProbe.isUsable(w))
        assertEquals("多云 8℃ · 连州市 · 15:02", WeatherProbe.display(w))
    }

    @Test
    fun shortStringGetsDefaultsAndDoesNotThrow() {
        val w = WeatherProbe.parse("15::2::多云")
        assertTrue(w != null)
        assertEquals("多云", w!!.text)
        assertEquals("℃", w.unit)
        assertEquals("", w.city)
        assertNull(w.temperatureC)
        assertTrue(WeatherProbe.isUsable(w))
        assertEquals("多云 · 15:02", WeatherProbe.display(w))
    }

    @Test
    fun emptyOrGarbageIsNullAndUnusable() {
        assertNull(WeatherProbe.parse(null))
        assertNull(WeatherProbe.parse(""))
        assertNull(WeatherProbe.parse("   "))
        val blank = WeatherProbe.parse("::::")
        assertFalse(WeatherProbe.isUsable(blank))
    }
}
