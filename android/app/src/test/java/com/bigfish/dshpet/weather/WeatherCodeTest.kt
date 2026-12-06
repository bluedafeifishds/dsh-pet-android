package com.bigfish.dshpet.weather

import com.bigfish.dshpet.WeatherKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** WMO code → 5 类 + Open-Meteo URL（纯函数，不联网）。 */
class WeatherCodeTest {

    @Test
    fun wmoCodesMapToTheFiveExistingKinds() {
        assertEquals(WeatherKind.CLEAR, NetworkClient.kindFor(0))
        for (code in listOf(1, 2, 3, 45, 48)) {
            assertEquals(WeatherKind.CLOUDY, NetworkClient.kindFor(code))
        }
        for (code in listOf(51, 57, 61, 67, 80, 82)) {
            assertEquals(WeatherKind.RAIN, NetworkClient.kindFor(code))
        }
        for (code in listOf(71, 77, 85, 86)) {
            assertEquals(WeatherKind.SNOW, NetworkClient.kindFor(code))
        }
        for (code in listOf(95, 97, 99)) {
            assertEquals(WeatherKind.THUNDER, NetworkClient.kindFor(code))
        }
    }

    @Test
    fun unknownCodeDoesNotGuess() {
        assertNull(NetworkClient.kindFor(-1))
        assertNull(NetworkClient.kindFor(42))
        assertNull(NetworkClient.kindFor(100))
    }

    @Test
    fun urlIsTheFixedOpenMeteoEndpointAndOnlyCarriesCoordinates() {
        val url = NetworkClient.buildUrl(39.9042, 116.4074)
        assertTrue(url.startsWith("https://api.open-meteo.com/v1/forecast?"))
        assertTrue(url.contains("latitude=39.9042"))
        assertTrue(url.contains("longitude=116.4074"))
        assertTrue(url.contains("current=weather_code,temperature_2m"))
        assertTrue(url.contains("forecast_days=1"))
        assertTrue("不把城市名/设备信息塞进 URL", !url.contains("city"))
    }
}
