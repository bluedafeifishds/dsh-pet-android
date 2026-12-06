package com.bigfish.dshpet.pool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * dsh244 文图共放：只钉"台词状态 → 用哪个图片事件"这对映射。
 *
 * 选图/贴图在 Android 层（`ImageRunner.pickForBubble` + 气泡 ImageView），JVM 单测碰不到；
 * 这里守住最容易写反的映射表（尤其 WALK ↔ MOVE）。
 */
class BubbleImageTest {

    @Test
    fun statesWithAnImageEventUseTheirOwnPool() {
        assertEquals(ImageEvent.CLICK, BubbleImage.eventFor(PhraseState.CLICK))
        assertEquals(ImageEvent.DRAG, BubbleImage.eventFor(PhraseState.DRAG))
        assertEquals(ImageEvent.EAT, BubbleImage.eventFor(PhraseState.EAT))
        assertEquals(ImageEvent.ANGRY, BubbleImage.eventFor(PhraseState.ANGRY))
        // 台词枚举叫 WALK，图片事件叫 MOVE —— 写反了就是"走路配了点击图"。
        assertEquals(ImageEvent.MOVE, BubbleImage.eventFor(PhraseState.WALK))
    }

    @Test
    fun statesWithoutAnEventFallBackToTheGlobalLibrary() {
        // null = 走全局库（不是"不配图"、更不是"不显示气泡"）。
        assertNull(BubbleImage.eventFor(PhraseState.IDLE))
        assertNull(BubbleImage.eventFor(PhraseState.RAMBLE))
        assertNull(BubbleImage.eventFor(PhraseState.MENU))
        assertNull(BubbleImage.eventFor(PhraseState.WEATHER))
        assertNull(BubbleImage.eventFor(PhraseState.COMPANION))
    }

    @Test
    fun imageBoxIsTheFixed220x140dpWhenThereIsRoom() {
        val (w, h) = BubbleImage.imageBoxPx(
            safeHeightPx = 2400,
            textHeightPx = 200,
            verticalPaddingPx = 48,
            density = 2f,
        )!!
        assertEquals("220dp × density", 440, w)
        assertEquals("140dp × density", 280, h)
    }

    @Test
    fun overThe55PercentCapTheImageShrinksButTheTextDoesNot() {
        // 安全区 1000px ⇒ 上限 550；文字 300 + 内边距 48 ⇒ 图只剩 202px。
        val (w, h) = BubbleImage.imageBoxPx(
            safeHeightPx = 1000,
            textHeightPx = 300,
            verticalPaddingPx = 48,
            density = 2f,
        )!!
        assertEquals("按可用高度压图", 202, h)
        assertTrue("宽度等比缩，不许拉伸", w < 440)
    }

    @Test
    fun noRoomMeansNoImageRatherThanATinySliver() {
        // 安全区 500 ⇒ 上限 275；文字 300 已经超了，再塞图只会把气泡顶出安全区。
        assertNull(
            BubbleImage.imageBoxPx(
                safeHeightPx = 500,
                textHeightPx = 300,
                verticalPaddingPx = 48,
                density = 2f,
            ),
        )
    }
}
