package com.bigfish.dshpet.pool

import android.content.Context
import android.net.Uri
import android.util.Log
import com.bigfish.dshpet.PetOverlayService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 导出词库（dsh126）：把当前状态的台词**导出文本 / 导出语音**，走 SAF（用户自己选保存位置）。
 *
 * 为什么走 SAF 而不是写公共目录：
 * ①Android 11+ 分区存储下写 `/sdcard/xxx` 要 MANAGE_EXTERNAL_STORAGE（会被商店拒）；
 * ②用户明确要求"导出"这类动作必须是**他选路径**，不是我们替他挑一个地方。
 *
 * 两条硬约束：
 * 1. **不把整份数据读进内存**：语音导出是逐条流式拷贝进 zip，一条 30 秒的 WAV 也就几 MB。
 * 2. **导出内容要能独立复原**：文本带 `状态\t条数` 头注释与逐行台词；zip 里的文件名保持
 *    `<台词id>-<随机>.wav`，并附一份 `manifest.json` 说明 id↔文本对应关系——否则导出去的
 *    语音包永远拼不回来（UUID 是唯一权威，id 丢了就再也对不上）。
 */
object PhraseExport {

    private const val TAG = "PhraseExport"
    private const val MIME_TEXT = "text/plain"
    private const val MIME_ZIP = "application/zip"

    fun mimeOf(kind: String): String = if (kind == KIND_ZIP) MIME_ZIP else MIME_TEXT

    const val KIND_TEXT = "text"
    const val KIND_ZIP = "zip"

    /**
     * 给 SAF 的 `CreateDocument(mime)` 用的建议文件名。
     *
     * dsh133（用户 2026-11-15）：「导入文本 .txt 和导出语音 .zip，**不要强制给用户文件加死后缀**，
     * 用户输入什么就是什么，系统内部去处理格式」→ 这里只给"名字"，不带 `.txt`/`.zip`；
     * 用户在系统弹窗里自己写什么就是什么，后缀由他自己决定。
     */
    fun suggestedName(kind: String, stateName: String): String = when (kind) {
        KIND_ZIP -> "${stateName}-语音"
        else -> "${stateName}-台词"
    }

    /**
     * 导出文本：`<状态> / 共 N 条` + 每行一条。
     *
     * 只导**当前状态**（用户在编辑页选中的那个状态），不是全库——用户在哪个页面点导出，
     * 就导哪一页，避免"点了导出却不知道自己导了什么"。
     */
    suspend fun exportText(
        context: Context,
        uri: Uri,
        stateName: String,
        items: List<PhraseItem>,
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val text = buildString {
                appendLine("# 桌宠台词导出 · $stateName · 共 ${items.size} 条")
                appendLine("# 每行一条；带语音的条目在行尾标注 [voice]")
                items.forEach { item ->
                    append(item.text)
                    if (item.hasAudio) append("  [voice]")
                    appendLine()
                }
            }
            context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: error("openOutputStream 返回 null")
            Log.i(TAG, "text exported: $stateName items=${items.size} bytes=${text.toByteArray().size}")
            items.size
        }.onFailure { Log.w(TAG, "text export failed: ${it.javaClass.simpleName}: ${it.message}") }
    }

    /**
     * 导出语音：把有录音的条目打进一个 zip，附 `manifest.json`（id → text → 文件名）。
     *
     * 一个都找不到语音时**返回失败**而不是空 zip —— 空包对用户毫无意义，还容易让他以为
     * "导出成功了但文件是坏的"。
     */
    suspend fun exportZip(
        context: Context,
        uri: Uri,
        filesDir: File,
        stateName: String,
        items: List<PhraseItem>,
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val withAudio = items.filter { it.hasAudio && AudioStore.exists(filesDir, it.audioUri) }
            if (withAudio.isEmpty()) error("no-audio")
            val entries = withAudio.mapNotNull { item ->
                val file = AudioStore.fileOf(filesDir, item.audioUri) ?: return@mapNotNull null
                item to file
            }
            if (entries.isEmpty()) error("no-file")

            context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                ZipOutputStream(out.buffered()).use { zip ->
                    entries.forEach { (item, file) ->
                        zip.putNextEntry(ZipEntry(file.name))
                        file.inputStream().use { it.copyTo(zip, 64 * 1024) }
                        zip.closeEntry()
                    }
                    // manifest 放最后，但 zip 里照样能读；顺序不影响工具解压体验。
                    zip.putNextEntry(ZipEntry("manifest.json"))
                    val manifest = buildString {
                        appendLine("{")
                        appendLine("  \"state\": ${jsonEscape(stateName)},")
                        appendLine("  \"count\": ${entries.size},")
                        appendLine("  \"items\": [")
                        entries.forEachIndexed { index, (item, file) ->
                            append("    {\"id\": ${jsonEscape(item.id)}, ")
                            append("\"text\": ${jsonEscape(item.text)}, ")
                            append("\"file\": ${jsonEscape(file.name)}}")
                            if (index != entries.lastIndex) append(',')
                            appendLine()
                        }
                        appendLine("  ]")
                        appendLine("}")
                    }
                    zip.write(manifest.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            } ?: error("openOutputStream 返回 null")
            Log.i(TAG, "zip exported: $stateName files=${entries.size}")
            entries.size
        }.onFailure { Log.w(TAG, "zip export failed: ${it.message}") }
    }

    /** 极简 JSON 字符串转义（只处理导出用到的这几个字符，不引第三方库）。 */
    private fun jsonEscape(raw: String): String = buildString {
        append('"')
        raw.forEach { c ->
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
    }
}