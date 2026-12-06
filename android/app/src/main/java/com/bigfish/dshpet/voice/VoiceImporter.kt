package com.bigfish.dshpet.voice

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import com.bigfish.dshpet.pool.SafDocuments
import java.io.File

/**
 * 语音包导入（P3.1，用户 2026-10-25 清债指令第 4 条：「在卡片内新增【导入语音包】按钮
 * （调用 SAF 选文件夹并存入私有目录）」）。
 *
 * 为什么**一定要复制**到 `filesDir/custom_voices/` 而不是直接记住 URI：
 * ①SAF URI 的授权会被系统回收（用户清缓存、换 ROM、provider 崩溃），
 *   记住 URI 的结果就是「昨天还能听，今天全是静音」；
 * ②SoundPool 加载要能 seek 的 fd，SAF 流不一定给得了；
 * ③P3.2 形象包也走同一套「复制进私有目录」的路子，保持一致。
 *
 * 落盘用 `.staging` 临时文件再 rename：写一半被系统杀掉时，目录里不会出现
 * 半个坏音频把播放器拖下水。
 */
object VoiceImporter {

    /** 私有目录名；播放器与设置页必须用同一个（单一真源）。 */
    const val ROOT_NAME = "custom_voices"

    private const val TAG = "VoiceImport"
    private const val STAGING = ".staging"

    /** 应用私有语音目录。 */
    fun rootOf(context: Context): File = File(context.filesDir, ROOT_NAME)

    data class Result(
        val imported: Int = 0,
        val replaced: Int = 0,
        val rejected: List<VoiceRules.Rejected> = emptyList(),
        /** 目录打不开之类的整体失败；null 表示跑完了。 */
        val error: String? = null,
    ) {
        val accepted: Int get() = imported + replaced
        val isEmpty: Boolean get() = accepted == 0 && rejected.isEmpty() && error == null
    }

    /** 该 key 在私有目录里是否已有自定义录音。 */
    fun hasCustom(root: File?, key: String): Boolean =
        findCustom(root, key) != null

    /** 找出 key 对应的自定义文件（ogg 优先，其次 mp3、wav）。 */
    fun findCustom(root: File?, key: String): File? {
        if (root == null) return null
        for (ext in EXT_ORDER) {
            val file = File(root, "$key.$ext")
            if (file.isFile && file.length() > 0L) return file
        }
        return null
    }

    /** 已导入的 key 数量，用于设置页显示。 */
    fun count(root: File?): Int {
        if (root == null || !root.isDirectory) return 0
        return root.listFiles()
            ?.count { it.isFile && it.extension.lowercase() in VoiceRules.ALLOWED_EXTENSIONS && it.length() > 0L }
            ?: 0
    }

    /** 清空已导入的语音包（用户要「恢复默认」时）。 */
    fun clear(root: File?): Int {
        if (root == null || !root.isDirectory) return 0
        var removed = 0
        root.listFiles()?.forEach { file ->
            if (file.isFile && file.extension.lowercase() in VoiceRules.ALLOWED_EXTENSIONS) {
                if (runCatching { file.delete() }.getOrDefault(false)) removed++
            }
        }
        return removed
    }

    /**
     * 从一个 SAF 目录导入。
     *
     * 全程不抛：目录被回收、单个文件读失败都只记进 `rejected` / `error`，
     * 设置页据此显示结果，绝不因为一个坏文件把界面搞崩。
     */
    fun importTree(context: Context, treeUri: Uri, root: File): Result {
        // `children` 返回 null = 读失败（见 `SafDocuments.children` 的 KDoc）。
        // 这里换成一句用户能懂的话，**不要**退化成"文件夹里没有音频"。
        val entries = SafDocuments.children(context, treeUri)
            ?: return Result(error = "无法读取该文件夹")
        if (entries.isEmpty()) return Result(error = "文件夹里没有可导入的音频")

        val sized = entries.mapNotNull { entry ->
            val size = runCatching { sizeOf(context, Uri.parse(entry.uri)) }.getOrDefault(0L)
            entry.name to size
        }
        val plan = VoiceRules.planFiles(sized)
        if (plan.accepted.isEmpty()) {
            return Result(rejected = plan.rejected)
        }

        if (!root.isDirectory && !root.mkdirs()) {
            return Result(rejected = plan.rejected, error = "无法创建语音目录")
        }
        val staging = File(root, STAGING)
        staging.deleteRecursively()
        if (!staging.mkdirs() && !staging.isDirectory) {
            return Result(rejected = plan.rejected, error = "无法创建临时目录")
        }

        var imported = 0
        var replaced = 0
        val failed = ArrayList<VoiceRules.Rejected>(plan.rejected)
        for (candidate in plan.accepted) {
            val key = candidate.key ?: continue
            val ext = VoiceRules.extensionOf(candidate.name)
            val target = File(root, "$key.$ext")
            val existed = target.isFile
            val temp = File(staging, "$key.$ext")
            val ok = runCatching {
                val source = entries.firstOrNull { it.name == candidate.name }?.uri ?: return@runCatching false
                context.contentResolver.openInputStream(Uri.parse(source))?.use { input ->
                    temp.outputStream().use { output -> input.copyTo(output) }
                } ?: return@runCatching false
                temp.length() > 0L
            }.getOrElse { error ->
                Log.w(TAG, "copy failed: ${candidate.name} (${error.javaClass.simpleName})")
                false
            }
            if (ok && runCatching { temp.renameTo(target) || (target.delete() && temp.renameTo(target)) }
                    .getOrDefault(false)) {
                // 换扩展名时把旧格式的同 key 文件清掉，避免两份并存
                EXT_ORDER.filter { it != ext }.forEach { other -> File(root, "$key.$other").delete() }
                if (existed) replaced++ else imported++
            } else {
                temp.delete()
                failed += VoiceRules.Rejected(candidate.name, VoiceRules.Reason.EMPTY)
            }
        }
        staging.deleteRecursively()
        return Result(imported = imported, replaced = replaced, rejected = failed)
    }

    private fun sizeOf(context: Context, uri: Uri): Long {
        val projection = arrayOf(DocumentsContract.Document.COLUMN_SIZE)
        return context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else 0L
        } ?: 0L
    }

    private val EXT_ORDER = listOf("ogg", "mp3", "wav")
}