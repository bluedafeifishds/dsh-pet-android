package com.bigfish.dshpet.pool

import com.bigfish.dshpet.config.ConfigPaths
import java.io.File

/**
 * 导入/清空时**修剪私有副本**之前，算出"必须保留"的 rel 集合。
 *
 * ## 为什么不能只 keep 当前形象的新列表
 * `files/images/<事件>/` 是**所有形象共用**的目录（`ImageStore.dirOf` 只按事件分，
 * 见 `ImageStore.kt:76`），而 `local` 列表按形象分（`PoolRepository.imagesForSkin`）。
 * 导入/重新统计时若只 keep 当前这一轮的新文件，其它形象在 `InteractionImages.json` 里
 * 仍在引用的副本会被 [ImageStore.pruneEvent] 删掉，对方立刻变裂图
 * （`ImageCopy.kt` 的 KDoc 也警告过同一件事：「绝不用 pruneEvent(..., emptySet())」）。
 *
 * ## 解析与"拒绝"口径不写第二份
 * 全部交给 [ImageOrphans.readRefs] / [ImageOrphans.IMAGE_CONFIG]：
 * - 任一**参与的**配置存在但读不出来 ⇒ 返回 `null`；调用方必须**跳过整次 prune**，
 *   不许删一部分；
 * - 这样"孤儿清理"和"导入/清空修剪"对同一个坏文件给出同一个结论。
 *
 * @param excludeSkinId 正在被新列表替换的那一份配置所属形象（`null` = 内置）。
 *   它的旧引用**不参与** keep：新列表马上覆盖它，旧文件应当被清掉（或至少不阻止清理）。
 */
object ImagePrune {

    /** 全局图片库在私有目录里的子目录名（`ImageStore.dirOf(filesDir, global)`）。 */
    const val GLOBAL_KEY = "global"

    /**
     * 这一轮 prune 必须保留的 rel 并集。
     *
     * @return `null` = 某份参与计算的配置读不出来 ⇒ **拒绝 prune**。
     */
    fun keepFor(filesDir: File, eventKey: String, excludeSkinId: String?): Set<String>? {
        val keep = HashSet<String>()

        fun absorb(file: File): Boolean {
            val refs = ImageOrphans.readRefs(file) ?: return false
            keep += if (eventKey == GLOBAL_KEY) refs.global else refs.byEvent[eventKey].orEmpty()
            return true
        }

        val configRoot = File(filesDir, ConfigPaths.ROOT)
        val dirs = configRoot.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: emptyList()
        for (dir in dirs) {
            val skinId = if (dir.name == ConfigPaths.BUILTIN_DIR) null else dir.name
            if (skinId == excludeSkinId) continue
            val file = File(dir, ImageOrphans.IMAGE_CONFIG)
            if (!file.exists()) continue
            if (!absorb(file)) return null
        }

        val legacy = File(File(filesDir, "interaction"), ImageOrphans.IMAGE_CONFIG)
        if (legacy.exists() && !absorb(legacy)) return null

        return keep
    }
}
