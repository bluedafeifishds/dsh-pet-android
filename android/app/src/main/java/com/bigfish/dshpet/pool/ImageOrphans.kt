package com.bigfish.dshpet.pool

import com.bigfish.dshpet.config.ConfigPaths
import com.bigfish.dshpet.pool.JsonValue
import java.io.File

/**
 * 「清理无主图片」（dsh263 / 160）。
 *
 * ## 第一原则：宁可清不掉，也不许误删
 * "无主"的判据 = **所有形象配置里 `local.rel` / `globalLocal[*].rel` 的并集**。
 * 这个并集只要漏一个来源，被漏掉的那些图就会被当孤儿删掉；而图片是用户选的，删了没有第二份。
 *
 * 因此有两条硬约束：
 * 1. **"配置文件存在但读不出来" ⇒ 整次清理拒绝执行**（返回 [Result.Refused]），一个文件都不删。
 *    "不存在"是正常的（那个形象没配过图），两者**不许合并成一个分支**。
 * 2. **并集必须覆盖所有来源**，代码里逐个点名：
 *    - `files/config/<skinId>/InteractionImages.json`（**扫目录**，不是只看当前形象）里的
 *      `images.<事件>.local[*].rel` **和** `globalLocal[*].rel`；
 *    - 老路径 `files/interaction/InteractionImages.json` —— `ConfigMigrator` 在
 *      "内置 `PhrasePool.json` 不在、老文件还在"时会**退回读整个老目录**（含图片配置），
 *      那时这些图**正在被使用**；
 *    - 已用 grep 确认**只有这两处**会读 `InteractionImages.json`（`InteractionPoolStore` 经
 *      `ConfigPaths.dirFor` / `ConfigMigrator.builtinPoolDir`），没有第三处。
 *
 * ## 触发约束
 * **本对象只接受用户显式触发**。不许在服务启动 / 形象切换 / 导入成功后"顺手"调用 ——
 * 删除操作一旦挂在用户没意识到的时机上，就是一次静默的数据丢失。
 *
 * ## 边界
 * 只删 `files/images/` 下面的**普通文件**；**不删目录**；**绝不碰** `files/config` /
 * `files/characters` / `files/audio`（与 `ConfigOrphans` 同一条边界）。
 */
object ImageOrphans {

    /** 一个孤儿图片文件（真实字节，不估算）。 */
    data class Orphan(val rel: String, val bytes: Long)

    sealed interface Result {
        /** @param files 实际存在的孤儿文件（按 rel 排序，dry-run 直接展示） */
        data class Ok(val files: List<Orphan>, val bytes: Long) : Result

        /** 拒绝执行：`unreadableConfig` = 读不出来的配置文件相对路径；`null` = 一个配置都没找到。 */
        data class Refused(val unreadableConfig: String?) : Result
    }

    sealed interface CleanResult {
        data class Deleted(val count: Int, val bytes: Long) : CleanResult
        data class Refused(val unreadableConfig: String?) : CleanResult
    }

    /**
     * 每个形象配置里的图片配置文件名。
     *
     * `internal` 而不是 private：`ImagePrune` 要用**同一份**解析（见它 KDoc 的互指说明）。
     * 谁再写第二个解析器，谁的"读不出来"判据就会和这里漂移。
     */
    internal const val IMAGE_CONFIG = "InteractionImages.json"
    /** dry-run：只扫描，不动任何文件。 */
    fun scan(filesDir: File): Result {
        val referenced = HashSet<String>()
        var configFilesSeen = 0

        val configRoot = File(filesDir, ConfigPaths.ROOT)
        val dirs = configRoot.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: emptyList()
        for (dir in dirs) {
            val file = File(dir, IMAGE_CONFIG)
            if (!file.exists()) continue
            configFilesSeen++
            val refs = readRefs(file) ?: return Result.Refused(
                file.relativeTo(filesDir).invariantSeparatorsPath(),
            )
            referenced.addAll(refs.all)
        }

        val legacy = File(File(filesDir, "interaction"), IMAGE_CONFIG)
        if (legacy.exists()) {
            configFilesSeen++
            val refs = readRefs(legacy) ?: return Result.Refused(
                legacy.relativeTo(filesDir).invariantSeparatorsPath(),
            )
            referenced.addAll(refs.all)
        }

        val imagesRoot = ImageStore.rootOf(filesDir)
        val allFiles = if (imagesRoot.isDirectory) {
            imagesRoot.walkTopDown().filter { it.isFile }.toList()
        } else {
            emptyList()
        }

        // 反向保护：一个配置文件都找不到、却有图片文件 ⇒ 不敢当作"全是孤儿"。
        if (configFilesSeen == 0 && allFiles.isNotEmpty()) {
            return Result.Refused(null)
        }

        val orphans = allFiles.mapNotNull { file ->
            val rel = file.relativeTo(filesDir).invariantSeparatorsPath()
            if (rel in referenced) null else Orphan(rel, file.length())
        }.sortedBy { it.rel }

        return Result.Ok(orphans, orphans.sumOf { it.bytes })
    }

    /**
     * 真正执行（**只应接在用户确认之后**）。
     *
     * 重新扫一遍再删（而不是删 UI 上那份旧清单）：两次之间用户可能改了配置，
     * "确认后重扫"能把误删窗口压到最小；任何文件删除失败也不抛，返回实际删掉的数。
     */
    fun clean(filesDir: File): CleanResult {
        return when (val scanned = scan(filesDir)) {
            is Result.Refused -> CleanResult.Refused(scanned.unreadableConfig)
            is Result.Ok -> {
                var count = 0
                var bytes = 0L
                for (orphan in scanned.files) {
                    val file = ImageStore.fileOf(filesDir, orphan.rel) ?: continue
                    if (!file.isFile) continue
                    val size = file.length()
                    if (runCatching { file.delete() }.getOrDefault(false)) {
                        count++
                        bytes += size
                    }
                }
                CleanResult.Deleted(count, bytes)
            }
        }
    }

    /**
     * 一份配置里被引用的图片，按**来源**分组（不是打包成一个集合）。
     *
     * 分组是给 [ImagePrune] 用的：事件级 prune 只能 keep 该事件的 rel，全局库 prune 只能
     * keep `globalLocal`；混成一个集合会把"全局清空"变成空操作。
     */
    internal data class Refs(
        val global: Set<String>,
        val byEvent: Map<String, Set<String>>,
    ) {
        val all: Set<String>
            get() {
                val out = HashSet<String>(global)
                byEvent.values.forEach { out.addAll(it) }
                return out
            }
    }

    /**
     * 解析 `InteractionImages.json`；`null` = 文件存在但读不出来/结构不可信
     * （调用方**必须拒绝执行**，不许当成空集）。
     *
     * 这是全包**唯一**的图片配置解析器：本对象（并集/拒绝）与 [ImagePrune]（按事件/全局分组）
     * 共用它。两处 KDoc 互指，别写第二份——判定"读不出来"的口径一旦漂移，
     * 一边拒绝、另一边当空集，就是删用户私有副本。
     */
    internal fun readRefs(file: File): Refs? {
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        val root = runCatching { Json.parseOrNull(text) }.getOrNull() as? JsonValue.Obj ?: return null
        val global = HashSet<String>()
        val byEvent = LinkedHashMap<String, Set<String>>()

        // globalLocal
        if (root.fields.containsKey("globalLocal")) {
            val arr = root.fields["globalLocal"] as? JsonValue.Arr ?: return null
            for (item in arr.items) {
                val obj = item as? JsonValue.Obj ?: return null
                val rel = (obj.fields["rel"] as? JsonValue.Str)?.value ?: return null
                global.add(rel)
            }
        }

        // images.<event>.local
        if (root.fields.containsKey("images")) {
            val images = root.fields["images"] as? JsonValue.Obj ?: return null
            for ((eventKey, node) in images.fields) {
                val event = node as? JsonValue.Obj ?: return null
                val local = event.fields["local"] ?: continue
                val arr = local as? JsonValue.Arr ?: return null
                val rels = LinkedHashSet<String>()
                for (item in arr.items) {
                    val obj = item as? JsonValue.Obj ?: return null
                    val rel = (obj.fields["rel"] as? JsonValue.Str)?.value ?: return null
                    rels.add(rel)
                }
                byEvent[eventKey] = rels
            }
        }
        return Refs(global, byEvent)
    }

    private fun File.invariantSeparatorsPath(): String = path.replace(File.separatorChar, '/')
}
