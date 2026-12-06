package com.bigfish.dshpet.assets.pipeline

import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.arrayField
import com.bigfish.dshpet.pool.doubleField
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.pool.stringField
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.zip.ZipFile

/**
 * 素材包导入（P3.2 主路径）：**零解码**，只做结构校验 + 按需取帧 + 原子落盘。
 *
 * ## 为什么不需要转码
 * 4.4 素材包本身就已经是 `webp 帧序列 + part.json + manifest.json`（1418MB / 7 个分卷），
 * 上游桌面管线已经把 webm 转好了。所以这里既不碰 MediaCodec 也不碰 Bitmap，
 * 全程只是**字节搬运**——这是内存能压在 KB 级而不是 212MB 的根本原因。
 *
 * ## 三条红线（用户 2026-10-31）
 * 1. **零拷贝**：目录源走 [FileChannel.transferTo]；zip 源无法零拷贝（deflate 必须解压），
 *    用 `InputStream.transferTo` 直连，且**绝不解码成 Bitmap**。实际走到哪条记在
 *    [ImportResult.copyMode] 里，不靠猜。
 * 2. **原子替换**：全部在 `.staging/<id>` 内完成，成功后整目录 `renameTo` 到目标。
 * 3. **异常兜底**：任何异常（IO / 空间不足 / 用户取消）都在 `finally` 里
 *    `deleteRecursively()` 清空 staging，绝不留半截残骸。
 *
 * ## 与 `ImportFrameBudget` 的配合
 * 每个 clip 独立算预算：241 帧 @24fps 640×360 会被夹到 60 帧（52.7MB 安全线），
 * 超出的帧**根本不复制**（求 `pickFrames` 的下标），而不是先拷 241 帧再删——
 * 后者会让 staging 峰值翻 4 倍，正是要避免的。
 */
class FramePackImporter(private val filesDir: File) {

    /** 导入源：已解压目录或 zip。 */
    sealed interface PackSource {
        val label: String

        data class Dir(val root: File) : PackSource {
            override val label: String get() = root.name
        }

        data class Zip(val file: File) : PackSource {
            override val label: String get() = file.name
        }
    }

    /** 实际使用的复制通道，供验收（不靠猜）。 */
    enum class CopyMode { CHANNEL, STREAM, MIXED }

    data class ImportedClip(
        val name: String,
        val category: String,
        /** 相对 characterRoot 的目录，形如 `frames/idle/待机呼吸休闲`。 */
        val dir: String,
        val sourceFrames: Int,
        val keptFrames: Int,
        val fps: Double,
        val bytes: Long,
        val droppedBy: ImportFrameBudget.DropReason,
        /** 关键帧间隔（原包 `key_every`）；写进落盘 manifest 供 LRU 用。 */
        val keyEvery: Int = 0,
    )

    data class ImportResult(
        val characterId: String,
        val root: File,
        val clips: List<ImportedClip>,
        val totalBytes: Long,
        val elapsedMs: Long,
        val copyMode: CopyMode,
        val heapPeakBytes: Long,
        /** 因超过序列帧上限（1500 帧 / 60 秒）被整段拒收的 clip 名；不静默丢。 */
        val skipped: List<String> = emptyList(),
    )

    sealed interface Progress {
        data class Part(val index: Int, val total: Int, val label: String) : Progress
        data class Clip(
            val name: String,
            val index: Int,
            val total: Int,
            val done: Int,
            val frames: Int,
            val bytes: Long,
        ) : Progress
    }

    /**
     * 导入一个形象的**全部**分卷。
     *
     * @param sources 分卷列表（core + extra1..6）。每个分卷各自带 part.json。
     * @param characterId 目标形象 id（调用方负责保证唯一，导入分享包时用新 UUID）
     * @return 成功后 [ImportResult.root] 已存在且完整；失败抛异常且**不留任何目录**
     */
    fun import(
        sources: List<PackSource>,
        characterId: String,
        onProgress: (Progress) -> Unit = {},
    ): ImportResult {
        require(sources.isNotEmpty()) { "no sources" }
        require(AssetLayout.isSafeRelative(characterId)) { "bad characterId: $characterId" }

        val startedAt = System.currentTimeMillis()
        val staging = AssetLayout.characterStaging(filesDir, characterId)
        val target = AssetLayout.characterRoot(filesDir, characterId)

        staging.deleteRecursively()
        if (!staging.mkdirs()) error("cannot create staging: ${staging.path}")

        var zipInUse = false
        var dirInUse = false
        val imported = mutableListOf<ImportedClip>()
        val skipped = mutableListOf<String>()
        var heapPeak = currentHeapUsed()

        try {
            val parts = collectParts(sources) { zipInUse = zipInUse || it == CopyMode.STREAM; dirInUse = dirInUse || it == CopyMode.CHANNEL }
            require(parts.isNotEmpty()) { "no part.json found in sources" }

            val first = parts.first()
            val body = first.bodyBox
            val head = first.headBox
            // 形象包红线：两个 box 必填，缺失即拒绝整包（审查文档 v1.1）
            requireBox("body_box", body)
            requireBox("head_box", head)

            val allClips = parts.flatMap { p -> p.clips.map { p to it } }
            require(allClips.isNotEmpty()) { "no clips" }

            for ((index, entry) in allClips.withIndex()) {
                val (part, clip) = entry
                requireSegment("clip.name", clip.name)
                requireSegment("clip.category", clip.category)

                val plan = ImportFrameBudget.plan(
                    frames = clip.frames,
                    fps = part.fps,
                    width = part.canvasWidth,
                    height = part.canvasHeight,
                    // 4.4 素材包是**专业序列帧**：60 秒 / 1500 帧，且禁止截断抽帧
                    profile = ImportFrameBudget.Profile.FRAME_SEQUENCE,
                )
                if (plan.rejected) {
                    // 用户红线：序列帧绝不截断。超限就整段拒收并记账，让用户看见少了哪段
                    skipped += clip.name
                    continue
                }
                val keep = ImportFrameBudget.pickFrames(plan, clip.frames)
                val outDirRel = "${AssetLayout.FRAME_DIR}/${clip.category}/${clip.name}"
                val outDir = AssetLayout.clipDir(staging, outDirRel)
                if (!outDir.isDirectory && !outDir.mkdirs()) error("mkdirs failed: ${outDir.path}")

                var bytes = 0L
                for ((outIndex, srcIndex) in keep.withIndex()) {
                    val dst = AssetLayout.frameFile(outDir, outIndex + 1)
                    bytes += part.copyFrame(clip, srcIndex, dst)
                    if ((outIndex + 1) % 10 == 0 || outIndex == keep.lastIndex) {
                        onProgress(Progress.Clip(clip.name, index, allClips.size, outIndex + 1, keep.size, bytes))
                    }
                    heapPeak = maxOf(heapPeak, currentHeapUsed())
                }

                imported += ImportedClip(
                    name = clip.name,
                    category = clip.category,
                    dir = outDirRel,
                    sourceFrames = clip.frames,
                    keptFrames = keep.size,
                    fps = plan.playbackFps,
                    bytes = bytes,
                    droppedBy = plan.droppedBy,
                    keyEvery = clip.keyEvery,
                )
            }

            // manifest 最后写：它是"这份包完整"的标志，写完就 rename
            writeManifest(staging, characterId, first, imported)

            target.deleteRecursively()
            target.parentFile?.mkdirs()
            if (!staging.renameTo(target)) error("rename staging -> target failed")

            val mode = when {
                zipInUse && dirInUse -> CopyMode.MIXED
                zipInUse -> CopyMode.STREAM
                else -> CopyMode.CHANNEL
            }
            return ImportResult(
                characterId = characterId,
                root = target,
                clips = imported,
                totalBytes = imported.sumOf { it.bytes },
                elapsedMs = System.currentTimeMillis() - startedAt,
                copyMode = mode,
                heapPeakBytes = heapPeak,
                skipped = skipped.toList(),
            )
        } catch (t: Throwable) {
            // 红线 3：任何失败都清场，绝不留半截残骸
            staging.deleteRecursively()
            throw t
        } finally {
            // 双保险：正常路径下 staging 已被 rename 走（不存在），异常路径已删。
            // 但如果 rename 之后又出问题，这里兜住。
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    // ---- 源解析 ---------------------------------------------------------------

    private class ClipInfo(
        val name: String,
        val category: String,
        val frames: Int,
        val part: String,
        /** 真实包的关键帧间隔（如 12）；0 = 未声明。 */
        val keyEvery: Int = 0,
    )

    private abstract class PartInfo(
        val label: String,
        val clips: List<ClipInfo>,
        val fps: Double,
        val canvasWidth: Int,
        val canvasHeight: Int,
        val bodyBox: List<Int>,
        val headBox: List<Int>,
    ) {
        /** 把一个源帧复制到 dst，返回写入字节数。 */
        abstract fun copyFrame(clip: ClipInfo, srcIndex: Int, dst: File): Long
        abstract fun close()
    }

    private fun collectParts(
        sources: List<PackSource>,
        onMode: (CopyMode) -> Unit,
    ): List<PartInfo> = sources.mapIndexed { i, source ->
        when (source) {
            is PackSource.Dir -> {
                onMode(CopyMode.CHANNEL)
                dirPart(source)
            }

            is PackSource.Zip -> {
                onMode(CopyMode.STREAM)
                zipPart(source)
            }
        }
    }

    private fun dirPart(source: PackSource.Dir): PartInfo {
        val partJson = File(source.root, "part.json")
        require(partJson.isFile) { "missing part.json in ${source.label}" }
        val manifestJson = File(source.root, "manifest.json")
        val meta = parseMeta(partJson.readText(Charsets.UTF_8), manifestJson.takeIf { it.isFile }?.readText(Charsets.UTF_8))
        return object : PartInfo(source.label, meta.clips, meta.fps, meta.canvasW, meta.canvasH, meta.bodyBox, meta.headBox) {
            override fun copyFrame(clip: ClipInfo, srcIndex: Int, dst: File): Long {
                // 原包目录结构是 anim/<category>/<name>/f_0001.webp
                val src = File(source.root, "anim/${clip.category}/${clip.name}/${AssetLayout.frameName(srcIndex)}")
                require(src.isFile) { "missing frame: ${src.path}" }
                copyChannel(src, dst)
                return dst.length()
            }

            override fun close() = Unit
        }
    }

    private fun zipPart(source: PackSource.Zip): PartInfo {
        val zip = ZipFile(source.file)
        val partText = readZipText(zip, "part.json") ?: run { zip.close(); error("missing part.json in ${source.label}") }
        val manifestText = readZipText(zip, "manifest.json")
        val meta = parseMeta(partText, manifestText)
        return object : PartInfo(source.label, meta.clips, meta.fps, meta.canvasW, meta.canvasH, meta.bodyBox, meta.headBox) {
            override fun copyFrame(clip: ClipInfo, srcIndex: Int, dst: File): Long {
                val entryName = "anim/${clip.category}/${clip.name}/${AssetLayout.frameName(srcIndex)}"
                val entry = zip.getEntry(entryName) ?: error("missing entry: $entryName")
                dst.parentFile?.mkdirs()
                zip.getInputStream(entry).use { input ->
                    dst.outputStream().use { output -> input.transferTo(output) }
                }
                return dst.length()
            }

            override fun close() {
                runCatching { zip.close() }
            }
        }
    }

    private data class Meta(
        val clips: List<ClipInfo>,
        val fps: Double,
        val canvasW: Int,
        val canvasH: Int,
        val bodyBox: List<Int>,
        val headBox: List<Int>,
    )

    private fun parseMeta(partText: String, manifestText: String?): Meta {
        val root = Json.parse(partText)
        val canvas = ints(root.field("canvas"))
        val clips = root.arrayField("clips").map { node ->
            ClipInfo(
                name = node.stringField("name") ?: error("clip missing name"),
                category = node.stringField("category") ?: "misc",
                frames = node.doubleField("frames", 0.0).toInt(),
                part = node.stringField("part") ?: "",
                keyEvery = node.doubleField("key_every", 0.0).toInt().coerceAtLeast(0),
            )
        }
        val manifest = manifestText?.let { Json.parse(it) }
        return Meta(
            clips = clips,
            fps = root.doubleField("fps", 24.0).takeIf { it > 0 } ?: 24.0,
            canvasW = canvas.getOrElse(0) { 640 },
            canvasH = canvas.getOrElse(1) { 360 },
            bodyBox = ints(manifest?.field("body_box") ?: root.field("body_box")),
            headBox = ints(manifest?.field("head_box") ?: root.field("head_box")),
        )
    }

    private fun readZipText(zip: ZipFile, name: String): String? {
        val entry = zip.getEntry(name) ?: return null
        return zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    // ---- 复制 ----------------------------------------------------------------

    /**
     * 真零拷贝：两个 FileChannel 之间走内核 sendfile，用户态不中转。
     *
     * `transferTo` 在部分平台上可能一次只搬一部分（返回值 < 请求值），
     * 所以必须循环到搬完，不能调一次就当作成功。
     */
    private fun copyChannel(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        FileChannel.open(src.toPath(), StandardOpenOption.READ).use { input ->
            FileChannel.open(
                dst.toPath(),
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING,
            ).use { output ->
                val size = input.size()
                var position = 0L
                while (position < size) {
                    val moved = input.transferTo(position, size - position, output)
                    if (moved <= 0L) break
                    position += moved
                }
                check(position == size) { "short copy: $position/$size for ${src.name}" }
            }
        }
    }

    // ---- manifest -------------------------------------------------------------

    private fun writeManifest(staging: File, characterId: String, meta: PartInfo, clips: List<ImportedClip>) {
        val value = JsonValue.Obj(
            linkedMapOf(
                "schema" to JsonValue.Num(1.0),
                "id" to JsonValue.Str(characterId),
                "canvas" to JsonValue.Arr(
                    listOf(JsonValue.Num(meta.canvasWidth.toDouble()), JsonValue.Num(meta.canvasHeight.toDouble())),
                ),
                "fps" to JsonValue.Num(meta.fps),
                "body_box" to JsonValue.Arr(meta.bodyBox.map { JsonValue.Num(it.toDouble()) }),
                "head_box" to JsonValue.Arr(meta.headBox.map { JsonValue.Num(it.toDouble()) }),
                "clips" to JsonValue.Arr(
                    clips.map { c ->
                        JsonValue.Obj(
                            linkedMapOf(
                                "name" to JsonValue.Str(c.name),
                                "category" to JsonValue.Str(c.category),
                                "dir" to JsonValue.Str(c.dir),
                                "frames" to JsonValue.Num(c.keptFrames.toDouble()),
                                "fps" to JsonValue.Num(c.fps),
                                "source_frames" to JsonValue.Num(c.sourceFrames.toDouble()),
                                "key_every" to JsonValue.Num(c.keyEvery.toDouble()),
                            ),
                        )
                    },
                ),
            ),
        )
        val file = File(staging, AssetLayout.MANIFEST)
        file.writeText(Json.write(value), Charsets.UTF_8)
    }

    // ---- 校验小工具 -----------------------------------------------------------

    private fun requireBox(name: String, box: List<Int>) {
        require(box.size == 4) { "$name must have 4 values, got ${box.size}" }
        require(box[0] < box[2] && box[1] < box[3]) { "$name invalid: $box" }
    }

    private fun requireSegment(name: String, value: String) {
        require(value.isNotBlank()) { "$name blank" }
        require(!value.contains('/') && !value.contains('\\')) { "$name contains separator: $value" }
        require(value != "." && value != "..") { "$name traversal: $value" }
        require(value.length <= 64) { "$name too long: ${value.length}" }
    }

    private fun ints(node: JsonValue?): List<Int> =
        (node as? JsonValue.Arr)?.items?.mapNotNull { (it as? JsonValue.Num)?.value?.toInt() } ?: emptyList()

    private fun currentHeapUsed(): Long {
        val runtime = Runtime.getRuntime()
        return runtime.totalMemory() - runtime.freeMemory()
    }
}