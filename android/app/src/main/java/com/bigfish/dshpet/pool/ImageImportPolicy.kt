package com.bigfish.dshpet.pool

/**
 * 「一次图片导入结束后，配置要不要更新、旧文件要不要 prune」的**纯决策**。
 *
 * ## 为什么要单独提出来
 * 原来的 `importFolder` 不管读没读成功，最后都 `pruneEvent(keep=本轮成功项)`：
 * - SAF 读失败被当成"空目录" ⇒ 删光自己的副本（违反删除红线①：读失败必须中止）；
 * - 全部导入失败（存储满/权限坏）⇒ 同样删空（"全部失败退化成删空"，红线①）。
 *
 * 决策里刻意区分了四种结局，而不是"成功/失败"两态：
 * - [Decision.ABORT_READ_FAILED]：目录根本没读成功。**不 prune、不改配置**，明确告诉用户
 *   "原来的图片都还在"。
 * - [Decision.ABORT_ALL_FAILED]：读成功了，但一张都没导进来（IO/预算类失败）。
 *   同样**不 prune、不改配置** —— 磁盘坏的时候正是最不该再删东西的时刻。
 * - [Decision.APPLY_KEEP_FILES]：可以更新引用（可能部分成功，也可能目录真的空了），
 *   但**不删任何旧文件**；旧副本变成孤儿，交给显式的"清理无主图片"。
 * - [Decision.APPLY_AND_PRUNE]：只有在"全部成功且没有 IO/预算类跳过"时才删旧文件。
 *
 * 纯函数、无 File/Android 依赖，`ImageImportPolicyTest` 直接钉。
 */
object ImageImportPolicy {

    enum class Decision {
        APPLY_AND_PRUNE,
        APPLY_KEEP_FILES,
        ABORT_READ_FAILED,
        ABORT_ALL_FAILED,
    }

    /**
     * @param scanOk 目录是否读成功（`SafDocuments.scan` 返回非 null）
     * @param scannedCount 读到的图片数（0 = 真空目录）
     * @param importedCount 真正写进私有目录的张数
     * @param skippedOther IO/预算类失败数（不是"过大/帧多"这类策略拒收）
     * @param budgetExhausted 256 MiB 总量预算是否在中途用尽
     */
    fun decide(
        scanOk: Boolean,
        scannedCount: Int,
        importedCount: Int,
        skippedOther: Int,
        budgetExhausted: Boolean,
    ): Decision {
        if (!scanOk) return Decision.ABORT_READ_FAILED
        // 真·空目录（读成功、0 张）：可以更新引用，但旧文件不删（删了也无法恢复）。
        if (scannedCount <= 0) return Decision.APPLY_KEEP_FILES
        // 有图可导却一张都没成功 —— 不碰旧配置、不 prune。
        if (importedCount <= 0 && (skippedOther > 0 || budgetExhausted)) {
            return Decision.ABORT_ALL_FAILED
        }
        // 部分失败（IO/预算）：只更新引用，旧文件全部留着当孤儿。
        if (skippedOther > 0 || budgetExhausted) return Decision.APPLY_KEEP_FILES
        // 有图数 = 0 张导入成功，但全是"过大/帧多"这类策略拒收：同样只更新引用、不删。
        if (importedCount <= 0) return Decision.APPLY_KEEP_FILES
        return Decision.APPLY_AND_PRUNE
    }
}
