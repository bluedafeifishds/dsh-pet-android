package com.bigfish.dshpet.lifecycle

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 196 的漏口回归：**「应用内隐藏」被自愈当成窗口故障修回去**（缺陷 A）。
 *
 * ## 现场（真机可复现）
 *
 * 应用在前台 + `hideInApp=true` ⇒ `applyInAppHidden()` 把宠物窗口设成
 * `visibility = GONE` 且加 `FLAG_NOT_TOUCHABLE`（这是 196 的设计形状）。
 * 此时用户手机自动锁屏、再解锁，并且**停在我们应用里**：
 *
 * 1. `updateVisibility(forceVisible = true)` 看到 `powerState == THROTTLED` ⇒ `healIfNeeded()`；
 * 2. `WindowHealthProbe.probe` 据实上报 `visible=false, touchable=false`；
 * 3. [WindowHealth.verdict] 的岛豁免（`hiddenByDesign`）**只跳过"看不见"**
 *    ⇒ 命中 `!visible && !hiddenByDesign` ⇒ 判 `INVISIBLE`（`UNTOUCHABLE` 那一句根本走不到：
 *    visibility 的判决排在它前面。所以豁免必须同时覆盖这两项，只盖一项没用）；
 * 4. [SelfHealPolicy.decide] 给 `L2_RESTORE` ⇒ `restoreWindow()` 把
 *    `visibility` 改回 VISIBLE **并清掉 `NOT_TOUCHABLE`**。
 *
 * 用户看到的：「我在应用里调设置，手机自动锁屏，解锁回来宠物又挡在按钮上了」——
 * 正是 196 要修的那个缺陷，而且这次会话不会再纠正（`applyInAppHidden()` 的
 * 幂等短路仍然成立，要等下一次 onPause/onResume 或设置变化）。
 *
 * 红→绿记录（197 开批时的实测）：
 * - 红：`expected:<NONE> but was:<L2_RESTORE>`（当时只传 `hiddenByDesign`）；
 * - 绿：本文件现在的断言（传 `inAppHidden = true` 后策略给 NONE）。
 *
 * ## 这个测试证明什么、不证明什么
 *
 * 证明：**给定同一份探针快照与同一份"这是我的意图"的输入，策略不再决定去修**；
 * 且豁免边界正确（可见却点不到仍要修、DETACHED 永远要修）。
 * 不证明：真机上 `healIfNeeded` 一定把意图传进来了 —— 那条由
 * `InAppHideWiringTest.selfHealKnowsTheWindowIsHiddenOnPurpose` 扫源码钉住；
 * 也不证明 GT2 上真跑过一次锁屏解锁（那是真机自证，写在交付报告里）。
 */
class InAppHideSelfHealTest {

    /** 196 真机现场的那一份快照：看不见 + 点不到（两项都是我们自己设的）。 */
    private val inAppHiddenProbe = WindowHealth(visible = false, touchable = false)

    @Test
    fun `the probe alone cannot tell our hiding from a fault`() {
        // 这条不是缺陷，是前提：探针只报事实，"这是不是我故意的"只有服务知道。
        assertEquals(
            "没有意图输入时，探针只能报 INVISIBLE —— 这就是缺陷 A 的入口（随后 L2 会清掉 NOT_TOUCHABLE）",
            WindowHealth.Verdict.INVISIBLE,
            inAppHiddenProbe.verdict(),
        )
    }

    @Test
    fun `the heal chain must not restore a window we hid for the app`() {
        assertEquals(
            "看不见 + 点不到 + 应用内隐藏 ⇒ 健康（不是窗口故障）",
            WindowHealth.Verdict.OK,
            inAppHiddenProbe.verdict(inAppHidden = true),
        )
        assertEquals(
            "healthy ⇒ 策略什么都不做（restoreWindow 不会被调用，宠物不会回到应用界面）",
            SelfHealPolicy.Level.NONE,
            SelfHealPolicy.decide(
                inAppHiddenProbe.verdict(inAppHidden = true),
                SelfHealPolicy.Attempts(),
            ).level,
        )
    }

    @Test
    fun `the exemption only explains a window that is also invisible`() {
        // 可见却点不到：不可能是"藏起来"造成的（我们藏的时候两项一起设）⇒ 仍要修。
        val visibleButDead = WindowHealth(visible = true, touchable = false)
        assertEquals(
            WindowHealth.Verdict.UNTOUCHABLE,
            visibleButDead.verdict(inAppHidden = true),
        )
        assertEquals(
            "点不到仍走 L2",
            SelfHealPolicy.Level.L2_RESTORE,
            SelfHealPolicy.decide(
                visibleButDead.verdict(inAppHidden = true),
                SelfHealPolicy.Attempts(),
            ).level,
        )
    }

    @Test
    fun `a detached window is still healed while the pet is hidden for the app`() {
        // 正意图断言：豁免只针对"看不见 + 点不到"，窗口真被系统拆掉必须照修。
        val detached = inAppHiddenProbe.copy(viewAttached = false)
        assertEquals(
            WindowHealth.Verdict.DETACHED,
            detached.verdict(inAppHidden = true),
        )
        assertEquals(
            "真故障仍走 L4（不自愈 = 幽灵化）",
            SelfHealPolicy.Level.L4_REMOUNT,
            SelfHealPolicy.decide(detached.verdict(inAppHidden = true), SelfHealPolicy.Attempts()).level,
        )
    }

    @Test
    fun `other symptoms are still reported while hidden for the app`() {
        val hidden = inAppHiddenProbe
        assertEquals(
            "insets 没装上仍要修（与藏不藏无关）",
            WindowHealth.Verdict.INSETS_MISSING,
            hidden.copy(insetsInstalled = false).verdict(inAppHidden = true),
        )
        assertEquals(
            "帧链断了仍要修",
            WindowHealth.Verdict.FROZEN,
            hidden.copy(frozenMs = 9_999L).verdict(inAppHidden = true),
        )
    }
}
