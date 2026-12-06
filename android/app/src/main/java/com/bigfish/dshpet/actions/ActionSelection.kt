package com.bigfish.dshpet.actions

/**
 * 动作勾选的**纯逻辑**（dsh251）——UI 只负责把结果画出来。
 *
 * ## 为什么单独抽出来
 *
 * 用户 2026-11-28 要「分类级一键全选」，而全选和多选上限会打架。三条必须可测的语义：
 * 1. **撞上限不许静默丢**（旧实现 `take(MAX_CLIPS)` 直接把第 25 个吃掉，用户毫无感知）；
 * 2. **全选超限必须整体拒绝**，不许"选到上限为止"——勾上一半最坏，用户会以为全选了；
 * 3. **拒绝时列表一个字都不许变**。
 *
 * 这三条肉眼验不出来，只能在 JVM 单测里钉（`ActionSelectionTest`）。
 *
 * ## 数字的归属
 *
 * [Outcome.Rejected] 带 `free`（还剩几个位置）与 `missing`（这次想加几个），
 * 让 UI 能说「这个分类还有 5 个没选，但只剩 4 个位置」，而不是笼统的"失败了"。
 * 上限平时**不展示**（用户不需要知道一个他碰不到的数），只在被拒绝时说出来。
 */
object ActionSelection {

    /** 一次勾选/全选的结果。 */
    sealed interface Outcome {
        /** 成功：`ids` 是**新的完整列表**（顺序 = 原顺序 + 新加的，去重）。 */
        data class Applied(val ids: List<String>) : Outcome

        /** 拒绝：列表保持原样。 */
        data class Rejected(val reason: Reason, val free: Int, val missing: Int) : Outcome
    }

    enum class Reason {
        /** 已经到上限了，再加一个都放不下。 */
        AT_CAP,

        /** 全选这个分类会超上限（整体拒绝，不部分选取）。 */
        GROUP_EXCEEDS_CAP,
    }

    /** 勾/取消一个动作。已选 ⇒ 移除；未选且已满 ⇒ 拒绝（不替换、不丢弃）。 */
    fun toggle(selected: List<String>, id: String, cap: Int = ActionConfig.MAX_CLIPS): Outcome {
        val current = selected.distinct()
        if (id in current) return Outcome.Applied(current - id)
        val free = (cap - current.size).coerceAtLeast(0)
        if (free == 0) return Outcome.Rejected(Reason.AT_CAP, free = 0, missing = 1)
        return Outcome.Applied(current + id)
    }

    /**
     * 一键全选某个分类：只补**该分类里还没选**的，不碰别的分类。
     *
     * 已经全选 ⇒ 原样返回 `Applied`（调用方据此把按钮切成「全不选」后走 [clearGroup]）。
     * 放不下 ⇒ 整体拒绝，`missing` = 这个分类还缺几个，`free` = 还剩几个位置。
     */
    fun selectGroup(selected: List<String>, groupIds: List<String>, cap: Int = ActionConfig.MAX_CLIPS): Outcome {
        val current = selected.distinct()
        val missing = groupIds.distinct().filterNot { it in current }
        if (missing.isEmpty()) return Outcome.Applied(current)
        val free = (cap - current.size).coerceAtLeast(0)
        if (missing.size > free) {
            return Outcome.Rejected(Reason.GROUP_EXCEEDS_CAP, free = free, missing = missing.size)
        }
        return Outcome.Applied(current + missing)
    }

    /** 一键全不选：只移除该分类的 id，别的分类原样保留。 */
    fun clearGroup(selected: List<String>, groupIds: List<String>): List<String> {
        val drop = groupIds.toSet()
        return selected.filterNot { it in drop }
    }

    /**
     * 该分类是否已经全部选中（UI 用它决定按钮显示「全选」还是「全不选」）。
     *
     * **空分组返回 `false`**（不是 true）：true 会让按钮显示「全不选」，点了却什么都不发生；
     * 返回 false 至少语义是"还没全选"，而真正的防呆在 UI —— 空分类**不渲染按钮**
     * （`ActionSection` 的 `if (items.isNotEmpty())`）。理论上 `ActionMenu.groupClips`
     * 不会产出空组，但这条不许靠"不会发生"活着。
     */
    fun isGroupAllSelected(selected: List<String>, groupIds: List<String>): Boolean =
        groupIds.isNotEmpty() && groupIds.all { it in selected }
}
