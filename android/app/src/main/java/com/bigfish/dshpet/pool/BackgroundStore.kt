package com.bigfish.dshpet.pool

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.util.UUID

/**
 * 应用背景图的私有化落盘（dsh154）。
 *
 * 用户 2026-10-25 原话：「必须支持 jpg/png/webp 及 gif 动图；必须用 Coil 加载并限制长边
 * 最大 2048px；动图需限制时长防发热；必须自动加半透明深色遮罩保证文字清晰。」
 *
 * 为什么必须复制：SAF 的 content:// 会被系统或 ROM 收回，换机、清数据、挪目录都会让背景变空白；
 * 私有副本（filesDir/background）与应用同生共死。
 *
 * 文件命名 bg-xxxxxxxx.ext：Coil 按路径做缓存，同名覆盖会让用户看到上一张图，换名即失效。
 *
 * 尺寸与时长不在这里管：长边 2048 由 Coil 在解码期限制；动图播满 8 秒停首帧由 PetBackdropLayer
 * 负责。这里只负责扩展名白名单、大小上限、先写临时文件再改名。
 */
object BackgroundStore {

    private const val TAG = "BackgroundStore"

    /** 私有目录名，filesDir/background。PetOptions.backgroundPath 存 background/文件名。 */
    const val DIR = "background"

    /** 单文件上限 24MB。背景是整屏解码，再多没有意义。 */
    const val MAX_BYTES = 24L * 1024 * 1024

    private const val COPY_BUFFER = 64 * 1024

    private val EXTENSIONS = setOf(".jpg", ".jpeg", ".png", ".webp", ".gif")

    private val MIME_EXT = mapOf(
        "image/jpeg" to ".jpg",
        "image/png" to ".png",
        "image/webp" to ".webp",
        "image/gif" to ".gif",
    )

    enum class Failure { NOT_IMAGE, TOO_LARGE, IO }

    /** 导入结果：path 是相对路径（写进 PetOptions），失败时 failure 说明原因。 */
    data class Imported(
        val path: String? = null,
        val failure: Failure? = null,
        val bytes: Long = 0L,
    ) {
        val ok: Boolean get() = path != null
    }

    /** 背景根目录。 */
    fun rootOf(filesDir: File): File = File(filesDir, DIR)

    /**
     * 把 backgroundPath 还原成真实文件；不合法或不存在返回 null。
     *
     * 只认 background/文件名，文件名里不许有路径分隔符或 ..：设置是持久化数据，
     * 被手改成 ../../ 之类不能顺着它读盘。
     */
    fun fileOf(filesDir: File, path: String?): File? {
        val rel = path?.trim().orEmpty()
        val prefix = DIR + "/"
        if (!rel.startsWith(prefix)) return null
        val name = rel.substring(prefix.length)
        if (name.length == 0 || name.length > 96) return null
        if (name.indexOf("..") >= 0) return null
        if (name.indexOf('/') >= 0) return null
        if (name.indexOf(File.separatorChar) >= 0) return null
        val file = File(rootOf(filesDir), name)
        return if (file.isFile) file else null
    }

    /**
     * 扩展名判定（纯函数）：显示名优先，其次 MIME。
     *
     * 显示名优先是因为很多 ROM 对 webp 的 getType() 只给一个笼统的 image 类型甚至 null，
     * 而文件名是用户看得见的东西。
     */
    fun extensionOf(displayName: String?, mime: String?): String? {
        val name = displayName?.trim()?.lowercase().orEmpty()
        val fromName = EXTENSIONS.firstOrNull { name.endsWith(it) }
        if (fromName != null) return normalize(fromName)
        return MIME_EXT[mime?.trim()?.lowercase().orEmpty()]
    }

    private fun normalize(ext: String): String = if (ext == ".jpeg") ".jpg" else ext

    /**
     * 复制 SAF 里选中的一张图进私有目录。阻塞调用，必须在 IO 线程跑。
     *
     * displayName 由调用方已拿到时传入，省一次查询。
     */
    fun import(
        context: Context,
        filesDir: File,
        uri: Uri,
        displayName: String? = null,
    ): Imported {
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        val name = displayName ?: displayNameOf(context, uri)
        val ext = extensionOf(name, mime) ?: return Imported(failure = Failure.NOT_IMAGE)

        val dir = rootOf(filesDir)
        val stem = "bg-" + UUID.randomUUID().toString().take(8)
        val staging = File(dir, stem + ext + ".part")
        try {
            dir.mkdirs()
            val stream = context.contentResolver.openInputStream(uri)
            if (stream == null) {
                // 打开失败也要收尾：`.part` 已经创建过，留着就是一份孤儿文件。
                runCatching { staging.delete() }
                return Imported(failure = Failure.IO)
            }
            var tooLarge = false
            var copied = 0L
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
                return Imported(failure = Failure.TOO_LARGE, bytes = copied)
            }
            if (copied <= 0L) {
                runCatching { staging.delete() }
                return Imported(failure = Failure.IO)
            }
            val target = File(dir, stem + ext)
            if (!staging.renameTo(target)) {
                runCatching { staging.delete() }
                return Imported(failure = Failure.IO, bytes = copied)
            }
            Log.d(TAG, "import ok " + target.name + " bytes=" + copied)
            return Imported(path = DIR + "/" + target.name, bytes = copied)
        } catch (error: Throwable) {
            runCatching { staging.delete() }
            Log.w(TAG, "import failed", error)
            return Imported(failure = Failure.IO, bytes = 0)
        }
    }

    /** 删掉一张背景（换图或移除时调用）。删不掉不抛。 */
    fun remove(filesDir: File, path: String?) {
        fileOf(filesDir, path)?.let { runCatching { it.delete() } }
    }

    /** 清空整个背景目录（应用重置时调用）。 */
    fun clear(filesDir: File) {
        runCatching { rootOf(filesDir).deleteRecursively() }
    }

    private fun displayNameOf(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index < 0) null else cursor.getString(index)
            }
    }.getOrNull()
}
