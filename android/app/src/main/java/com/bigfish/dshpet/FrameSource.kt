package com.bigfish.dshpet

import android.content.res.AssetManager
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * 帧数据的来源（P3.2 第 4 步 / 热切换的地基）。
 *
 * 之前 [FrameLoader] 直接吃 `AssetManager`，等于"形象只能来自 APK 内置的 assets"。
 * 热切换要读 `files/characters/<id>/frames/...`，所以把"怎么打开一个相对路径"抽出来：
 * 解码器只认 [FrameSource]，内置形象与每个已装形象各给一个实现。
 *
 * 路径一律是**相对路径**（`pet/clips/...` 或 `frames/idle/0001.webp`），
 * 由 [ClipSpec.framePath] 产出，这样缓存键和日志在两种来源下长得一样。
 */
interface FrameSource {

    /** 只用于 dump/日志：`assets` 或形象的目录名。 */
    val label: String

    /** 打开相对路径；不存在返回 null（**不抛**，帧解码路径上不能因为缺一帧就炸服务）。 */
    fun open(path: String): InputStream?
}

/** APK 内置素材（`assets/pet/...`）。 */
class AssetFrameSource(private val assets: AssetManager) : FrameSource {

    override val label: String get() = "assets"

    override fun open(path: String): InputStream? =
        runCatching { assets.open(path) }.getOrNull()
}

/**
 * 已装形象目录（`files/characters/<id>/`）。
 *
 * 这里有**一条安全线**：包里的相对路径来自 manifest/目录枚举，不能全信。
 * 解析后的绝对路径必须仍在 root 之内，否则 `../../shared_prefs/` 这种就能被读出去。
 */
/**
 * 「内置素材 + 已装动作包」双来源（dsh231 合并特性的地基）。
 *
 * 为什么需要它：内置形象的 `ClipSpec.files` 是**空**的，帧走 `pet/clips/<id>/f_0001.webp`
 * （APK assets）；素材包的 `ClipSpec.files` 非空，帧走 `frames/<action>/0001.webp`
 * （`files/characters/<id>/` 目录）。**一个 catalog 原本只能配一个来源**，
 * 而合并后的 catalog 里两种路径同时存在。
 *
 * 分流规则（唯一一条，别再加规则）：**`pet/` 开头 → assets，其余 → 目录**。
 * `ClipSpec.framePath()` 产出的路径只有这两种形态，所以按前缀分流是完备的；
 * 两边都返回 null 时不抛 —— 帧解码路径上缺一帧不许炸服务（与 [FrameSource.open] 约定一致）。
 */
class CompositeFrameSource(
    private val assets: AssetManager,
    private val dirRoot: File,
) : FrameSource {

    private val assetSource = AssetFrameSource(assets)
    private val dirSource = DirFrameSource(dirRoot)

    override val label: String get() = "assets+${dirRoot.name}"

    override fun open(path: String): InputStream? =
        if (path.startsWith("pet/")) assetSource.open(path) else dirSource.open(path)
}

class DirFrameSource(private val root: File) : FrameSource {

    override val label: String get() = root.name

    override fun open(path: String): InputStream? {
        val base = root.absoluteFile
        val file = File(base, path).absoluteFile
        val prefix = base.path + File.separator
        if (!file.path.startsWith(prefix)) return null
        if (!file.isFile) return null
        return runCatching { FileInputStream(file) }.getOrNull()
    }
}
