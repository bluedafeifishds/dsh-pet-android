package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 静态扫描：**`onDraw` 内不许分配对象**（Bug-02 的守门测试）。
 *
 * 为什么用源码扫描而不是运行时断言：JVM 单测里没有真实的 Canvas/Choreographer，
 * 拿不到「这一帧分配了几个对象」这种证据。而这里的规则很窄——onDraw 体内不得出现
 * 分配型写法——所以扫源码既准确又便宜，还能把规则钉在代码库里，防止下一轮又写回去。
 *
 * 规则本身由 [violations] 承担，并用 [scannerFlagsAKnownBadOnDraw] 反向验证：
 * 一个故意写坏的片段必须被抓出来，否则这条测试就是空转。
 */
class OnDrawAllocationTest {

    private val source: String by lazy {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/PetView.kt",
            "app/src/main/java/com/bigfish/dshpet/PetView.kt",
        )
        val file = candidates.map(::File).firstOrNull { it.isFile }
            ?: error("找不到 PetView.kt（工作目录=${File(".").absolutePath}）")
        file.readText()
    }

    private fun onDrawBody(text: String): String {
        val start = text.indexOf("override fun onDraw(")
        assertTrue("PetView 里必须还有 onDraw", start >= 0)
        val end = text.indexOf("PetRuntime.draws.incrementAndGet()", start)
        assertTrue("onDraw 的结尾锚点不见了，请同步更新这条扫描", end > start)
        return text.substring(start, end)
    }

    /** 去掉注释：规则只针对**代码**，注释里提到类名不该被误判。 */
    private fun stripComments(text: String) = text
        .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        .replace(Regex("//[^\n]*"), "")

    /** 分配型写法（左 = 源码片段，右 = 人话理由）。 */
    private val forbidden = listOf(
        "FloatArray(" to "每帧 new 一个数组（Q 弹几何改用 Squash.writeGeometry + 复用缓冲）",
        "floatArrayOf(" to "每帧 new 一个数组",
        "arrayOf(" to "每帧 new 一个数组",
        "WindowGeometry.contentOffset(" to "每帧 new 一个 ContentOffset（改用 PetView.ensureOffset 缓存）",
        "Squash.geometry(" to "每帧 new 一个 FloatArray（改用 Squash.writeGeometry）",
        "BitmapFactory" to "绘制期解码（绝不允许）",
        "StringBuilder" to "字符串分配",
        "String.format(" to "字符串分配",
        "listOf(" to "集合分配",
        "map {" to "lambda / 集合分配",
        "filter {" to "lambda / 集合分配",
        "toList()" to "集合拷贝",
        "Rect()" to "每帧 new 一个 Rect",
        "RectF()" to "每帧 new 一个 RectF",
        "new " to "Java 风格对象分配",
        "\" +" to "字符串拼接分配",
    )

    private fun violations(body: String): List<String> {
        val code = stripComments(body)
        return forbidden.filter { (snippet, _) -> code.contains(snippet) }
            .map { (snippet, why) -> "onDraw 里出现了 `$snippet` —— $why" }
    }

    @Test
    fun onDrawAllocatesNothing() {
        assertEquals("onDraw 里不许分配对象", emptyList<String>(),
            violations(onDrawBody(source)))
    }

    /** 反向验证：故意写坏的片段必须被抓出来（否则上面的断言就是空转）。 */
    @Test
    fun scannerFlagsAKnownBadOnDraw() {
        val bad = """
            override fun onDraw(canvas: Canvas) {
                val offset = WindowGeometry.contentOffset(crop, union, scale)
                val box = Squash.geometry(0f, 0f, 1f, 1f, progress)
                val rect = Rect()
                PetRuntime.draws.incrementAndGet()
            }
        """.trimIndent()
        val found = violations(bad)
        assertTrue("应当抓到 ContentOffset 分配", found.any { it.contains("contentOffset") })
        assertTrue("应当抓到 FloatArray 分配", found.any { it.contains("Squash.geometry") })
        assertTrue("应当抓到 Rect 分配", found.any { it.contains("Rect()") })
    }

    /** 注释里提到类名不算违规（规则只针对代码）。 */
    @Test
    fun commentsAreNotViolations() {
        val commented = """
            override fun onDraw(canvas: Canvas) {
                // 以前这里是 val offset = WindowGeometry.contentOffset(...)
                /* 也不许再写 Squash.geometry(...) */
                PetRuntime.draws.incrementAndGet()
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), violations(commented))
    }
}
