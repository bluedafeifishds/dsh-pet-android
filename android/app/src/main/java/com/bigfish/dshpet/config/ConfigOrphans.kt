package com.bigfish.dshpet.config

import java.io.File

/**
 * "无主配置"的枚举与清理（dsh253）。
 *
 * 用户 2026-11-28 原话：「可以，记得**加个清理**，防止错误删除。（参考："想删除一个形象，
 * **却忘勾选上台词和图片**，这个可以不用再给他装进来再删除一次。）」
 *
 * ## 唯一判据（写死在这里，别在别处再定一次）
 *
 * ```
 * files/config/<x>/ 存在
 * 且 x != __builtin__                     ← 第一行判断！内置配置永远不算无主
 * 且 x 不在 SkinRegistry 的已装 id 集合里
 * ```
 *
 * ⚠️ `__builtin__` 是内置形象的配置目录，它在登记簿里**本来就没有条目**。
 * 这条判断如果漏了，就等于把用户的内置台词/图片当垃圾删掉 —— **最严重的后果**，所以是第 1 条规则
 * （单测 `builtinIsNeverAnOrphan` 钉住）。
 *
 * ⚠️ 判据是"目录存在"，而**目录是首次保存配置时才建的**（见 [ConfigPaths]）。
 * ⇒ 删一个**从没改过配置**的形象不会有孤儿，UI 那一行不出现是**正确行为**，
 * 不是"清理坏了"，更不是"配置丢了"。
 *
 * ## 边界
 *
 * **只碰 `files/config/`**：`files/skins/`（素材）、`files/characters/`、`files/images/`、
 * `files/audio/` 一个都不许动。删之前先 [orphans] 列出 + 统计体积（dry-run），确认后再 [delete]。
 */
object ConfigOrphans {

    /** 一个无主配置：`id` = 目录名，`bytes` = 递归真实体积。 */
    data class Orphan(val id: String, val bytes: Long)

    /** 列出无主配置（按 id 排序，UI 显示稳定）。**只读**。 */
    fun orphans(filesDir: File, knownIds: Collection<String>): List<Orphan> {
        // ★ 第一行：内置配置永远不是无主。
        val known = knownIds.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.toSet()
        val root = File(filesDir, ConfigPaths.ROOT)
        val dirs = root.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        return dirs.asSequence()
            .filter { it.name != ConfigPaths.BUILTIN_DIR }
            .filter { it.name !in known }
            .map { Orphan(it.name, sizeOf(it)) }
            .sortedBy { it.id }
            .toList()
    }

    /**
     * 删掉当前所有无主配置。
     *
     * @return 释放的字节数（用于"清理了 n 个 / x MB"的反馈）
     */
    fun delete(filesDir: File, knownIds: Collection<String>): Long {
        var freed = 0L
        orphans(filesDir, knownIds).forEach { orphan ->
            val dir = File(File(filesDir, ConfigPaths.ROOT), orphan.id)
            if (runCatching { dir.deleteRecursively() }.getOrDefault(false)) freed += orphan.bytes
        }
        return freed
    }

    /** 递归真实体积（不跟符号链接，避免指到别处）。 */
    fun sizeOf(dir: File): Long = runCatching {
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }.getOrDefault(0L)

    /** `36 KB` / `1.4 MB` / `2.3 GB`（1024 进制，一位小数；够日常读数）。 */
    fun humanBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = listOf("B", "KB", "MB", "GB")
        var value = bytes.toDouble()
        var index = 0
        while (value >= 1024 && index < units.lastIndex) {
            value /= 1024
            index++
        }
        return if (index == 0) {
            "${bytes} B"
        } else if (value >= 10) {
            "${roundToInt(value)} ${units[index]}"
        } else {
            val rounded = kotlin.math.round(value * 10) / 10.0
            "${rounded} ${units[index]}"
        }
    }

    private fun roundToInt(value: Double): Long = kotlin.math.round(value).toLong()
}
