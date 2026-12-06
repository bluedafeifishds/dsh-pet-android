package com.bigfish.dshpet.ui

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * SAF 选中的 zip → cacheDir 的**共享搬运层**（dsh245 从 `AvatarPage.kt` 原样搬出）。
 *
 * 为什么单独一个文件：现在有两个地方要复制用户选的文件 ——「导入形象包」页（`ui/skins/SkinImportScreen.kt`）
 * 与音色包导入（`voices/`）。同一段带上限的流拷贝 + 三种结局，写两遍必然漂移；
 * 搬到 `ui/` 包里（**保持包名不变**），`SkinCacheLimitTest` 也就不用跟着改 import。
 *
 * 语义与抽出来的理由见 [copyLimited] 的 KDoc（纯函数、可脱离 Android 单测上限判定）。
 */
internal sealed interface SkinCacheResult {
    data class Ok(val file: File) : SkinCacheResult

    /** 超过 [SKIN_CACHE_LIMIT_BYTES]：与「读不出来」是两回事，要给不同文案。 */
    data object TooLarge : SkinCacheResult

    /** 系统没给流 / 读的过程中抛异常。 */
    data object Unreadable : SkinCacheResult
}

/**
 * 复制到 cacheDir 的上限（dsh167 / UB-35）。
 *
 * 官方 4.4 分卷素材包单卷 246–255MB，旧的 240MB 会让**每一卷**都在这一步被静默拒掉，
 * 用户看到的就是「读不出来」。现在放到 1GB：真正的包体红线由校验层（`skin.SkinZip`）
 * 用准确错误码给出，这一层只防"把手机撑爆"。
 */
internal const val SKIN_CACHE_LIMIT_BYTES: Long = 1024L * 1024 * 1024

/** [copyLimited] 的结局。抽成独立类型是为了能**不依赖 Android** 单测上限判定。 */
internal sealed interface CopyOutcome {
    data class Copied(val bytes: Long) : CopyOutcome

    /** 写出去之前就发现会超限；[dst] 此刻已被截断，调用方负责删文件。 */
    data class Exceeded(val limit: Long) : CopyOutcome
}

/**
 * 带上限的流拷贝（dsh168 / UB-35 边界证明）。
 *
 * 从 [copyToCache] 里抽出来的**纯函数**：只吃 `InputStream` / `OutputStream`，
 * 因此在 JVM 单测里可以用一个 255MB 的**稀疏文件**直接验证「255MB 的包不会被判超限」，
 * 不需要 Android `Context`/`Uri`，也不用真占 255MB 磁盘。
 *
 * 语义：**超过** [limit] 才算超限（等于不超），且超限时**不写出**那一块，避免多占空间。
 */
internal fun copyLimited(
    source: java.io.InputStream,
    sink: java.io.OutputStream,
    limit: Long,
    bufferBytes: Int = 64 * 1024,
): CopyOutcome {
    var copied = 0L
    val buffer = ByteArray(bufferBytes)
    while (true) {
        val read = source.read(buffer)
        if (read < 0) break
        if (copied + read > limit) return CopyOutcome.Exceeded(limit)
        sink.write(buffer, 0, read)
        copied += read
    }
    return CopyOutcome.Copied(copied)
}

internal fun copyToCache(context: Context, uri: Uri): SkinCacheResult = runCatching {
    val dir = File(context.cacheDir, "skin-import").apply { mkdirs() }
    val dst = File(dir, "picked-${System.currentTimeMillis()}.zip")
    val input = context.contentResolver.openInputStream(uri) ?: return SkinCacheResult.Unreadable
    val outcome = input.use { source ->
        dst.outputStream().use { output -> copyLimited(source, output, SKIN_CACHE_LIMIT_BYTES) }
    }
    when (outcome) {
        is CopyOutcome.Exceeded -> {
            dst.delete()
            SkinCacheResult.TooLarge
        }
        is CopyOutcome.Copied -> SkinCacheResult.Ok(dst)
    }
}.getOrElse { SkinCacheResult.Unreadable }
