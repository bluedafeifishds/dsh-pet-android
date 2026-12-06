package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 三槽位状态机的验收单测（dsh177）。
 *
 * 这一批**不需要设备**：`IslandMachine` 是纯 Kotlin、零 Android 依赖，
 * 全部时序都在 JVM 里钉死。
 *
 * 覆盖 peer 点名的 5 个场景 + 优先级顺序本身。
 */
class IslandMachineTest {

    private fun machine(dwell: Long = 1000L, say: Long = 500L) =
        IslandMachine(dwellMs = dwell, sayMs = say)

    // ── 场景 1：PET 在驻留 + SAY 进来 ⇒ 显示 SAY，SAY 到期后回到 PET（不是缩回）──

    @Test
    fun `say takes over a dwelling pet then falls back to pet not retracted`() {
        val m = machine(dwell = 1000L, say = 500L)
        m.expand(nowMs = 0L)                       // 宠物入岛，PET 到 1000ms
        assertEquals(IslandMachine.Phase.DWELLING, m.phase)

        m.say(nowMs = 100L)                        // 100–600ms 播报
        assertEquals("播报期必须显示（不能因为 PET 在就吞掉）", IslandMachine.Phase.DWELLING, m.phase)

        // 600ms：SAY 到期，但 PET 还有 400ms → **必须回到 PET，不能缩回**
        assertTrue("SAY 到期是一次内容变化，要触发重绘", m.tick(nowMs = 600L))
        assertEquals("SAY 到期后应回落到 PET", IslandMachine.Phase.DWELLING, m.phase)

        // 1001ms：PET 也到期 → 真缩回
        assertTrue(m.tick(nowMs = 1001L))
        assertEquals(IslandMachine.Phase.RETRACTED, m.phase)
    }

    // ── 场景 2：SAY 期间 PET 的驻留计时不能把 SAY 吃掉（旧单 dwellMs 的毛病）──

    @Test
    fun `pet dwell timer cannot cut a running say short`() {
        val m = machine(dwell = 100L, say = 1000L)
        m.expand(nowMs = 0L)                       // PET 到 100ms
        m.say(nowMs = 10L)                         // SAY 到 1010ms

        // 200ms：PET 到期，但 SAY 还在 ⇒ **phase 不变（仍展开），但内容要从 PET 变 SAY**
        assertTrue("PET 到期是内容变化，必须触发重绘", m.tick(nowMs = 200L))
        assertEquals("隔着一整段 PET 过期仍要说下去", IslandMachine.Phase.DWELLING, m.phase)

        // 1011ms：SAY 也到期了 → 缩回
        assertTrue(m.tick(nowMs = 1011L))
        assertEquals(IslandMachine.Phase.RETRACTED, m.phase)
    }

    // ── 场景 3：优先级固定：SAY > PET > CHARGE ──

    @Test
    fun `priority is say over pet over charge`() {
        val m = machine(dwell = 10_000L, say = 10_000L)

        // 只有 CHARGE
        m.setCharging(nowMs = 0L, on = true)
        assertEquals(IslandMachine.Phase.DWELLING, m.phase)

        // CHARGE + PET ⇒ 仍展开（但内容由宿主按优先级取 PET）
        m.expand(nowMs = 0L)
        assertEquals(IslandMachine.Phase.DWELLING, m.phase)

        // 全清后只留 CHARGE ⇒ 仍展开
        m.retract(nowMs = 1L)
        assertEquals("retract 清全部槽位", IslandMachine.Phase.RETRACTED, m.phase)
        m.setCharging(nowMs = 2L, on = true)
        assertEquals(IslandMachine.Phase.DWELLING, m.phase)
    }

    @Test
    fun `say wins even when pet and charge are both present`() {
        val m = machine(dwell = 10_000L, say = 200L)
        m.setCharging(0L, true)
        m.expand(0L)
        m.say(0L)
        // 200ms 后 SAY 过期：phase 仍是 DWELLING（PET/CHARGE 撑着），但内容变了 → 要重绘
        assertTrue("SAY 到期是内容变化", m.tick(200L))
        assertEquals(IslandMachine.Phase.DWELLING, m.phase)
    }

    // ── 场景 4：任一槽位到期不影响其它槽位 ──

    @Test
    fun `expiring one slot does not clear the others`() {
        val m = machine(dwell = 1000L, say = 300L)
        m.expand(0L)
        m.say(0L)
        m.setCharging(0L, true)

        m.tick(400L)   // SAY 过期
        // PET 还有 600ms，CHARGE 永不过期 → 必须还展开
        assertEquals(IslandMachine.Phase.DWELLING, m.phase)

        m.tick(1001L)  // PET 也过期，只剩 CHARGE
        assertEquals("CHARGE 不自动到期，所以不能缩回", IslandMachine.Phase.DWELLING, m.phase)

        m.setCharging(1002L, false)  // 最后清掉 CHARGE
        assertEquals(IslandMachine.Phase.RETRACTED, m.phase)
    }

    // ── 场景 5：全部槽位清空 ⇒ RETRACTED ──

    @Test
    fun `empty slots mean retracted`() {
        val m = machine()
        assertEquals("初始就是缩回", IslandMachine.Phase.RETRACTED, m.phase)

        m.expand(0L)
        m.say(0L)
        m.setCharging(0L, true)
        assertEquals(IslandMachine.Phase.DWELLING, m.phase)

        m.retract(nowMs = 1L)
        assertEquals("retract 必须清空全部槽位，否则点了没反应", IslandMachine.Phase.RETRACTED, m.phase)
    }

    // ── 现有行为不能被改坏（回归锁）──

    @Test
    fun `expand resets dwell even when already dwelling`() {
        val m = machine(dwell = 1000L)
        m.expand(0L)
        m.expand(500L)                 // 第二次 expand 要重置计时
        m.tick(1001L)                  // 按第一次算早该过期了
        assertEquals("重新入岛应重新算 3 秒", IslandMachine.Phase.DWELLING, m.phase)
        m.tick(1501L)
        assertEquals(IslandMachine.Phase.RETRACTED, m.phase)
    }

    @Test
    fun `tap toggles and closing clears every slot`() {
        val m = machine(dwell = 1000L)
        m.tap(0L)                      // 缩回 → 展开（PET 置位）
        assertEquals(IslandMachine.Phase.DWELLING, m.phase)

        m.say(10L)                     // 展开态下加一条播报
        m.tap(20L)                     // 展开 → 缩回：必须把 SAY 也清掉
        assertEquals(IslandMachine.Phase.RETRACTED, m.phase)
        assertEquals("用户主动关闭后 SAY 不能还挂着", IslandMachine.Phase.RETRACTED, m.desiredMode(21L))
    }

    @Test
    fun `tick is monotonic and does not fire before any deadline`() {
        val m = machine(dwell = 1000L, say = 500L)
        m.expand(0L)
        assertFalse("没到期不该报变化", m.tick(1L))
        assertFalse(m.tick(999L))
        assertTrue(m.tick(1000L))
        assertFalse("已经缩回了，再 tick 不该重复报变化", m.tick(1001L))
    }

    @Test
    fun `snapshot reports the three slots`() {
        val m = machine(dwell = 1000L, say = 500L)
        m.expand(0L)
        m.say(0L)
        m.setCharging(0L, true)
        val s = m.snapshot(0L)
        assertTrue("快照要能看出三槽状态: $s", s.contains("pet=true"))
        assertTrue("快照要能看出三槽状态: $s", s.contains("say="))
        assertTrue("快照要能看出三槽状态: $s", s.contains("charge=true"))
    }

    // ── activeSlot 与 desiredMode 必须永远一致 ─────────────────────────
    //
    // 优先级只允许有一处定义（`activeSlot`），`desiredMode` 复用它。
    // 这几条单测钉的就是"不许有人把优先级再抄一份"。

    @Test
    fun `activeSlot and desiredMode agree for all eight slot combinations`() {
        for (pet in listOf(false, true)) {
            for (say in listOf(false, true)) {
                for (charge in listOf(false, true)) {
                    val m = machine(dwell = 1000L, say = 500L)
                    if (pet) m.expand(0L)
                    if (say) m.say(0L)
                    if (charge) m.setCharging(0L, true)

                    val slot = m.activeSlot(100L)
                    val phase = m.desiredMode(100L)
                    val expected =
                        if (slot == null) IslandMachine.Phase.RETRACTED else IslandMachine.Phase.DWELLING
                    assertEquals(
                        "pet=$pet say=$say charge=$charge slot=$slot 与 phase 不一致",
                        expected, phase,
                    )
                    // 展开态必须能指出**具体**是哪个槽，否则宿主没法决定画什么内容
                    if (phase == IslandMachine.Phase.DWELLING) {
                        assertTrue("展开态必须指出具体槽位，实际 slot=null", slot != null)
                    }
                }
            }
        }
    }

    @Test
    fun `activeSlot reports say over pet over charge`() {
        val m = machine(dwell = 1000L, say = 500L)
        m.expand(0L)
        m.setCharging(0L, true)
        assertEquals(
            "只有 PET+CHARGE 时应报 PET",
            IslandMachine.Slot.PET, m.activeSlot(100L),
        )

        m.say(100L)
        assertEquals("SAY 最高，应报 SAY", IslandMachine.Slot.SAY, m.activeSlot(200L))

        // SAY 到期（600ms）→ 回落 PET；PET 到期（1001ms）→ 才轮到 CHARGE
        assertTrue(m.tick(600L))
        assertEquals("SAY 到期应回落 PET，不是缩回也不是 CHARGE",
            IslandMachine.Slot.PET, m.activeSlot(600L))
        assertTrue(m.tick(1001L))
        assertEquals("PET 到期后轮到 CHARGE", IslandMachine.Slot.CHARGE, m.activeSlot(1001L))
    }

    @Test
    fun `activeSlot is null when every slot is empty`() {
        val m = machine()
        assertEquals("三槽全空时不该有内容", null, m.activeSlot(0L))
        assertEquals(IslandMachine.Phase.RETRACTED, m.desiredMode(0L))
    }

    @Test
    fun `pet slot does auto expire but charge slot does not`() {
        // 这条钉死两个容易记反的语义（2026-11-19 peer 就把它记反了）：
        // PET = 3 秒驻留后自动到期；CHARGE = 不自动到期，只能显式关。
        val m = machine(dwell = 1000L, say = 500L)
        m.expand(0L)
        m.setCharging(0L, true)

        m.tick(1001L)                       // PET 到期
        assertEquals("PET 必须自动到期", null, m.activeSlot(1001L)?.takeIf {
            it == IslandMachine.Slot.PET
        })
        assertEquals(
            "PET 到期后应只剩 CHARGE（而不是全部清空）",
            IslandMachine.Slot.CHARGE, m.activeSlot(50_000L),
        )

        m.setCharging(50_000L, on = false)
        assertEquals("CHARGE 显式关掉后才真的空", null, m.activeSlot(50_000L))
    }
}
