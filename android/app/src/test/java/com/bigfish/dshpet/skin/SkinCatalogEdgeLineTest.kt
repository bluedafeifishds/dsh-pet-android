package com.bigfish.dshpet.skin

import com.bigfish.dshpet.SourceBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `dsh288`：`OPAQUE_SUSPECT` 守卫的复测路径（剔导出边框线）。
 *
 * 这些用例直接打纯函数 [SkinCatalog.edgeLineBounds]（不吃 Android 位图），
 * 所以能在 JVM 单测里跑。覆盖四件事：
 * 1. 整行被填满的**边框线**要被丢掉，bbox 落在真内容上；
 * 2. 真的整张不透明素材仍然返回 null（语义不能变，否则占位图会被裁成奇怪的框）；
 * 3. 半透明"雾边"不算内容（复测用 128，不是主路径的 8）；
 * 4. 测量算法版本进缓存键（改算法后旧缓存必须失效）。
 */
class SkinCatalogEdgeLineTest {

    private fun assertBox(expected: SourceBox, actual: SourceBox?) {
        assertTrue("bbox 不应为 null", actual != null)
        assertEquals("left", expected.left, actual!!.left, 0.001)
        assertEquals("top", expected.top, actual.top, 0.001)
        assertEquals("right", expected.right, actual.right, 0.001)
        assertEquals("bottom", expected.bottom, actual.bottom, 0.001)
    }

    /** 1. 顶部一整行 100% 不透明（导出的边框线）必须被丢掉，bbox 只框住中间那块内容。 */
    @Test
    fun `a fully opaque row is dropped like an export edge line`() {
        val w = 64
        val h = 64
        val box = SkinCatalog.edgeLineBounds(w, h) { x, y ->
            if (y == 0) 255 else if (x in 20..44 && y in 20..44) 255 else 0
        }
        assertBox(SourceBox(20.0, 20.0, 45.0, 45.0), box)
    }

    /** 2. 整张 100% 不透明的素材：两趟之后什么都不剩 ⇒ 仍然返回 null（语义保持）。 */
    @Test
    fun `a genuinely opaque image still yields null`() {
        val box = SkinCatalog.edgeLineBounds(64, 64) { _, _ -> 255 }
        assertNull("真正没有透明背景的素材必须保持 null（退回 declared 是它的正常路径）", box)
    }

    /** 3. 半透明雾边（alpha=60）不计入 bbox：复测阈值是 128，核心 255 才算内容。 */
    @Test
    fun `semi transparent fringe is not treated as content`() {
        val w = 64
        val h = 64
        val box = SkinCatalog.edgeLineBounds(w, h) { x, y ->
            if (x in 20..44 && y in 20..44) 255 else 60
        }
        assertBox(SourceBox(20.0, 20.0, 45.0, 45.0), box)
    }

    /** 4. 算法版本必须进 [SkinCatalog.measureKey]，老键不许再命中。 */
    @Test
    fun `measure key carries the algorithm version`() {
        val root = File(System.getProperty("java.io.tmpdir"), "skin-algo-${System.nanoTime()}")
        try {
            root.mkdirs()
            val file = File(root, "f.webp")
            file.writeText("x")
            val key = SkinCatalog.measureKey(root, file)
            assertTrue("键必须带算法版本前缀，否则旧缓存会让新算法看起来没生效：$key",
                key.startsWith("v2|"))
            val legacy = "f.webp|${file.length()}|${file.lastModified()}"
            assertNotEquals("老格式键必须与新键不同", legacy, key)
        } finally {
            root.deleteRecursively()
        }
    }
}
