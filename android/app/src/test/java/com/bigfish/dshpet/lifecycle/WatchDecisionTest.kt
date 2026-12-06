package com.bigfish.dshpet.lifecycle

import com.bigfish.dshpet.lifecycle.WatchSignal.HIT
import com.bigfish.dshpet.lifecycle.WatchSignal.MISS
import com.bigfish.dshpet.lifecycle.WatchSignal.UNCHANGED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「前台应用感知」的决策层（纯函数）。
 *
 * 三条语义必须钉死：**藏要立刻**（HIT 不看时间）、**显要等 250ms**
 * （「切桌面瞬间闪一下＝像 bug，回桌面晚 0.25s＝像加载」）、
 * **拿不准就什么都不做**（包名未知/系统一闪/输入法 ⇒ UNCHANGED）。
 *
 * ## 200 第二版重写了本文件（第一版全绿但漏了真 bug）
 *
 * 第一版判据是 `nowMs - lastFlipMs >= 250`，而 `lastFlipMs` 只在**翻转时**更新，于是：
 * - 用户在被监视应用里待 5 分钟再回桌面 ⇒ 300 秒 ≥ 250 ⇒ **立刻恢复**，迟滞形同不存在；
 * - 闪进闪出（250ms 内返回桌面）⇒ 判 UNCHANGED 且**没有任何定时器复核**
 *   ⇒ 宠物永久卡在隐藏态，直到下一次窗口变化。
 *
 * 所以本文件现在钉的是「中性**已持续**多久」+ 「到点必须有人复核」，
 * 并且专门留了一条用例（`neutralAccumulatesEvenIfFlipWasLongAgo`）——
 * 它按旧时钟实现必然红，只有换时钟才过。
 */
class WatchDecisionTest {

    private val watched = setOf("com.miHoYo.Yuanshen", "tv.danmaku.bili")
    private val other = "com.tencent.mm"

    @Test
    fun `delay constant is a quarter second`() {
        assertEquals("用户定案是 0.25s", 250L, WatchDecision.MISS_DELAY_MS)
    }

    // ── 不猜：包名未知 / 瞬态 / 输入法 ────────────────────────────────────────

    @Test
    fun `unknown package name never guesses`() {
        for (pkg in listOf(null, "", "   ")) {
            val out = WatchDecision.decide(pkg, watched, previous = true, nowMs = 10_000L,
                neutralSinceMs = null)
            assertEquals("包名未知不许猜（猜会造成可见闪回）：[$pkg]", UNCHANGED, out.signal)
            assertNull("包名未知时也不该排复核：[$pkg]", out.recheckAtMs)
            assertNull("包名未知要清掉中性起点：[$pkg]", out.neutralSinceMs)
        }
    }

    @Test
    fun `transient system ui is ignored`() {
        for (pkg in WatchDecision.TRANSIENT_PACKAGES) {
            val out = WatchDecision.decide(pkg, watched, previous = true, nowMs = 10_000L,
                neutralSinceMs = 9_000L)
            assertEquals("瞬态界面不算切走：$pkg", UNCHANGED, out.signal)
            assertNull("瞬态界面要把中性起点清掉：$pkg", out.neutralSinceMs)
        }
        // 桌面**不**在瞬态集合里：那是"用户真的切走了"的合法信号。
        assertTrue("桌面不许被当成瞬态", "com.android.launcher" !in WatchDecision.TRANSIENT_PACKAGES)
    }

    @Test
    fun `input method is ignored`() {
        for (pkg in listOf(
            "com.sohu.inputmethod.sogou",
            "com.google.android.inputmethod.latin",
            "xyz.inputMethod.abc",
        )) {
            val out = WatchDecision.decide(pkg, watched, previous = true, nowMs = 10_000L,
                neutralSinceMs = 9_000L)
            assertEquals("输入法弹起不是切走：$pkg", UNCHANGED, out.signal)
            assertNull("输入法要清掉中性起点：$pkg", out.neutralSinceMs)
        }
    }

    /**
     * **公开的限制**（不是隐藏的 bug）：规则只能识别包名里带 `inputmethod` 的输入法。
     *
     * 真实反例：百度输入法的包名是 `com.baidu.input` —— 里面没有 `inputmethod`，
     * 所以它弹起时**会**被当成"中性包"，250ms 后宠物回来，然后用户继续打字时再被……
     * （实际影响：输入法盖在被监视应用上时宠物可能短暂出现在输入法上方）。
     *
     * 为什么不在这批偷偷加白名单：包名无法穷举，加白名单就变成"我们猜哪些是输入法"，
     * 猜错的代价（把真正的应用当输入法忽略 ⇒ 该藏不藏）比这更大。**记录在案**，
     * 要彻底解决只能读 `InputMethodManager` 或用 `TYPE_WINDOWS_CHANGED`，那是另一批的事。
     */
    @Test
    fun `known gap - input methods whose package lacks the word`() {
        val out = WatchDecision.decide("com.baidu.input", watched, previous = true,
            nowMs = 10_000L, neutralSinceMs = null)
        assertEquals("现行规则识别不了它，会被当中性包", UNCHANGED, out.signal)
        assertEquals("于是它会排一次复核 —— 这就是那条限制的可观察后果",
            10_250L, out.recheckAtMs)
    }

    // ── 命中：立即 ────────────────────────────────────────────────────────────

    @Test
    fun `hit hides immediately without any delay`() {
        val out = WatchDecision.decide(watched.first(), watched, previous = false,
            nowMs = 10_000L, neutralSinceMs = 9_999L)
        assertEquals("命中必须立刻藏", HIT, out.signal)
        assertNull("命中不需要复核", out.recheckAtMs)
        assertNull("命中要清掉中性起点", out.neutralSinceMs)
    }

    @Test
    fun `hit wins even when a neutral streak is pending`() {
        val out = WatchDecision.decide(watched.first(), watched, previous = true,
            nowMs = 10_000L, neutralSinceMs = 9_900L)
        assertEquals("中性还没到点又命中 ⇒ 仍然是藏", HIT, out.signal)
        assertNull("命中要把待复核取消", out.recheckAtMs)
    }

    // ── 未命中且本来没藏：什么都不做 ──────────────────────────────────────────

    @Test
    fun `not watched while visible does nothing`() {
        val out = WatchDecision.decide(other, watched, previous = false, nowMs = 10_000L,
            neutralSinceMs = null)
        assertEquals("本来就没藏，没有取消可做", UNCHANGED, out.signal)
        assertNull("没藏时不需要复核", out.recheckAtMs)
        assertNull("没藏时不记中性起点", out.neutralSinceMs)
    }

    // ── 迟滞：中性持续满 250ms（本批的核心修复）──────────────────────────────

    @Test
    fun `first neutral observation arms a recheck instead of restoring`() {
        val out = WatchDecision.decide(other, watched, previous = true, nowMs = 10_000L,
            neutralSinceMs = null)
        assertEquals("刚回到中性态不许立刻恢复", UNCHANGED, out.signal)
        assertEquals("必须排 250ms 后复核", 10_250L, out.recheckAtMs)
        assertEquals("必须记下中性起点", 10_000L, out.neutralSinceMs)
    }

    @Test
    fun `second neutral event before the deadline keeps the same deadline`() {
        // 起点 10_000 ⇒ deadline 10_250；10_100 再来一个中性事件，复核时刻**不许往后推**。
        val out = WatchDecision.decide(other, watched, previous = true, nowMs = 10_100L,
            neutralSinceMs = 10_000L)
        assertEquals("还没到点，不许恢复", UNCHANGED, out.signal)
        assertEquals("复核时刻必须对齐同一个 deadline（推后＝一直切窗口就永远不回来）",
            10_250L, out.recheckAtMs)
        assertEquals("起点不许被刷新", 10_000L, out.neutralSinceMs)
    }

    @Test
    fun `neutral for 250ms restores`() {
        assertEquals("249ms 还不够", UNCHANGED,
            WatchDecision.decide(other, watched, previous = true, nowMs = 10_249L,
                neutralSinceMs = 10_000L).signal)
        val out = WatchDecision.decide(other, watched, previous = true, nowMs = 10_250L,
            neutralSinceMs = 10_000L)
        assertEquals("满 250ms 才允许恢复", MISS, out.signal)
        assertNull("恢复后不再需要复核", out.recheckAtMs)
        assertNull("恢复后清掉中性起点", out.neutralSinceMs)
    }

    /**
     * ★ 这条是"换时钟才过"的那条：`neutralSince` 只持续了 50ms，
     * 但"距上次翻转"已经 300 秒 —— 旧实现会立刻 MISS（错的），新实现必须继续等。
     */
    @Test
    fun `neutralAccumulatesEvenIfFlipWasLongAgo`() {
        val now = 1_000_000L
        val out = WatchDecision.decide(other, watched, previous = true, nowMs = now,
            neutralSinceMs = now - 50L)
        assertEquals("中性才持续 50ms ⇒ 不许恢复（旧实现这里会立刻 MISS）", UNCHANGED, out.signal)
        assertEquals("复核时刻 = 起点 + 250", now - 50L + 250L, out.recheckAtMs)
        // 反过来：中性已经持续 300 秒 ⇒ 一看见就该恢复，而不是再等一轮。
        assertEquals("中性已持续 300 秒 ⇒ 立刻恢复",
            MISS, WatchDecision.decide(other, watched, previous = true, nowMs = now,
                neutralSinceMs = now - 300_000L).signal)
    }

    // ── 定时器路径（没有新事件也要能走完）───────────────────────────────────

    @Test
    fun `recheck restores when no further event ever arrives`() {
        val recheck = WatchDecision.recheck(previous = true, nowMs = 10_250L,
            neutralSinceMs = 10_000L)
        assertEquals("到点仍未命中 ⇒ 必须恢复（不许靠第二个事件）", MISS, recheck.signal)
        assertNull("恢复后撤掉复核", recheck.recheckAtMs)
    }

    @Test
    fun `recheck before the deadline re-arms the same deadline`() {
        val out = WatchDecision.recheck(previous = true, nowMs = 10_100L, neutralSinceMs = 10_000L)
        assertEquals(UNCHANGED, out.signal)
        assertEquals("提前醒了就按同一个 deadline 再排", 10_250L, out.recheckAtMs)
    }

    @Test
    fun `recheck without a neutral streak does nothing`() {
        assertEquals("没记起点 ⇒ 不复核", UNCHANGED,
            WatchDecision.recheck(previous = true, nowMs = 10_000L, neutralSinceMs = null).signal)
        assertEquals("本来没藏 ⇒ 不复核", UNCHANGED,
            WatchDecision.recheck(previous = false, nowMs = 10_000L, neutralSinceMs = 9_000L).signal)
        assertNull("没有起点就不该排复核",
            WatchDecision.recheck(previous = true, nowMs = 10_000L, neutralSinceMs = null).recheckAtMs)
    }

    /**
     * 「连续 3 个中性事件只排 1 个复核」的**纯函数半边**：三次判定给的都是同一个 deadline，
     * 服务侧按"先撤后排"落实（那条在 `WatchAppsWiringTest` 里钉）。
     */
    @Test
    fun `repeated neutral events all point at one deadline`() {
        val deadline = WatchDecision.decide(other, watched, previous = true, nowMs = 10_000L,
            neutralSinceMs = null)
        var since = deadline.neutralSinceMs
        val at = mutableListOf<Long?>()
        for (t in listOf(10_050L, 10_120L, 10_200L)) {
            val out = WatchDecision.decide(other, watched, previous = true, nowMs = t,
                neutralSinceMs = since)
            since = out.neutralSinceMs
            at.add(out.recheckAtMs)
        }
        assertEquals("三个事件必须指向同一个 deadline：$at",
            listOf(10_250L, 10_250L, 10_250L), at)
        assertEquals("起点一路不变", 10_000L, since)
    }
}
