package com.bigfish.dshpet.tts

/**
 * 语音功能包导入的**纯逻辑守卫**（无 Android 依赖，可 JVM 单测）。
 *
 * 用户 2026-11-15（dsh137）对 SAF 导入提出的四条硬要求，全部落在这里：
 * ①单条目上限（防"一个条目就把内存/磁盘吃光"）；
 * ②解压前空间预检（944.4MB 的包解出来约 1.4GB，必须提前判，绝不能解到一半失败）；
 * ③流式解压（[safeEntry] 只做名字校验，数据一路 write 到文件，绝不 readBytes 进内存）；
 * ④失败回滚（由 [TtsModelStore] 删 staging 保障，这里只提供判据）。
 */
object TtsImportGuard {

    /** 单个 zip 条目解压后的上限：600MB（大肥鱼单体 262MB，bert 300MB，都在这条线内）。 */
    const val PER_ENTRY_LIMIT: Long = 600L * 1024 * 1024

    /** 不管包多大，可用空间低于这条线就直接拒绝：1.6GB。 */
    const val MIN_FREE_BYTES: Long = 1600L * 1024 * 1024

    /** 拿不到包大小（converter 不给 SIZE）时，按这个保守值估：实测包 944MB / 解压 1444MB。 */
    const val FALLBACK_PACKAGE_BYTES: Long = 1000L * 1024 * 1024

    /** 解压膨胀系数：实测 raw 1443.9 / zip 944.4 ≈ 1.53，取 1.6 留余量。 */
    const val INFLATE_FACTOR_NUM: Long = 16
    const val INFLATE_FACTOR_DEN: Long = 10

    /**
     * 解压前需要的可用字节。
     *
     * 取「下限 1.6GB」与「包大小 × 1.6」两者的较大值——用户要的是"至少 1.5~2GB"，
     * 而小包不该被 1.6GB 一刀切拒绝（比如只补一个 5MB 的 addon）。
     */
    fun requiredFreeBytes(packageBytes: Long?): Long {
        val declared = packageBytes?.takeIf { it > 0 } ?: FALLBACK_PACKAGE_BYTES
        val inflated = declared / INFLATE_FACTOR_DEN * INFLATE_FACTOR_NUM
        return maxOf(inflated, MIN_FREE_BYTES)
    }

    /** 空间够不够（严格：可用 == 需求 放行，少于才拒）。 */
    fun hasEnoughSpace(availableBytes: Long, requiredBytes: Long): Boolean =
        availableBytes >= requiredBytes

    /**
     * zip-slip 与绝对路径防护。注意 `..` 一律拒，连 `a/../b` 这种也拒（宁可误杀）。
     */
    fun safeEntry(name: String): Boolean {
        if (name.isEmpty()) return false
        if (name.startsWith("/") || name.startsWith("\\")) return false
        if (name.contains("..")) return false
        if (name.contains(':')) return false // Windows 盘符/ADS，虽然端上是 Linux，防御性拒绝
        return true
    }

    /** 只搬这些扩展名，其余（README、__MACOSX 等）不进模型目录。 */
    fun isModelFile(name: String): Boolean {
        if (name.contains('/') || name.contains('\\')) return false
        if (name.startsWith("._")) return false
        return name.endsWith(".onnx") || name.endsWith(".bin") || name.endsWith(".json") ||
            name.endsWith(".txt") || name.endsWith(".wav")
    }

    /**
     * 进度 0f..1f。`totalBytes` 拿不到时按 [FALLBACK_PACKAGE_BYTES] 估算，
     * 并夹在 0..0.99（1f 只由"解压完全成功"那一刻给）。
     */
    fun progress(bytesRead: Long, totalBytes: Long?): Float {
        val total = totalBytes?.takeIf { it > 0 } ?: FALLBACK_PACKAGE_BYTES
        if (total <= 0) return 0f
        return (bytesRead.toFloat() / total.toFloat()).coerceIn(0f, 0.99f)
    }
}