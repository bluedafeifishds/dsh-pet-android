package com.bigfish.dshpet.reset

import org.junit.Assert.assertEquals
import org.junit.Test

/** 体积文案的边界：改口径必须连这里一起改（界面数字全靠它）。 */
class ByteTextTest {

    @Test
    fun zeroAndBytes() {
        assertEquals("0 B", ByteText.format(0))
        assertEquals("0 B", ByteText.format(-5))
        assertEquals("1 B", ByteText.format(1))
        assertEquals("1023 B", ByteText.format(1023))
    }

    @Test
    fun kilobytesAreIntegers() {
        assertEquals("1 KB", ByteText.format(1024))
        assertEquals("1 KB", ByteText.format(1536))
        assertEquals("1023 KB", ByteText.format(1024L * 1024L - 1))
    }

    @Test
    fun megabytesAndGigabytesKeepOneDecimal() {
        assertEquals("1.0 MB", ByteText.format(1024L * 1024L))
        assertEquals("1.5 MB", ByteText.format(1024L * 1024L * 3 / 2))
        assertEquals("1.0 GB", ByteText.format(1024L * 1024L * 1024L))
        assertEquals("1.5 GB", ByteText.format(1024L * 1024L * 1024L * 3 / 2))
    }
}
