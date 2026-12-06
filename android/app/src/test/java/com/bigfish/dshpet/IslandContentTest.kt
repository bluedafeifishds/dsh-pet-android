package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 内容层（2026-11-20）：**槽位 → 岛上一行字**的映射，以及"内容切换不该动尺寸"。
 *
 * ## 这一批修的是什么结构缺陷
 *
 * `IslandMachine` 的三槽位（SAY/PET/CHARGE）**早就实现了但没接线**：`activeSlot` 会算出
 * "现在该显示哪个槽"，而 `IslandHost.render()` 只看 `phase`，文案写死成两个常量。
 * 也就是说状态机算出了答案，宿主根本没读。
 *
 * ## 这个测试钉的四件事（都能写错，且错了不报错）
 *
 * ① `null` 槽位 ≠ SAY 槽位（收起态 vs 展开态，两者都"没有台词"）；
 * ② SAY 有台词时**不许**回落到 PET 文案（否则"播报"变成"在岛上等着你"）；
 * ③ PET 槽是**固定文案**（用户 2026-11-20 要求），**与形象名无关** ——
 *    形象名链路仍然留着，但当前不参与输出，这条单测就是"当前契约"的钉子；
 * ④ SAY 到期回落 PET 时**窗口宽高不变** ⇒ 不许触发缩小动画（"聊完一句岛又缩一下"）。
 *
 * **不测"字好不好看/该不该显示这句"** —— 那是产品判断，归用户的清单。
 */
class IslandContentTest {

    /** 收起态：窗口只有 56dp 宽，放不下字，显示一个圆点。 */
    @Test
    fun idle_slot_is_the_retracted_dot() {
        assertEquals(IslandContent.RETRACTED_TEXT, IslandContent.forSlot(null, "小蓝", "随便一句"))
        // 收起态**与有没有台词无关**：槽位为 null 就说明没有槽在占用
        assertEquals(
            IslandContent.RETRACTED_TEXT,
            IslandContent.forSlot(slot = null, skinName = null, sayText = null),
        )
    }

    /** SAY 槽：显示那句话本身，不是 PET 文案。 */
    @Test
    fun say_slot_shows_the_sentence() {
        assertEquals(
            "再陪你一会儿。",
            IslandContent.forSlot(IslandMachine.Slot.SAY, "小蓝", "再陪你一会儿。"),
        )
        // 首尾空白要吃掉：台词池里的句子可能带空格
        assertEquals(
            "嗯。",
            IslandContent.forSlot(IslandMachine.Slot.SAY, "小蓝", "  嗯。  "),
        )
    }

    /**
     * SAY 与 PET 同时存在时，岛上显示的是**台词**。
     *
     * 这条同时验证两件事：优先级由 [IslandMachine.activeSlot] 单点给出（SAY > PET），
     * 而映射层不自行改写这个结论。**若哪天有人把 SAY 的优先级调低，这条会红。**
     */
    @Test
    fun say_beats_pet_on_the_island() {
        val machine = IslandMachine()
        machine.expand(nowMs = 0L)          // PET 槽：宠物已入岛，驻留 3 秒（petUntil = 3000）
        machine.say(nowMs = 1_000L, durationMs = 1_000L)  // SAY 槽：1 秒后到期，petUntil 不受影响

        assertEquals(IslandMachine.Slot.SAY, machine.activeSlot(1_500L))
        assertEquals("我来啦", IslandContent.forSlot(machine.activeSlot(1_500L), "小蓝", "我来啦"))

        // SAY 到期后回落 PET：同一台状态机，只剩那句固定文案
        // ⚠️ 时刻必须早于 petUntil（3000）—— PET 槽**自己也会到期**，
        // 写成 3500 会得到 null（两个槽都没了），那验的就不是"回落"而是"全空"。
        assertEquals(IslandMachine.Slot.PET, machine.activeSlot(2_500L))
        assertEquals(
            IslandContent.PET_TEXT,
            IslandContent.forSlot(machine.activeSlot(2_500L), "小蓝", "我来啦"),
        )

        // 再往后两个槽都空 ⇒ 收起态。这一行同时说明"sayText 还留着也不会漏出来"。
        assertEquals(null, machine.activeSlot(3_500L))
        assertEquals(
            IslandContent.RETRACTED_TEXT,
            IslandContent.forSlot(machine.activeSlot(3_500L), "小蓝", "我来啦"),
        )
    }

    /**
     * PET 槽：**固定文案，与形象名无关**（用户 2026-11-20 原话
     * 「灵动岛上面的文字可以改成显示为「桌宠在岛上等着你」」）。
     *
     * ⚠️ 这条**不是**在说"形象名没用"：`skinName` 链路（`setSkinName` → `SkinStore`）仍然留着，
     * 将来若要显示形象名，先改这条单测再改 `IslandContent` —— 顺序反了就是"测试跟着代码改"。
     */
    @Test
    fun pet_slot_shows_the_fixed_sentence_for_now() {
        assertEquals(IslandContent.PET_TEXT, IslandContent.forSlot(IslandMachine.Slot.PET, "小蓝", null))
        assertEquals(IslandContent.PET_TEXT, IslandContent.forSlot(IslandMachine.Slot.PET, null, null))
        assertEquals(IslandContent.PET_TEXT, IslandContent.forSlot(IslandMachine.Slot.PET, "   ", null))
        // 名字**不再影响输出**（当前契约）：三种输入得到同一句
        assertEquals(
            IslandContent.forSlot(IslandMachine.Slot.PET, "小蓝", null),
            IslandContent.forSlot(IslandMachine.Slot.PET, "别的形象", null),
        )
        // 文案本身要是用户要的那句，别被顺手改字
        assertEquals("桌宠在岛上等着你", IslandContent.PET_TEXT)
    }

    /**
     * SAY 槽的台词是空白时退回 PET 文案。
     *
     * 理由：此时岛是**展开**的，显示一个圆点（收起态文案）会让人以为"岛卡住了"；
     * 而空白文本在 TextView 里等于什么都不显示，看起来更像坏了。
     */
    @Test
    fun say_slot_with_blank_text_falls_back_to_pet_text() {
        assertEquals(
            IslandContent.PET_TEXT,
            IslandContent.forSlot(IslandMachine.Slot.SAY, "小蓝", "   "),
        )
        assertEquals(
            IslandContent.PET_TEXT,
            IslandContent.forSlot(IslandMachine.Slot.SAY, null, null),
        )
    }

    /** CHARGE 槽：显示自己的文案，**不许**回落到 PET（否则"充电中"变成"在岛上等着你"）。 */
    @Test
    fun charge_slot_has_its_own_text() {
        val charge = IslandContent.forSlot(IslandMachine.Slot.CHARGE, "小蓝", "我来啦")
        assertEquals(IslandContent.CHARGE_TEXT, charge)
        assertNotEquals(IslandContent.PET_TEXT, charge)
    }

    /**
     * ⭐ **内容切换不动尺寸** ⇒ 不许触发缩小动画。
     *
     * SAY 到期回落 PET 时 `phase` 仍是 `DWELLING`（两者都展开），宿主算出的目标宽高不变，
     * 而 [IslandResize.shouldAnimate] 要求"目标比当前窄"才动画 ⇒ 恒为 false。
     * 真机表现就是"聊完一句岛不会缩一下"。
     *
     * 这条是**结构性的**（不是"当前恰好没触发"）：只要内容变化不改 `phase`，尺寸就不变。
     */
    @Test
    fun switching_from_say_to_pet_keeps_the_phase_so_nothing_animates() {
        val machine = IslandMachine()
        machine.expand(nowMs = 0L)
        machine.say(nowMs = 0L, durationMs = 1_000L)

        assertEquals(IslandMachine.Phase.DWELLING, machine.phase)
        // SAY 到期（tick 清槽），依然是展开态
        machine.tick(1_500L)
        assertEquals(IslandMachine.Phase.DWELLING, machine.phase)

        // 展开态宽 504px、缩回态 168px（真机 dump 读数）。同宽 ⇒ 不动画。
        val expandedWidth = 504
        assertFalse(IslandResize.shouldAnimate(expandedWidth, expandedWidth, occupied = true))
    }
}
