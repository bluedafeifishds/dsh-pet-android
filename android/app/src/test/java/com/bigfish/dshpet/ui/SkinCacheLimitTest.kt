package com.bigfish.dshpet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FileInputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * UB-35 的**边界证明**（dsh168）。
 *
 * 背景：官方 4.4 分卷素材包单卷 246–255MB，旧的 `copyToCache` 上限是 240MB，
 * 于是**每一卷**都在"复制到 cache"这一步被静默拒掉，用户看到的是「读不出来」。
 * dsh167 把上限放到 1GB，但当时**没有任何一条测试证明"255MB 真的能过"**——
 * 而用户接下来要连装 5 卷 × 250MB，赌不起。
 *
 * 做法：用**稀疏文件**（`RandomAccessFile.setLength`，几乎不占磁盘、读出来是零页）
 * 造一个真实大小的输入，再拷到 `OutputStream.nullOutputStream()`（不落盘），
 * 直接断言上限判定本身。不依赖 Android `Context`/`Uri`，也不占 255MB 磁盘。
 */
class SkinCacheLimitTest {

    @get:Rule
    val temp = TemporaryFolder()

    /** 不落盘的 sink：只统计字节数。 */
    private class CountingSink : OutputStream() {
        var bytes = 0L
        override fun write(b: Int) {
            bytes += 1
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            bytes += len
        }
    }

    private fun sparse(megabytes: Long): java.io.File {
        val file = temp.newFile("sparse-${megabytes}mb.bin")
        RandomAccessFile(file, "rw").use { it.setLength(megabytes * 1024 * 1024) }
        return file
    }

    @Test
    fun `255MB passes the 1GB cache limit`() {
        val file = sparse(255)
        val sink = CountingSink()
        val outcome = FileInputStream(file).use { copyLimited(it, sink, SKIN_CACHE_LIMIT_BYTES) }
        assertTrue("255MB 必须判为 Copied，实际 $outcome", outcome is CopyOutcome.Copied)
        assertEquals(255L * 1024 * 1024, (outcome as CopyOutcome.Copied).bytes)
        // 真的写出去了，不是"判定通过但一块没写"。
        assertEquals(255L * 1024 * 1024, sink.bytes)
    }

    @Test
    fun `exactly the limit still passes`() {
        // 边界语义：**超过**才拒，等于要放过（否则"刚好 1GB"这种包会莫名其妙失败）。
        val sink = CountingSink()
        val chunk = ByteArray(1024)
        val source = object : java.io.InputStream() {
            var remaining = SKIN_CACHE_LIMIT_BYTES
            override fun read(): Int = if (remaining-- > 0) 0 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0) return -1
                val n = minOf(len.toLong(), remaining).toInt()
                java.util.Arrays.fill(b, off, off + n, 0)
                remaining -= n
                return n
            }
        }
        val outcome = copyLimited(source, sink, SKIN_CACHE_LIMIT_BYTES, bufferBytes = chunk.size)
        assertTrue("等于上限必须放行", outcome is CopyOutcome.Copied)
    }

    @Test
    fun `one byte over the limit is rejected and that block is not written`() {
        val limit = 1024L * 1024
        val sink = CountingSink()
        val source = object : java.io.InputStream() {
            var remaining = limit + 1
            override fun read(): Int = if (remaining-- > 0) 0 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0) return -1
                val n = minOf(len.toLong(), remaining).toInt()
                remaining -= n
                return n
            }
        }
        val outcome = copyLimited(source, sink, limit, bufferBytes = 64 * 1024)
        assertTrue("超 1 字节必须拒", outcome is CopyOutcome.Exceeded)
        // 关键：越过上限的那一块**没有写出去**，sink 停在不超过 limit 的位置。
        assertTrue("越界块不许写出，实际写了 ${sink.bytes}", sink.bytes <= limit)
    }

    @Test
    fun `old 240MB limit would have rejected every official volume`() {
        // 这条钉住"当年的 bug 长什么样"：246–255MB 的包在 240MB 上限下**必然**被拒。
        val oldLimit = 240L * 1024 * 1024
        val file = sparse(255)
        val sink = CountingSink()
        val outcome = FileInputStream(file).use { copyLimited(it, sink, oldLimit) }
        assertTrue("240MB 上限必须挡住 255MB（这正是用户报的现象）", outcome is CopyOutcome.Exceeded)
        // 已写出去的部分不会超过上限（越界那块没写），所以磁盘上是"半截包"——这也解释了
        // 旧版为什么只表现为"读不出来"而不是"报错退出"。
        assertTrue("越界块不许写出，实际写了 ${sink.bytes}", sink.bytes <= oldLimit)
    }
}
