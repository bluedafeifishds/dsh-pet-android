package com.bigfish.dshpet.plugin

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * 插件包的**安全检查 + 解包**（纯 `java.io`/`java.util.zip`，零 Android 依赖，可在 JVM 单测里跑）。
 *
 * ## 这份代码只做两件事
 *
 * 1. **判定"这个 zip 能不能当插件包"**（[inspect]）：必须根目录有 `manifest.json`、
 *    必须至少有一个 `.dex`（`classes.dex`，或 `libs/` 下的 `classes2.dex` 之类）、条目数与体积不能超限；
 * 2. **安全解包**（[extract]）：拒绝目录穿越，写入前先查绝对路径确实在目标目录内。
 *
 * ## 为什么不用 `ZipFile.getInputStream` 一路 `copyTo`
 *
 * 项目在素材包那边踩过：`copyTo` 会一直读到流结束，**上限只能靠"事后比对长度"发现**，
 * 而这中间已经把多余字节写进目标文件了。这里一律**带长度上限的有界拷贝**（[copyBounded]），
 * 超限立刻失败并删掉半成品。
 */
object PluginArchive {

    /** 插件包根目录必须叫这个名字。 */
    const val MANIFEST = "manifest.json"

    /** 主 dex 名（多 dex 时放 `libs/classes2.dex` 之类）。 */
    const val DEX = "classes.dex"

    /**
     * 安全阈值。**按"插件不可能这么大"定，而不是按"服务器能传多大"定。**
     *
     * 参考：素材包用 400MB 上限，那是因为一包 25k 张图；插件是纯代码，
     * 一个读余额的插件 200KB 都算大。给到 8MB 已经是 40 倍余量。
     */
    data class Limits(
        val maxEntries: Int = 512,
        val maxZipBytes: Long = 8L * 1024 * 1024,
        val maxDexBytes: Long = 8L * 1024 * 1024,
        val maxOtherBytes: Long = 2L * 1024 * 1024,
    )

    /** 一个 zip 的体检结果（还没解包，也不代表 manifest 合法 —— manifest 由 [PluginManifest.parse] 判）。 */
    data class Report(
        val manifestText: String,
        val dexNames: List<String>,
        val entryCount: Int,
        val zipBytes: Long,
    )

    /**
     * 体检。失败一律带**用户能懂的原因**：
     * 插件包坏了是作者的问题，用户唯一能做的是"找作者要个新的"，所以文案要指向这个动作。
     */
    fun inspect(zip: File, limits: Limits = Limits()): PluginResult<Report> {
        if (!zip.isFile) return PluginResult.Fail(PluginError.IO, "找不到插件文件")
        if (zip.length() > limits.maxZipBytes) {
            return PluginResult.Fail(
                PluginError.TOO_BIG,
                "插件包太大（${zip.length() / 1024} KB，上限 ${limits.maxZipBytes / 1024} KB）",
            )
        }
        val zipFile = runCatching { ZipFile(zip) }.getOrNull()
            ?: return PluginResult.Fail(PluginError.BAD_JSON, "这不是一个能打开的压缩包（文件可能坏了）")
        try {
            val entries = zipFile.entries().toList()
            if (entries.size > limits.maxEntries) {
                return PluginResult.Fail(
                    PluginError.TOO_BIG,
                    "插件包里的文件太多（${entries.size} 个，上限 ${limits.maxEntries} 个）",
                )
            }
            var manifestText: String? = null
            val dexNames = mutableListOf<String>()
            for (entry in entries) {
                // 目录条目（`libs/`）**先跳过、再校验**：它的名字以 '/' 结尾，按"文件路径"规则
                // `split('/')` 末段是空串 ⇒ 会被判成非法路径。2026-12-05 用户真实导入多 dex
                // 包时被这条挡下（提示「插件包里有非法路径：libs/」）—— 任何带子目录的包都中招，
                // 而 3.3.0 那种平铺包没有目录条目，所以此前一直没暴露。
                if (entry.isDirectory) continue
                val name = entry.name.replace('\\', '/')
                if (!isSafeEntryName(name)) {
                    return PluginResult.Fail(PluginError.UNSAFE_PATH, "插件包里有非法路径：$name")
                }
                when {
                    name == MANIFEST -> {
                        if (entry.size > 64L * 1024) {
                            return PluginResult.Fail(PluginError.TOO_BIG, "插件描述文件异常大（${entry.size} 字节）")
                        }
                        manifestText = zipFile.getInputStream(entry).use {
                            it.readBytes().toString(Charsets.UTF_8)
                        }
                    }

                    name.endsWith(".dex", ignoreCase = true) -> {
                        if (entry.size > limits.maxDexBytes) {
                            return PluginResult.Fail(PluginError.TOO_BIG, "插件代码太大：$name")
                        }
                        dexNames += name
                    }

                    else -> {
                        if (entry.size > limits.maxOtherBytes) {
                            return PluginResult.Fail(PluginError.TOO_BIG, "插件包里的文件太大：$name")
                        }
                    }
                }
            }
            if (manifestText == null) {
                return PluginResult.Fail(PluginError.NO_MANIFEST, "插件包里没有 manifest.json（要在压缩包最外层）")
            }
            if (dexNames.isEmpty()) {
                return PluginResult.Fail(
                    PluginError.NO_DEX,
                    "插件包里没有代码（缺 classes.dex）：插件要用 d8 把 jar 转成 dex 再打包",
                )
            }
            return PluginResult.Ok(Report(manifestText, dexNames, entries.size, zip.length()))
        } finally {
            runCatching { zipFile.close() }
        }
    }

    /**
     * 解包到 [target]（**目标目录会先清空**：重装同一插件时不能残留上一次的 dex）。
     *
     * 只接受 [inspect] 已经放行过的包 —— 调用方必须先 inspect 再 extract，
     * 因为这里的路径检查是"最后一道"，而不是唯一一道。
     */
    fun extract(zip: File, target: File, limits: Limits = Limits()): PluginResult<Long> {
        val root = target.absoluteFile
        if (!root.exists() && !root.mkdirs()) {
            return PluginResult.Fail(PluginError.IO, "建不了插件目录：${root.path}")
        }
        root.listFiles()?.forEach { it.deleteRecursively() }

        val zipFile = runCatching { ZipFile(zip) }.getOrNull()
            ?: return PluginResult.Fail(PluginError.BAD_JSON, "这不是一个能打开的压缩包")
        var written = 0L
        try {
            for (entry in zipFile.entries()) {
                if (entry.isDirectory) continue
                val name = entry.name.replace('\\', '/')
                if (!isSafeEntryName(name)) {
                    return PluginResult.Fail(PluginError.UNSAFE_PATH, "插件包里有非法路径：$name")
                }
                val dst = File(root, name)
                // 双保险：规范化之后必须仍在 root 里（`..` 已经被 isSafeEntryName 挡一次）。
                if (!dst.canonicalPath.startsWith(root.canonicalPath + File.separator)) {
                    return PluginResult.Fail(PluginError.UNSAFE_PATH, "插件包试图写到目录外面：$name")
                }
                dst.parentFile?.mkdirs()
                val limit = if (name.endsWith(".dex", true)) limits.maxDexBytes else limits.maxOtherBytes
                zipFile.getInputStream(entry).use { input ->
                    val written2 = copyBounded(input, dst, limit)
                    if (written2 is PluginResult.Fail) {
                        dst.delete()
                        return written2
                    }
                    written += (written2 as PluginResult.Ok).value
                }
            }
            return PluginResult.Ok(written)
        } finally {
            runCatching { zipFile.close() }
        }
    }

    /**
     * 有界拷贝：**最多写 [limit] 字节**，多一个就失败。
     *
     * 与 `InputStream.copyTo` 的区别：`copyTo` 会读到流结束，超限只能事后发现，
     * 而那时多余字节已经落到盘上了（素材包那边踩过这个坑）。
     */
    private fun copyBounded(input: InputStream, dst: File, limit: Long): PluginResult<Long> {
        var total = 0L
        val buf = ByteArray(64 * 1024)
        FileOutputStream(dst).use { out ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > limit) return PluginResult.Fail(PluginError.TOO_BIG, "解包超限：${dst.name}")
                out.write(buf, 0, n)
            }
            out.flush()
        }
        return PluginResult.Ok(total)
    }

    /**
     * 条目名安全：不许绝对路径、不许 `..` 段、不许空段、不许冒号（Windows 盘符/ADS）。
     *
     * 注意 `manifest.json` 必须**正好在根**：`a/manifest.json` 不认（否则插件可以把清单藏进子目录，
     * 而解包后我们的扫描只找根那一层 —— 症状是"明明有清单却说没有"）。
     */
    fun isSafeEntryName(name: String): Boolean {
        // `libs/` 这种**目录条目**：先把结尾那一个斜杠（目录标记）剥掉再判各段。
        // 不剥的话 `split('/')` 末尾得空串 ⇒ 任何目录条目都判非法（2026-12-05 真实导入事故）。
        // 只剥一个：`libs//` 仍非法 —— 双斜杠是畸形包，不是目录标记。
        val path = if (name.endsWith("/")) name.dropLast(1) else name
        if (path.isEmpty() || path.length > 200) return false
        if (path.startsWith("/") || path.contains(":") || path.contains('\u0000')) return false
        val segments = path.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return false
        return true
    }
}
