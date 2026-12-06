package com.bigfish.dshpet.plugin

import com.bigfish.dshpet.plugin.api.PluginFiles
import java.io.File

/**
 * 插件的**私有目录**（`filesDir/plugins/data/<pluginId>/`）。
 *
 * ## 为什么单独一层，而不是让插件读写 `files/`
 *
 * 插件拿到 `File`/`getFilesDir()` 就等于拿到整个应用私有目录，权限门面当场作废。
 * 这里只暴露"读一个名字、写一个名字、列、删"四件事，**所有路径拼接都在宿主这一侧**，
 * 插件永远拿不到 `File` 对象。
 *
 * ## 与设置值（`PluginSettingsStore`）不是一回事
 *
 * 设置值是**用户在应用里填的**、插件只读；这里存的是**插件自己的数据**（缓存、状态、日志）。
 * 卸载插件时两者一起删（`PluginHost.uninstall`），避免孤儿目录与"同 id 重装继承旧数据"。
 *
 * ## 上限是写死的，撞上限返回 false
 *
 * 单文件 1 MB、单插件合计 4 MB。**不截断**：截断会让插件以为写成功了，
 * 而读到的东西少了一截 —— 这种坏法排查成本极高。
 */
class PluginDataStore(private val filesDir: File) {

    companion object {
        /** 目录名：`files/plugins/data/`。与 `plugins/settings/` 平级。 */
        private const val ROOT = "plugins/data"

        /** 单个文件上限（1 MB）。 */
        const val FILE_MAX_BYTES = 1024L * 1024L

        /** 单个插件目录合计上限（4 MB）。 */
        const val PLUGIN_MAX_BYTES = 4L * 1024L * 1024L

        /** 文件名规则：字母/数字/下划线开头，其余允许 `.-_`，最长 64。 */
        private val NAME = Regex("""^\w[\w.\-]{0,63}$""")

        /**
         * 名字是否可用。**越界一律拒绝，不做任何"清洗"**。
         *
         * 拒绝清单（每条都有测试钉住）：空串、`.`、`..`、含 `/`、含 `\`、超长、以 `.` 开头。
         * 为什么不"把 `../x` 修成 `x`"：那会让调用方以为它写到了想写的地方。
         */
        fun isValidName(name: String): Boolean =
            name.isNotEmpty() && name != "." && name != ".." &&
                !name.contains('/') && !name.contains('\\') && NAME.matches(name)
    }

    /** 这个插件的目录（不保证已存在）；插件 id 不合法返回 null。 */
    fun dirFor(pluginId: String): File? {
        if (!PluginManifest.isSafeId(pluginId)) return null
        return File(File(filesDir, ROOT), pluginId)
    }

    /** 目录已占用的字节数（不存在 = 0）。 */
    fun bytesUsed(pluginId: String): Long {
        val dir = dirFor(pluginId) ?: return 0L
        return dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
    }

    /** 绑定了插件 id 的 [PluginFiles] 门面（`PluginContext.files` 用它）。 */
    fun filesFor(pluginId: String): PluginFiles = Bounded(pluginId)

    private inner class Bounded(private val pluginId: String) : PluginFiles {
        override fun read(name: String): ByteArray? {
            if (!isValidName(name)) return null
            val dir = dirFor(pluginId) ?: return null
            val file = File(dir, name)
            if (!file.isFile) return null
            if (file.length() > FILE_MAX_BYTES) return null
            return runCatching { file.readBytes() }.getOrNull()
        }

        override fun write(name: String, bytes: ByteArray): Boolean {
            if (!isValidName(name)) return false
            if (bytes.size > FILE_MAX_BYTES) return false
            val dir = dirFor(pluginId) ?: return false
            // 先算"扣掉同名文件之后"的占用：覆盖写不该因为自己的旧体积而撞上限。
            val existing = File(dir, name).takeIf { it.isFile }?.length() ?: 0L
            if (bytesUsed(pluginId) - existing + bytes.size > PLUGIN_MAX_BYTES) return false
            if (!dir.isDirectory && !dir.mkdirs()) return false
            return runCatching { File(dir, name).writeBytes(bytes) }.isSuccess
        }

        override fun list(): List<String> {
            val dir = dirFor(pluginId) ?: return emptyList()
            return dir.listFiles()?.filter { it.isFile }?.map { it.name }?.sorted() ?: emptyList()
        }

        override fun delete(name: String): Boolean {
            if (!isValidName(name)) return false
            val dir = dirFor(pluginId) ?: return false
            return runCatching { File(dir, name).takeIf { it.isFile }?.delete() }.getOrNull() == true
        }
    }

    /** 卸载插件时删整个目录（与 `PluginSettingsStore.delete` 同一处被调用）。 */
    fun delete(pluginId: String) {
        runCatching { dirFor(pluginId)?.deleteRecursively() }
    }
}
