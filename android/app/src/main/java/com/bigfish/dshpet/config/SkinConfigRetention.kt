package com.bigfish.dshpet.config

import java.io.File

/**
 * 删掉第三方形象之后，它的配置（`files/config/<id>/`）怎么处理（dsh253）。
 *
 * ## 用户原话（2026-11-28，逐字）
 *
 * > 「我的建议是"**保留**"和"**一起删**"都可以做。
 * > "保留"可以确保玩家在**更新形象**的时候，不会丢失原来的配置。
 * > "一起删"可以保证玩家**真正想删除一个形象时**的方便快捷。」
 *
 * ⇒ 不是二选一：**同一次删除里给两个出口**，默认 [KEEP]（更安全的一侧）：
 * - 场景 A「更新形象」（先删旧、再装新）⇒ 用默认，配置接得上；
 * - 场景 B「真正不想要了」⇒ 用户在确认框里勾"同时清理"，走 [DELETE]。
 *
 * ## 调用点只有一个
 *
 * `ui/skins/ImportedSkinsScreen.kt` 的删除确认框里。**顺序必须是**：
 * 删素材（`SkinStore.removeWithFiles`）→ 本函数 → `RESCAN_ASSETS`。
 * 反过来（先删配置再删素材）中途失败会留下"有配置没形象"的半个状态。
 *
 * ## 孤儿配置
 *
 * 选了 [KEEP] 又确实不想要了的形象，配置会慢慢攒下来。它的出口是
 * **`C5 应用重置`（已规划的三档）或形象管理页底部的「清理无用配置」** —— 本批不做，
 * 但这条必须留在这里，别让它变成没人知道的垃圾。
 */
object SkinConfigRetention {

    enum class Retention {
        /** 只删素材，配置留着（更新形象时接得上）。 */
        KEEP,

        /** 素材和配置一起删（用户明确不要了）。 */
        DELETE,
    }

    /**
     * @return true = 配置目录真的被删掉了（用于日志/测试；UI 不需要分支）
     */
    fun afterSkinRemoved(filesDir: File, skinId: String?, retention: Retention): Boolean {
        // 内置形象没有"删除"这回事；传 null 一律不动（防御，不给"清空内置配置"留入口）。
        if (skinId.isNullOrBlank()) return false
        if (retention == Retention.KEEP) return false
        val dir = ConfigPaths.dirFor(filesDir, skinId)
        if (!dir.exists()) return false
        return runCatching { dir.deleteRecursively() }.getOrDefault(false)
    }
}
