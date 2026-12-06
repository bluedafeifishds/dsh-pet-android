package com.bigfish.dshpet.pool

/**
 * 互动池的 11 个台词状态（需求-B「台词状态」+ 附录I「台词状态表」）。
 *
 * [key] 是 JSON 里的字段名，**一旦发布不得改名**（用户改过的台词存在这些 key 下面）。
 *
 * [visibleInSettings] / [wired] 分别回答两个不同的问题：
 * - visible：设置页要不要显示（需求：过滤「锁屏」与「解锁」，含「分身互动」）
 * - wired：这一轮有没有真实触发源（false = 配了暂时不会响）
 *
 * 用户 2026-10-25 拍板：`app` 不显示（属阶段 3/7）；`weather` 显示但触发源在 P2.8。
 */
enum class PhraseState(
    val key: String,
    /** 设置页是否列出。11 个里显示 9 个。 */
    val visibleInSettings: Boolean,
    /** 是否有真实触发源。false 时 UI 不保证能响，但配置照样存（P2.8 直接生效）。 */
    val wired: Boolean,
) {
    /** 回待机那一刻说一句（不是每帧说）。 */
    IDLE("idle", visibleInSettings = true, wired = true),

    /** 自由游走 / 命令式移动中。对应图片事件「移动」。 */
    WALK("walk", visibleInSettings = true, wired = true),

    /** 进食中。对应图片事件「进食」。 */
    EAT("eat", visibleInSettings = true, wired = true),

    /** 生气叠加态。对应图片事件「生气」。 */
    ANGRY("angry", visibleInSettings = true, wired = true),

    /** 碎碎念：定时自动触发（原来那个 20–60 秒）或菜单手动触发。 */
    RAMBLE("ramble", visibleInSettings = true, wired = true),

    /** 菜单打开。 */
    MENU("menu", visibleInSettings = true, wired = true),

    /** 天气状态变化。只触发台词与表情，**不触发图片**。dsh240 起有真实触发源（天气页拿到结果时）。 */
    WEATHER("weather", visibleInSettings = true, wired = true),

    /** 应用感知：前台包名命中。触发源在阶段 3/7，**用户拍板本轮不显示**。 */
    APP("app", visibleInSettings = false, wired = false),

    /** 解锁播放。只在「解锁播放设置页」（P2.6）配置，这里过滤掉。 */
    UNLOCK("unlock", visibleInSettings = false, wired = false),

    /** 分身（小鲸鱼）被点击。独立文案池，不复用点击台词。 */
    COMPANION("companion", visibleInSettings = true, wired = true),

    /**
     * 主形象单击。需求：「点击台词池（主形象单击台词池，独立存在，互动池设置页显示）」。
     * 注意它**不是** IDLE 的子集，也不是碎碎念。
     */
    CLICK("click", visibleInSettings = true, wired = true),

    /**
     * 拖动中。**独立台词池**（内置 drag1 / drag2）。
     *
     * ⚠️ 以前拖动复用 [CLICK] 池（`SpeechModule.observeMode` 里 `DRAG, CLICK -> CLICK`），
     * 那条旧需求已被用户 2026-11-21 推翻 —— 他实测报「拖动时说的居然是点击的碎碎念」。
     * 现在拖动有自己的池，`key = "drag"`，`PhraseBook.STATE_GROUP` 映射到上游 `drag` 组。
     *
     * 新池默认 `enabled = true`（[PhraseConfig] 的默认值），装上就能听到 drag1 / drag2；
     * 老存档里没有 `"drag"` 这个键，读到的是默认配置，不需要迁移。
     */
    DRAG("drag", visibleInSettings = true, wired = true),
    ;

    companion object {
        /** 设置页按这个顺序渲染（需求表里的顺序）。 */
        val settingsOrder: List<PhraseState> =
            listOf(IDLE, WALK, EAT, ANGRY, RAMBLE, MENU, WEATHER, COMPANION, DRAG, CLICK)

        /** 旧数据里可能出现的废弃状态：读到了就丢掉，不报错。 */
        const val DEPRECATED_LOCK = "lock"

        fun fromKey(key: String): PhraseState? = entries.firstOrNull { it.key == key }
    }
}