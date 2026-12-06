package com.bigfish.dshpet.config

import java.io.File

/**
 * 老配置 → `files/config/<skinId>/` 的一次性迁移（dsh253）。
 *
 * ## 口径（用户/lead 拍板）
 *
 * - **copy 不 move**：老文件原样留在 `files/interaction/`、`files/actions.json`，
 *   留一个版本的后悔药；下一次启动靠"目标文件已存在"跳过，不会二次搬运。
 * - **目标存在就不搬**：判据是**文件存在**，不是"内容非空"。
 *   用户把配置清空（文件在、items 为空）⇒ 不会被老文件覆盖回去。
 * - **只在 builtin 上跑**：老配置是一次性的全局配置，归内置形象；
 *   第三方形象第一次被切到时按默认懒创建（不批量造文件）。
 *
 * ## 为什么抽成纯 JVM 类
 *
 * 迁移是最怕"跑两次"的代码，必须能在单测里连跑两次断言幂等（见 `ConfigMigratorTest`）。
 * 这里只碰 [File]，不碰 Context。
 */
object ConfigMigrator {

    /** 迁移结果：只用于日志/测试，调用方不需要分支。 */
    data class Result(val copied: List<String> = emptyList()) {
        val didCopy: Boolean get() = copied.isNotEmpty()
    }

    /**
     * 把老位置的文件复制到内置形象目录。**幂等**：可重复调用。
     *
     * @param filesDir App 的 `filesDir`（老文件在它下面，新目录也在它下面）
     */
    fun migrate(filesDir: File): Result {
        val target = ConfigPaths.builtinDir(filesDir)
        val copied = mutableListOf<String>()
        // 台词池 / 图片事件配置：老位置 files/interaction/<name>
        listOf("PhrasePool.json", "InteractionImages.json").forEach { name ->
            val legacy = File(File(filesDir, "interaction"), name)
            if (copyIfAbsent(legacy, File(target, name))) copied += name
        }
        // 动作配置：老位置 files/actions.json
        if (copyIfAbsent(File(filesDir, "actions.json"), File(target, "actions.json"))) {
            copied += "actions.json"
        }
        return Result(copied)
    }

    /** true = 真的拷了一份；目标已存在或源不存在都返回 false（都不算"搬了"）。 */
    private fun copyIfAbsent(source: File, target: File): Boolean {
        if (!source.isFile) return false
        if (target.exists()) return false
        target.parentFile?.mkdirs()
        return runCatching {
            source.inputStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            true
        }.getOrDefault(false)
    }

    /**
     * 内置形象的台词/图片池该读哪个目录 —— **失败时退回老路径**。
     *
     * 迁移可能失败（磁盘满、权限、target 建不出来）。判据是"目标文件不存在、老文件还在"⇒ 继续读老位置。
     * 这正是 lead 要求的口径：**宁可退回老路径继续能用，不许崩、不许静默变空池**
     * （空池 = 用户所有台词消失，最坏形态）。
     */
    fun builtinPoolDir(filesDir: File): File {
        val target = ConfigPaths.builtinDir(filesDir)
        val legacyDir = File(filesDir, "interaction")
        val targetFile = File(target, "PhrasePool.json")
        val legacyFile = File(legacyDir, "PhrasePool.json")
        return if (!targetFile.isFile && legacyFile.isFile) legacyDir else target
    }

    /**
     * 某形象的 `actions.json` 该读哪个目录 —— 同样有"退回老路径"的兜底。
     *
     * 老位置是 `files/actions.json`，只有内置形象才有老数据；第三方形象永远读自己的目录。
     */
    fun actionsDir(filesDir: File, skinId: String?): File {
        val target = ConfigPaths.dirFor(filesDir, skinId)
        if (skinId != null) return target
        val legacy = File(filesDir, "actions.json")
        return if (!File(target, "actions.json").isFile && legacy.isFile) filesDir else target
    }
}
