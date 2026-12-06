package com.bigfish.dshpet.skin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分块计划的边界（dsh191 并行改造）。
 *
 * 为什么这些断言值得写：块边界算错一个字节，**文件尺寸就对不上**，而尺寸校验在 sha256 之后才报 ——
 * 用户等到"下完了"才看到"被改坏了"，250MB 白下。所以边界、总和、续传认块都必须钉死。
 */
class SkinPackChunkPlanTest {

    @Test
    fun plan_covers_every_byte_without_gaps_or_overlap() {
        val total = 1000L
        val chunks = SkinPackChunkPlan.plan(total, chunkBytes = 128)
        assertEquals(0L, chunks.first().start)
        assertEquals(total - 1, chunks.last().endInclusive)
        chunks.zipWithNext().forEach { (a, b) ->
            assertEquals("块必须首尾相接", a.endInclusive + 1, b.start)
        }
        assertEquals(total, chunks.sumOf { it.length })
        assertEquals(chunks.size, chunks.map { it.index }.distinct().size)
    }

    @Test
    fun the_last_chunk_may_be_shorter_than_the_chunk_size() {
        val chunks = SkinPackChunkPlan.plan(1000L, chunkBytes = 128)
        assertTrue(chunks.last().length < 128)
        assertEquals(1000L, chunks.sumOf { it.length })
    }

    /** 总量小于一块时只有一块，且 `chunkBytes > total` 不能把总量放大。 */
    @Test
    fun a_small_file_becomes_one_chunk() {
        val chunks = SkinPackChunkPlan.plan(10L, chunkBytes = 8 * 1024 * 1024)
        assertEquals(1, chunks.size)
        assertEquals(0L, chunks[0].start)
        assertEquals(9L, chunks[0].endInclusive)
    }

    @Test
    fun zero_and_negative_totals_produce_no_chunks() {
        assertTrue(SkinPackChunkPlan.plan(0).isEmpty())
        assertTrue(SkinPackChunkPlan.plan(-5).isEmpty())
    }

    @Test
    fun range_header_is_inclusive_on_both_ends() {
        val chunk = PackChunk(0, 0, 8388607)
        assertEquals("bytes=0-8388607", chunk.rangeHeader)
        assertEquals(8388608L, chunk.length)
    }

    @Test
    fun concurrency_never_exceeds_the_cap_and_leaves_no_idle_workers() {
        // 一块就别开 4 个线程
        assertEquals(1, SkinPackChunkPlan.concurrency(SkinPackChunkPlan.plan(10, 8 * 1024 * 1024)))
        // 很多块时封顶
        assertEquals(
            SkinPackChunkPlan.MAX_CONCURRENCY,
            SkinPackChunkPlan.concurrency(SkinPackChunkPlan.plan(1_000_000_000L, 1024 * 1024)),
        )
    }

    @Test
    fun pending_returns_only_unfinished_chunks() {
        val chunks = SkinPackChunkPlan.plan(1000L, 250)
        assertEquals(listOf(1, 3), SkinPackChunkPlan.pending(chunks, setOf(0, 2)).map { it.index })
    }

    @Test
    fun done_bytes_sums_finished_chunk_lengths() {
        val chunks = SkinPackChunkPlan.plan(1000L, 250)
        // 0,1,2 完整 = 750；最后一块 250
        assertEquals(750L, SkinPackChunkPlan.doneBytes(chunks, setOf(0, 1, 2)))
        assertEquals(1000L, SkinPackChunkPlan.doneBytes(chunks, setOf(0, 1, 2, 3)))
    }

    /**
     * 第一版单线程留下的顺序前缀 → 已完成的块。
     *
     * 判据保守：**整块被覆盖**才算完成。块内残缺就当没下 —— 少算的代价是多下一次 8MB，
     * 多算的代价是坏文件。
     */
    @Test
    fun a_legacy_sequential_prefix_adopts_only_fully_covered_chunks() {
        val chunks = SkinPackChunkPlan.plan(1000L, 250) // 4 块：0-249 / 250-499 / 500-749 / 750-999
        assertEquals(setOf(0), SkinPackChunkPlan.adoptPrefix(chunks, 250))
        // 499 字节只覆盖到第二块的第 249 个字节（第二块要 250..499 全有才算）
        assertEquals(setOf(0), SkinPackChunkPlan.adoptPrefix(chunks, 499))
        assertEquals(setOf(0, 1), SkinPackChunkPlan.adoptPrefix(chunks, 500))
        assertEquals(setOf(0, 1, 2, 3), SkinPackChunkPlan.adoptPrefix(chunks, 1000))
        assertTrue(SkinPackChunkPlan.adoptPrefix(chunks, 0).isEmpty())
    }

    @Test
    fun state_round_trips_through_json() {
        val state = PackDownloadState(8 * 1024 * 1024, setOf(0, 2, 5))
        val back = PackDownloadState.fromJson(state.toJson())
        assertEquals(state, back)
    }

    @Test
    fun corrupt_or_missing_state_is_null_not_a_crash() {
        assertEquals(null, PackDownloadState.fromJson(null))
        assertEquals(null, PackDownloadState.fromJson(""))
        assertEquals(null, PackDownloadState.fromJson("not json"))
        assertEquals(null, PackDownloadState.fromJson("""{"schema":2,"chunk":8,"done":[0]}"""))
        assertEquals(null, PackDownloadState.fromJson("""{"schema":1,"chunk":0,"done":[]}"""))
    }
}
