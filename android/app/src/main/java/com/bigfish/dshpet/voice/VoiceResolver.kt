package com.bigfish.dshpet.voice

import java.io.File

/**
 * 语音解析：三级降级链（P3.1，用户 2026-10-25 拍板的优先级）。
 *
 * ```
 * 1. 用户导入的私有目录 filesDir/custom_voices/   ← 优先
 * 2. 内置 assets/voice/                            ← 兜底
 * 3. null                                          ← 静音，只显示文字气泡
 * ```
 *
 * **按 key 解析，不按"第几句"猜**：key 来自 [VoiceLines]（上游 `LINES` 的反向表），
 * 它同时决定了这一句的文本和录音，所以文本与声音永远说的是同一件事。
 * 用户自己写的台词没有 key → 落到第 3 层，只显示文字，这正是他定的规则。
 *
 * 自定义语音按 **key 命名**（`lore1.ogg` 覆盖内置 lore1），用户不必还原 assets 里的
 * 子目录结构——少一层出错的地方。
 *
 * 本类是纯逻辑：文件是否存在由注入的两个探针回答，可完全离线单测。
 */
class VoiceResolver(
    private val hasCustom: (String) -> Boolean = { false },
    private val hasAsset: (String) -> Boolean = { false },
) {

    enum class Source {
        /** 用户导入的语音包。 */
        CUSTOM,

        /** 内置 assets。 */
        ASSET,

        /**
         * 台词自己带的录音（P4.5 第 6 条）：私有目录里的一个真实文件。
         *
         * 与 [CUSTOM] 的区别是**定位方式**：CUSTOM 按"录音 key"命名、用于覆盖内置语料；
         * FILE 按 `PhraseItem.audioUri` 定位，名字是 UUID，和 key 没有任何关系。
         */
        FILE,
    }

    /**
     * @param path `CUSTOM` 时是 key（`lore1`）；`ASSET` 时是 assets 内相对路径（`lore/lore1.ogg`）。
     */
    data class Resolved(val path: String, val source: Source) {
        /** 真正用于打开文件的定位串。 */
        val name: String get() = path
    }

    /**
     * 按录音 key（如 `lore6`）解析。
     *
     * 任何一层抛异常都继续往下走——绝不让一个损坏的自定义文件把内置语音一起拖死。
     */
    fun resolve(key: String): Resolved? {
        if (key.isBlank()) return null
        val path = VoiceLines.pathOf(key) ?: return null
        if (safeCheck { hasCustom(key) }) return Resolved(key, Source.CUSTOM)
        if (safeCheck { hasAsset(path) }) return Resolved(path, Source.ASSET)
        return null
    }

    private inline fun safeCheck(block: () -> Boolean): Boolean =
        try {
            block()
        } catch (_: Throwable) {
            false
        }

    /**
     * 台词自带的录音（P4.5 第 6 条）：把 `PhraseItem.audioUri`（私有目录**相对路径**）
     * 解析成一个真实存在的文件。
     *
     * 三条拒绝规则都是必须的，不是洁癖：
     * 1. **只认相对路径**。`content://` 一律拒绝——SAF 授权随时会失效，用户 2026-10-31 原话
     *    「SAF 的授权随时可能失效，这是安卓的常识」。库里存了外部 URI 只说明迁移没跑完，
     *    此时宁可静音出字，也不要拿着失效授权去 `openFileDescriptor` 抛异常。
     * 2. **不能逃出私有根目录**。`../` 与绝对路径都拒绝：台词文件是用户导入的内容，
     *    放任它指向 `/data/data/<pkg>/shared_prefs/…` 就是给自己开一条任意读的口子。
     * 3. **0 字节视同不存在**。被截断的空文件交给 SoundPool 只会换来一个 `load` 失败，
     *    提前挡掉才能安静地降级到"只出文字"。
     *
     * @param relative `PhraseItem.audioUri`，形如 `audio/<uuid>.wav`
     * @param base 私有根目录（通常是 `context.filesDir`）
     * @return 可播的 [Resolved]（`path` 为**绝对路径**）；不存在/不合法返回 null
     */
    fun resolveLocal(relative: String?, base: File?): Resolved? {
        if (relative.isNullOrBlank() || base == null) return null
        val rel = relative.trim()
        // 外部 scheme 与 Windows/Unix 绝对路径：一律不认（见 KDoc 第 1、2 条）。
        if (rel.contains("://")) return null
        if (rel.startsWith("/") || rel.startsWith("\\")) return null
        if (rel.contains("..")) return null
        return safeResolve {
            val root = base.canonicalFile
            val file = File(root, rel).canonicalFile
            // canonicalFile 之后再比一次前缀：符号链接把路径绕出去也只能落在这里。
            if (!file.path.startsWith(root.path + File.separator)) return@safeResolve null
            if (!file.isFile || file.length() <= 0L) return@safeResolve null
            Resolved(file.absolutePath, Source.FILE)
        }
    }

    private inline fun <T> safeResolve(block: () -> T?): T? =
        try {
            block()
        } catch (_: Throwable) {
            null
        }
}