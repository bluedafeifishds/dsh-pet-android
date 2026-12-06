package com.bigfish.dshpet.pool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * 动图探测与"防线"裁决（P3 第 11 条）。
 *
 * 这里**不碰 Android**：GIF/WebP 的容器结构都是公开格式，构造字节数组就能把
 * 「帧数怎么数」「时长怎么累加」「61 帧必须被拒」钉死。真机只负责最后一件事——
 * 让用户肉眼看动图在动（那部分必须他自己验）。
 */
class ImageMediaTest {

    // ---- GIF ---------------------------------------------------------------

    /** 最小可解析 GIF：header + 屏幕描述符 + 每帧 (可选 GCE + image descriptor) + trailer。 */
    private fun gif(
        frames: Int,
        delayCs: Int = 5,
        width: Int = 3,
        height: Int = 4,
        withGce: Boolean = true,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        out.u16(width)
        out.u16(height)
        out.write(0x00) // 无全局色表
        out.write(0x00) // 背景色索引
        out.write(0x00) // 像素宽高比
        repeat(frames) {
            if (withGce) {
                out.write(0x21) // extension
                out.write(0xF9) // graphic control
                out.write(0x04) // block size
                out.write(0x00) // packed
                out.u16(delayCs)
                out.write(0x00) // transparent index
                out.write(0x00) // terminator
            }
            out.write(0x2C) // image descriptor
            out.u16(0)
            out.u16(0)
            out.u16(width)
            out.u16(height)
            out.write(0x00) // 无局部色表
            out.write(0x02) // LZW min code size
            out.write(0x02) // 子块长度
            out.write(0x4C)
            out.write(0x01)
            out.write(0x00) // 子块链结束
        }
        out.write(0x3B) // trailer
        return out.toByteArray()
    }

    @Test
    fun aSingleFrameGifIsStatic() {
        val info = ImageMedia.probe(ByteArrayInputStream(gif(frames = 1)))
        assertNotNull(info)
        assertEquals(ImageMedia.Kind.STATIC, info!!.kind)
        assertEquals(1, info.frames)
        assertEquals(3, info.width)
        assertEquals(4, info.height)
    }

    @Test
    fun aMultiFrameGifCountsFramesAndAccumulatesDelays() {
        // 4 帧 × 5 厘秒 = 200ms。数错帧或漏加 delay 都会在这里红。
        val info = ImageMedia.probe(ByteArrayInputStream(gif(frames = 4, delayCs = 5)))
        assertNotNull(info)
        assertEquals(ImageMedia.Kind.ANIMATED, info!!.kind)
        assertEquals(4, info.frames)
        assertEquals(200L, info.durationMs)
    }

    @Test
    fun aGifWithoutGraphicControlStillCountsFrames() {
        // 有些导出工具不写 GCE（delay 缺失）：帧数照样要数对，时长则只能是 0。
        val info = ImageMedia.probe(ByteArrayInputStream(gif(frames = 2, withGce = false)))
        assertEquals(2, info!!.frames)
        assertEquals(0L, info.durationMs)
    }

    // ---- WebP --------------------------------------------------------------

    /** RIFF 分块构造器：四字符标签 + 长度 + 负载（奇数长度补 1 字节）。 */
    private class Riff {
        private val body = ByteArrayOutputStream()

        fun chunk(tag: String, payload: ByteArray): Riff {
            body.write(tag.toByteArray(Charsets.US_ASCII))
            body.u32(payload.size.toLong())
            body.write(payload)
            if (payload.size % 2 == 1) body.write(0x00)
            return this
        }

        fun build(): ByteArray {
            val payload = body.toByteArray()
            val out = ByteArrayOutputStream()
            out.write("RIFF".toByteArray(Charsets.US_ASCII))
            out.u32((payload.size + 4).toLong())
            out.write("WEBP".toByteArray(Charsets.US_ASCII))
            out.write(payload)
            return out.toByteArray()
        }
    }

    private fun vp8x(flags: Int, width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(flags)
        out.write(0x00); out.write(0x00); out.write(0x00) // 3 字节保留
        out.u24(width - 1)
        out.u24(height - 1)
        return out.toByteArray()
    }

    private fun anmf(durationMs: Int, dataBytes: Int = 4): ByteArray {
        val out = ByteArrayOutputStream()
        out.u24(0) // x
        out.u24(0) // y
        out.u24(9) // 宽 - 1
        out.u24(9) // 高 - 1
        out.u24(durationMs)
        out.write(0x02) // flags（保留位随便填）
        repeat(dataBytes) { out.write(0x00) }
        return out.toByteArray()
    }

    @Test
    fun anAnimatedWebpCountsAnmfChunksAndTheirDurations() {
        val bytes = Riff()
            .chunk("VP8X", vp8x(flags = 0x02, width = 100, height = 50))
            .chunk("ANMF", anmf(100))
            .chunk("ANMF", anmf(200))
            .build()
        val info = ImageMedia.probe(ByteArrayInputStream(bytes))
        assertNotNull(info)
        assertEquals(ImageMedia.Kind.ANIMATED, info!!.kind)
        assertEquals(2, info.frames)
        assertEquals(300L, info.durationMs)
        assertEquals(100, info.width)
        assertEquals(50, info.height)
    }

    @Test
    fun aStaticWebpIsStatic() {
        val bytes = Riff().chunk("VP8L", ByteArray(8) { 0x2F }).build()
        val info = ImageMedia.probe(ByteArrayInputStream(bytes))
        assertNotNull(info)
        assertEquals(ImageMedia.Kind.STATIC, info!!.kind)
        assertEquals(1, info.frames)
    }

    // ---- 其它格式 -----------------------------------------------------------

    @Test
    fun pngAndJpegAreRecognisedAsStatic() {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(),
            'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)
        assertEquals(ImageMedia.Kind.STATIC, ImageMedia.probe(ByteArrayInputStream(png))!!.kind)
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0)
        assertEquals(ImageMedia.Kind.STATIC, ImageMedia.probe(ByteArrayInputStream(jpeg))!!.kind)
    }

    @Test
    fun aTextFileIsNotAnImage() {
        val text = "hello world, this is not an image".toByteArray()
        assertNull(ImageMedia.probe(ByteArrayInputStream(text)))
    }

    @Test
    fun aTruncatedGifDoesNotCrash() {
        val bytes = gif(frames = 3).copyOf(12)
        assertNull(ImageMedia.probe(ByteArrayInputStream(bytes)))
    }

    // ---- 裁决 --------------------------------------------------------------

    @Test
    fun sixtyFramesIsTheLimitAndSixtyOneIsRejected() {
        val ok = ImageMedia.decide(ImageMedia.Info(ImageMedia.Kind.ANIMATED, frames = 60, durationMs = 2000))
        assertTrue(ok.ok)
        assertEquals(ImageMedia.Verdict.OK, ok.verdict)
        val tooMany = ImageMedia.decide(ImageMedia.Info(ImageMedia.Kind.ANIMATED, frames = 61, durationMs = 2000))
        assertFalse(tooMany.ok)
        assertEquals(ImageMedia.Verdict.TOO_MANY_FRAMES, tooMany.verdict)
    }

    @Test
    fun anOversizedAnimatedCanvasIsRejectedNotDownscaled() {
        val big = ImageMedia.decide(
            ImageMedia.Info(ImageMedia.Kind.ANIMATED, frames = 10, durationMs = 1000, width = 4096, height = 512),
        )
        assertEquals(ImageMedia.Verdict.ANIMATED_TOO_LARGE, big.verdict)
    }

    @Test
    fun playbackIsTruncatedToTenSeconds() {
        val long = ImageMedia.decide(ImageMedia.Info(ImageMedia.Kind.ANIMATED, frames = 30, durationMs = 30_000))
        assertTrue(long.ok) // 收，但只播前 10 秒
        assertEquals(ImageMedia.MAX_ANIMATED_MS, long.playMs)
        val short = ImageMedia.decide(ImageMedia.Info(ImageMedia.Kind.ANIMATED, frames = 30, durationMs = 1500))
        assertEquals(1500L, short.playMs)
        // 时长未知（没有 delay 的 GIF）→ 按上限给，宁可少播不可无限播。
        val unknown = ImageMedia.decide(ImageMedia.Info(ImageMedia.Kind.ANIMATED, frames = 30))
        assertEquals(ImageMedia.MAX_ANIMATED_MS, unknown.playMs)
    }

    @Test
    fun aStaticImageHasNoPlaybackCap() {
        val decision = ImageMedia.decide(ImageMedia.Info(ImageMedia.Kind.STATIC))
        assertEquals(0L, decision.playMs)
        assertEquals(ImageMedia.Verdict.NOT_IMAGE, ImageMedia.decide(null).verdict)
    }

    // ---- 尺寸 --------------------------------------------------------------

    @Test
    fun decodeSampleKeepsTheDecodePeakUnderOneAndAHalfTimesTheLimit() {
        // 2048 以内不采样；超大图跳档但解码后必须 ≤ 1.5×2048（3072），否则峰值就炸了。
        assertEquals(1, ImageMedia.decodeSample(2048, 1000))
        assertEquals(1, ImageMedia.decodeSample(3000, 1000))
        assertEquals(2, ImageMedia.decodeSample(4000, 3000))
        assertEquals(4, ImageMedia.decodeSample(8000, 6000))
        val peak = 8192 / ImageMedia.decodeSample(8192, 6144)
        assertTrue("解码后长边 $peak 超过了 1.5 倍上限", peak <= ImageMedia.MAX_EDGE * 3 / 2)
    }

    @Test
    fun targetSizeKeepsTheLongEdgeAtTheLimit() {
        assertEquals(2048 to 1024, ImageMedia.targetSize(4096, 2048))
        assertEquals(1024 to 2048, ImageMedia.targetSize(2048, 4096))
        // 没超限就原样返回，绝不放大。
        assertEquals(800 to 600, ImageMedia.targetSize(800, 600))
    }

    @Test
    fun extensionsAreLowercasedAndUnknownTypesAreRejected() {
        assertEquals(".gif", ImageMedia.extensionOf("a.GIF", null))
        assertEquals(".webp", ImageMedia.extensionOf("no-ext", "image/webp"))
        // 后缀原样保留（不把 .jpeg 改写成 .jpg）：私有副本是"原样复制"，不该改用户文件名语义。
        assertEquals(".jpeg", ImageMedia.extensionOf("x.jpeg", null))
        assertNull(ImageMedia.extensionOf("song.mp3", "audio/mpeg"))
        assertNull(ImageMedia.extensionOf(null, null))
    }
}

private fun ByteArrayOutputStream.u16(value: Int) {
    write(value and 0xFF)
    write((value shr 8) and 0xFF)
}

private fun ByteArrayOutputStream.u24(value: Int) {
    write(value and 0xFF)
    write((value shr 8) and 0xFF)
    write((value shr 16) and 0xFF)
}

private fun ByteArrayOutputStream.u32(value: Long) {
    write((value and 0xFF).toInt())
    write(((value shr 8) and 0xFF).toInt())
    write(((value shr 16) and 0xFF).toInt())
    write(((value shr 24) and 0xFF).toInt())
}
