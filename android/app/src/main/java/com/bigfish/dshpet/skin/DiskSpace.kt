package com.bigfish.dshpet.skin

import android.os.StatFs
import java.io.File

/**
 * 真机上的可用空间采样（宪法第一部分第 1 条的 IO 半边）。
 *
 * 只有**一个**职责：把 [StatFs] 包成「失败返回 0」。0 在 [SpaceBudget.check] 里
 * 表示「量不出来」，于是预检放行 —— 这是刻意的 fail-open：某种 ROM 上 StatFs 抛异常
 * 时，宁可让后续 IO 自己报错，也不能凭空拒绝用户装包。
 *
 * 单测不碰这个对象（它需要 Android 运行时），边界条件全在 [SpaceBudget] 里覆盖。
 */
object DiskSpace {

    /** 目标目录所在分区的可用字节数；量不出来返回 0。 */
    fun availableBytes(dir: File): Long = runCatching {
        StatFs(dir.absolutePath).availableBytes
        // ⚠️ 0L = Unknown（`SpaceBudget.check` 的哨兵），**不是「没空间」**。
        // 这是刻意的 fail-open：某些 ROM 上 StatFs 会抛异常，宁可让后续 IO 自己报错，
        // 也不能凭空拒绝用户装包。盘点脚本/静态扫描常把它误报成缺陷 —— **别改成兜底失败**。
    }.getOrDefault(0L)
}