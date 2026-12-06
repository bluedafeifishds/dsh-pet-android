package com.bigfish.dshpet.skin

import java.io.File

/**
 * 导入后自检（dsh169 / UB-36 派生的真缺陷）。
 *
 * ## 为什么要有它
 *
 * 老的 `SkinInstaller` 只保证"文件写进去了"，不保证"写进去了能播"。于是可以产出一类包：
 * `manifest.clips` 数对、目录也在，但某个 clip 的 `dir` 落空、或目录里帧数**少于声明**。
 * 这种包**装的时候不报错**，用户切过去点一下才崩 —— UB-36「一切换就秒崩」正是这个形状
 * （那次现场已被用户重导覆盖，崩溃本身无法复现，但这个"半残包能装进去"的通道必须堵上）。
 *
 * ## 判定口径
 *
 * - 目录不存在 → 不完整；
 * - 目录里一张 `.webp` 都没有 → 不完整；
 * - 声明了 `frames > 0` 且实际帧数 **少于** 声明 → 不完整；
 * - 声明为 0（老包没这个字段）→ 只要求"目录存在且非空"，不做数量比对（不误杀老格式）。
 *
 * **多出来的帧不算错**（有些包会带额外的关键帧或预览图），只有"少"才是缺。
 *
 * 纯函数、只吃 `File`，因此能在 JVM 单测里直接构造临时目录验证，不需要 Android 运行时。
 */
internal object SkinIntegrity {

    /** 一个 clip 的完整性问题；返回 null 表示这一条没问题。 */
    fun clipProblem(root: File, decl: ClipDecl): String? {
        val dir = File(root, decl.dir)
        if (!dir.isDirectory) return "${label(decl)}：目录不存在（${decl.dir}）"
        val actual = countFrames(dir)
        if (actual == 0) return "${label(decl)}：一张图都没有"
        if (decl.frames > 0 && actual < decl.frames) {
            return "${label(decl)}：清单写 ${decl.frames} 帧，实际只有 $actual 帧"
        }
        return null
    }

    /**
     * 整个包的自检。返回**第一条**问题（给用户的文案要短，列一长串没人看）。
     *
     * [clips] 传"这个包声称会存在的全部动作"——主包传 manifest 里所有 clip，
     * 增补卷传 `part.clips` 里本轮新增的那些。
     */
    fun firstProblem(root: File, clips: List<ClipDecl>): String? {
        for (decl in clips) {
            clipProblem(root, decl)?.let { return it }
        }
        return null
    }

    /** 目录里真实的帧数（`.webp`，大小写不敏感——解压工具可能改写扩展名）。 */
    fun countFrames(dir: File): Int =
        dir.listFiles { file -> file.isFile && file.extension.equals("webp", true) }?.size ?: 0

    /**
     * 在**还没落盘**的时候用 zip 条目名做同样的检查。
     *
     * 给 `mergeAddon` 用：先验完再拷，失败时磁盘上什么都没变，不需要"回滚半个形象"
     * （回滚远比不开始难写对）。
     *
     * [entryNames] 是 zip 里的全部条目名（`anim/random/骑木马/f_0001.webp` 这种）。
     */
    fun firstProblemInZip(entryNames: Collection<String>, clips: List<ClipDecl>): String? {
        val frameCounts = HashMap<String, Int>()
        for (name in entryNames) {
            if (!name.endsWith(".webp", ignoreCase = true)) continue
            val dir = name.substringBeforeLast('/')
            frameCounts[dir] = (frameCounts[dir] ?: 0) + 1
        }
        for (decl in clips) {
            val dir = decl.dir.trimEnd('/')
            val actual = frameCounts[dir] ?: 0
            if (actual == 0) return "${label(decl)}：包里没有它的图（$dir）"
            if (decl.frames > 0 && actual < decl.frames) {
                return "${label(decl)}：清单写 ${decl.frames} 帧，包里只有 $actual 帧"
            }
        }
        return null
    }

    private fun label(decl: ClipDecl): String =
        decl.name.takeIf { it.isNotBlank() } ?: decl.dir.substringAfterLast('/')
}
