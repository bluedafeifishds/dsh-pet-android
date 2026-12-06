package com.bigfish.dshpet.pool

/**
 * 5 个图片事件（需求-B「图片事件（共 5 个）」+ 附录I「图片事件表」）。
 *
 * [phraseState] 是需求的「图片事件与台词池映射表」：
 * | 图片事件 | 对应台词池 |
 * | 点击 | 点击台词池 |
 * | 拖动 | **拖动台词池**（`PhraseState.DRAG`） |
 * | 进食 | 吃食台词池 |
 * | 生气 | 生气台词池 |
 * | 移动 | 行走台词池 |
 *
 * 本轮（互动池重构）**不实现图片显示**，只建模型与互斥规则（P2.5 接线）。
 */
enum class ImageEvent(
    val key: String,
    /**
     * 它"对位"的台词池。
     *
     * ⚠️ 2026-11-21 起**不再用于自动关闭**：用户拍板「要的就是全放开」，
     * `PoolRules.MUTEX_ENABLED = false`，开图不会再关台词（详见 `PoolRules` 类注释）。
     * 现在它仍然用在两处：① 设置页告诉用户"这个状态关联了几张图"（`ImageEvent.of`）；
     * ② 恢复互斥时的对位关系。**不要因为互斥关了就把字段删掉。**
     */
    val phraseState: PhraseState,
) {
    CLICK("click", PhraseState.CLICK),

    /**
     * 拖动：有**自己的台词池** [PhraseState.DRAG]（内置 drag1 / drag2）。
     *
     * ⚠️ 旧口径是「拖动复用点击台词池」（`PhraseState.CLICK`），那条旧需求已被用户
     * 2026-11-21 推翻：他实测报「拖动时说的居然是点击的碎碎念，而不是 drag1 / drag2」。
     * 所以对位台词池改成了 DRAG 池 —— **拖动图与拖动台词才是一对**。
     *
     * 拖动图自己的文件夹与开关从来就是独立的（附录I 明确），这点没变。
     */
    DRAG("drag", PhraseState.DRAG),

    EAT("eat", PhraseState.EAT),

    ANGRY("angry", PhraseState.ANGRY),

    MOVE("move", PhraseState.WALK),
    ;

    companion object {
        /** 设置页顺序（需求表顺序）。本轮不显示，但顺序先定好。 */
        val settingsOrder: List<ImageEvent> = listOf(CLICK, DRAG, EAT, ANGRY, MOVE)

        fun fromKey(key: String): ImageEvent? = entries.firstOrNull { it.key == key }

        /** 某个台词池被哪些图片事件占用（互斥是双向的，所以两边都要能查）。 */
        fun of(state: PhraseState): List<ImageEvent> = entries.filter { it.phraseState == state }
    }
}