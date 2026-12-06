package com.bigfish.dshpet.tts

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipInputStream

/**
 * TTS 模型仓库（dsh127，BYOM：Bring Your Own Model）。
 *
 * ## 为什么主程序不内置模型（用户 2026-11-14 死命令）
 * 原话：「刚才导出的这个通用模型，仅仅是用来测通 :tts 骨架的"小白鼠"。这个通用模型，
 * 以及未来任何跟'大肥鱼'相关的 TTS 模型，**绝对不允许内置进 APK 的 assets 中**。」
 * 配套理由是他给的第二条：**版权合规**——主程序只带纯引擎，模型由用户自行导入。
 *
 * ## 目录约定
 * ```
 * filesDir/tts_models/
 *   └── <modelId>/
 *         manifest.json          ← 必需：声明 type/inputs/sample_rate
 *         dfy_vits.onnx          ← 必需：4 个图
 *         dfy_t2s_encoder.onnx
 *         dfy_t2s_fsdec.onnx
 *         dfy_t2s_sdec.onnx
 *         shared_weights.bin     ← 必需：external data 共享权重（必须与 .onnx 同目录）
 * ```
 * `shared_weights.bin` 必须与 .onnx **放在同一目录**：ONNX 的 external_data 用的是
 * **相对路径**，onnxruntime 按"模型文件所在目录"解析。少一层/多一层目录都会报
 * `Failed to load external data file`。
 */
object TtsModelStore {

    private const val TAG = "TtsModelStore"

    /** 模型根目录（`filesDir/tts_models`）。 */
    const val DIR = "tts_models"

    /** 必需的文件名（图）。 */
    val REQUIRED_GRAPHS = listOf(
        "dfy_t2s_encoder.onnx",
        "dfy_t2s_fsdec.onnx",
        "dfy_t2s_sdec.onnx",
        "dfy_vits.onnx",
    )

    const val MANIFEST = "manifest.json"
    const val SHARED = "shared_weights.bin"

    /**
     * dsh130：共用权重按区段拆成三份（见 `tools/shrink_onnx.py --split-shared`）。
     *
     * 旧包只有一个 579MB 的 `shared_weights.bin`，四图都引用它，于是**建任一 session 都会映射整份**
     * （只剩 vits 时 `:tts` Pss 仍 740MB，整机 Pss 峰值 950MB）。拆开后任一时刻只映射本阶段要用的那份。
     * 为兼容旧包，两者取其一即可（见 [check]）。
     */
    val WEIGHT_FILES = listOf("cpu_enc.bin", "gpt_shared.bin", "vits_weights.bin")

    /**
     * 解压/拷贝时的**单条目**上限（防 zip bomb）：600MB。
     *
     * dsh137 修正：以前这同一个常量还被拿去卡**整包累计**（`total > MAX_ENTRY_BYTES`），
     * 而语音功能包解压后是 1443.9MB → 必然报 `too-large`，整包导入根本走不通。
     * 现在两个口径分开：单条目 [MAX_ENTRY_BYTES]，整包 [MAX_TOTAL_BYTES]。
     */
    private const val MAX_ENTRY_BYTES = 600L * 1024 * 1024

    /** 整包解压后的累计上限：2GB（实测语音功能包 1443.9MB，留 40% 余量）。 */
    private const val MAX_TOTAL_BYTES = 2048L * 1024 * 1024

    /** 落盘白名单里的扩展名（dsh137 补了 `.txt`/`.wav`：`reference.txt` 是 ref_seq 的转写）。 */
    private fun isModelFileName(name: String): Boolean =
        name.endsWith(".onnx") || name.endsWith(".bin") || name.endsWith(".json") ||
            name.endsWith(".txt") || name.endsWith(".wav")

    /**
     * dsh131：群主给的**单体包**（v2Pro SoVITS 单图，只有 vits 阶段）。
     *
     * 布局：`<dir>/vocals_e20_s400_v2Pro.onnx`（+ 可选 `reference.wav`）。
     * 用户 2026-11-14 的死命令：**内置有且只有这一套**，四图通用包一律不许内置。
     */
    const val SINGLE_GRAPH = "vocals_e20_s400_v2Pro.onnx"

    /**
     * dsh148：**VITS 音色包**的文件名约定（与 APK 内置音色完全同构）。
     *
     * 我们自己发的 38MB 包（GitHub release `feiyu-voice-model`）就是这三个文件，
     * 所以下载下来能直接被 `VitsZhEngine` 加载，不需要额外的转换步骤。
     */
    const val VITS_MODEL = "model.onnx"
    const val VITS_LEXICON = "lexicon.txt"
    const val VITS_TOKENS = "tokens.txt"

    /** 一个已安装模型。 */
    data class Installed(
        val id: String,
        val dir: File,
        val bytes: Long,
        val complete: Boolean,
        val missing: List<String>,
        /** true = 单体包（只有 SoVITS 单图）；false = 四图通用包。 */
        val single: Boolean = false,
        /**
         * dsh148：**VITS 音色包**（我们自己在 GitHub release 上发的 38MB 那个）。
         * 布局只有三个文件：`model.onnx` + `lexicon.txt` + `tokens.txt`。
         */
        val vits: Boolean = false,
        /**
         * dsh249：给用户看的名字（列表项就显示它）。
         *
         * 优先级：**包自己的 `manifest.json` 里的 `name`** → **目录名** → 空串（UI 回落资源文案）。
         * 为什么不用一个固定形容词（旧值「高阶音色包」）：那是在替用户的包承诺品质——
         * 用户导入一个 40MB 的小包，界面照样叫它"高阶"，这就是假承诺。
         * 只在导入时已有的文件里读，**不为了取名字去解压 zip**（目录名已经足够区分）。
         */
        val displayName: String = "",
    ) {
        fun describe(): String = when {
            complete && vits -> "已就绪·VITS 音色包（${bytes / 1024 / 1024} MB）"
            complete && single -> "已就绪·单体包（${bytes / 1024 / 1024} MB）"
            complete -> "已就绪（${bytes / 1024 / 1024} MB）"
            else -> "缺文件：" + missing.joinToString("、")
        }
    }

    /** 一条导入结果（成功/失败都带人话原因，UI 直接显示）。 */
    data class ImportResult(
        val ok: Boolean,
        val installed: Installed? = null,
        val reason: String? = null,
    )

    fun rootOf(context: Context): File = File(context.filesDir, DIR)

    /** 扫描已安装模型（按目录名排序，第一个有效模型即"当前模型"）。 */
    fun list(context: Context): List<Installed> {
        val root = rootOf(context)
        if (!root.isDirectory) return emptyList()
        return root.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.map { check(it) }
            ?.sortedByDescending { it.complete }
            .orEmpty()
    }

    /** 当前应加载的模型：第一个 complete 的。 */
    fun active(context: Context): Installed? = list(context).firstOrNull { it.complete }

    fun check(dir: File): Installed {
        val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val displayName = displayNameOf(dir)
        // dsh148：VITS 音色包（GitHub release 上那 38MB）→ model.onnx + 词表两件。
        if (File(dir, VITS_MODEL).isFile) {
            val missing = buildList {
                if (!File(dir, VITS_LEXICON).isFile) add(VITS_LEXICON)
                if (!File(dir, VITS_TOKENS).isFile) add(VITS_TOKENS)
            }
            return Installed(dir.name, dir, bytes, missing.isEmpty(), missing, vits = true, displayName = displayName)
        }
        val single = File(dir, SINGLE_GRAPH).isFile
        if (single) {
            // 单体 vits 在。再看有没有 GPT 三图 + 两组权重 + ssl → 混合模式（能读字）。
            val gpt = REQUIRED_GRAPHS.dropLast(1).all { File(dir, it).isFile }
            val weights = listOf("cpu_enc.bin", "gpt_shared.bin").all { File(dir, it).isFile }
            val hasSsl = File(dir, TtsPipeline.SSL).isFile
            val hasRef = File(dir, TtsPipeline.REFERENCE).isFile
            val missing = buildList {
                if (gpt && !weights) add("cpu_enc.bin / gpt_shared.bin（GPT 三图要用）")
                if (gpt && !hasSsl) add(TtsPipeline.SSL)
                if (!hasRef) add(TtsPipeline.REFERENCE)
            }
            return Installed(dir.name, dir, bytes, missing.isEmpty(), missing, single = true, displayName = displayName)
        }
        val missing = buildList {
            if (!File(dir, MANIFEST).isFile) add(MANIFEST)
            REQUIRED_GRAPHS.forEach { if (!File(dir, it).isFile) add(it) }
            // 权重包两种布局都认：新包（三段）或旧包（单个 shared_weights.bin）
            val split = WEIGHT_FILES.all { File(dir, it).isFile }
            if (!split && !File(dir, SHARED).isFile) add(WEIGHT_FILES.joinToString(" / "))
        }
        return Installed(dir.name, dir, bytes, missing.isEmpty(), missing, displayName = displayName)
    }

    /** 删除一个模型（用户在 UI 里点「删除」）。 */
    fun remove(dir: File): Boolean = runCatching { dir.deleteRecursively() }.getOrDefault(false)

    /**
     * dsh249：包里那个"给用户看的名字"。
     *
     * 只读**已经在磁盘上的** `manifest.json`（GPT-SoVITS 包有），不去解压 zip、不联网。
     * 取法刻意用最小正则而不是完整 JSON 解析：manifest 是导入时写进来的固定文件，
     * 我们只要第一个 `name` 字段；解析失败也不该让"列出模型"这件事整体失败。
     * 读不到就回落目录名（如 `imported` / `downloaded`），再读不到返回空串由 UI 兜底。
     */
    private fun displayNameOf(dir: File): String {
        val fromManifest = runCatching {
            val mf = File(dir, MANIFEST)
            if (!mf.isFile) return@runCatching ""
            val text = mf.readText()
            Regex("\"name\"\\s*:\\s*\"([^\"]{1,60})\"").find(text)?.groupValues?.getOrNull(1)
                ?.trim()
                .orEmpty()
        }.getOrDefault("")
        return fromManifest.ifBlank { dir.name }
    }

    // ---- 内置音色（dsh128 骨架，等用户确认音色后把 zip 丢进 assets） -------------

    /**
     * assets 里内置音色的存放目录（`assets/tts_models/`）。
     *
     * 用户 2026-11-14 的规划：群主发来的 SoVITS 模型「先由我确认是否是大肥鱼音色，随后再决定
     * 是否内置」；确认后压缩成 `.zip` 放进这里，用户点「解压并启用」才落到 filesDir。
     * **主程序里现在不放任何 zip**——这条只是把管道铺好，别提前把 250MB 塞进 APK。
     */
    const val ASSET_DIR = "tts_models"

    /** assets 里可用的内置音色包（没有就返回空列表 → UI 显示"暂无内置模型"）。 */
    fun builtinAssets(context: Context): List<String> = runCatching {
        context.assets.list(ASSET_DIR)
            ?.filter { it.endsWith(".zip", ignoreCase = true) }
            .orEmpty()
    }.getOrDefault(emptyList())

    /**
     * 把 assets 里的内置音色包解压到 `filesDir/tts_models/<modelId>/`。
     *
     * 与 [importZip] 共用同一套解压/校验/落盘逻辑（统一从 `tts_models/` 读，见用户要求
     * 「不管是用户外部导入的还是内置解压的，统统从 filesDir/tts_models/ 读取」）。
     *
     * @param onProgress 0f..1f（按 zip 条目字节数估算；asset 流没有总长，用 5MB 一档的粗进度）
     */
    suspend fun installBuiltin(
        context: Context,
        assetName: String,
        modelId: String = "builtin",
        onProgress: (Float) -> Unit = {},
    ): ImportResult = withContext(Dispatchers.IO) {
        val staging = File(rootOf(context), ".staging-$modelId")
        staging.deleteRecursively()
        staging.mkdirs()
        runCatching {
            context.assets.open("$ASSET_DIR/$assetName").use { input ->
                unzipTo(input, staging, null, onProgress)
            }
        }.onFailure {
            Log.w(TAG, "installBuiltin failed: ${it.javaClass.simpleName}: ${it.message}")
            staging.deleteRecursively()
            return@withContext ImportResult(false, reason = it.message ?: it.javaClass.simpleName)
        }
        val modelRoot = findModelRoot(staging)
            ?: run {
                staging.deleteRecursively()
                return@withContext ImportResult(false, reason = "内置包里找不到语音模型（manifest.json 或 model.onnx）")
            }
        installFrom(modelRoot, modelId)
    }

    /**
     * 解压到 staging（zip 输入统一入口）。
     *
     * dsh137 四条硬要求都在这里：
     * ①**流式**——64KB 缓冲一路 write 到文件，绝不 `readBytes()` 进内存（944MB 包不会 OOM）；
     * ②**单条目上限** [MAX_ENTRY_BYTES] 与**整包上限** [MAX_TOTAL_BYTES] 分开计（以前混用会误杀 1.4GB 的包）；
     * ③**真进度**——按已读压缩字节 / 包总大小算（[TtsImportGuard.progress]）；
     * ④防 zip-slip（[TtsImportGuard.safeEntry]）。
     */
    private fun unzipTo(
        input: java.io.InputStream,
        staging: File,
        totalBytes: Long?,
        onProgress: (Float) -> Unit,
    ) {
        ZipInputStream(input.buffered()).use { zip ->
            var entry = zip.nextEntry
            var totalWritten = 0L
            var compressed = 0L
            while (entry != null) {
                var entryWritten = 0L
                if (!entry.isDirectory && TtsImportGuard.safeEntry(entry.name) && isModelFileName(entry.name)) {
                    val out = File(staging, entry.name)
                    out.parentFile?.mkdirs()
                    out.outputStream().use { os ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            val n = zip.read(buf)
                            if (n <= 0) break
                            entryWritten += n
                            totalWritten += n
                            compressed += n
                            if (entryWritten > MAX_ENTRY_BYTES) error("条目过大：${entry.name}")
                            if (totalWritten > MAX_TOTAL_BYTES) error("整包过大：超过 ${MAX_TOTAL_BYTES / 1024 / 1024}MB")
                            os.write(buf, 0, n)
                        }
                    }
                }
                onProgress(TtsImportGuard.progress(compressed, totalBytes))
                zip.closeEntry()
                entry = zip.nextEntry
            }
            Log.i(TAG, "unzip done: ${totalWritten / 1024 / 1024} MB")
        }
        onProgress(1f)
    }

    // ---- 导入 ----------------------------------------------------------

    /**
     * dsh132：**增补包合并**。GPT 增补包（`layout: hybrid-addon`）不是独立模型，
     * 它只有 GPT 三图 + 权重 + ssl，必须**并进已有大肥鱼单体所在目录**才能组成混合模式。
     *
     * 返回 null 表示"这不是增补包"，调用方继续走普通导入。
     */
    private fun mergeAddon(context: Context, staging: File): ImportResult? {
        val mf = File(staging, MANIFEST)
        if (!mf.isFile) return null
        // dsh137：**整套语音功能包**里也带单体 vits。这种包要独立装成一个模型目录，
        // 不能走"并进已有单体"的增补逻辑（否则全新机器上会报"还没有大肥鱼单体模型"）。
        if (File(staging, SINGLE_GRAPH).isFile) {
            Log.i(TAG, "package contains $SINGLE_GRAPH -> install as full model")
            return null
        }
        val layout = runCatching {
            org.json.JSONObject(mf.readText()).optString("layout")
        }.getOrDefault("")
        if (layout != "hybrid-addon") return null

        val target = rootOf(context).listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") && File(it, SINGLE_GRAPH).isFile }
            ?.sortedBy { if (it.name == "builtin") 0 else 1 }
            ?.firstOrNull()
        if (target == null) {
            staging.deleteRecursively()
            return ImportResult(false, reason = "还没有大肥鱼单体模型：请先点「解压并启用」内置音色")
        }
        val copied = runCatching {
            staging.listFiles()?.forEach { f ->
                if (f.isFile && f.name != MANIFEST) f.copyTo(File(target, f.name), overwrite = true)
            }
        }
        staging.deleteRecursively()
        copied.onFailure { return ImportResult(false, reason = it.message ?: "合并失败") }

        runCatching {
            val cur = File(target, MANIFEST)
            val obj = if (cur.isFile) org.json.JSONObject(cur.readText()) else org.json.JSONObject()
            obj.put("hybrid_addon", true)
            cur.writeText(obj.toString(2))
        }
        Log.i(TAG, "addon merged into ${target.name}: ${check(target).describe()}")
        val after = check(target)
        return ImportResult(after.complete, after, if (after.complete) null else after.describe())
    }

    /**
     * 从 **zip** 导入（用户选了 `dfy-modelpack.zip`）。
     *
     * 两种 zip 布局都认：
     * ①根目录直接放 4 个 onnx + shared_weights.bin（我们打的包就是这样）；
     * ②外面套一层文件夹（`dfy/xxx.onnx`）——按**含 manifest.json 的最浅层**作为模型根。
     * 另：`hybrid-addon` 增补包会被并入已有单体目录（见 [mergeAddon]）。
     */
    suspend fun importZip(
        context: Context,
        uri: Uri,
        modelId: String,
        onProgress: (Float) -> Unit = {},
    ): ImportResult = withContext(Dispatchers.IO) {
        doImport(
            context = context,
            pkgBytes = zipSizeOf(context, uri),
            modelId = modelId,
            onProgress = onProgress,
            open = { context.contentResolver.openInputStream(uri) ?: error("openInputStream=null") },
        )
    }

    /**
     * dsh137：**模拟"用户选中了一个 944.4MB 的 zip"**——真机探针与自动化用。
     *
     * 与 SAF 路径走的是同一套 `doImport`（空间预检 → 流式解压 → 合并增补 → 落盘校验），
     * 唯一区别是输入从 `Uri` 换成磁盘上的 [file]，这样 `adb shell am start` 就能跑通整条链路。
     */
    suspend fun importZipFile(
        context: Context,
        file: File,
        modelId: String,
        onProgress: (Float) -> Unit = {},
    ): ImportResult = withContext(Dispatchers.IO) {
        doImport(
            context = context,
            pkgBytes = file.length().takeIf { it > 0 },
            modelId = modelId,
            onProgress = onProgress,
            open = { file.inputStream() },
        )
    }

    private fun doImport(
        context: Context,
        pkgBytes: Long?,
        modelId: String,
        onProgress: (Float) -> Unit,
        open: () -> java.io.InputStream,
    ): ImportResult {
        // dsh137：解压前先判空间——944.4MB 的包解出来 1443.9MB，绝不能解到一半失败。
        val need = TtsImportGuard.requiredFreeBytes(pkgBytes)
        val free = availableBytes(context.filesDir)
        Log.i(TAG, "import space: free=${free / 1024 / 1024}MB need=${need / 1024 / 1024}MB pkg=${pkgBytes ?: -1}")
        if (free in 1 until need) {
            return ImportResult(false, reason = "空间不足：需要 ${need / 1024 / 1024}MB，可用 ${free / 1024 / 1024}MB")
        }

        val staging = File(rootOf(context), ".staging-$modelId")
        staging.deleteRecursively()
        staging.mkdirs()
        runCatching {
            open().use { input -> unzipTo(input, staging, pkgBytes, onProgress) }
        }.onFailure {
            Log.w(TAG, "import failed: ${it.javaClass.simpleName}: ${it.message}")
            staging.deleteRecursively()
            return ImportResult(false, reason = it.message ?: it.javaClass.simpleName)
        }

        mergeAddon(context, staging)?.let { return it }

        val modelRoot = findModelRoot(staging)
            ?: run {
                staging.deleteRecursively()
                return ImportResult(false, reason = "压缩包里找不到语音模型（manifest.json 或 model.onnx）")
            }
        return installFrom(modelRoot, modelId)
    }

    /** 从 SAF 拿包大小（拿不到返回 null，[TtsImportGuard] 会退回保守估算）。 */
    private fun zipSizeOf(context: Context, uri: Uri): Long? = runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.SIZE)
            if (idx >= 0 && c.moveToFirst()) c.getLong(idx).takeIf { it > 0 } else null
        }
    }.getOrNull()

    /** 可用空间（StatFs 拿不到时返回 -1，调用方按"未知放行"处理）。 */
    private fun availableBytes(dir: File): Long = runCatching {
        android.os.StatFs(dir.absolutePath).availableBytes
    }.getOrDefault(-1L)

    /**
     * 从 **SAF 目录树**导入（用户直接选了放模型的文件夹）。
     *
     * 走 `DocumentFile` 逐个拷贝：SAF 没有"整目录递归复制"的系统 API，
     * 自己递归时要注意**只认白名单扩展名**（.onnx/.bin/.json），别把用户的其它文件一起搬进来。
     */
    suspend fun importTree(context: Context, treeUri: Uri, modelId: String): ImportResult =
        withContext(Dispatchers.IO) {
            val staging = File(rootOf(context), ".staging-$modelId")
            staging.deleteRecursively()
            staging.mkdirs()
            runCatching {
                val root = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, treeUri)
                    ?: error("fromTreeUri=null")
                var total = 0L
                root.listFiles().forEach { doc ->
                    val name = doc.name ?: return@forEach
                    if (!isModelFileName(name)) return@forEach
                    context.contentResolver.openInputStream(doc.uri)?.use { input ->
                        File(staging, name).outputStream().use { os ->
                            val buf = ByteArray(1 shl 16)
                            var entry = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                entry += n
                                total += n
                                if (entry > MAX_ENTRY_BYTES) error("条目过大：$name")
                                if (total > MAX_TOTAL_BYTES) error("整包过大：超过 ${MAX_TOTAL_BYTES / 1024 / 1024}MB")
                                os.write(buf, 0, n)
                            }
                        }
                    }
                }
                Log.i(TAG, "tree import done: ${total / 1024 / 1024} MB")
            }.onFailure {
                Log.w(TAG, "importTree failed: ${it.javaClass.simpleName}: ${it.message}")
                staging.deleteRecursively()
                return@withContext ImportResult(false, reason = it.message ?: it.javaClass.simpleName)
            }
            installFrom(staging, modelId)
        }

    /** 把 staging 里的模型文件搬到最终目录，并做完整性校验。 */
    private fun installFrom(source: File, modelId: String): ImportResult {
        // staging 就在 `tts_models/.staging-<id>`，父目录即模型根。
        val modelsRoot = source.parentFile ?: source
        val target = File(modelsRoot, modelId)
        target.deleteRecursively()
        target.mkdirs()
        // 只搬白名单文件，保持"图 + 共享权重 + manifest 同目录"这条硬约束。
        source.listFiles()?.forEach { f ->
            if (f.isFile && isModelFileName(f.name)) {
                f.renameTo(File(target, f.name))
            }
        }
        // staging 里的外层目录（zip 套壳的情况）也要清掉。
        source.deleteRecursively()
        val installed = check(target)
        Log.i(TAG, "installed ${installed.id} complete=${installed.complete} bytes=${installed.bytes}")
        return if (installed.complete) {
            ImportResult(true, installed)
        } else {
            ImportResult(false, installed, "模型不完整：" + installed.missing.joinToString("、"))
        }
    }

    /**
     * 在解压结果里找"模型根目录"。
     *
     * dsh148：以前只认 `manifest.json`（GPT-SoVITS 大包），所以官网那 38MB 的 VITS 音色包
     * （`model.onnx + lexicon.txt + tokens.txt`）下载完必然报「压缩包里找不到 manifest.json」。
     * 现在两种布局都认：VITS 包以「含 model.onnx 的最浅层」为根。
     */
    private fun findModelRoot(root: File): File? {
        if (File(root, MANIFEST).isFile) return root
        if (File(root, VITS_MODEL).isFile) return root
        return root.walkTopDown()
            .maxDepth(3)
            .firstOrNull {
                it.isDirectory && (File(it, MANIFEST).isFile || File(it, VITS_MODEL).isFile)
            }
    }

    }