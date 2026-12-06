package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 固定外壳 + 局部触摸区的几何契约。
 *
 * 数值全部取自真实素材（与 [WindowGeometryTest] 同一套 body / crop / union / scale），
 * 这样断言算出来的是真机上的像素量级，而不是随便编的整数。
 *
 * 这里钉死的是四条**不变量**（而不是某个具体数字）：外壳覆盖每个 clip、触摸区包含精灵、
 * insets 永不为负且至少留 1px、外壳与当前 clip 无关。改实现时只要这四条还成立，
 * 具体数值漂几像素无妨。
 */
class TouchInsetsTest {
    private val body = SourceBox(212.0, 60.0, 428.0, 330.0)
    private val idle = SourceBox(194.0, 58.0, 446.0, 332.0)
    private val wideClick = SourceBox(114.0, 62.0, 526.0, 332.0)
    private val tallClick = SourceBox(181.0, 17.0, 459.0, 333.0)
    private val move = SourceBox(119.0, 56.0, 521.0, 337.0)
    private val union = SourceBox(114.0, 17.0, 526.0, 337.0)
    private val scale = 1.2444
    private val crops = listOf(idle, wideClick, tallClick, move)
    private val catalog = AssetCatalog(
        canvasWidth = 640, canvasHeight = 360, body = body, unionCrop = union,
        clips = crops.map { ClipSpec("clip", "idle", 24.0, 241, crop = it) },
        phrases = emptyList(),
    )
    private val shell = TouchInsets.shell(catalog, scale)

    @Test
    fun theShellCoversEveryClip() {
        for (crop in crops) {
            val box = TouchInsets.spriteBox(crop, union, scale, shell)
            val label = "${crop.width}x${crop.height}"
            assertTrue("$label left=${box.left}", box.left >= 0f)
            assertTrue("$label top=${box.top}", box.top >= 0f)
            assertTrue("$label right=${box.right} shell=${shell.width}",
                box.right <= shell.width.toFloat())
            assertTrue("$label bottom=${box.bottom} shell=${shell.height}",
                box.bottom <= shell.height.toFloat())
        }
    }

    @Test
    fun theShellNeverDependsOnTheCurrentClip() {
        // 固定窗口的前提：同一个 catalog + scale 反复求值必须完全一致。
        val again = TouchInsets.shell(catalog, scale)
        assertEquals(shell.width, again.width)
        assertEquals(shell.height, again.height)
        assertEquals(shell.pivotX, again.pivotX, 0f)
        assertEquals(shell.pivotY, again.pivotY, 0f)
        assertEquals(shell.shiftX, again.shiftX, 0f)
        assertEquals(shell.shiftY, again.shiftY, 0f)
    }

    @Test
    fun aClipAsBigAsTheUnionNeedsInsetOnlyForThePulseMargin() {
        val box = TouchInsets.spriteBox(union, union, scale, shell)
        val insets = TouchInsets.insetsFor(shell.width, shell.height, box)
        // 并集 clip 左右各留了 Q 弹余量（pulse = union.width*scale*WIDEN/2 ≈ 25.6px），
        // 上下只有 1px 取整垫。这两个数字对不上就说明坐标基准接错层了。
        assertTrue("left=${insets[0]}", insets[0] in 24..28)
        assertTrue("right=${insets[2]}", insets[2] in 24..28)
        assertTrue("top=${insets[1]}", insets[1] <= 2)
        assertTrue("bottom=${insets[3]}", insets[3] <= 2)
    }

    @Test
    fun aSmallerClipGetsLargerInsets() {
        val big = TouchInsets.insetsFor(shell.width, shell.height,
            TouchInsets.spriteBox(wideClick, union, scale, shell))
        val small = TouchInsets.insetsFor(shell.width, shell.height,
            TouchInsets.spriteBox(idle, union, scale, shell))
        assertTrue("idle left=${small[0]} wide left=${big[0]}", small[0] >= big[0])
        assertTrue("idle right=${small[2]} wide right=${big[2]}", small[2] >= big[2])
    }

    @Test
    fun theTouchRectAlwaysContainsTheSprite() {
        // 这是「贴边」策略的核心承诺：鱼身上每一个不透明像素都必须落在触摸区内。
        for (crop in crops) {
            val box = TouchInsets.spriteBox(crop, union, scale, shell)
            val insets = TouchInsets.insetsFor(shell.width, shell.height, box)
            val label = "${crop.width}x${crop.height}"
            val touchLeft = insets[0].toFloat()
            val touchTop = insets[1].toFloat()
            val touchRight = (shell.width - insets[2]).toFloat()
            val touchBottom = (shell.height - insets[3]).toFloat()
            assertTrue("$label left $touchLeft > ${box.left}", touchLeft <= box.left)
            assertTrue("$label top $touchTop > ${box.top}", touchTop <= box.top)
            assertTrue("$label right $touchRight < ${box.right}", touchRight >= box.right)
            assertTrue("$label bottom $touchBottom < ${box.bottom}",
                touchBottom >= box.bottom)
        }
    }

    @Test
    fun insetsAreNeverNegativeAndLeaveAtLeastOnePixel() {
        // 比外壳还大的矩形（不该发生，但防御）：clamp 之后仍必须是合法 insets。
        val absurd = SpriteBox(-50f, -50f, 5000f, 5000f)
        val insets = TouchInsets.insetsFor(shell.width, shell.height, absurd)
        insets.forEach { assertTrue("inset=$it", it >= 0) }
        assertTrue("horizontal", insets[0] + insets[2] <= shell.width - 1)
        assertTrue("vertical", insets[1] + insets[3] <= shell.height - 1)
    }

    @Test
    fun aDegenerateSpriteStillLeavesATouchablePixel() {
        // curl（空中护头会把精灵缩到一点）不能把触摸区算成 0×0，否则宠物彻底点不到。
        val zero = SpriteBox(100f, 100f, 0f, 0f)
        val insets = TouchInsets.insetsFor(shell.width, shell.height, zero)
        val width = shell.width - insets[0] - insets[2]
        val height = shell.height - insets[1] - insets[3]
        assertTrue("touch ${width}x$height", width >= 1 && height >= 1)
    }
}