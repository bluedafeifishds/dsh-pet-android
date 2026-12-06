package com.bigfish.dshpet.skin

import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.arrayField
import com.bigfish.dshpet.pool.field

/**
 * 分块下载的**纯算术部分**（dsh191 重构，2026-11-20）。
 *
 * ## 为什么要分块
 *
 * GitHub release 资产是**按连接限速**的：本机 2026-10-17 实测单连接 ~0.02MB/s，
 * 16 连接并行后 0.37MB/s（约 18 倍）。真机上单线程下 `core` 卷实测 ~60KB/s，
 * 138MB 要将近 40 分钟，7 卷就是几个小时 —— 用户不会等。
 *
 * ⇒ 把一卷切成若干块，**每块一个 Range 请求、各写各的偏移**，并发 4~6。
 * 这不是"优化"，是没有它这个功能就不可用。
 *
 * ## 为什么切块逻辑必须是纯函数
 *
 * 边界算错（最后一块多/少一字节、块数与 total 不整除）的后果是**文件尺寸对不上**，
 * 而尺寸校验在 sha256 之后才报，等于白下 250MB。这类算术必须能在 JVM 单测里钉死。
 */
data class PackChunk(
    val index: Int,
    /** 含。 */
    val start: Long,
    /** **含**（HTTP Range 的 end 也是含的，别写成半开区间——差一个字节会让整卷校验失败）。 */
    val endInclusive: Long,
) {
    val length: Long get() = endInclusive - start + 1

    /** `Range: bytes=start-end`。 */
    val rangeHeader: String get() = "bytes=$start-$endInclusive"
}

/**
 * 断点状态：哪些块**已下完**，以及每个块**已写到自己区间的第几个字节**。
 *
 * 为什么要记每块的 `written`（而不是只记"整卷已下多少"）：
 * 多线程下各块进度是错开的，一个全局偏移量没有任何意义 —— 下次续传时每块的请求要变成
 * `Range: bytes=(start+written)-end`。**只存一个全局进度，等于把续传做成假的。**
 *
 * `done` 与 `partial` 不该同时出现同一个下标：`partial` 只放没下完的块。
 */
data class PackDownloadState(
    val chunkBytes: Long,
    val done: Set<Int>,
    /** 块下标 → 该块已写字节数（`0` 不记）。 */
    val partial: Map<Int, Long> = emptyMap(),
) {
    fun toJson(): String {
        val indexes = done.sorted().joinToString(",")
        val parts = partial.toSortedMap().entries
            .filter { it.value > 0L }
            .joinToString(",") { "\"${it.key}\":${it.value}" }
        return """{"schema":1,"chunk":$chunkBytes,"done":[$indexes],"partial":{$parts}}"""
    }

    /** 某块已写多少（没记就是 0）。 */
    fun writtenOf(index: Int): Long = partial[index] ?: 0L

    companion object {
        const val FILE_SUFFIX = ".state"

        fun fromJson(text: String?): PackDownloadState? {
            if (text.isNullOrBlank()) return null
            val root = Json.parseOrNull(text) ?: return null
            if ((root.field("schema") as? JsonValue.Num)?.value?.toInt() != 1) return null
            val chunk = (root.field("chunk") as? JsonValue.Num)?.value?.toLong()?.takeIf { it > 0 }
                ?: return null
            val done = (root.arrayField("done") ?: emptyList())
                .mapNotNull { (it as? JsonValue.Num)?.value?.toInt() }
                .toSet()
            val partial = (root.field("partial") as? JsonValue.Obj)?.fields.orEmpty()
                .mapNotNull { (k, v) ->
                    val index = k.toIntOrNull() ?: return@mapNotNull null
                    val written = (v as? JsonValue.Num)?.value?.toLong() ?: return@mapNotNull null
                    if (written <= 0L) null else index to written
                }
                .toMap()
            return PackDownloadState(chunk, done, partial)
        }
    }
}

object SkinPackChunkPlan {

    /**
     * 默认块大小 8MB。
     *
     * 太小（1MB）连接开销占比高、服务器更容易限流；太大（32MB）会让"断点续传的粒度"变粗 ——
     * 断在第 30MB 时白扔掉一整块。8MB 在 138MB 的主卷上是 18 块，断点粒度可接受。
     */
    const val DEFAULT_CHUNK_BYTES: Long = 8L * 1024 * 1024

    /**
     * 并发上限 **8**。
     *
     * 依据是项目里 2026-10-17 的实测：GitHub release 资产**按连接限速**，
     * 单连接 ~0.02MB/s（52.7MB 要 40 分钟），16 连接 0.37MB/s（约 18 倍）。
     * 手机上 8 是折中：明显快于单连接，又不会把系统连接池/对端限流打满。
     * **固定值，不做"先测速再调线程"** —— GitHub 的限速是按连接固定的，不是波动的；
     * 多一个会自己变的变量，只会多一个出错的地方。
     */
    const val MAX_CONCURRENCY: Int = 8

    /**
     * 切块。
     *
     * @param totalBytes 期望总字节数（清单里的 `bytes`）
     * @param chunkBytes 块大小；`<= 0` 时用 [DEFAULT_CHUNK_BYTES]
     *
     * 保证：块按顺序、首尾相接、无空洞、最后一块可能更短；`sum(length) == totalBytes`。
     */
    fun plan(totalBytes: Long, chunkBytes: Long = DEFAULT_CHUNK_BYTES): List<PackChunk> {
        if (totalBytes <= 0L) return emptyList()
        val size = if (chunkBytes in 1..totalBytes) chunkBytes else DEFAULT_CHUNK_BYTES
        val chunks = ArrayList<PackChunk>()
        var start = 0L
        var index = 0
        while (start < totalBytes) {
            val end = minOf(start + size - 1, totalBytes - 1)
            chunks += PackChunk(index, start, end)
            start = end + 1
            index++
        }
        return chunks
    }

    /** 实际并发数：块数小于上限时按块数来（别为 2 块开 4 个线程）。 */
    fun concurrency(chunks: List<PackChunk>, max: Int = MAX_CONCURRENCY): Int =
        chunks.size.coerceAtMost(max).coerceAtLeast(1)

    /** 同时下几块；给界面显示用（"镜像 · 4 路"）。 */
    fun concurrencyFor(totalBytes: Long, max: Int = MAX_CONCURRENCY): Int =
        concurrency(plan(totalBytes), max)

    /** 还没下的块（按顺序）。 */
    fun pending(chunks: List<PackChunk>, done: Set<Int>): List<PackChunk> =
        chunks.filter { it.index !in done }

    /** 已下完的字节数（给"继续"时的进度条用）。 */
    fun doneBytes(chunks: List<PackChunk>, done: Set<Int>): Long =
        chunks.filter { it.index in done }.sumOf { it.length }

    /**
     * 把"老版本留下的顺序前缀"认成已完成的块。
     *
     * 为什么需要：dsh191 第一版是单线程顺序写 `.part`，用户已经下了一半的 23MB 在盘上。
     * 重构后如果直接把这些字节当垃圾清掉，等于**让用户白下一次**。
     * 判据是保守的 —— 只有**整块都被前缀覆盖**才算完成（块内残缺就当没下）。
     */
    fun adoptPrefix(chunks: List<PackChunk>, partLength: Long): Set<Int> {
        if (partLength <= 0L) return emptySet()
        return chunks.filter { it.endInclusive < partLength }.map { it.index }.toSet()
    }
}
