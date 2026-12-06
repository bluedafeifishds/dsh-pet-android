package com.bigfish.dshpet.config

import java.io.File

/**
 * 每形象配置的**路径唯一真源**（dsh253）。
 *
 * ```
 * files/config/__builtin__/PhrasePool.json
 * files/config/__builtin__/InteractionImages.json
 * files/config/__builtin__/actions.json
 * files/config/<skinId>/…                    ← 第三方形象
 * ```
 *
 * ## 为什么不放 `files/skins/`
 *
 * `files/skins/<id>/` 是 `SkinInstaller` 解压**素材**的地方，`SkinRegistry.load()` 会扫它的
 * 每个子目录；把配置塞进去会被当成"没有 manifest 的形象目录"，也会被删除素材的
 * `deleteRecursively()` 连带清掉。**配置和素材是两种东西，父目录必须分开。**
 *
 * ⚠️ 目录是**首次保存配置时才创建**的：切到一个形象只是读默认值、不写盘。
 * 所以"某形象有配置目录" ⇔ "用户真的给它存过东西"。
 * 这决定了"清理无主配置"行的行为：删一个**从没改过配置**的形象不会有孤儿，那一行不出现是**正确**的
 * —— 不提前说明的话，用户会当成"配置丢了"来报（我们制造的假 bug）。
 *
 * ## 为什么内置形象的目录叫 `__builtin__`
 *
 * `builtin` 是一个合法的第三方形象 id（`SkinManifest` 允许），直接拿它当目录名会和内置撞。
 * 双下划线前后缀在形象 id 的校验规则里**不是合法字符**（见 `SkinManifest` 的 id 规则），
 * 所以 `__builtin__` 不可能被第三方占用；`SkinManifest` 侧另有一条保留名检查（双保险）。
 */
object ConfigPaths {

    /** `files/config`。 */
    const val ROOT = "config"

    /** 内置形象的配置目录名（第三方 id 不可能等于它）。 */
    const val BUILTIN_DIR = "__builtin__"

    /** 某个形象的配置目录。`skinId == null/空白` = 内置形象。 */
    fun dirFor(filesDir: File, skinId: String?): File =
        File(File(filesDir, ROOT), skinId?.trim()?.takeIf { it.isNotEmpty() } ?: BUILTIN_DIR)

    /** 内置形象的配置目录。 */
    fun builtinDir(filesDir: File): File = File(File(filesDir, ROOT), BUILTIN_DIR)
}
