package com.bigfish.dshpet.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 下载卡上的数字怎么显示（dsh191）。
 *
 * 为什么值得一提：1.4GB 的大数字是用户**唯一**能判断"这活儿有多大"的依据。
 * 把 1_488_431_924 字节显示成 "1.4 MB"、或者把 0 显示成 "0 B"，都会直接误导决策。
 */
class SkinPackFormatTest {

    @Test
    fun gigabytes_keep_one_decimal() {
        assertEquals("1.4 GB", formatBytes(1_488_431_924L))
        assertEquals("1.0 GB", formatBytes(1024L * 1024 * 1024))
    }

    @Test
    fun megabytes_are_rounded_without_decimals() {
        // 144_352_172 B ÷ 1024² = 137.66 → "138 MB"（**二进制** MB，与系统设置里的口径一致）
        assertEquals("138 MB", formatBytes(144_352_172L))
        assertEquals("30 MB", formatBytes(31_966_739L))
    }

    @Test
    fun zero_and_negative_are_not_shown_as_bytes() {
        assertEquals("0 MB", formatBytes(0))
        assertEquals("0 MB", formatBytes(-1))
    }

    @Test
    fun percent_is_clamped_and_safe_on_zero_total() {
        assertEquals(0, percentOf(10, 0))
        assertEquals(0, percentOf(0, 100))
        assertEquals(50, percentOf(50, 100))
        assertEquals(100, percentOf(200, 100))
    }
}
