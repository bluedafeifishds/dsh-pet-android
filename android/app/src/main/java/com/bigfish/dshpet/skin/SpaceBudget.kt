package com.bigfish.dshpet.skin

import java.util.Locale
import kotlin.math.ceil

/**
 * 解压前的空间预检（《00_Project_Charter.md》第一部分第 1 条）。
 *
 * 宪法原文：「空间预检：解压前必须检查手机空间，若 `可用空间 < 包体解压大小×1.5`，
 * 直接拒绝。」
 *
 * ## 为什么是 1.5 倍
 * 解压期间的峰值占用不是「最终大小」：staging 目录要写完整份新包，旧版本此时还
 * 原地保留（[SkinInstaller] 的原子替换要求 ②③ 之间新旧共存），系统自己还要记账。
 * 1.5 倍是用户定的安全线，不是随便取的余量。
 *
 * ## 为什么要「解压前」
 * 半途写满磁盘的后果比拒绝难看：staging 里留下半份文件、安装流程抛 IO、
 * 用户看到的是「安装失败」而不是「空间不够」——下次还会重试，再把磁盘擦一遍。
 *
 * 这个类**纯函数、零 Android 依赖**：可用空间由调用方采样（真机走 [DiskSpace]，
 * 单测直接喂数值），所以边界条件可以完整覆盖。
 */
object SpaceBudget {

    /** 宪法钉死的余量倍数。 */
    const val UNPACK_RATIO: Double = 1.5

    /** 预检结论。`Unknown` 不拦（测不出来时不能把用户锁死），但调用方应当记账。 */
    sealed interface Verdict {
        /** 空间够。 */
        data object Ok : Verdict

        /** 量不出来（例如 StatFs 失败、包的展开大小未知）——放行，不拦。 */
        data object Unknown : Verdict

        /** 空间不够，必须拒绝。 */
        data class NotEnough(val requiredBytes: Long, val availableBytes: Long) : Verdict
    }

    /**
     * 解压这个包需要预留多少字节 = `解压大小 × 1.5`（向上取整）。
     *
     * 非法输入一律收敛到 0（= 未知），绝不让负数/NaN 变成"永远够"或"永远不够"。
     */
    fun requiredBytes(uncompressedBytes: Long, ratio: Double = UNPACK_RATIO): Long {
        if (uncompressedBytes <= 0L) return 0L
        val effective = ratio.takeIf { it.isFinite() && it >= 1.0 } ?: UNPACK_RATIO
        return ceil(uncompressedBytes * effective).toLong()
    }

    /**
     * 判定。
     *
     * @param uncompressedBytes 包解压后的总字节数（[SkinZip.Report.expandedBytes]）
     * @param availableBytes 目标分区当前可用字节数（`<= 0` 视为量不出来）
     */
    fun check(
        uncompressedBytes: Long,
        availableBytes: Long,
        ratio: Double = UNPACK_RATIO,
    ): Verdict {
        // 两个"未知"都不拦：宁可让 IO 层自己失败，也不要在量不出来时凭空拦用户。
        if (uncompressedBytes <= 0L) return Verdict.Unknown
        if (availableBytes <= 0L) return Verdict.Unknown
        val required = requiredBytes(uncompressedBytes, ratio)
        // 宪法口径是严格的 `<`：「可用 < 需求」才拒绝，恰好等于需求放行。
        return if (availableBytes < required) {
            Verdict.NotEnough(required, availableBytes)
        } else {
            Verdict.Ok
        }
    }

    /** 人话（提示里直接给用户看）：`12.3 MB`。 */
    fun megabytes(bytes: Long): String =
        String.format(Locale.US, "%.1f MB", bytes.coerceAtLeast(0L) / 1024.0 / 1024.0)
}