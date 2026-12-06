package com.bigfish.dshpet.ui.actionpacks

import android.content.Context
import com.bigfish.dshpet.R

/**
 * 官方素材包下载的**阶段**（dsh247 / ⑦ 分步提示）。
 *
 * 用户 2026-11-21 的原话口径：「**verify-dir → download → verify → unzip 各自提示**」——
 * 以前只有一句笼统的"下载中"，用户看不出卡在哪一步。
 *
 * ## 为什么必须是枚举
 *
 * 1. **阶段顺序只有这一处**：界面拿到的永远是枚举值，不在 UI 里散着拼字符串；
 * 2. 失败时要回答"**哪一步**失败了 + 人能怎么办"，有了枚举才能按阶段给不同的话；
 * 3. 与 145 的"完成态判定"共用同一份事实（卷是否已装），**没有第二套进度真相**。
 *
 * ## 文案红线（dsh150）
 * 用户话里不许出现 `zip` / `sha256` / `校验` / `manifest` / `解压`。
 * 这里统一说「核对下载的文件」「装进手机」。
 */
internal enum class PackStage {
    /** 点开始后的第一件事：看手机还有多少空间。 */
    CHECKING_SPACE,

    /** 空间够之后：看已有目录里哪些部分已经下过/装过（只读）。 */
    CHECKING_FILES,

    /** 正在下（`Downloader` 的进度回调驱动）。 */
    DOWNLOADING,

    /** 下完了，正在核对文件（进度到 100% 到 `download()` 返回之间就是这段：真机按百 MB 级是秒级）。 */
    VERIFYING,

    /** 核对通过，正在装进手机（`SkinInstaller` 在跑）。 */
    INSTALLING,

    /** 这一轮全部装好。 */
    DONE,
    ;

    /**
     * 这一步当前该显示的一句话；`null` = 没有 (不会发生，所有阶段都有)。
     *
     * @param index 第几卷（1 起）
     * @param total 本次一共几卷（「只补缺的」时是缺的卷数，不是 7）
     * @param percent 当前这一卷的百分比（只有下载阶段用）
     * @param speed 已经算出来的速度文本（没有就传空串，不许编造）
     */
    fun label(
        context: Context,
        index: Int,
        total: Int,
        percent: Int,
        speed: String,
    ): String = when (this) {
        CHECKING_SPACE -> context.getString(R.string.skin_pack_stage_checking_space)
        CHECKING_FILES -> context.getString(R.string.skin_pack_stage_checking_files)
        DOWNLOADING -> if (speed.isEmpty()) {
            context.getString(R.string.skin_pack_stage_downloading, index, total, percent)
        } else {
            context.getString(R.string.skin_pack_stage_downloading_speed, index, total, percent, speed)
        }
        VERIFYING -> context.getString(R.string.skin_pack_stage_verifying, index, total)
        INSTALLING -> context.getString(R.string.skin_pack_stage_installing, index, total)
        DONE -> context.getString(R.string.skin_pack_stage_done)
    }

    /**
     * 在这一步失败了：告诉用户**断在哪**、**下一步怎么办**。
     *
     * 只说"失败了"等于没说 —— 用户无从判断是网络、空间还是文件坏了。
     */
    fun failureHint(context: Context): String = when (this) {
        CHECKING_SPACE -> context.getString(R.string.skin_pack_fail_space)
        CHECKING_FILES -> context.getString(R.string.skin_pack_fail_files)
        DOWNLOADING -> context.getString(R.string.skin_pack_fail_download)
        VERIFYING -> context.getString(R.string.skin_pack_fail_verify)
        INSTALLING -> context.getString(R.string.skin_pack_fail_install)
        DONE -> context.getString(R.string.skin_pack_state_done)
    }
}
