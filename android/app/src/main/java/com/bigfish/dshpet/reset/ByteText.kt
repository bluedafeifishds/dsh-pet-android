package com.bigfish.dshpet.reset

import java.util.Locale

/**
 * 体积文案（只给界面用）。
 *
 * 为什么单独一个对象：`reset` 包里其余东西都碰磁盘，只有它是纯字符串，
 * 这样 `ByteTextTest` 能在 JVM 上把所有边界钉死，不用起 Android。
 *
 * 口径：`< 1 KB` 显示字节；`< 1 MB` 显示整数 KB；其余 MB / GB 一位小数。
 * 数字一律 `Locale.US`（小数点固定 `.`），与项目其它数值文案一致，不做本地化。
 */
object ByteText {

    fun format(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        if (bytes < 1024L) return "$bytes B"
        if (bytes < 1024L * 1024L) return "${bytes / 1024L} KB"
        val mb = bytes / (1024.0 * 1024.0)
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.1f GB", mb / 1024.0)
    }
}
