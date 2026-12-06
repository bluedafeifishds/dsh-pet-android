package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 静态扫描：**悬浮窗的物理边界必须直达屏幕物理边缘**（2026-10-24 回炉问题 1 的守门测试）。
 *
 * 用户原话：「桌宠都无法拖到屏幕绝对的左上角/右边缘（被状态栏、导航栏或安全区拦截了）……
 * 物理引擎的边界计算（safeBounds）需要忽略系统状态栏和导航栏的 Insets，让边界直达屏幕
 * 物理边缘（0,0）；横屏和反向横屏必须同样生效。」
 *
 * 为什么扫源码：`safeBounds()` 依赖 `WindowManager.currentWindowMetrics`，JVM 单测里拿不到
 * 真实 Insets（`unitTests.isReturnDefaultValues` 下 Android 方法返回空实现），没法用行为断言
 * 证明「有没有减 Insets」。而规则极窄——这个函数体里不许出现 systemBars/displayCutout/insets——
 * 扫源码既准确又能防止下一轮被人「顺手加回去」。
 */
class OverlayBoundsTest {

    private val source: String by lazy {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/PetOverlayService.kt",
            "app/src/main/java/com/bigfish/dshpet/PetOverlayService.kt",
        )
        val file = candidates.map(::File).firstOrNull { it.isFile }
            ?: error("找不到 PetOverlayService.kt（工作目录=${File(".").absolutePath}）")
        file.readText()
    }

    private fun safeBoundsBody(text: String): String {
        val start = text.indexOf("private fun safeBounds(")
        assertTrue("服务里必须还有 safeBounds()", start >= 0)
        // 函数体结束锚点：下一个顶层 `private fun`／`}` 之前的那段。
        val rest = text.substring(start)
        val end = rest.indexOf("\n    private fun ", 1).let { if (it < 0) rest.length else it }
        return rest.substring(0, end)
    }

    private fun stripComments(text: String) = text
        .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        .replace(Regex("//[^\n]*"), "")

    /**
     * [render] 的函数体：从签名起，截到**下一个 4 空格缩进的收尾大括号**。
     *
     * 原来写的是 `start + 4_000` 这种魔数，本轮热切换在 render 之前加了代码、
     * 函数体本身也长了几十字，`force || clipChanged` 正好被切在 4000 之外 → 假红。
     * 按函数边界切才是稳的（改函数体长度不该让守门测试红）。
     */
    private fun renderBody(text: String): String {
        val start = text.indexOf("private fun render(")
        assertTrue("服务里必须还有 render()", start >= 0)
        val end = text.indexOf("\n    }\n", start)
        return if (end > start) text.substring(start, end + 7) else text.substring(start)
    }

    /**
     * 用户 2026-10-24（拖拽第一瞬间卡顿）的守门测试：**换动画段那一次必须立刻落地**。
     *
     * 窗口矩形跟着当前 clip 走：idle crop 252×274、drag crop 264×308。按下起手切到 drag 时
     * x/y/宽/高会整块变，如果这次重排被 16ms 节流挡下，画面已经按新 clip 画了、窗口还是旧
     * 尺寸——第一帧错位再跳，手感上就是用户报的「长按并开始拖动第一瞬间卡顿」。
     *
     * 这条规则藏在 `render()` 里（要 WindowManager 才跑得起来，JVM 单测够不到行为），
     * 所以扫源码钉住它：必须检测换段，并且让换段参与 `allow` 的放行判断。
     */
    @Test
    fun renderSubmitsImmediatelyWhenTheClipChanges() {
        val body = stripComments(renderBody(source))
        assertTrue("render 必须检测换段（缺 clipChanged 就会让尺寸突变被节流延后）",
            body.contains("clipChanged"))
        assertTrue("换段必须参与 allow 的放行判断（force || clipChanged）",
            body.contains("force || clipChanged") || body.contains("clipChanged || force"))
    }

    /** 减 Insets 的写法（左 = 源码片段，右 = 人话理由）。 */
    private val forbidden = listOf(
        "systemBars()" to "减掉状态栏/导航栏 Insets 会让边界停在系统栏以内，桌面拖不到物理边缘",
        "displayCutout()" to "减掉刘海/挖孔 Insets 会在屏幕一侧留下死区",
        "insets.left" to "左边界被 Insets 推内，左上角永远拖不到",
        "insets.top" to "上边界被 Insets 推内，顶部永远拖不到",
        "insets.right" to "右边界被 Insets 推内",
        "insets.bottom" to "下边界被 Insets 推内",
        "WindowInsets." to "安全区计算不该再碰 WindowInsets",
    )

    private fun violations(body: String): List<String> {
        val code = stripComments(body)
        return forbidden.filter { (snippet, _) -> code.contains(snippet) }
            .map { (snippet, why) -> "safeBounds 里出现了 `$snippet` —— $why" }
    }

    @Test
    fun safeBoundsReachesThePhysicalScreenEdge() {
        assertEquals("边界必须直达屏幕物理边缘（含横屏/反向横屏）", emptyList<String>(),
            violations(safeBoundsBody(source)))
    }

    /** 反向验证：把老写法塞回去必须被抓出来，否则上面的断言就是空转。 */
    @Test
    fun scannerFlagsTheInsetSubtraction() {
        val bad = """
            private fun safeBounds(): Rect {
                val metrics = windows.currentWindowMetrics
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                return Rect(metrics.bounds).apply {
                    left += insets.left; top += insets.top
                    right -= insets.right; bottom -= insets.bottom
                }
            }
        """.trimIndent()
        val found = violations(bad)
        assertTrue("应当抓到 systemBars", found.any { it.contains("systemBars()") })
        assertTrue("应当抓到 displayCutout", found.any { it.contains("displayCutout()") })
        assertTrue("应当抓到 insets.top", found.any { it.contains("insets.top") })
        assertTrue("应当抓到 insets.bottom", found.any { it.contains("insets.bottom") })
    }

    /** 注释里解释历史不算违规（规则只针对代码）。 */
    @Test
    fun commentsDoNotCount() {
        val commented = """
            private fun safeBounds(): Rect {
                // 以前这里减过 insets.top / WindowInsets.Type.systemBars()，见 §12
                /* 也不许再写 insets.left */
                return Rect(windows.currentWindowMetrics.bounds)
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), violations(commented))
    }
}
