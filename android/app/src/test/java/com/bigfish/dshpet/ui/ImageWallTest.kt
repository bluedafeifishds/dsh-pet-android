package com.bigfish.dshpet.ui

import com.bigfish.dshpet.PetImages
import com.bigfish.dshpet.pool.InteractionPool
import com.bigfish.dshpet.pool.LocalImage
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UB-05 照片墙：常量、数据选择、以及"绝不在墙里加载原图"的源码形状。
 *
 * 滚动/内存本身 JVM 测不到（无 Compose 运行时），只能把**请求形状**钉死：
 * 有人把 `.size(300)` 删掉或换成原图，这里必红。
 */
class ImageWallTest {

    private val module = findModuleRoot()

    private fun findModuleRoot(): File {
        val candidates = listOf(File("src"), File("app/src"), File("android/app/src"))
        return candidates.map { it.absoluteFile }.firstOrNull { it.isDirectory }
            ?: error("找不到源码根目录，当前目录=${File(".").absolutePath}")
    }

    private fun source(relative: String): String {
        val file = File(module, relative)
        assertTrue("源文件不存在：${file.path}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    @Test
    fun specPinsR29Numbers() {
        assertEquals("R29 硬要求 300px", 300, ImageWallSpec.THUMB_PX)
        assertEquals("预览才加载原图，长边 2048", 2048, ImageWallSpec.PREVIEW_PX)
        assertEquals(30, ImageWallSpec.MAX_VISIBLE)
        assertEquals(3, ImageWallSpec.COLUMNS)
    }

    @Test
    fun localCopiesTakePrecedenceOverLegacySafList() {
        val local = listOf(
            LocalImage(rel = "images/global/a.webp", name = "a", animated = true),
            LocalImage(rel = "images/global/b.webp", name = "b"),
        )
        val pool = InteractionPool.defaults().copy(
            globalLocal = local,
            globalFiles = listOf("content://tree/x/document/y"),
        )

        val items = ImageWallItems.of(pool)

        assertEquals("有私有副本时只显示私有副本（它才是实际播放源）", 2, items.size)
        assertEquals("images/global/a.webp", items[0].rel)
        assertNull("不混排老 SAF 列表", items[0].uri)
        assertTrue(items[0].animated)
        assertFalse(items[1].animated)
    }

    @Test
    fun legacySafListIsShownOnlyWhenThereIsNoLocalCopy() {
        val pool = InteractionPool.defaults().copy(
            globalFiles = listOf("content://tree/x/document/a", "content://tree/x/document/b"),
        )

        val items = ImageWallItems.of(pool)

        assertEquals(2, items.size)
        assertEquals("content://tree/x/document/a", items[0].uri)
        assertNull(items[0].rel)
        assertFalse("老 SAF 图没有逐图元信息，不能假装知道它是不是动图", items[0].animated)
    }

    @Test
    fun emptyPoolMeansNoWall() {
        assertTrue(ImageWallItems.of(InteractionPool.defaults()).isEmpty())
    }

    @Test
    fun wallRequestsAlwaysUseThumbSizeAndFirstFrame() {
        val wall = code(source("main/java/com/bigfish/dshpet/ui/ImageWall.kt"))

        assertTrue("墙请求必须是 300px：size(ImageWallSpec.THUMB_PX)", wall.contains("size(ImageWallSpec.THUMB_PX)"))
        assertTrue("预览必须是 2048：size(ImageWallSpec.PREVIEW_PX)", wall.contains("size(ImageWallSpec.PREVIEW_PX)"))
        assertTrue(
            "墙内必须 per-request 指定首帧解码（否则 20 个动图同时播）",
            wall.contains("decoderFactory(BitmapFactoryDecoder.Factory())"),
        )
        assertFalse("墙内不许请求原图（Size.ORIGINAL）", wall.contains("Size.ORIGINAL"))
        assertFalse("墙内不许请求原图（size(Original)）", wall.contains("size(Original)"))

        val host = code(source("main/java/com/bigfish/dshpet/ImageHost.kt"))
        assertFalse(
            "宠物悬浮层要动图：request 里不许带 BitmapFactoryDecoder",
            host.contains("BitmapFactoryDecoder"),
        )
    }

    @Test
    fun globalLoaderKeepsAnimatedDecodingAndExplicitCacheCaps() {
        val loader = code(source("main/java/com/bigfish/dshpet/PetImages.kt"))

        assertTrue("全局 loader 必须装动图解码器", loader.contains("ImageDecoderDecoder.Factory()"))
        assertFalse(
            "全局换 BitmapFactoryDecoder 会让宠物图/背景退化成只动第一帧",
            loader.contains("BitmapFactoryDecoder"),
        )
        assertTrue("通知栏 KDoc 要求的显式内存上限", loader.contains("maxSizeBytes(MEMORY_CACHE_BYTES.toInt())"))
        assertTrue("通知栏 KDoc 要求的显式磁盘上限", loader.contains("maxSizeBytes(DISK_CACHE_BYTES)"))

        val mem = PetImages.MEMORY_CACHE_BYTES
        val disk = PetImages.DISK_CACHE_BYTES
        assertTrue("内存上限要在合理区间（不是 0、也不无上限）", mem in 8L * 1024 * 1024..128L * 1024 * 1024)
        assertTrue("磁盘上限要在合理区间", disk in 16L * 1024 * 1024..256L * 1024 * 1024)
        assertTrue("磁盘上限不该小于内存上限", disk >= mem)
    }

    @Test
    fun safReadFailureHasExactlyOneShapeAndCallersHandleIt() {
        val saf = code(source("main/java/com/bigfish/dshpet/pool/SafDocuments.kt"))
        assertTrue(
            "children 必须返回可空列表（null = 读失败）",
            saf.contains("fun children(context: Context, treeUri: Uri): List<DocumentEntry>?"),
        )
        assertTrue(
            "scan 必须返回可空扫描（null = 读失败）",
            saf.contains("fun scan(context: Context, treeUri: Uri, limit: Int = ImageConfig.MAX_FILES): ImageScan?"),
        )
        assertFalse("不许再保留\"失败也返回空列表\"的第二种形状", saf.contains("return emptyList()"))

        val voice = source("main/java/com/bigfish/dshpet/voice/VoiceImporter.kt")
        assertTrue(
            "音频导入必须把读失败说成读失败，而不是\"文件夹里没有音频\"",
            voice.contains("?: return Result(error = \"无法读取该文件夹\")"),
        )
        val section = code(source("main/java/com/bigfish/dshpet/ui/ImageEventSection.kt"))
        assertTrue(
            "图片导入必须把读失败变成 ABORT 结果（不改配置、不 prune）",
            section.contains("?: return ImportResult("),
        )
        assertTrue("照片墙必须接进全局库卡片", section.contains("GlobalImageWall("))
        assertTrue(
            "prune 的 keep 必须并入本轮新文件：当前形象被 exclude，否则刚导入的副本会被当孤儿删掉",
            section.contains("keep + local.mapTo(HashSet()) { it.rel }"),
        )
    }
}
