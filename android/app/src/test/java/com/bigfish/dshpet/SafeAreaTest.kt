package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 安全区计算的语义（用户 2026-10-25 批准的计划 §一）。
 *
 * 真机参数：1080×2412、density 480、状态栏 96px、导航栏 128px。
 * 这些断言就是拿这组真实数字算的，所以「竖屏 70%」到底等于多少像素是可以对账的。
 */
class SafeAreaTest {

    private val statusBar = 96
    private val navBar = 128
    private val insets = SafeInsets(0, statusBar, 0, navBar)

    @Test
    fun usableAreaSubtractsSystemBars() {
        val usable = SafeArea.usable(1080, 2412, insets)
        assertEquals(0, usable.left)
        assertEquals(96, usable.top)
        assertEquals(1080, usable.right)
        assertEquals(2284, usable.bottom)
        assertEquals(1080, usable.width)
        assertEquals(2188, usable.height)
    }

    @Test
    fun portraitCardIsSeventyPercentOfUsable() {
        val card = SafeArea.maxCard(1080, 2412, insets, portrait = true)
        // 1080*0.7 = 756；2188*0.7 = 1531.6 → 取整 1531
        assertEquals(756, card.width)
        assertEquals(1531, card.height)
        assertTrue("卡片高度绝不能超过可用高度", card.height <= 2188)
    }

    @Test
    fun landscapeCardIsSixtyPercentOfUsable() {
        // 横屏：2412 宽 1080 高，状态栏 96 导航栏 128 仍在上下
        val card = SafeArea.maxCard(2412, 1080, insets, portrait = false)
        assertEquals("宽度仍按 70%", 1688, card.width)
        assertEquals("高度按 60%：(1080-224)*0.6=513.6", 513, card.height)
    }

    @Test
    fun orientationIsDecidedByBoundsNotByRotation() {
        assertTrue(SafeArea.isPortrait(1080, 2412))
        assertFalse(SafeArea.isPortrait(2412, 1080))
        assertTrue("正方形按竖屏处理，取更大的 70%", SafeArea.isPortrait(1000, 1000))
    }

    @Test
    fun asymmetricCutoutInsetsAreSubtractedPerSide() {
        // 横屏挖孔在左侧时，left/right 不对称
        val cutout = SafeInsets(120, 96, 40, 128)
        val usable = SafeArea.usable(2412, 1080, cutout)
        assertEquals(120, usable.left)
        assertEquals(2412 - 40, usable.right)      // 2372
        assertEquals(2412 - 40 - 120, usable.width) // 2252
    }

    @Test
    fun absurdInsetsNeverProduceAnInvertedOrEmptyRect() {
        // 分屏 + 超大挖孔：insets 把屏幕吃光
        val huge = SafeInsets(2000, 3000, 2000, 3000)
        val usable = SafeArea.usable(1080, 2412, huge)
        assertTrue("left 必须小于 right", usable.left < usable.right)
        assertTrue("top 必须小于 bottom", usable.top < usable.bottom)
        assertTrue("至少留 1px", usable.width >= 1 && usable.height >= 1)

        val card = SafeArea.maxCard(1080, 2412, huge, portrait = true)
        assertTrue(card.width >= 1 && card.height >= 1)
    }

    @Test
    fun negativeInsetsAreIgnoredInsteadOfGrowingTheCard() {
        val negative = SafeInsets(-50, -50, -50, -50)
        val card = SafeArea.maxCard(1080, 2412, negative, portrait = true)
        assertEquals("负 inset 不许把卡片撑到超出屏幕", 756, card.width)
        assertEquals(1688, card.height)   // 2412*0.7 = 1688.4
    }

    @Test
    fun cardNeverExceedsUsableWidthEvenWhenRatioWould() {
        // 极小屏：70% 可能小于下限，此时以下限为准但不能超过可用宽度
        val card = SafeArea.maxCard(300, 600, SafeInsets.NONE, portrait = true)
        assertEquals("300*0.7=210 < 240 下限 → 抬到 240，且 ≤300", 240, card.width)
        assertEquals(420, card.height)    // 600*0.7
    }

    @Test
    fun centeringKeepsTheCardInsideTheUsableArea() {
        val usable = SafeArea.usable(1080, 2412, insets)
        val card = SafeArea.maxCard(1080, 2412, insets, portrait = true)
        val (x, y) = SafeArea.centerIn(usable, card.width, card.height)
        assertEquals("水平居中", (1080 - 756) / 2, x)
        assertEquals("垂直居中于可用区", 96 + (2188 - 1531) / 2, y)
        assertTrue(x >= usable.left && x + card.width <= usable.right)
        assertTrue(y >= usable.top && y + card.height <= usable.bottom)
    }

    @Test
    fun aCardTallerThanTheAreaStillGetsAClampedOrigin() {
        val usable = SafeArea.usable(1080, 2412, insets)
        val (_, y) = SafeArea.centerIn(usable, 700, 99999)
        assertTrue("超大内容也不能把卡片顶到负坐标", y >= usable.top)
    }

    // ---- 锚定桌宠（用户 2026-10-25：菜单不能弹在屏幕中央，要贴着桌宠）-------

    /** 真机桌宠窗口：303,2073 起、347×343 大小（贴着屏幕底部）。 */
    private val petAtBottom = SafeRect(303, 2073, 650, 2416)

    @Test
    fun theCardSitsDirectlyAboveThePet() {
        val usable = SafeArea.usable(1080, 2412, insets)
        val (x, y) = SafeArea.anchorAbove(usable, petAtBottom, cardWidth = 600, cardHeight = 838, gapPx = 36)
        assertEquals("卡片底边紧贴桌宠上沿 + 缝隙", 2073 - 36, y + 838)
        assertEquals("水平对齐桌宠中心", 476 - 600 / 2, x)
        assertTrue("整卡在安全区内", y >= usable.top)
    }

    @Test
    fun aPetAtTheVeryTopFlipsTheCardBelow() {
        val usable = SafeArea.usable(1080, 2412, insets)
        val petAtTop = SafeRect(300, 100, 647, 443)
        val (_, y) = SafeArea.anchorAbove(usable, petAtTop, cardWidth = 600, cardHeight = 838, gapPx = 36)
        assertEquals("上方放不下就翻到桌宠下方", 443 + 36, y)
    }

    @Test
    fun theCardNeverLeavesTheUsableAreaSideways() {
        val usable = SafeArea.usable(1080, 2412, insets)
        // 桌宠贴左边：卡片必须被推回可用区内，不能左溢出
        val (xLeft, _) = SafeArea.anchorAbove(usable, SafeRect(0, 2073, 347, 2416), 600, 838, 36)
        assertEquals(0, xLeft)
        // 桌宠贴右边
        val (xRight, _) = SafeArea.anchorAbove(usable, SafeRect(733, 2073, 1080, 2416), 600, 838, 36)
        assertEquals("右端不能越界", 1080 - 600, xRight)
    }

    @Test
    fun aCardTallerThanEverythingStillStartsAtTheTopOfTheUsableArea() {
        val usable = SafeArea.usable(1080, 2412, insets)
        val (_, y) = SafeArea.anchorAbove(usable, petAtBottom, 600, 99999, 36)
        assertEquals("卡片比屏幕还高时贴可用区顶，超出部分交给内部滚动", usable.top, y)
    }
}