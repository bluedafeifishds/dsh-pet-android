package com.bigfish.dshpet.pool

import com.bigfish.dshpet.config.ConfigPaths
import java.io.File
import java.security.MessageDigest

/**
 * 图片的「一键沿用」（dsh259 / 157；161 加 OVERWRITE / MERGE 两种模式）。
 * 用户 2026-11-28 原话：「建议可以一键沿用另一个形象的台词，图片（省的用户配置）」。
 *
 * ## 连文件一起搬
 * 只搬引用会让两个形象共享同一批文件：任一边重新导入/清空都会按自己的池子算孤儿、删掉对方还在用的文件。
 * 所以逐张**字节级复制成新文件**（新 `rel`），两边各用各的。
 *
 * ## 两种模式（161，用户原话）
 * - [Mode.OVERWRITE]：「覆盖的话直接把原来的删了」——拷新文件后，**精确删除**目标这一栏旧 `local` 里、
 *   且不在新列表里的文件（逐个 `delete()`；**绝不用 `pruneEvent(filesDir, event, emptySet())`**，
 *   那会删整个事件目录、把别的形象副本一起删），`index = 0`。
 * - [Mode.MERGE]：「不覆盖（新增）直接将两个不同形象的图片整合在一起」——保留原 `local`，
 *   只追加**内容不重复**的（新 `rel`），`index` **不动**。
 *
 * ## "同一张图"按内容判，不按文件名
 * 导入时文件名是 `uuid8.jpg`，两个形象各导同一张图会得到不同文件名 ⇒ 按名字判永远判不出重复。
 * 这里用 **SHA-256 内容哈希**（先按 `bytes` 分组快速筛，同大小才算哈希；哈希是现算的，
 * `LocalImage` 里不存哈希）。
 *
 * ## ⚠️ 关于旧文件的两条历史
 * - **161 起**覆盖模式会删旧文件；
 * - **161 之前**（157/159）产生的孤儿只能靠 160 的「清理无主图片」处理，**不会自动消失**。
 *   看到 `files/images/` 里还剩旧副本时，先确认它是哪一版留下的。
 *
 * ## 不复制的东西
 * - `files`（SAF `content://`）与 `folderUri`：某形象/某次授权的绑定，跨形象无效；
 * - `globalLocal`：与事件无关的全局兜底库，逐栏搬会按事件数翻倍（明确不搬）；
 * - `fileCount`（外部目录扫描数）、`enabled`/`order`/`displayMs`/`mode`/`ignored`：一律原样。
 */
object ImageCopy {

    enum class Mode { OVERWRITE, MERGE }

    /** 一个"这一栏有私有图片可复制"的其它形象。 */
    data class Source(
        val skinId: String?,
        val name: String,
        val count: Int,
        val bytes: Long,
        val pool: InteractionPool,
    )

    /** 复制结果。 */
    data class Applied(
        val pool: InteractionPool,
        val mode: Mode,
        /** 真正复制的新张数。 */
        val copied: Int,
        /** 内容已存在、被跳过（"不再进行替换"）的张数，**不是失败**。 */
        val duplicated: Int,
        /** `rel` 已不存在的张数（跳过、不产生新坏引用）。 */
        val skippedMissing: Int,
        /** OVERWRITE 下删掉的旧文件数（MERGE 恒为 0）。 */
        val deletedOld: Int,
        /** 来源这一栏本来就没有 `local`（纯 SAF 来源）⇒ 无可复制，**不是**"复制了 0 张的成功"。 */
        val sourceHadNothing: Boolean,
        /**
         * 源里有图、但**一张都没写成功** ⇒ 拒绝执行：没删任何旧文件、没改配置。
         *
         * 界面必须说「复制没有完成，原来的图片都还在」，**不许写成"复制成功 0 个"**。
         * 为什么不是概率问题：这是用户相册里的图，删了不可恢复；而"全盘写失败"（存储满 / 目录权限坏 /
         * 路径异常）恰恰是磁盘出问题时才会出现的，那正是最不该再删东西的时刻。
         */
        val refusedNoCopy: Boolean = false,
    )

    /** 这一栏现有私有图片的总字节数（= 复制后"会多占约"的上限，精确可算因为走字节拷贝）。 */
    fun estimateBytes(pool: InteractionPool, event: ImageEvent): Long =
        pool.imagesOf(event).local.sumOf { it.bytes }

    fun localCount(pool: InteractionPool, event: ImageEvent): Int = pool.imagesOf(event).local.size

    /** 覆盖模式且目标这一栏已经有私有图片 ⇒ 必须用户确认（模式选择即确认）。 */
    fun needsConfirm(target: InteractionPool, event: ImageEvent, mode: Mode): Boolean =
        mode == Mode.OVERWRITE && localCount(target, event) > 0

    /**
     * 把 [from] 在 [event] 这一栏的私有图片复制到 [to] 的同一栏。
     *
     * 三态判定**在拷贝前**算好（先看哪些内容已存在、再决定拷几张），所以 x/y 与实际写入必然一致。
     *
     * @param confirmed 覆盖模式且目标已有图片时必须为 true；否则返回 `null`（**什么都不写、不拷文件**）。
     */
    fun applyForEvent(
        from: InteractionPool,
        event: ImageEvent,
        to: InteractionPool,
        filesDir: File,
        mode: Mode = Mode.OVERWRITE,
        confirmed: Boolean = false,
    ): Applied? {
        if (needsConfirm(to, event, mode) && !confirmed) return null
        val source = from.imagesOf(event).local
        if (source.isEmpty()) {
            return Applied(to, mode, 0, 0, 0, 0, sourceHadNothing = true)
        }

        val targetBefore = to.imagesOf(event).local
        // 同一批里**每个文件路径只算一次哈希**（同一路径出现两次不该算两遍）。
        val hashCache = HashMap<String, String?>()
        fun hashOfPath(file: File): String? =
            hashCache.getOrPut(file.absolutePath) { hashOf(file) }
        // 已有内容的哈希（只算磁盘上真实存在的文件；坏引用不参与"重复"判定）
        val existingHashes = HashSet<String>()
        if (mode == Mode.MERGE) {
            for (image in targetBefore) {
                val file = ImageStore.fileOf(filesDir, image.rel) ?: continue
                if (file.isFile) hashOfPath(file)?.let { existingHashes.add(it) }
            }
        }
        val seen = HashSet<String>()
        val added = ArrayList<LocalImage>(source.size)
        var duplicated = 0
        var skippedMissing = 0
        for (image in source) {
            val srcFile = ImageStore.fileOf(filesDir, image.rel)
            if (srcFile == null || !srcFile.isFile || srcFile.length() <= 0L) {
                skippedMissing++
                continue
            }
            if (mode == Mode.MERGE) {
                val hash = hashOfPath(srcFile)
                if (hash == null) {
                    skippedMissing++
                    continue
                }
                if (hash in existingHashes || hash in seen) {
                    duplicated++
                    continue
                }
                seen.add(hash)
            }
            val newImage = ImageStore.copyToNewRel(filesDir, image, event.key)
            if (newImage == null) skippedMissing++ else added.add(newImage)
        }

        // 源里有图、却**一张都没写成功**（存储满 / 目录权限坏 / 路径异常）⇒ 拒绝执行：
        // 不删任何旧文件、不改配置。磁盘出问题时正是最不该再删东西的时刻。
        // 注意与两个已有分支的区别：`source.isEmpty()` 是"没有可复制的"（顶部早退），
        // 这里是"有得复制但全失败"；而 MERGE 的"全同"是 `duplicated > 0`，不算失败。
        if (added.isEmpty() && skippedMissing > 0 && duplicated == 0) {
            return Applied(
                pool = to,
                mode = mode,
                copied = 0,
                duplicated = 0,
                skippedMissing = skippedMissing,
                deletedOld = 0,
                sourceHadNothing = false,
                refusedNoCopy = true,
            )
        }

        var deletedOld = 0
        val next: ImageConfig
        if (mode == Mode.OVERWRITE) {
            // **先拷成功再删**：`added` 在上一段循环里已经全部写盘成功（写失败的那些只计入
            // `skippedMissing`，不会进 `added`）。所以走到这里删旧文件不会出现"删了却没有新图"。
            // 另外：源这一栏没有 local 时在最上面就 return 了，根本走不到这段。
            val keep = added.mapTo(HashSet()) { it.rel }
            val ownDirPrefix = "images/${event.key}/"
            for (old in targetBefore) {
                if (old.rel in keep) continue
                // 只删**目标这一栏自己的**旧文件：
                // ① `rel` 必须在 `images/<本事件>/` 下（防手改配置/老数据把别的目录的文件
                //    塞进 local —— 那样删下去会删掉全局库或别的事件还在用的图）；
                // ② 逐个 `File.delete()`（`ImageStore.delete`），**不用 deleteRecursively，也不用
                //    `pruneEvent(..., emptySet())`**（那会删整个事件目录、连别的形象副本一起删）。
                if (!old.rel.startsWith(ownDirPrefix)) continue
                if (ImageStore.delete(filesDir, old.rel)) deletedOld++
            }
            // ⚠️ `fileCount`/`files` 原样：`fileCount` 是外部目录扫描数（与 `files` 一致），不是总张数。
            next = to.imagesOf(event).copy(local = added, index = 0)
        } else {
            next = to.imagesOf(event).copy(local = targetBefore + added) // `index` 不动
        }
        return Applied(
            pool = to.copy(images = to.images + (event to next)),
            mode = mode,
            copied = added.size,
            duplicated = duplicated,
            skippedMissing = skippedMissing,
            deletedOld = deletedOld,
            sourceHadNothing = false,
        )
    }

    /** 内容哈希（SHA-256 十六进制）。读不了返回 null（按"坏引用"处理，不参与去重）。 */
    private fun hashOf(file: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /**
     * 列出其它形象里**这一栏有私有图片**的（含内置）。
     *
     * 只统计 `local`：纯 SAF 来源（只有 `files`）复制不了，列出来会让用户以为能复制。
     */
    fun sources(
        filesDir: File,
        activeSkinId: String?,
        skins: List<Pair<String, String>>,
        builtinName: String,
        event: ImageEvent,
    ): List<Source> {
        val result = ArrayList<Source>()
        if (activeSkinId != null) {
            val pool = runCatching {
                InteractionPoolStore(ConfigPaths.builtinDir(filesDir)).read()
            }.getOrDefault(InteractionPool.defaults())
            val count = pool.imagesOf(event).local.size
            if (count > 0) {
                result += Source(null, builtinName, count, estimateBytes(pool, event), pool)
            }
        }
        for ((id, name) in skins) {
            if (id == activeSkinId) continue
            val pool = runCatching {
                InteractionPoolStore(ConfigPaths.dirFor(filesDir, id)).read()
            }.getOrNull() ?: continue
            val count = pool.imagesOf(event).local.size
            if (count > 0) result += Source(id, name, count, estimateBytes(pool, event), pool)
        }
        return result
    }
}
