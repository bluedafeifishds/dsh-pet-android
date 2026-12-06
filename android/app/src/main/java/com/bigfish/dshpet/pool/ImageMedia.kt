package com.bigfish.dshpet.pool

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import kotlin.math.roundToInt

/**
 * 图片文件的**纯逻辑**探测：静态还是动图、动图有多少帧、总时长多久、画布多大。
 *
 * ## 为什么自己解头部，而不是问 `ImageDecoder`
 * API 30 的 `AnimatedImageDrawable` **不暴露帧数**（只有 repeatCount/start/stop），
 * `ImageDecoder.decodeHeader` 也只给尺寸和"是不是动画"。而 P3 第 11 条的防线恰恰是
 * 「帧数 ≤ 60」，必须知道确切帧数才能判。所以这里直接读 GIF/WebP 的容器结构：
 * 只走头部与块表，**不解像素**，几毫秒、零内存放大。
 *
 * ## 为什么放在纯逻辑层
 * 零 Android 依赖 → 构造字节数组就能在 JVM 单测里把「GIF 3 帧 = 3」「ANMF 计数」
 * 「delay 累加」「61 帧必须被拒」这些判据钉死，不用真机碰运气。
 */
object ImageMedia {

    /** 静态图长边上限（审查文档 §五 第 11 条：只在 IO 线程做**单次有界**解码）。 */
    const val MAX_EDGE = 2048

    /** 动图帧数上限（P2 需求：>60 帧抽帧到 60）。 */
    const val MAX_ANIMATED_FRAMES = 60

    /** 动图播放时长上限（P2 需求：>10 秒只播前 10 秒）。 */
    const val MAX_ANIMATED_MS = 10_000L

    enum class Kind { STATIC, ANIMATED }

    /**
     * 探测结果。
     *
     * @param frames 帧数。静态图恒为 1。
     * @param durationMs 动图总时长；GIF 里 delay 为 0 的帧按 0 计（浏览器也这么干，
     *   我们自己不擅自补成 100ms，否则和用户看到的播放节奏对不上）。
     * @param width/height 画布尺寸；静态 WebP/PNG/JPEG 不在这里解（交给 BitmapFactory 的
     *   `inJustDecodeBounds`，那一步本来就要做）。
     */
    data class Info(
        val kind: Kind,
        val frames: Int = 1,
        val durationMs: Long = 0L,
        val width: Int = 0,
        val height: Int = 0,
    ) {
        val animated: Boolean get() = kind == Kind.ANIMATED
    }

    /** 导入闸门的裁决。 */
    enum class Verdict {
        OK,
        NOT_IMAGE,
        TOO_MANY_FRAMES,
        ANIMATED_TOO_LARGE,
    }

    /**
     * 一张图的裁决 + 它该显示多久。
     *
     * @param playMs 动图只播前 [MAX_ANIMATED_MS]；时长未知的动图按上限给。
     *   调用方拿它和用户的 `displayMs` 取小（用户的显示时长本身已 clamp 到 ≤10s）。
     */
    data class Decision(val info: Info?, val verdict: Verdict, val playMs: Long) {
        val ok: Boolean get() = verdict == Verdict.OK
    }

    fun decide(info: Info?): Decision {
        if (info == null) return Decision(null, Verdict.NOT_IMAGE, 0L)
        if (!info.animated) return Decision(info, Verdict.OK, 0L)
        // 帧数超限：API 30 的 AnimatedImageDrawable 不给帧级控制，真"抽帧"必须重编码
        // （要自带 GIF/WebP 编码器）。这里**明确拒绝并计数**，绝不假装抽过帧。
        if (info.frames > MAX_ANIMATED_FRAMES) {
            return Decision(info, Verdict.TOO_MANY_FRAMES, 0L)
        }
        // 动图画布过大同样没法降采样（重编码才能改尺寸），超限一律拒收。
        if (maxOf(info.width, info.height) > MAX_EDGE) {
            return Decision(info, Verdict.ANIMATED_TOO_LARGE, 0L)
        }
        val playMs = if (info.durationMs > 0L) {
            minOf(info.durationMs, MAX_ANIMATED_MS)
        } else {
            MAX_ANIMATED_MS
        }
        return Decision(info, Verdict.OK, playMs)
    }

    // ---- 探测器 ---------------------------------------------------------------

    private const val HEAD = 16

    /** 从流里探；不支持的格式 / 截断的文件一律返回 null（调用方当"不是图片"处理）。 */
    fun probe(input: InputStream): Info? {
        val stream = if (input.markSupported()) input else BufferedInputStream(input)
        stream.mark(HEAD)
        val head = ByteArray(HEAD)
        var n = 0
        while (n < HEAD) {
            val read = stream.read(head, n, HEAD - n)
            if (read < 0) break
            n += read
        }
        stream.reset()
        if (n < 4) return null
        return when {
            isGif(head, n) -> runCatching { probeGif(stream) }.getOrNull()
            isWebp(head, n) -> runCatching { probeWebp(stream) }.getOrNull()
            isPng(head, n) || isJpeg(head, n) || isBmp(head, n) ||
                isHeifLike(head, n) -> Info(Kind.STATIC)
            else -> null
        }
    }

    fun probeFile(file: File): Info? = runCatching {
        FileInputStream(file).use { probe(it) }
    }.getOrNull()

    /**
     * GIF：数 image descriptor（0x2C）＝ 帧数，累加 Graphic Control Extension 的 delay。
     *
     * 结构（每块都要完整跳过，否则下一个块的起始位置就错了）：
     * `GIF89a` + 逻辑屏幕描述符(7) + [全局色表] + 若干块 + `0x3B`
     */
    private fun probeGif(input: InputStream): Info? {
        val c = Cursor(input)
        c.skip(6) // "GIF87a" / "GIF89a"
        val width = c.u16()
        val height = c.u16()
        val packed = c.u8()
        c.skip(2) // 背景色索引 + 像素宽高比
        if (packed and 0x80 != 0) {
            // 全局色表：3 字节/色 × 2^(N+1)
            c.skip(3L * (1 shl ((packed and 0x07) + 1)))
        }
        var frames = 0
        var totalMs = 0L
        var pendingCs = 0
        while (true) {
            when (val block = c.u8()) {
                0x3B -> break // trailer
                0x21 -> { // 扩展块
                    val label = c.u8()
                    if (label == 0xF9) {
                        // Graphic Control Extension: size(4) packed delay(2) transparent(1) terminator
                        val size = c.u8()
                        if (size < 4) throw IllegalStateException("bad gce size $size")
                        c.u8()
                        pendingCs += c.u16()
                        c.u8()
                        repeat(size - 4) { c.u8() }
                        c.skipSubBlocks()
                    } else {
                        c.skipSubBlocks()
                    }
                }
                0x2C -> { // image descriptor
                    c.skip(4) // left/top
                    c.u16() // width
                    c.u16() // height
                    val ip = c.u8()
                    if (ip and 0x80 != 0) c.skip(3L * (1 shl ((ip and 0x07) + 1)))
                    c.u8() // LZW minimum code size
                    c.skipSubBlocks()
                    frames++
                    totalMs += pendingCs.toLong() * 10L
                    pendingCs = 0
                }
                else -> throw IllegalStateException("bad gif block 0x${block.toString(16)}")
            }
        }
        if (frames <= 0) return null
        return if (frames == 1) {
            Info(Kind.STATIC, frames = 1, width = width, height = height)
        } else {
            Info(Kind.ANIMATED, frames = frames, durationMs = totalMs, width = width, height = height)
        }
    }

    /**
     * WebP（RIFF 容器）：`VP8X` 给"是动画"与画布尺寸，`ANMF` 每块一帧、块头里带毫秒时长。
     */
    private fun probeWebp(input: InputStream): Info? {
        val c = Cursor(input)
        c.skip(4) // "RIFF"
        val riffSize = c.u32()
        c.skip(4) // "WEBP"
        var remaining = riffSize - 4
        var frames = 0
        var totalMs = 0L
        var width = 0
        var height = 0
        var animationFlag = false
        while (remaining >= 8) {
            val tag = c.tag(4)
            val size = c.u32()
            val padded = size + (size and 1L)
            remaining -= 8 + padded
            when (tag) {
                "VP8X" -> {
                    val flags = c.u8()
                    c.skip(3)
                    width = c.u24() + 1
                    height = c.u24() + 1
                    animationFlag = flags and 0x02 != 0
                    if (size > 10) c.skip(size - 10)
                }
                "ANMF" -> {
                    c.skip(12) // frame x/y/w/h
                    totalMs += c.u24().toLong()
                    frames++
                    if (size > 15) c.skip(size - 15)
                }
                else -> c.skip(padded)
            }
        }
        val animated = animationFlag && frames > 1
        return when {
            animated -> Info(Kind.ANIMATED, frames, totalMs, width, height)
            else -> Info(Kind.STATIC, width = width, height = height)
        }
    }

    // ---- 尺寸计算（纯函数）-----------------------------------------------------

    /**
     * 降采样倍率（`BitmapFactory.Options.inSampleSize`，必须是 2 的幂）。
     *
     * 规则：取「解码后长边 ≤ **1.5×上限**」的最大倍率。
     * 为什么不是"解码后 ≤ 上限"：那会让 5000px 的图被压成 1250px（4 倍跳档直接砍掉一半细节）；
     * 为什么不是"解码后 ≥ 上限"：那会让 8000px 的图解成 4000×3000 = 48MB，正是 OOM 的来源。
     * 1.5× 是两者的折中——解码峰值 ≤ 3072px（≈28MB），再由 [targetSize] 精确缩到 2048。
     */
    fun decodeSample(width: Int, height: Int, maxEdge: Int = MAX_EDGE): Int {
        if (width <= 0 || height <= 0 || maxEdge <= 0) return 1
        val cap = maxEdge + maxEdge / 2
        var sample = 1
        while (sample < 64 && maxOf(width / sample, height / sample) > cap) sample *= 2
        return sample
    }

    /** 最终要落盘的尺寸（长边恰好 = maxEdge，等比）。 */
    fun targetSize(width: Int, height: Int, maxEdge: Int = MAX_EDGE): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return width to height
        val long = maxOf(width, height)
        if (long <= maxEdge) return width to height
        val k = maxEdge.toFloat() / long
        return maxOf(1, (width * k).roundToInt()) to maxOf(1, (height * k).roundToInt())
    }

    fun extensionOf(displayName: String?, mime: String?): String? {
        val ext = displayName?.substringAfterLast('.', "")?.lowercase().orEmpty()
        if (ext in ALLOWED_EXT) return ".$ext"
        val type = mime?.lowercase().orEmpty()
        if (!type.startsWith("image/")) return null
        return when {
            type.contains("gif") -> ".gif"
            type.contains("webp") -> ".webp"
            type.contains("png") -> ".png"
            type.contains("jpeg") || type.contains("jpg") -> ".jpg"
            type.contains("bmp") -> ".bmp"
            type.contains("heic") || type.contains("heif") -> ".heic"
            type.contains("avif") -> ".avif"
            else -> null
        }
    }

    private val ALLOWED_EXT =
        setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "avif")

    // ---- 魔数判定 --------------------------------------------------------------

    private fun isGif(head: ByteArray, n: Int): Boolean =
        n >= 6 && head[0] == 'G'.code.toByte() && head[1] == 'I'.code.toByte() &&
            head[2] == 'F'.code.toByte() && head[3] == '8'.code.toByte()

    private fun isWebp(head: ByteArray, n: Int): Boolean =
        n >= 12 && ascii(head, 0, 4) == "RIFF" && ascii(head, 8, 4) == "WEBP"

    private fun isPng(head: ByteArray, n: Int): Boolean =
        n >= 8 && head[0] == 0x89.toByte() && head[1] == 'P'.code.toByte() &&
            head[2] == 'N'.code.toByte() && head[3] == 'G'.code.toByte() &&
            head[4] == 0x0D.toByte() && head[5] == 0x0A.toByte() &&
            head[6] == 0x1A.toByte() && head[7] == 0x0A.toByte()

    private fun isJpeg(head: ByteArray, n: Int): Boolean =
        n >= 3 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() &&
            head[2] == 0xFF.toByte()

    private fun isBmp(head: ByteArray, n: Int): Boolean =
        n >= 2 && head[0] == 'B'.code.toByte() && head[1] == 'M'.code.toByte()

    /** HEIC / HEIF / AVIF：ISO-BMFF，`ftyp` 在第 4 字节，品牌在第 8 字节。 */
    private fun isHeifLike(head: ByteArray, n: Int): Boolean {
        if (n < 12 || ascii(head, 4, 4) != "ftyp") return false
        return ascii(head, 8, 4) in HEIF_BRANDS
    }

    private val HEIF_BRANDS =
        setOf("heic", "heix", "hevc", "heim", "heis", "mif1", "msf1", "avif", "avis")

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String {
        if (offset + length > bytes.size) return ""
        val sb = StringBuilder(length)
        for (i in 0 until length) sb.append(bytes[offset + i].toInt().toChar())
        return sb.toString()
    }

    /** 最小游标：只做 LE 整数、跳字节、子块跳过。越界一律抛（外层 runCatching 收口）。 */
    private class Cursor(private val input: InputStream) {
        fun u8(): Int {
            val b = input.read()
            if (b < 0) throw IllegalStateException("unexpected eof")
            return b
        }

        fun u16(): Int = u8() or (u8() shl 8)

        fun u24(): Int = u8() or (u8() shl 8) or (u8() shl 16)

        fun u32(): Long = u16().toLong() or (u16().toLong() shl 16)

        fun tag(length: Int): String {
            val sb = StringBuilder(length)
            repeat(length) { sb.append(u8().toChar()) }
            return sb.toString()
        }

        fun skip(count: Long) {
            var left = count
            if (left <= 0) return
            // 用 skip 而不是逐个 read：文件尾部可能很长（帧数据），逐字节读会白烧 CPU。
            while (left > 0) {
                val skipped = input.skip(left)
                if (skipped > 0) {
                    left -= skipped
                } else {
                    if (input.read() < 0) throw IllegalStateException("unexpected eof")
                    left -= 1
                }
            }
        }

        /** GIF 子块链：每块 1 字节长度 + 数据，长度 0 结束。 */
        fun skipSubBlocks() {
            while (true) {
                val size = u8()
                if (size == 0) return
                skip(size.toLong())
            }
        }
    }
}
