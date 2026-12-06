package com.bigfish.dshpet.pool

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.util.UUID

/**
 * 图片事件的**私有化落盘与清理**（P3 第 11 条，2026-10-31）。
 *
 * ## 为什么必须复制
 * 用户 2026-10-31 拍板的口径：「显示时优先私有副本 + 提示重新导入，绝对不要强制重选」。
 * SAF 的 tree 授权随时可能被系统/ROM 收回，用户换机、清数据、挪目录都会让
 * `content://` 永久失效；而私有目录里的副本与应用同生共死。
 *
 * ## 两条防线（都只在**导入期**付出代价，显示期零额外成本）
 * 1. **静态图**：长边 > [ImageMedia.MAX_EDGE] 时，在 IO 线程做**单次有界解码**
 *    （`inSampleSize` 先把解码量压到 ≤1.5×上限，再精确缩到 2048）后重编码成无损 WebP。
 *    红线口径：**禁止主线程/显示期**用 BitmapFactory 解全尺寸；导入期这一次是允许的。
 * 2. **动图**：探头部数帧（[ImageMedia.probeFile]）。> 60 帧或画布 > 2048 一律**拒收并计数**，
 *    因为我们没有重编码能力，假装"抽过帧"比拒收更糟；≤10 秒的限制在播放期生效
 *    （[LocalImage.playMs]）。
 *
 * ## 文件命名 = `<8 位 UUID>.<ext>`
 * 与 `AudioStore` 同一条理由：Coil 按 URI/路径做内存缓存，同名覆盖会让用户看到上一张图。
 * 换名 = 缓存天然失效。
 *
 * 所有方法都会阻塞（复制 + 解码），**必须在 IO 线程调用**；失败一律返回结果对象、不抛。
 */
object ImageStore {

    private const val TAG = "ImageStore"

    /** 私有目录下的子目录名；`LocalImage.rel` 就是 `images/<事件>/<文件名>`。 */
    const val DIR = "images"

    /** 单文件上限：动图会被整份解码进内存，静态图要过一次解码，再大不值得冒险。 */
    const val MAX_BYTES = 24L * 1024 * 1024

    /** 单次导入的总量上限：200 张 × 24MB 会吃掉整个私有空间，必须整批刹车。 */
    const val MAX_TOTAL_BYTES = 256L * 1024 * 1024

    private const val COPY_BUFFER = 64 * 1024

    /** 失败原因。交给 UI 变文案，不让界面猜"为什么没成"。 */
    enum class Failure {
        NOT_IMAGE,
        TOO_LARGE,
        TOO_MANY_FRAMES,
        ANIMATED_TOO_LARGE,
        IO,
    }

    /**
     * 导入结果。
     *
     * @param image 成功时是私有副本的元信息；失败为 null
     * @param bytes 实际复制了多少字节（失败时用于诊断）
     */
    data class Imported(
        val image: LocalImage? = null,
        val failure: Failure? = null,
        val bytes: Long = 0L,
    ) {
        val ok: Boolean get() = image != null
    }

    /** 私有图片根目录：`filesDir/images`。 */
    fun rootOf(filesDir: File): File = File(filesDir, DIR)

    /** 某个事件的私有目录：`filesDir/images/<事件 key>`。 */
    fun dirOf(filesDir: File, eventKey: String): File = File(filesDir, "$DIR/$eventKey")

    /**
     * 把用户 SAF 里的一个文件复制进私有目录。
     *
     * @param eventKey 事件 key（`click`/`drag`/…）或全局库用的 `global`
     * @param displayName 枚举阶段已经拿到名字时传进来，省一次 `query`
     */
    fun import(
        context: Context,
        filesDir: File,
        eventKey: String,
        uri: Uri,
        displayName: String? = null,
    ): Imported {
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        val name = displayName ?: displayNameOf(context, uri)
        val ext = ImageMedia.extensionOf(name, mime)
            ?: return Imported(failure = Failure.NOT_IMAGE)

        val dir = dirOf(filesDir, eventKey)
        val stem = UUID.randomUUID().toString().take(8)
        val staging = File(dir, "$stem$ext.part")
        try {
            dir.mkdirs()
            val stream = context.contentResolver.openInputStream(uri)
                ?: return Imported(failure = Failure.IO)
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
            val decision = ImageMedia.decide(ImageMedia.probeFile(staging))
            if (!decision.ok) {
                runCatching { staging.delete() }
                return Imported(failure = failureOf(decision.verdict), bytes = copied)
            }
            val info = decision.info ?: run {
                runCatching { staging.delete() }
                return Imported(failure = Failure.NOT_IMAGE, bytes = copied)
            }
            if (info.animated) {
                // 动图原样保留：重编码会丢掉帧，而我们只做"收/不收"的裁决。
                val target = File(dir, "$stem$ext")
                if (!staging.renameTo(target)) {
                    runCatching { staging.delete() }
                    return Imported(failure = Failure.IO, bytes = copied)
                }
                val image = LocalImage(
                    rel = "$DIR/$eventKey/${target.name}",
                    name = name.orEmpty(),
                    animated = true,
                    frames = info.frames,
                    durationMs = info.durationMs,
                    bytes = copied,
                )
                Log.d(TAG, "import anim ok ${image.rel} frames=${info.frames} ms=${info.durationMs} bytes=$copied")
                return Imported(image = image, bytes = copied)
            }
            // 静态图：先问尺寸，超限才解一次。
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(staging.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                runCatching { staging.delete() }
                return Imported(failure = Failure.NOT_IMAGE, bytes = copied)
            }
            if (maxOf(bounds.outWidth, bounds.outHeight) <= ImageMedia.MAX_EDGE) {
                // 没超限 → 原样保留（零重编码：不丢质量、不丢 EXIF）。
                val target = File(dir, "$stem$ext")
                if (!staging.renameTo(target)) {
                    runCatching { staging.delete() }
                    return Imported(failure = Failure.IO, bytes = copied)
                }
                val image = LocalImage(
                    rel = "$DIR/$eventKey/${target.name}",
                    name = name.orEmpty(),
                    bytes = copied,
                )
                Log.d(TAG, "import static ok ${image.rel} ${bounds.outWidth}x${bounds.outHeight} bytes=$copied")
                return Imported(image = image, bytes = copied)
            }
            return shrinkStatic(dir, stem, staging, bounds.outWidth, bounds.outHeight, name, copied)
        } catch (error: Throwable) {
            runCatching { staging.delete() }
            Log.w(TAG, "import failed: ${error.javaClass.simpleName}")
            return Imported(failure = Failure.IO)
        }
    }

    /**
     * 超限静态图的**单次有界解码**：先 `inSampleSize` 把解码量压到 ≤1.5×上限，
     * 再精确缩到 2048 并写成无损 WebP。
     *
     * 内存峰值 ≈ `(2048×1.5)² × 4B ≈ 28MB`，只在导入这一瞬间存在；不这么做的话
     * 一张 8000×6000 的图单独解码就要 190MB，必 OOM。
     */
    private fun shrinkStatic(
        dir: File,
        stem: String,
        staging: File,
        width: Int,
        height: Int,
        name: String?,
        copied: Long,
    ): Imported {
        val sample = ImageMedia.decodeSample(width, height)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = runCatching { BitmapFactory.decodeFile(staging.absolutePath, options) }
            .getOrNull()
        if (decoded == null) {
            runCatching { staging.delete() }
            return Imported(failure = Failure.NOT_IMAGE, bytes = copied)
        }
        val (tw, th) = ImageMedia.targetSize(width, height)
        val scaled = runCatching {
            if (decoded.width == tw && decoded.height == th) {
                decoded
            } else {
                Bitmap.createScaledBitmap(decoded, tw, th, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            }
        }.getOrNull()
        if (scaled == null) {
            runCatching { decoded.recycle() }
            runCatching { staging.delete() }
            return Imported(failure = Failure.IO, bytes = copied)
        }
        val target = File(dir, "$stem.webp")
        val out = File(dir, "$stem.webp.part")
        val written = runCatching {
            out.outputStream().use { sink ->
                scaled.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, sink)
            }
        }.getOrDefault(false)
        runCatching { scaled.recycle() }
        runCatching { staging.delete() }
        if (!written || !out.renameTo(target)) {
            runCatching { out.delete() }
            return Imported(failure = Failure.IO, bytes = copied)
        }
        val image = LocalImage(
            rel = "$DIR/${dir.name}/${target.name}",
            name = name.orEmpty(),
            bytes = target.length(),
        )
        Log.d(TAG, "import shrink ok ${image.rel} ${width}x${height} -> ${tw}x${th} sample=$sample")
        return Imported(image = image, bytes = image.bytes)
    }

    /**
     * 相对路径 → 真实文件，**做完路径安全校验**再给。
     *
     * 与 `AudioStore.fileOf` 同一套三条拒绝规则（外部 scheme / 绝对路径 / `..`），
     * 外加"必须以 `images/` 开头"的纵深防御：有人往 `rel` 里塞了
     * `interaction/PhrasePool.json` 时，清理逻辑也不会去删配置文件。
     */
    fun fileOf(filesDir: File, relative: String?): File? {
        if (relative.isNullOrBlank()) return null
        val rel = relative.trim()
        if (rel.contains("://")) return null
        if (rel.startsWith("/") || rel.startsWith("\\")) return null
        if (rel.contains("..")) return null
        if (!rel.startsWith("$DIR/")) return null
        return runCatching {
            val root = rootOf(filesDir).canonicalFile
            val file = File(filesDir, rel).canonicalFile
            if (file.path.startsWith(root.path + File.separator)) file else null
        }.getOrNull()
    }

    fun exists(filesDir: File, relative: String?): Boolean =
        fileOf(filesDir, relative)?.let { it.isFile && it.length() > 0L } == true

    /**
     * 把一张**已有私有副本**按字节原样复制到 [eventKey] 目录下的新文件（dsh259 / 157）。
     *
     * ## 为什么单独开一条，不复用 [import] / [shrinkStatic]
     * 复制要满足两件事：①**逐字节相等**（证明"没有重编码、没有有损"）；
     * ②**体积可精确预告**（界面要告诉用户"会多占约 X"，重编码后的体积不可预测，那句话就成了骗人）。
     * `import` 的收编逻辑会重编码静态图为 webp —— 那是有损且不可预告的，所以这里只做 `copyTo`。
     *
     * @return 新的 [LocalImage]（`rel` 指向新文件；`name`/`animated`/`frames`/`durationMs` 沿用源，
     *   `bytes` 取新文件实际长度）；源文件不存在/为空 ⇒ `null`（调用方计为"坏引用"）。
     */
    fun copyToNewRel(filesDir: File, source: LocalImage, eventKey: String): LocalImage? {
        val src = fileOf(filesDir, source.rel) ?: return null
        if (!src.isFile || src.length() <= 0L) return null
        val dir = dirOf(filesDir, eventKey)
        return runCatching {
            dir.mkdirs()
            val ext = src.name.substringAfterLast('.', "")
            val suffix = ext.ifEmpty { "webp" }
            var attempts = 0
            var target = File(dir, "${UUID.randomUUID().toString().take(8)}.$suffix")
            while (target.exists() && attempts < 8) {
                attempts++
                target = File(dir, "${UUID.randomUUID().toString().take(8)}.$suffix")
            }
            src.copyTo(target, overwrite = false)
            source.copy(
                rel = "$DIR/$eventKey/${target.name}",
                bytes = target.length(),
            )
        }.getOrNull()
    }

    fun delete(filesDir: File, relative: String?): Boolean {
        val file = fileOf(filesDir, relative) ?: return false
        return runCatching { file.isFile && file.delete() }.getOrDefault(false)
    }

    /**
     * 某个事件重新导入后的孤儿清理：目录里不在 [keep] 中的文件全删。
     *
     * 只认相对路径，不按文件名比对：文件名是随机段，重跑一次导入必然全变。
     * 返回删掉的条数，方便 dump/日志对账。
     */
    fun pruneEvent(filesDir: File, eventKey: String, keep: Set<String>): Int {
        val dir = dirOf(filesDir, eventKey)
        val files = dir.listFiles() ?: return 0
        var removed = 0
        for (file in files) {
            val rel = "$DIR/$eventKey/${file.name}"
            if (rel in keep) continue
            if (runCatching { file.isFile && file.delete() }.getOrDefault(false)) removed++
        }
        return removed
    }

    /**
     * 全量孤儿清理：私有目录里所有不在 [keep] 的文件删掉（换目录、清配置时用）。
     *
     * 空目录顺手删掉，避免 `images/click/` 这种壳子越积越多。
     */
    fun pruneAll(filesDir: File, keep: Set<String>): Int {
        val root = rootOf(filesDir)
        val events = root.listFiles() ?: return 0
        var removed = 0
        for (eventDir in events) {
            if (!eventDir.isDirectory) {
                val rel = "$DIR/${eventDir.name}"
                if (rel !in keep && runCatching { eventDir.delete() }.getOrDefault(false)) removed++
                continue
            }
            val children = eventDir.listFiles() ?: continue
            for (file in children) {
                val rel = "$DIR/${eventDir.name}/${file.name}"
                if (rel in keep) continue
                if (runCatching { file.isFile && file.delete() }.getOrDefault(false)) removed++
            }
            if (eventDir.listFiles()?.isEmpty() == true) runCatching { eventDir.delete() }
        }
        return removed
    }

    // ---- 内部 ----------------------------------------------------------------

    private fun failureOf(verdict: ImageMedia.Verdict): Failure = when (verdict) {
        ImageMedia.Verdict.OK -> Failure.IO
        ImageMedia.Verdict.NOT_IMAGE -> Failure.NOT_IMAGE
        ImageMedia.Verdict.TOO_MANY_FRAMES -> Failure.TOO_MANY_FRAMES
        ImageMedia.Verdict.ANIMATED_TOO_LARGE -> Failure.ANIMATED_TOO_LARGE
    }

    private fun displayNameOf(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
            }
    }.getOrNull()
}
