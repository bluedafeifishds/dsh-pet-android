package com.bigfish.dshpet.skin

import com.bigfish.dshpet.assets.pipeline.AssetLayout
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * `.dshskin.zip` 的 **ZIP 安全层**（P3.2 第二步）。
 *
 * 职责边界：只做"这个压缩包能不能碰"，不解释 manifest 语义（那是 [SkinManifest]）、
 * 不落盘（那是安装层）。三层分开的好处是——安全策略可以在不碰业务代码的情况下收紧，
 * 而且**每一层都能被纯 JVM 单测钉死**。
 *
 * ## 六道闸（顺序即优先级，早失败省 IO）
 * 1. 包体大小 ≤ [Limits.maxZipBytes]
 * 2. 条目数 ≤ [Limits.maxEntries]（防"几十万个小文件"这种慢速炸弹）
 * 3. 每个条目路径 `isSafeRelative`（`..` / 绝对路径 / 反斜杠 / 控制字符 / 空段）
 * 4. 同名条目只能出现一次（后一条会静默覆盖前一条，这是经典绕过手法）
 * 5. 扩展名：**白名单**（webp/png/jpg/jpeg/json/txt）+ **黑名单**（音色/可执行/音频，
 *    命中即拒整包——用户 2026-11-01 拍板："形象包绝不允许夹带私货"）
 * 6. 单条 ≤ [Limits.maxEntryBytes]、解压总量 ≤ [Limits.maxExpandedBytes]、
 *    以及压缩比 ≤ [Limits.maxRatio]（Zip Bomb 的硬墙）
 *
 * 还有一道独立的"根目录 manifest"判定：**必须正好在根**，
 * 藏在子目录里也算 [SkinError.MANIFEST_MISSING]（否则安装层会找不到、或被诱导去解压其它路径）。
 */
class SkinZip(private val file: File) {

    /** 安全阈值。默认值按"形象包 ≤200MB、单文件 ≤32MB、解压 ≤400MB"定，单测里会缩小来验边界。 */
    data class Limits(
        // dsh167 / UB-35：官方 4.4 分卷素材包各 246–255MB，200MB 会把每一卷都拒掉（用户看到"读不出来"）。
        val maxZipBytes: Long = 512L * 1024 * 1024,
        // dsh191：**官方增补卷实测 4358–4600 个条目**（每段动作 241 帧 WebP），4096 会把 extra1~5 全拒掉，
        // 用户看到「包内文件数量超出上限：超过 4096 个条目」——而包本身完全没问题。
        // 真实上界：一卷最多约 4.6k 条目，7 卷合成一个 zip 约 25.4k。所以门槛放在 32k。
        // **防炸弹的主力不是条目数，而是 maxExpandedBytes(400MB) 与压缩比上限**；
        // 条目数只用来挡"几十万个 1 字节文件"那种慢速攻击，32k 足够安全。
        val maxEntries: Int = 32 * 1024,
        val maxEntryBytes: Long = 32L * 1024 * 1024,
        val maxExpandedBytes: Long = 400L * 1024 * 1024,
        /** 压缩比上限：只在解压总量超过 [ratioFloorBytes] 时才判（小文件天然比高，不冤枉）。 */
        val maxRatio: Int = 120,
        val ratioFloorBytes: Long = 16L * 1024 * 1024,
        val maxManifestBytes: Long = 256L * 1024,
    )

    /** 一个条目（目录条目也会出现在报告里，便于调用方知道有目录）。 */
    data class Entry(
        val name: String,
        val expandedBytes: Long,
        val compressedBytes: Long,
    ) {
        val isDirectory: Boolean get() = name.endsWith("/")

        val extension: String get() = AssetLayout.extensionOf(name)
    }

    data class Report(
        val entries: List<Entry>,
        val expandedBytes: Long,
        val manifest: Entry,
    ) {
        /** 真正的素材条目（去掉目录与 manifest）。 */
        val payload: List<Entry> get() = entries.filter { !it.isDirectory && it.name != MANIFEST }
    }

    /**
     * 只读元数据的总检。
     *
     * 不解压任何一个字节（`ZipFile` 读的是 central directory），所以毫秒级，
     * 可以放心在 UI 上一进来就先跑一次。
     */
    fun inspect(limits: Limits = Limits()): SkinResult<Report> {
        if (!file.isFile) return fail(SkinError.IO, "文件不存在：${file.name}")
        val zipBytes = file.length()
        if (zipBytes <= 0L) return fail(SkinError.IO, "空文件")
        if (zipBytes > limits.maxZipBytes) {
            return fail(SkinError.ENTRY_TOO_LARGE, "包体 ${mb(zipBytes)} 超过 ${mb(limits.maxZipBytes)}")
        }

        val zip = try {
            ZipFile(file)
        } catch (e: ZipException) {
            return fail(SkinError.IO, "不是有效的 zip：${e.message.orEmpty()}")
        } catch (t: Throwable) {
            return fail(SkinError.IO, "打不开压缩包：${t.javaClass.simpleName}")
        }

        zip.use { open ->
            val entries = ArrayList<Entry>()
            val seen = HashSet<String>()
            var expanded = 0L
            var manifest: Entry? = null
            var nestedManifest: String? = null

            for (raw in open.entries()) {
                val name = raw.name
                if (name.isBlank()) return fail(SkinError.PATH_UNSAFE, "空条目名")

                val isDir = name.endsWith("/")
                val path = if (isDir) name.dropLast(1) else name
                if (path.isEmpty()) return fail(SkinError.PATH_UNSAFE, "空条目名")
                if (!AssetLayout.isSafeRelative(path)) {
                    return fail(SkinError.PATH_UNSAFE, path.take(120))
                }
                if (!seen.add(path)) {
                    return fail(SkinError.ENTRY_DUPLICATE, path.take(120))
                }
                if (entries.size >= limits.maxEntries) {
                    return fail(SkinError.TOO_MANY_ENTRIES, "超过 ${limits.maxEntries} 个条目")
                }

                val entry = Entry(name = name, expandedBytes = raw.size, compressedBytes = raw.compressedSize)
                if (!isDir) {
                    val ext = entry.extension
                    when {
                        ext.isEmpty() -> return fail(SkinError.ENTRY_EXTENSION, "无扩展名：${path.take(120)}")
                        ext in BLOCKED_EXTENSIONS ->
                            return fail(SkinError.ENTRY_EXTENSION, "夹带 .$ext：${path.take(120)}")
                        ext !in ALLOWED_EXTENSIONS ->
                            return fail(SkinError.ENTRY_EXTENSION, "不认识的 .$ext：${path.take(120)}")
                    }
                    if (raw.size < 0L) return fail(SkinError.IO, "条目大小未知：${path.take(120)}")
                    if (raw.size > limits.maxEntryBytes) {
                        return fail(
                            SkinError.ENTRY_TOO_LARGE,
                            "${path.take(80)} 是 ${mb(raw.size)}，上限 ${mb(limits.maxEntryBytes)}",
                        )
                    }
                    expanded += raw.size
                    if (expanded > limits.maxExpandedBytes) {
                        return fail(
                            SkinError.EXPANDED_TOO_LARGE,
                            "解压后已超 ${mb(limits.maxExpandedBytes)}",
                        )
                    }
                    if (path == MANIFEST) {
                        manifest = entry
                    } else if (path.endsWith("/$MANIFEST")) {
                        nestedManifest = path
                    }
                }
                entries += entry
            }

            val root = manifest ?: return fail(
                SkinError.MANIFEST_MISSING,
                nestedManifest?.let { "只找到 $it，必须在根目录" } ?: "压缩包里没有 manifest.json",
            )

            if (expanded > limits.ratioFloorBytes && zipBytes > 0L) {
                val ratio = expanded / zipBytes
                if (ratio > limits.maxRatio) {
                    return fail(
                        SkinError.EXPANDED_TOO_LARGE,
                        "压缩比 ${ratio}x 超过 ${limits.maxRatio}x（疑似 Zip Bomb）",
                    )
                }
            }

            return SkinResult.Ok(Report(entries, expanded, root))
        }
    }

    /**
     * 读根目录 manifest 的文本。**有上限**——旧代码用无上限的 `readBytes()`，
     * 一个 2GB 的 manifest 就能把进程打死，这条必须在安全层收掉。
     */
    fun readManifest(limits: Limits = Limits()): SkinResult<String> {
        val report = inspect(limits)
        if (report is SkinResult.Fail) return report
        val entry = (report as SkinResult.Ok).value.manifest
        if (entry.expandedBytes > limits.maxManifestBytes) {
            return fail(SkinError.ENTRY_TOO_LARGE, "manifest.json 有 ${mb(entry.expandedBytes)}")
        }
        val bytes = readEntryCapped(entry.name, limits.maxManifestBytes)
        if (bytes is SkinResult.Fail) return bytes
        val text = decodeUtf8((bytes as SkinResult.Ok).value)
        // BOM 必须先剥（decodeUtf8 里已经剥了），再看首个非空白字符是不是 `{` / `[`。
        if (!looksLikeJson(text)) {
            return fail(SkinError.ENTRY_MAGIC, "manifest.json 不是 JSON 文本")
        }
        return SkinResult.Ok(text)
    }

    /**
     * 把一个条目**限量**复制到 [dst]。安装层用它落盘，安全层的闸在这里继续生效：
     * 边写边数，超过 [Limits.maxEntryBytes] 立刻失败（不能只信 central directory 里的大小）。
     */
    fun copyEntry(entry: Entry, dst: File, limits: Limits = Limits()): SkinResult<Long> {
        if (!AssetLayout.isSafeRelative(entry.name) || entry.isDirectory) {
            return fail(SkinError.PATH_UNSAFE, entry.name.take(120))
        }
        dst.parentFile?.mkdirs()
        val zip = try {
            ZipFile(file)
        } catch (t: Throwable) {
            return fail(SkinError.IO, "打不开压缩包：${t.javaClass.simpleName}")
        }
        zip.use { open ->
            val raw = open.getEntry(entry.name) ?: return fail(SkinError.IO, "条目不存在：${entry.name}")
            var written = 0L
            open.getInputStream(raw).use { input ->
                dst.outputStream().use { output ->
                    val buffer = ByteArray(COPY_BUFFER)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        written += read
                        if (written > limits.maxEntryBytes) {
                            return fail(
                                SkinError.ENTRY_TOO_LARGE,
                                "${entry.name.take(80)} 实际超过 ${mb(limits.maxEntryBytes)}",
                            )
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (written != entry.expandedBytes) {
                // central directory 与实际内容不一致：宁可失败，也不要留一个"看起来对"的文件。
                return fail(SkinError.IO, "${entry.name.take(80)} 声明 ${entry.expandedBytes} 实际 $written")
            }
            return SkinResult.Ok(written)
        }
    }

    /**
     * 读条目开头的若干字节（Magic Number 校验用）。
     * 只解压前 [size] 个字节就关流——不会为了验一个文件头把 20MB 的图读进内存。
     */
    fun readHead(entry: Entry, size: Int = 16): SkinResult<ByteArray> {
        if (entry.isDirectory) return fail(SkinError.PATH_UNSAFE, entry.name)
        val zip = try {
            ZipFile(file)
        } catch (t: Throwable) {
            return fail(SkinError.IO, "打不开压缩包")
        }
        zip.use { open ->
            val raw = open.getEntry(entry.name) ?: return fail(SkinError.IO, "条目不存在：${entry.name}")
            val head = ByteArray(size)
            var filled = 0
            open.getInputStream(raw).use { input ->
                while (filled < size) {
                    val read = input.read(head, filled, size - filled)
                    if (read < 0) break
                    filled += read
                }
            }
            return SkinResult.Ok(head.copyOf(filled))
        }
    }

    // ---- 内部 ----------------------------------------------------------------

    private fun readEntryCapped(name: String, cap: Long): SkinResult<ByteArray> {
        val zip = try {
            ZipFile(file)
        } catch (t: Throwable) {
            return fail(SkinError.IO, "打不开压缩包")
        }
        zip.use { open ->
            val raw = open.getEntry(name) ?: return fail(SkinError.IO, "条目不存在：$name")
            val limit = (cap + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val out = ByteArrayOutputStream(minOf(raw.size.coerceAtLeast(0L), 64L * 1024).toInt())
            open.getInputStream(raw).use { input ->
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > cap) return fail(SkinError.ENTRY_TOO_LARGE, "$name 超过 ${mb(cap)}")
                    if (out.size() > limit) break
                }
            }
            return SkinResult.Ok(out.toByteArray())
        }
    }

    private fun decodeUtf8(bytes: ByteArray): String {
        // UTF-8 BOM 在手工编辑过的 manifest 里很常见，不剥掉会让 Json.parse 直接失败。
        val offset = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            3
        } else {
            0
        }
        return String(bytes, offset, bytes.size - offset, Charsets.UTF_8)
    }

    private fun mb(bytes: Long): String = "${bytes / (1024 * 1024)}MB"

    private fun fail(error: SkinError, detail: String = ""): SkinResult.Fail =
        SkinResult.Fail(SkinIssue(error, detail))

    companion object {
        const val MANIFEST = "manifest.json"

        /** 只认这些：帧图、manifest、许可证文本。 */
        val ALLOWED_EXTENSIONS: Set<String> = setOf("webp", "png", "jpg", "jpeg", "json", "txt")

        /**
         * 命中即**整包拒收**的扩展名（用户 2026-11-01："形象包绝不允许夹带私货"）。
         * 音色（onnx/bin）、音频（ogg/mp3/wav/…）、可执行（apk/dex/so/jar/zip）、
         * 以及会被 WebView/浏览器当活动内容解释的 html/js。
         */
        val BLOCKED_EXTENSIONS: Set<String> = setOf(
            "bin", "onnx", "apk", "dex", "so", "jar", "zip",
            "ogg", "mp3", "wav", "flac", "m4a", "aac", "opus", "amr", "mid",
            "ttf", "otf", "woff", "woff2",
            "html", "htm", "js", "mjs", "exe", "dll", "bat", "sh", "py",
        )

        private const val COPY_BUFFER = 32 * 1024

        /**
         * 文件头是否与扩展名相符（Magic Number 校验）。
         *
         * 只给前 N 个字节，够用且零解码；`txt` 不校验内容。
         * 这一条挡住"把 apk 改名成 .webp"这类最省事的绕过。
         */
        fun magicMatches(name: String, head: ByteArray): Boolean = when (AssetLayout.extensionOf(name)) {
            "webp" -> head.size >= 12 &&
                ascii(head, 0) == "RIFF" && ascii(head, 8) == "WEBP"

            "png" -> head.size >= 8 &&
                head[0] == 0x89.toByte() && ascii(head, 1, 3) == "PNG" &&
                head[4] == 0x0D.toByte() && head[5] == 0x0A.toByte() &&
                head[6] == 0x1A.toByte() && head[7] == 0x0A.toByte()

            "jpg", "jpeg" -> head.size >= 3 &&
                head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()

            "json" -> {
                val first = head.firstOrNull { !it.toInt().toChar().isWhitespace() }
                first == '{'.code.toByte() || first == '['.code.toByte()
            }

            "txt" -> true
            else -> false
        }

        private fun ascii(bytes: ByteArray, offset: Int, length: Int = 4): String? {
            if (offset + length > bytes.size) return null
            return String(bytes, offset, length, Charsets.US_ASCII)
        }

        /** 文本版 magic：首个非空白字符是 `{` 或 `[`。 */
        fun looksLikeJson(text: String): Boolean =
            when (text.firstOrNull { !it.isWhitespace() }) {
                '{', '[' -> true
                else -> false
            }
    }
}
