package com.bigfish.dshpet.ui.actionpacks

import com.bigfish.dshpet.MergedBuiltinCatalog
import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.stringField
import java.io.File
import java.util.zip.ZipFile

/**
 * 「动作包补充」页**唯一的逻辑层**（dsh246）：完成态标记、下载地址推导、包身份识别。
 *
 * ## 为什么动作包要"记在包目录里"
 *
 * 用户要求「下载完核验后显示下载已完成，以后进入这个页面就看到『下载已完成』」——
 * 这必须是**磁盘事实**，不是内存态。磁盘上已经有的事实是 `files/characters/shenshen/`
 * 在不在；缺的是"**7 卷是否都装过**"（装到第 3 卷停下时目录也在）。
 *
 * ⇒ 每装成功一卷，往**包目录里面**写一行卷名（[VOLUME_MARKER]）。选这个位置是关键：
 * 用户卸载时走 `SkinStore.removeWithFiles(shenshen)`，它 `deleteRecursively()` 整个目录
 * ⇒ 标记跟着消失，① 自动回到"未下载"，不需要任何清理代码（也就不可能漏清）。
 * 反过来如果把标记放在 `files/actionpacks/` 这种独立位置，卸载路径只要漏一行，
 * 用户就会看到"明明卸载了却显示下载已完成"。
 *
 * ## 为什么包身份识别只看 `id`
 *
 * 动作素材包没有独立格式：它就是形象包（`manifest.json` + 可选 `part.json` 的 7 卷）。
 * 而**动作表只从 `id = shenshen` 的目录合并**（`MergedBuiltinCatalog`）。
 * 所以本页只接受 `id = shenshen` 的包；别的 id 装进去只会变成"第三方形象"、
 * 它带的动作永远不进动作表 ⇒ 提前拒掉并说「文件格式不支持」，比装完了没效果强。
 *
 * ⚠️ 本批**不支持**任意第三方动作包（需要多目录 merge + 冲突规则 + 卸载摘表，
 * 那是另一件事）。这里不写"将来支持"，也不留空壳分支。
 */
internal object ActionPackStore {

    /** ① 看到了什么（[probe] 的结果）。`Partial` 里带着"还缺哪几卷"，正好给"只补缺的"用。 */
    sealed interface PackPresence {
        /** 包目录都不在。 */
        data object Absent : PackPresence

        /** 七卷齐。 */
        data class Complete(val parts: List<String>) : PackPresence

        /** 只装了一部分（例如只装了 core，或旧入口只导了几卷）。 */
        data class Partial(val present: List<String>, val missing: List<String>) : PackPresence
    }

    /** 卷名标记文件名。放在**包目录内**，与包同生共死（见类注释）。 */
    const val VOLUME_MARKER = ".dsh_volumes"

    /** 读包内 json 时的上限：这些清单都是几 KB，超了就是坏包，不浪费内存。 */
    private const val MAX_JSON_BYTES = 64 * 1024

    /** 官方动作素材包的 id（与 `MergedBuiltinCatalog.OFFICIAL_PACK_ID` 是同一个事实）。 */
    const val OFFICIAL_ID = MergedBuiltinCatalog.OFFICIAL_PACK_ID

    fun officialDir(context: android.content.Context): File = MergedBuiltinCatalog.packDir(context)

    fun markerOf(dir: File): File = File(dir, VOLUME_MARKER)

    /** 已经装过的卷名（文件不存在 = 空集，不抛）。 */
    fun readVolumes(dir: File): Set<String> {
        val marker = markerOf(dir)
        if (!marker.isFile) return emptySet()
        return runCatching {
            marker.readLines(Charsets.UTF_8)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        }.getOrDefault(emptySet())
    }

    /** 记下一个装成功的卷（幂等）。写盘失败不抛：这只是"完成态显示"，不该让安装报错。 */
    fun recordVolume(dir: File, name: String) {
        if (name.isEmpty()) return
        val done = readVolumes(dir) + name
        runCatching {
            if (!dir.isDirectory) return
            markerOf(dir).writeText(done.sorted().joinToString("\n") + "\n", Charsets.UTF_8)
        }
    }

    /** 全部卷都装过 **且** 目录还在。 */
    fun isComplete(dir: File, expected: Collection<String>): Boolean {
        if (!dir.isDirectory) return false
        if (expected.isEmpty()) return false
        return readVolumes(dir).containsAll(expected)
    }

    /**
     * ① 的状态（dsh247）：**从目录里实际有什么算出来**，不是只认标记。
     *
     * 用户 2026-11-22 的原话是「下载完核验后显示下载已完成，以后进入这个页面就看到『下载已完成』」。
     * 但这台机器上的 shenshen 是**在标记机制之前**装的 —— 只认标记就会让他看到"未下载"、
     * 点一下白下 1.4 GB，正好违反"不该为已经存在的东西再付一次代价"。
     *
     * 判据（每卷独立判定，装过哪几卷就能算出"还缺哪几卷"）：
     * - 标记里有这一卷（本批之后装的，最可靠）；**或**
     * - 这一卷的动作目录（[com.bigfish.dshpet.skin.PackVolume.clipDirs]）在包目录里**都存在且有素材文件**。
     *
     * 不选择"比对 manifest.json 的 fileCount/bytes 与七卷合计"：那两个数是 `measureMaterial`
     * 现算的、跨卷有 ~108 个重叠文件（本地实测 25,531 vs 机上 25,423），拿它们做等值判断会
     * 出现假阳性/假阴性；动作目录的存在性是**离散且可解释**的。
     *
     * ⚠️ 必须在 IO 线程调用（会碰几千个目录的存在性）。
     */
    fun probe(dir: File, volumes: List<com.bigfish.dshpet.skin.PackVolume>): PackPresence {
        if (!dir.isDirectory) return PackPresence.Absent
        if (volumes.isEmpty()) return PackPresence.Absent
        val marked = readVolumes(dir)
        val present = ArrayList<String>()
        val missing = ArrayList<String>()
        volumes.forEach { volume ->
            val byMarker = volume.name in marked
            val byFiles = volume.clipDirs.isNotEmpty() && volume.clipDirs.all { hasMaterial(File(dir, it)) }
            if (byMarker || byFiles) present += volume.name else missing += volume.name
        }
        return if (missing.isEmpty()) {
            PackPresence.Complete(present)
        } else {
            PackPresence.Partial(present, missing)
        }
    }

    /** 已经确认"全都在"之后把标记补齐，下次进页面就不用再扫目录了（IO）。 */
    fun backfill(dir: File, volumes: List<com.bigfish.dshpet.skin.PackVolume>) {
        val all = volumes.map { it.name }
        if (all.isEmpty()) return
        if (readVolumes(dir).containsAll(all)) return
        all.forEach { recordVolume(dir, it) }
    }

    /** 动作目录里至少有一个素材文件才算"这一行动作在"（空目录/半截目录不算）。 */
    private fun hasMaterial(dir: File): Boolean {
        if (!dir.isDirectory) return false
        val children = dir.listFiles() ?: return false
        return children.any { it.isFile && it.length() > 0L }
    }

    /**
     * 从 core 卷的下载地址推导**可给人看的发布的网页**。
     *
     * 清单里只有文件 URL：
     * `https://github.com/<owner>/<repo>/releases/download/<tag>/<file>`，
     * 去掉文件名把 `/download/` 换成 `/tag/` 就是发布页：
     * `https://github.com/<owner>/<repo>/releases/tag/<tag>`。
     * 不新增清单字段、不动 parser（用户只要能自己找到地方下载）。
     */
    fun releasePageUrl(anyVolumeUrl: String): String {
        val trimmed = anyVolumeUrl.trim().trimEnd('/')
        val dirUrl = if ('/' in trimmed) trimmed.substringBeforeLast('/') else ""
        if (dirUrl.isEmpty()) return ""
        return dirUrl.replace("/download/", "/tag/")
    }

    /** 目录占用（只统计文件，不跟符号链接）。 */
    fun dirBytes(dir: File): Long {
        if (!dir.isDirectory) return 0L
        return runCatching {
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)
    }

    /**
     * 读 zip 里声明的包 id（`part.json` 优先，其次 `manifest.json`）。
     *
     * 只读一个条目、有上限 ⇒ 不构成"第二套解压/校验"：真正的解压与安全检查仍然只有
     * `SkinInstaller` 一份，这里只回答"这是不是官方那种包"。
     * 打不开 / 读不出 / 没有 id ⇒ `null`（调用方说「文件格式不支持」）。
     */
    fun declaredId(zip: File): String? = runCatching {
        ZipFile(zip).use { zf ->
            val names = zf.entries().toList().map { it.name }
            // part.json 是官方分卷的身份证（位置按 PartInfo 的口径：根目录或任意一层唯一的那个）。
            val partName = names.firstOrNull { it == "part.json" }
                ?: names.firstOrNull { it.endsWith("/part.json") && names.count { n -> n.endsWith("part.json") } == 1 }
            val manifestName = names.firstOrNull { it == "manifest.json" }
                ?: names.firstOrNull { it.endsWith("/manifest.json") }
            val target = partName ?: manifestName ?: return null
            val entry = zf.getEntry(target) ?: return null
            if (entry.size > MAX_JSON_BYTES) return null
            val text = zf.getInputStream(entry).use { input ->
                val buffer = ByteArray(MAX_JSON_BYTES)
                var total = 0
                while (total < buffer.size) {
                    val read = input.read(buffer, total, buffer.size - total)
                    if (read <= 0) break
                    total += read
                }
                String(buffer, 0, total, Charsets.UTF_8)
            }
            Json.parseOrNull(text)?.stringField("id")?.trim()?.takeUnless { it.isEmpty() }
        }
    }.getOrNull()
}
