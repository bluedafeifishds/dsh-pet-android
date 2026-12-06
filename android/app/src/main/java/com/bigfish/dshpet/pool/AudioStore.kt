package com.bigfish.dshpet.pool

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * 台词配套录音的**落盘与清理**（P4.5 第 6 条，导入侧）。
 *
 * ## 为什么是"复制"而不是"存 URI"
 * 用户 2026-10-31 原话：「SAF 的授权随时可能失效，这是安卓的常识」。
 * 所以选完文件立刻**整份复制**进 `filesDir/audio/`，池子里只留**相对路径**。
 * 播放时 `VoiceResolver.resolveLocal` 从 `filesDir` 还原成真实文件，全程不碰 SAF。
 *
 * ## 文件名 = `<itemId>-<8 位随机><扩展名>`
 * 前缀用条目 id：id 永不变（见 [PhraseItem]），"这条台词的录音"永远能顺着 id 找回来。
 * 后缀带随机段是**为了绕开播放器的解码缓存**：[com.bigfish.dshpet.voice.VoicePlayer]
 * 按**绝对路径**缓存 sampleId 与 `failed`。若重绑时同名覆盖，用户听到的还是上一版录音，
 * 甚至一个曾经坏掉的路径会**永远被判坏**。换名 = 缓存天然失效，比在播放器里加版本号可靠。
 *
 * ## 三条硬上限（不是洁癖，是 SoundPool 的物理限制）
 * SoundPool 会把**整个文件解码成 PCM 常驻内存**，不是流式播放：
 * ①单文件 ≤ [MAX_BYTES]（8MB）；②时长 ≤ [MAX_SECONDS]（30 秒）；
 * ③复制全程 64KB 流式，绝不 `readBytes()` 一把梭——用户选到 100MB 音频也不该让 App 涨到 100MB。
 *
 * 所有方法都能在主线程调（内部自己切 IO），失败一律**返回结果对象、不抛异常**。
 */
object AudioStore {

    private const val TAG = "AudioStore"

    /** 私有目录下的子目录名；`audioUri` 就是 `audio/<文件名>`。 */
    const val DIR = "audio"

    /** 单文件上限：解码后的 PCM 会常驻，超过这个量级不值得冒 OOM 的险。 */
    const val MAX_BYTES = 8L * 1024 * 1024

    /** 单条时长上限（秒）。台词是一句话，不该是一整首歌。 */
    const val MAX_SECONDS = 30

    /** 复制缓冲：64KB。小到不占内存，大到不至于每读几次就一次系统调用。 */
    private const val COPY_BUFFER = 64 * 1024

    /** 认得的扩展名（mime 缺失时靠它兜底判断"这是不是音频"）。 */
    private val ALLOWED_EXT = setOf("mp3", "wav", "ogg", "m4a", "aac", "flac", "opus", "amr", "3gp")

    /** 失败原因。交给 UI 变文案，别让界面去猜"为什么没成"。 */
    enum class Failure { NOT_AUDIO, TOO_LARGE, TOO_LONG, IO }

    /**
     * 导入结果。
     *
     * @param relative 成功时是私有相对路径（`audio/<id>-<rand>.mp3`）；失败为 null
     * @param bytes 实际复制了多少字节（失败时用于诊断，也方便用户判断"是不是选错文件了"）
     */
    data class Imported(
        val relative: String? = null,
        val failure: Failure? = null,
        val bytes: Long = 0L,
    ) {
        val ok: Boolean get() = relative != null
    }

    /** 私人音频目录：`filesDir/audio`。 */
    fun dirOf(filesDir: File): File = File(filesDir, DIR)

    /**
     * 把用户通过 SAF 选中的音频复制进私有目录。
     *
     * **刻意不 `takePersistableUriPermission`**：我们复制完就不再需要那个授权，
     * 留着只会在系统里攒一堆随时失效的授权项（也省得用户以为"绑定的是那个文件夹"）。
     *
     * @param itemId 台词条目 id（文件名前缀），见 [PhraseItem.id]
     */
    suspend fun import(
        context: Context,
        filesDir: File,
        uri: Uri,
        itemId: String,
    ): Imported = withContext(Dispatchers.IO) {
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        val ext = extensionOf(displayNameOf(context, uri), mime)
            ?: return@withContext Imported(failure = Failure.NOT_AUDIO)

        val dir = dirOf(filesDir)
        val name = "$itemId-${UUID.randomUUID().toString().take(8)}$ext"
        val target = File(dir, name)
        val staging = File(dir, "$name.part")
        try {
            dir.mkdirs()
            var copied = 0L
            var tooLarge = false
            val stream = context.contentResolver.openInputStream(uri)
                ?: return@withContext Imported(failure = Failure.IO)
            stream.use { source ->
                staging.outputStream().use { sink ->
                    val buffer = ByteArray(COPY_BUFFER)
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        copied += read
                        if (copied > MAX_BYTES) {
                            tooLarge = true
                            break
                        }
                        sink.write(buffer, 0, read)
                    }
                }
            }
            if (tooLarge) {
                runCatching { staging.delete() }
                return@withContext Imported(failure = Failure.TOO_LARGE, bytes = copied)
            }
            if (copied <= 0L) {
                runCatching { staging.delete() }
                return@withContext Imported(failure = Failure.IO)
            }
            // 时长在这里拦：字节数管不住"小体积但很长"的压缩音频（mp3 128kbps 8MB≈8 分钟，
            // 解码成 PCM 要 30MB+），而 SoundPool 是全解码常驻。
            val seconds = secondsOf(staging)
            if (seconds != null && seconds > MAX_SECONDS) {
                runCatching { staging.delete() }
                return@withContext Imported(failure = Failure.TOO_LONG, bytes = copied)
            }
            // staging -> 正式名：先写 .part 再 rename，中途被杀不会留下半个音频文件。
            if (!staging.renameTo(target)) {
                runCatching { staging.delete() }
                return@withContext Imported(failure = Failure.IO, bytes = copied)
            }
            Log.d(TAG, "import ok $name bytes=$copied seconds=$seconds")
            Imported(relative = "$DIR/$name", bytes = copied)
        } catch (error: Throwable) {
            runCatching { staging.delete() }
            Log.w(TAG, "import failed: ${error.javaClass.simpleName}")
            Imported(failure = Failure.IO)
        }
    }

    /**
     * 相对路径 → 真实文件，**做完路径安全校验**再给。
     *
     * 三条拒绝规则：外部 scheme、绝对路径、`..`；另外要求以 `audio/` 开头——
     * 这条是"纵深防御"：即便某天有人往 `audioUri` 里塞了 `interaction/PhrasePool.json`，
     * 清理逻辑也不会去删配置文件。
     */
    fun fileOf(filesDir: File, relative: String?): File? {
        if (relative.isNullOrBlank()) return null
        val rel = relative.trim()
        if (rel.contains("://")) return null
        if (rel.startsWith("/") || rel.startsWith("\\")) return null
        if (rel.contains("..")) return null
        if (!rel.startsWith("$DIR/")) return null
        return runCatching {
            val root = dirOf(filesDir).canonicalFile
            val file = File(filesDir, rel).canonicalFile
            if (file.path.startsWith(root.path + File.separator)) file else null
        }.getOrNull()
    }

    /** 录音是否还在（UI 用它区分「已绑定」与「文件已丢失」）。 */
    fun exists(filesDir: File, relative: String?): Boolean =
        fileOf(filesDir, relative)?.let { it.isFile && it.length() > 0L } == true

    /**
     * 把 TTS 合成出来的 WAV 字节落盘（dsh125），返回 `audio/<文件名>`。
     *
     * 命名规则与 [import] 完全一致：`<itemId>-<8 位随机>.wav` —— 前缀是台词 UUID（**永不变**），
     * 后缀随机是为了让播放器的解码缓存天然失效（覆盖同名文件会听到上一版）。
     *
     * 三条与 import 相同的上限照旧：≤ [MAX_BYTES]、时长 ≤ [MAX_SECONDS]（按 16bit 单声道 44.1k 粗算）、
     * 先写 `.part` 再 rename，半路被杀不会留下半个 WAV。
     */
    fun writeWav(filesDir: File, itemId: String, bytes: ByteArray): String? {
        if (bytes.size < 44) return null
        if (bytes.size > MAX_BYTES) return null
        // 44 字节头 + 每秒 32000 字节（16kHz/16bit/单声道）保守估时长。
        val seconds = (bytes.size - 44) / 32_000.0
        if (seconds > MAX_SECONDS) return null
        val dir = dirOf(filesDir)
        if (!dir.mkdirs() && !dir.isDirectory) return null
        val name = "$itemId-${UUID.randomUUID().toString().take(8)}.wav"
        val target = File(dir, name)
        val staging = File(dir, "$name.part")
        return runCatching {
            staging.writeBytes(bytes)
            if (!staging.renameTo(target)) {
                staging.delete()
                return null
            }
            "$DIR/$name"
        }.getOrNull()
    }

    /** 删掉一条录音；返回是否真的删掉了。文件已不在也返回 false（幂等，不算错）。 */
    fun delete(filesDir: File, relative: String?): Boolean {
        val file = fileOf(filesDir, relative) ?: return false
        return runCatching { file.isFile && file.delete() }.getOrDefault(false)
    }

    /**
     * 台词被删除（或在编辑弹窗里被清掉）后的**孤儿录音清理**。
     *
     * 只认"id 消失了"这一种判据，不按文本比对：文本可以重复，id 不会。
     * 放在主线程之外调用；返回删掉的条数，方便 dump/日志对账。
     */
    fun prune(filesDir: File, before: List<PhraseItem>, after: List<PhraseItem>): Int {
        val kept = after.mapTo(mutableSetOf()) { it.id }
        var removed = 0
        for (item in before) {
            if (item.id in kept) continue
            if (delete(filesDir, item.audioUri)) removed++
        }
        return removed
    }

    // ---- 内部 ----------------------------------------------------------------

    /** 扩展名：优先用文件名（最可信），没有再用 mime 推。两者都不像音频 → null。 */
    private fun extensionOf(displayName: String?, mime: String?): String? {
        val ext = displayName?.substringAfterLast('.', "")?.lowercase().orEmpty()
        if (ext in ALLOWED_EXT) return ".$ext"
        val type = mime?.lowercase() ?: return null
        if (!type.startsWith("audio/")) return null
        return when {
            type.contains("mpeg") || type.contains("mp3") -> ".mp3"
            type.contains("m4a") || type.contains("mp4") || type.contains("aac") -> ".m4a"
            type.contains("ogg") || type.contains("opus") -> ".ogg"
            type.contains("flac") -> ".flac"
            type.contains("amr") -> ".amr"
            else -> ".wav"
        }
    }

    private fun displayNameOf(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
            }
    }.getOrNull()

    /** 读时长（秒）；读不出来返回 null（此时只靠字节上限兜底，不因此拒收）。 */
    private fun secondsOf(file: File): Long? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val millis = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
            millis?.let { (it + 999L) / 1000L }
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrNull()
}