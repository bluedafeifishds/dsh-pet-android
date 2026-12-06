package com.bigfish.dshpet.lifecycle

import com.bigfish.dshpet.lifecycle.WindowHealth.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 窗口健康判定（P4 阶段 4）。
 *
 * 最值钱的是**优先级顺序**：六种幽灵化可能同时成立，判错就会做无用功
 * （窗口都被拆了还去 invalidate），或者把"每次唤醒闪一下"的 remount 当默认修复。
 */
class WindowHealthTest {

    @Test
    fun `healthy sample is ok`() {
        assertEquals(Verdict.OK, WindowHealth.OK.verdict())
        assertTrue(WindowHealth.OK.healthy)
        assertFalse(WindowHealth.OK.needsRemount)
    }

    @Test
    fun `detached wins over every other symptom`() {
        // 窗口都没了：即便同时"不可见/不可点/insets 缺失"，也必须判 DETACHED
        val h = WindowHealth(
            viewAttached = false,
            visible = false,
            touchable = false,
            insetsInstalled = false,
            insetsCb = 0L,
            frozenMs = 9_999L,
        )
        assertEquals(Verdict.DETACHED, h.verdict())
        assertTrue("DETACHED 是必须重挂载的两类之一", h.needsRemount)
    }

    @Test
    fun `missing parent or dead token also counts as detached`() {
        assertEquals(Verdict.DETACHED, WindowHealth(parentPresent = false).verdict())
        assertEquals(Verdict.DETACHED, WindowHealth(tokenAlive = false).verdict())
    }

    @Test
    fun `invisible is detected`() {
        assertEquals(Verdict.INVISIBLE, WindowHealth(visible = false).verdict())
    }

    @Test
    fun `untouchable is detected`() {
        assertEquals(Verdict.UNTOUCHABLE, WindowHealth(touchable = false).verdict())
    }

    @Test
    fun `insets not installed is detected`() {
        assertEquals(Verdict.INSETS_MISSING, WindowHealth(insetsInstalled = false).verdict())
    }

    /** §4.7 最容易漏的验收点：install 成功 ≠ 生效，回调恒 0 等于没装。 */
    @Test
    fun `zero insets callback means insets missing even if reported installed`() {
        val h = WindowHealth(insetsInstalled = true, insetsCb = 0L)
        assertEquals("装了但系统从没问过 = 等于没装", Verdict.INSETS_MISSING, h.verdict())
    }

    @Test
    fun `frozen only after the threshold`() {
        assertEquals(Verdict.OK, WindowHealth(frozenMs = 1_000L).verdict())
        assertEquals(
            Verdict.FROZEN,
            WindowHealth(frozenMs = WindowHealth.DEFAULT_FREEZE_MS).verdict(),
        )
    }

    @Test
    fun `draw delta alone does not mean healthy`() {
        // draws 在涨但窗口不可见：仍然要修
        val h = WindowHealth(visible = false, drawDelta = 42L, frozenMs = 0L)
        assertEquals(Verdict.INVISIBLE, h.verdict())
    }

    @Test
    fun `only detached requires remount`() {
        assertTrue(WindowHealth(viewAttached = false).needsRemount)
        assertFalse(WindowHealth(visible = false).needsRemount)
        assertFalse(WindowHealth(touchable = false).needsRemount)
        assertFalse(WindowHealth(insetsInstalled = false).needsRemount)
        assertFalse(WindowHealth(frozenMs = 5_000L).needsRemount)
    }

    /**
     * UB-40 的回归：「宠物收进灵动岛时被设成 GONE，自愈系统把它当成窗口故障修回
     * VISIBLE」，用户看到"宠物从岛里被踢出来"。
     *
     * 判据：**谁说"看不见是我自己干的"** —— 只有服务里的 `islandPetId` 知道，
     * 所以由调用方作为入参传进来，[WindowHealth] 不持有这份状态
     * （那个 bug 的根因就是"同一个事实两套表达、没人负责同步"）。
     */
    @Test
    fun `hidden by design is not treated as a fault`() {
        val gone = WindowHealth(visible = false)
        assertEquals(
            "默认仍判 INVISIBLE：不是岛造成的隐藏必须照常修",
            Verdict.INVISIBLE,
            gone.verdict(),
        )
        assertEquals(
            "宠物在岛里（故意藏）=> 健康，不许触发 restoreWindow",
            Verdict.OK,
            gone.verdict(hiddenByDesign = true),
        )
    }

    /**
     * 最关键的一条：`hiddenByDesign` **只豁免"看不见"这一项**。
     *
     * 窗口真被系统拆掉（`parent == null` / token 死了）时，哪怕宠物正收在岛里，
     * 也必须照常判 DETACHED 走 L4 —— 否则"怕误修"就变成了"真故障也放过"。
     */
    @Test
    fun `hidden by design still cannot hide a detached window`() {
        val cases = listOf(
            "view 已被摘掉" to WindowHealth(viewAttached = false, visible = false),
            "parent 被换掉" to WindowHealth(parentPresent = false, visible = false),
            "窗口令牌死了" to WindowHealth(tokenAlive = false, visible = false),
        )
        for ((why, h) in cases) {
            assertEquals(
                "$why：哪怕在岛里也必须判 DETACHED",
                Verdict.DETACHED,
                h.verdict(hiddenByDesign = true),
            )
        }
    }

    /** 故意隐藏只豁免"看不见"，其余症状照旧上报，不能被一起吞掉。 */
    @Test
    fun `hidden by design does not mask other symptoms`() {
        val hidden = WindowHealth(visible = false)
        assertEquals(
            Verdict.UNTOUCHABLE,
            hidden.copy(touchable = false).verdict(hiddenByDesign = true),
        )
        assertEquals(
            Verdict.INSETS_MISSING,
            hidden.copy(insetsInstalled = false).verdict(hiddenByDesign = true),
        )
        assertEquals(
            Verdict.INSETS_MISSING,
            hidden.copy(insetsCb = 0L).verdict(hiddenByDesign = true),
        )
        assertEquals(
            Verdict.FROZEN,
            hidden.copy(frozenMs = 9_999L).verdict(hiddenByDesign = true),
        )
    }

    /**
     * 200：**前台应用感知**（用户筛的第三方应用在前台）把宠物藏起来时，走的是同一个豁免。
     *
     * 为什么不需要新入参：两种原因产生的窗口形状完全相同（`GONE` + `NOT_TOUCHABLE`），
     * `inAppHidden` 的语义本来就是"我们自己藏的"，谁来触发不影响判定。
     * 这条测试钉住的是**语义**：换一个触发原因，豁免仍然只由 `inAppHidden` 一个布尔决定，
     * 不许有人给 200 再补一个 `watchedHidden` 入参（那会变成两条各算一半的分支）。
     */
    @Test
    fun `watched app hidden state gets the same in-app exemption`() {
        val hidden = WindowHealth(visible = false, touchable = false)
        // 我们自己藏的（不管是 196 还是 200 触发的）⇒ 不许自愈，也不许报异常。
        assertFalse(
            "我们自己藏起来的窗口不许被判成 UNTOUCHABLE",
            hidden.verdict(hiddenByDesign = false, inAppHidden = true) == Verdict.UNTOUCHABLE,
        )
        assertEquals(
            Verdict.OK,
            hidden.verdict(hiddenByDesign = false, inAppHidden = true),
        )
        // 反过来：没有豁免时同样的症状就必须报（防止豁免写成了"永远豁免"）。
        assertEquals(
            "没有豁免时同样的症状必须报（优先级先判 INVISIBLE）",
            Verdict.INVISIBLE,
            hidden.verdict(hiddenByDesign = false, inAppHidden = false),
        )
        // 窗口都没了（DETACHED）时豁免无效 —— 这是 UB-40 已经踩过的顺序问题。
        assertEquals(
            Verdict.DETACHED,
            WindowHealth(viewAttached = false).verdict(hiddenByDesign = false, inAppHidden = true),
        )
    }
}
