package com.bigfish.dshpet.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** dsh247："当前位置"坐标缓存（重开/定时用存下的坐标，不重复定位）。 */
class DevicePlaceStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun saveAndLoadRoundTrips() {
        assertNull("没定位过就是空", DevicePlaceStore.load(tmp.root))
        DevicePlaceStore.save(tmp.root, DevicePlace(24.78, 112.37, "连州", 1_800_000_000_000L))
        val loaded = DevicePlaceStore.load(tmp.root)!!
        assertEquals(24.78, loaded.lat, 0.0)
        assertEquals(112.37, loaded.lon, 0.0)
        assertEquals("连州", loaded.name)
        assertEquals(1_800_000_000_000L, loaded.at)
    }

    @Test
    fun corruptOrOutOfRangeCoordinatesAreRejected() {
        val file = DevicePlaceStore.fileOf(tmp.root)
        file.parentFile!!.mkdirs()
        file.writeText("""{"lat":999,"lon":0,"name":"x","at":1}""")
        assertNull("越界坐标必须拒绝", DevicePlaceStore.load(tmp.root))
        file.writeText("not json")
        assertNull(DevicePlaceStore.load(tmp.root))
        assertNotNull(DevicePlaceStore.fileOf(tmp.root).parentFile)
    }

    @Test
    fun fileLivesUnderWeatherDirAndUsesStableCityId() {
        assertEquals(
            "weather/device.json",
            DevicePlaceStore.fileOf(tmp.root).parentFile!!.name + "/" +
                DevicePlaceStore.fileOf(tmp.root).name,
        )
        assertEquals("device", DevicePlaceStore.CITY_ID)
    }
}
