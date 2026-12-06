package com.bigfish.dshpet

/**
 * The module ids. `PetOptions` gates every optional capability through these,
 * and each module declares its own id from the same table, so an enable bit can
 * never drift away from the module it belongs to.
 */
object ModuleIds {
    const val WANDER = "wander"
    const val SPEECH = "speech"
    const val CLICK_SOUND = "clickSound"
    const val COMPANION = "companion"
    const val COLLISION = "collision"

    /** 喂食（需求 5）：白饭掉落、拖动、宠物走过去吃掉再生气。 */
    const val FEEDING = "feeding"

    /**
     * 长时间闲置（改进-02）：180 秒没有任何互动就自己生一会儿气（4 秒）。
     * 注意它不是「点击生气」——点击一律是减压互动，永不生气（用户 2026-10-24 拍板）。
     */
    const val IDLE = "idleAnger"

    val ALL = listOf(WANDER, SPEECH, CLICK_SOUND, COMPANION, COLLISION, FEEDING, IDLE)
}
