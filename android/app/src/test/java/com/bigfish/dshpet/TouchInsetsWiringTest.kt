package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 局部触摸区的**接线**契约。
 *
 * 几何算得对、但坐标喂错了，在真机上的表现是「点哪里都不对」，而单测看不出来 ——
 * 所以这里用静态扫描把三条接线规则钉死。规则本身来自真机实测（progress.md §28）：
 * 触摸区只能用**窗口本地坐标**；只能用 `TOUCHABLE_INSETS_CONTENT`（1），
 * `TOUCHABLE_INSETS_REGION`（3）在 Android 15 上连容器都不存在。
 */
class TouchInsetsWiringTest {
    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 $relative（工作目录=${File(".").absolutePath}）")
        return file.readText()
    }

    /**
     * 剥掉注释再扫。
     *
     * 不剥的话，源码里那句「绝不能用 `getLocationOnScreen()`」的**警告注释**会让测试失败，
     * 于是维护者只能删掉注释来让它变绿 —— 把安全警告逼成不能写的东西，比不扫更糟。
     */
    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    @Test
    fun theGeometryLayerNeverReachesForScreenCoordinates() {
        val text = code(source("TouchInsets.kt"))
        // 窗口每帧都在动，屏幕绝对坐标写进触摸区会让命中范围彻底错位。
        assertFalse("TouchInsets 必须只用窗口本地坐标（出现了 getLocationOnScreen）",
            text.contains("getLocationOnScreen"))
        assertFalse("TouchInsets 必须只用窗口本地坐标（出现了 rawX）", text.contains("rawX"))
    }

    @Test
    fun theServiceFeedsTheTouchRegionFromTheClipCrop() {
        val text = source("PetOverlayService.kt")
        // 触摸区必须由「当前 clip 的 crop」算出来，而不是拿窗口位置或屏幕矩形反推。
        // dsh108 Bug 3：外壳是「所有动作的并集」，单段动作的框才决定可点区；
        // 一旦这段框几乎等于整壳（没有收缩作用），必须退回 body —— 否则整窗吃点击，
        // 系统会弹「悬浮窗可能造成部分操作无响应」。
        assertTrue("可点框必须来自 clip.crop（C2：用该宠物自己的包 rt.catalog）",
            text.contains("if (coversShell(clip.crop, rt.catalog.unionCrop)) rt.catalog.anchor else clip.crop"))
        assertTrue(text.contains("TouchInsets.spriteBox(hitBox, rt.catalog.unionCrop"))
        assertTrue(text.contains("TouchInsets.insetsFor(shell.width, shell.height"))
        assertTrue("必须有整壳兜底判定", text.contains("private fun coversShell("))
    }

    @Test
    fun theViewOnlyUsesTheContentInsetsPath() {
        val text = source("PetView.kt")
        assertTrue(text.contains("setTouchableInsets\", Integer.TYPE"))
        assertTrue(text.contains("setInsets.invoke(info, 1)"))
        // TOUCHABLE_INSETS_REGION(3) 需要 Region 容器，而 Android 15 的 InternalInsetsInfo
        // 只剩三个 Rect/int 字段 —— 写 3 会静默不生效，所以这里直接禁掉。
        assertFalse("TOUCHABLE_INSETS_REGION(3) 在 Android 15 上没有容器可用",
            text.contains("invoke(info, 3)"))
    }

    @Test
    fun theTouchRegionIsAppliedEveryFrameWithTheFixedShell() {
        val text = source("PetOverlayService.kt")
        // 窗口固定后触摸区必须每帧跟着 clip 收缩，否则窗口会一直是「整窗吃点击」。
        assertTrue(text.contains("view.applyTouchInsets("))
        assertTrue(text.contains("shellFor(rt.catalog, surface.scale)"))
    }

    /**
     * 真机事故（2026-10-25 dsh44 之后）：精确模式曾经「只比 x/y、只写 x/y」，
     * 于是从动态窗口切回固定外壳时窗口停在 339×340，而外壳是 566×403。
     * 一个根因、两个症状：canvas 比外壳小 → 精灵右/下被裁（「头和脚都被切」）；
     * contentInsets 仍按外壳算 → 触摸区被推到窗口外 → 整窗彻底点不到。
     */
    @Test
    fun theWindowAlwaysTakesTheFrameSize() {
        val text = code(source("PetOverlayService.kt"))
        assertTrue("moved 必须同时比较宽高，否则模式切换时窗口不会长回去",
            text.contains("params.width != placement.width") &&
                text.contains("params.height != placement.height"))
        assertTrue("宽高必须无条件写回，不能只写在 !precise 分支里",
            text.contains("params.width = placement.width; params.height = placement.height"))
    }
}