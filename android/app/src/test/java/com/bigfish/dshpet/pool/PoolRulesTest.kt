package com.bigfish.dshpet.pool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 池配置的开关规则（`PoolRules`）。
 *
 * ## 当前契约：**配置层互斥全放开**（用户 2026-11-21 拍板「要的就是全放开」）
 *
 * 经过：用户先说「开了拖动图片就必须关点击台词」**其实也可以按 dsh-pet 一样，文字、图片同时显示**；
 * 我先只放开拖动那一对，他明确回答「**要的就是全放开**」。
 *
 * ⇒ `MUTEX_ENABLED = false`：图片事件和台词池**可以随便同时开**，开一个不会关另一个。
 *
 * ⚠️ **只放开配置层**。显示层仍受宪法 ⑤「图片与气泡绝不共存」约束 ——
 * 两个都配了，实际播放还是由最后触发者顶掉前一个。**这是取舍，不是 bug。**
 *
 * ⚠️ 要让互斥回来：把 `MUTEX_ENABLED` 改回 `true`，**同时**把本文件「可以同时开」那几条
 * 改回「开 A 关 B」——只改常量不改测试 = 测试假绿，比不改更糟。
 */
class PoolRulesTest {

    private fun defaults() = InteractionPool.defaults()

    // ── 契约哨兵：互斥确实关着 ────────────────────────────────────────
    @Test
    fun mutexIsCurrentlyDisabled() {
        assertFalse(
            "MUTEX_ENABLED 变成 true 了？那本文件下半部分断言全部会失效 —— 先改测试再改行为",
            PoolRules.MUTEX_ENABLED,
        )
    }

    // ── 每一对都能同时开（图片 → 台词方向）────────────────────────────
    @Test
    fun everyImageCanBeOnTogetherWithItsPhrasePool() {
        for (event in ImageEvent.entries) {
            val pool = PoolRules.applyImageToggle(defaults(), event, true)
            assertTrue("开 $event 图失败", pool.imagesOf(event).enabled)
            assertTrue(
                "开 $event 图不该关掉 ${event.phraseState} 台词（配置层互斥已放开）",
                pool.speaksIn(event.phraseState),
            )
        }
    }

    // ── 每一对都能同时开（台词 → 图片方向）────────────────────────────
    @Test
    fun everyPhrasePoolCanBeOnTogetherWithItsImages() {
        for (state in PhraseState.entries) {
            var pool = defaults()
            for (event in ImageEvent.of(state)) {
                pool = PoolRules.applyImageToggle(pool, event, true)
            }
            pool = PoolRules.applyPhraseToggle(pool, state, true)
            assertTrue("开 $state 台词失败", pool.speaksIn(state))
            for (event in ImageEvent.of(state)) {
                assertTrue(
                    "开 $state 台词不该关掉 $event 图（配置层互斥已放开）",
                    pool.imagesOf(event).enabled,
                )
            }
        }
    }

    // ── 全开到底也不冲突 ──────────────────────────────────────────────
    @Test
    fun turningEverythingOnLeavesNoConflict() {
        var pool = defaults()
        for (event in ImageEvent.entries) {
            pool = PoolRules.applyImageToggle(pool, event, true)
        }
        for (state in PhraseState.entries) {
            pool = PoolRules.applyPhraseToggle(pool, state, true)
        }
        for (event in ImageEvent.entries) {
            assertTrue("$event 应全开", pool.imagesOf(event).enabled)
        }
        for (state in PhraseState.entries) {
            assertTrue("$state 应全开", pool.speaksIn(state))
        }
        assertEquals(
            "全开也不该算冲突（MUTEX_ENABLED = false 时 conflicts 恒空）",
            emptyList<Pair<PhraseState, ImageEvent>>(),
            PoolRules.conflicts(pool),
        )
    }

    // ── 不变量 1：两者可都关 ───────────────────────────────────────────
    @Test
    fun bothCanBeOffAtTheSameTime() {
        val pool = PoolRules.applyPhraseToggle(defaults(), PhraseState.CLICK, false)
        assertFalse(pool.speaksIn(PhraseState.CLICK))
        assertFalse("台词关了不该顺手把图片打开", pool.imagesOf(ImageEvent.CLICK).enabled)
    }

    // ── 不变量 2：关一项永远不打开对手 ─────────────────────────────────
    @Test
    fun turningOneOffLeavesTheOtherAlone() {
        var pool = defaults()
        pool = PoolRules.applyPhraseToggle(pool, PhraseState.EAT, false)
        pool = PoolRules.applyImageToggle(pool, ImageEvent.EAT, true)
        pool = PoolRules.applyImageToggle(pool, ImageEvent.EAT, false)
        assertFalse(pool.imagesOf(ImageEvent.EAT).enabled)
        assertFalse("关图片不许顺手开台词，用户可能就是想两个都关", pool.speaksIn(PhraseState.EAT))
    }

    // ── 不变量 3：不碰无关项 ───────────────────────────────────────────
    @Test
    fun unrelatedStatesAreUntouched() {
        val pool = PoolRules.applyImageToggle(defaults(), ImageEvent.EAT, true)
        assertTrue("改进食不该动点击台词", pool.speaksIn(PhraseState.CLICK))
        assertTrue(pool.speaksIn(PhraseState.RAMBLE))
        assertTrue(pool.speaksIn(PhraseState.IDLE))
        assertFalse("改进食不该顺带打开点击图", pool.imagesOf(ImageEvent.CLICK).enabled)
        assertFalse("改进食不该顺带打开移动图", pool.imagesOf(ImageEvent.MOVE).enabled)
    }

    // ── 拖动有独立池（2026-11-21 契约变更，与互斥开关无关，单独钉住）─────
    // 旧需求「拖动复用点击台词池」已被用户推翻：拖动说 drag1/drag2。
    @Test
    fun dragHasItsOwnPhrasePoolSeparateFromClick() {
        val pool = PoolRules.applyPhraseToggle(defaults(), PhraseState.CLICK, false)
        assertFalse(pool.speaksIn(PhraseState.CLICK))
        assertTrue("关点击台词不该牵连拖动台词（两条独立的池）", pool.speaksIn(PhraseState.DRAG))
    }
}
