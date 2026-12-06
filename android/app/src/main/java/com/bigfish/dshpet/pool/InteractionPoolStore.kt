package com.bigfish.dshpet.pool

import java.io.File

/**
 * 两个 JSON 文件的读写。**原子写**：先写 `.tmp` 再 `renameTo`——半路被杀不会留下半个 JSON。
 *
 * 坏文件的处理：解析失败时把原文件改名成 `*.bad` 留档，然后回退默认池。
 * 不抛异常、不闪退（用户手改坏了应该能用，而不是让 App 起不来）。
 */
class InteractionPoolStore(private val dir: File) {

    val phrasesFile: File get() = File(dir, PHRASES_FILE)
    val imagesFile: File get() = File(dir, IMAGES_FILE)

    /**
     * 磁盘上的文件是否需要结构升级（版本 < 当前）。
     *
     * 为什么需要它：[read] 会把旧格式**在内存里**迁成 items，但不会写盘 ——
     * 如果不主动检查并写回，磁盘上永远是旧版本、`.bak` 永远不生成，
     * 等于"迁移只存在于这次运行的内存里"。
     */
    fun needsUpgrade(): Boolean {
        if (!phrasesFile.exists()) return false
        val text = readText(phrasesFile) ?: return false
        val root = Json.parseOrNull(text) ?: return false
        val version = ((root as? JsonValue.Obj)?.fields?.get("version") as? JsonValue.Num)
            ?.value?.toInt() ?: 0
        return version < InteractionPool.VERSION
    }

    /** 有没有存过（首次启动 = 没有，需要走旧数据迁移）。 */
    fun exists(): Boolean = phrasesFile.exists()

    fun read(): InteractionPool {
        val phrasesText = readText(phrasesFile)
        val imagesText = readText(imagesFile)
        val phrasesRoot = phrasesText?.let { Json.parseOrNull(it) }
        val imagesRoot = imagesText?.let { Json.parseOrNull(it) }
        // 解析失败（文本非空但 parseOrNull 返回 null）→ 留档并回退。
        if (phrasesText != null && phrasesRoot == null) quarantine(phrasesFile)
        if (imagesText != null && imagesRoot == null) quarantine(imagesFile)
        return InteractionPool.fromJson(phrasesRoot, imagesRoot)
    }

    fun write(pool: InteractionPool) {
        // ★ 结构升级前留一份 .bak（v2 的 texts → v3 的 items）。
        // 迁移写错的代价是**用户台词全丢**，用户原话：「有 .bak 备份在，我不怕数据丢失」。
        backupBeforeUpgrade()
        atomicWrite(phrasesFile, pool.toPhrasesJson())
        atomicWrite(imagesFile, pool.toImagesJson())
    }

    /** 仅当磁盘上的旧版本 < 当前版本时才备份，避免每次保存都多写一份。 */
    private fun backupBeforeUpgrade() {
        if (!phrasesFile.exists()) return
        val text = readText(phrasesFile) ?: return
        val root = Json.parseOrNull(text) ?: return
        val version = ((root as? JsonValue.Obj)?.fields?.get("version") as? JsonValue.Num)
            ?.value?.toInt() ?: 0
        if (version >= InteractionPool.VERSION) return
        runCatching { phrasesFile.copyTo(File(dir, PHRASES_FILE + ".bak"), overwrite = true) }
    }

    fun clear() {
        listOf(phrasesFile, imagesFile).forEach { runCatching { it.delete() } }
    }

    private fun readText(file: File): String? =
        if (file.exists()) runCatching { file.readText() }.getOrNull() else null

    private fun atomicWrite(file: File, text: String) {
        if (!dir.exists()) dir.mkdirs()
        val tmp = File(dir, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            // 少数文件系统 renameTo 会失败，退回直接覆盖（仍然不抛）。
            runCatching { file.writeText(text) }
            runCatching { tmp.delete() }
        }
    }

    private fun quarantine(file: File) {
        runCatching { file.renameTo(File(dir, file.name + ".bad")) }
    }

    companion object {
        const val DIR = "interaction"
        const val PHRASES_FILE = "PhrasePool.json"
        const val IMAGES_FILE = "InteractionImages.json"

        /** 设备上两个文件所在目录：`filesDir/interaction`。 */
        fun dirOf(filesDir: File): File = File(filesDir, DIR)
    }
}