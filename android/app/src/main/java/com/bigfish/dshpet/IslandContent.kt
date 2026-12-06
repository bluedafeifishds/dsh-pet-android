package com.bigfish.dshpet

/**
 * 岛里**显示什么字**（内容层第一个纯函数，2026-11-20）。
 *
 * ## 为什么单独抽出来
 *
 * [IslandMachine] 只回答"现在该显示哪个槽"（`activeSlot`），[IslandHost.render] 只负责
 * 把字符串塞进 `TextView`。**"槽位 → 字符串"这一步以前根本不存在** —— `render()` 只看
 * `phase`，然后写死两个常量。三槽位因此是"算出来了但没人用"。
 *
 * 抽成**零 Android 依赖**的对象，是为了让优先级在 JVM 单测里能钉死：
 * 这是本项目里唯一能真正拦住"顺手改一下优先级"的地方。
 *
 * ## 优先级**不在这里定义**
 *
 * `SAY > PET > CHARGE` 的唯一真源是 [IslandMachine.activeSlot]（它的 KDoc 里写着
 * "改这里先看 `IslandMachineTest` 的 priority 那几条"）。
 * **本对象只做"给定槽位 → 字符串"的翻译，不许再写一遍 if 链** ——
 * 两处各写一个 `when` 迟早漂移，漂移那一帧就是"槽位说该显示、字符说另一个"。
 *
 * ## 内容切换不该引起尺寸动画
 *
 * SAY 到期回落 PET 时 [IslandMachine.Phase] 不变（都还是 `DWELLING`），窗口宽高不变 ⇒
 * [IslandResize.shouldAnimate] 自然返回 `false`（`targetW == p.width`）。
 * 也就是说"聊完一句岛又缩一下"这种**结构上不可能发生**，不需要额外判断。
 * 钉这一点的单测是 `IslandContentTest.switching_from_say_to_pet_keeps_the_phase_so_nothing_animates`。
 */
internal object IslandContent {

    /**
     * 收起态：只剩一个小圆点。窗口只有 56dp 宽，放不下整句。
     *
     * **它表示"收起了"，不表示"没有内容"** —— 哪怕 PET 槽还在，缩回态也只显示这个点。
     */
    const val RETRACTED_TEXT = "·"

    /**
     * PET 槽文本。**固定文案，不拼形象名。**
     *
     * 用户 2026-11-20 原话：「在桌宠进入灵动岛后，灵动岛上面的文字可以改成显示为
     * 「**桌宠在岛上等着你**」」。
     *
     * ⚠️ **`skinName` 那条链路（`setSkinName` → `SkinStore` → dump）仍然留着**，只是当前
     * 不参与这里输出。将来若要显示形象名，改这一处（或 [forSlot] 的 PET 分支）即可 ——
     * **不要把链路拆掉再重建**，那条链路上有"取不到名字时留一行带原因的日志"这类积累。
     */
    const val PET_TEXT = "桌宠在岛上等着你"

    /** CHARGE 槽的文本。**本轮没有接线**（没有电量来源，见 [IslandMachine.setCharging]）。 */
    const val CHARGE_TEXT = "⚡ 充电中"

    /**
     * 槽位 → 要显示的一行字。
     *
     * @param slot [IslandMachine.activeSlot] 的返回值；`null` = 三槽全空 ⇒ 收起态。
     * @param skinName 当前形象包的名字。**当前不参与输出**（PET 槽是固定文案 [PET_TEXT]），
     *   保留它是为了不让"形象名链路"在这批里被顺手删掉；见 [PET_TEXT] 的说明。
     * @param sayText SAY 槽要显示的那句话；空白时**退回 PET 文本**（展开态的岛不能是空的，
     *   那会让人以为"岛坏了"）。
     *
     * **注意 `slot == null` 与 `slot == SAY` 是两种不同的事**：
     * `null` 收起了（窗口只剩 56dp，显示 [RETRACTED_TEXT]）；
     * `SAY` 是展开的，要显示那句话。
     */
    fun forSlot(slot: IslandMachine.Slot?, skinName: String?, sayText: String?): String = when (slot) {
        null -> RETRACTED_TEXT
        // SAY 分支**保留（防御性）**：用户 2026-11-20 拍板「其实可以不显示台词的，岛内宠物不说话」，
        // 服务侧已不再调用 `IslandMachine.say()`，所以这一支当前进不来。
        // 保留它是因为"槽位存在 ⇒ 就该有对应文案"，否则一旦哪天又有人往里写，
        // 会掉到 `null` 分支显示成一个圆点（看起来像岛坏了，且没人想得到是映射缺了一格）。
        IslandMachine.Slot.SAY -> sayText?.trim()?.takeIf { it.isNotEmpty() } ?: PET_TEXT
        // PET 槽：**固定文案**（用户 2026-11-20 要求）。`skinName` 现在不影响输出，见类 KDoc。
        IslandMachine.Slot.PET -> PET_TEXT
        IslandMachine.Slot.CHARGE -> CHARGE_TEXT
    }
}
