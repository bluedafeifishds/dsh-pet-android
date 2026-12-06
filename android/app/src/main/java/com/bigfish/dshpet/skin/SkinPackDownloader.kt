package com.bigfish.dshpet.skin

import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * **源速度窗口**（分块与单流共用同一份判定）。
 *
 * 为什么必须共用：两条路径都要回答"这个源是不是慢到该换"，各写一份的话，
 * 迟早一条改了一条没改（本项目已经栽过"同一个算式出现在两处"）。
 *
 * `add()` 返回 **true = 这个源该换了**。窗口长度 [SkinPackDownloader.SPEED_WINDOW_MS]。
 * 时钟可注入：单测要能在不 sleep 的情况下把窗口推过去。
 */
internal class SourceSpeedWindow(
    private val floorBps: Long,
    private val windowNanos: Long,
    private val clock: () -> Long = System::nanoTime,
) {
    private var startedAt = clock()
    private var bytes = 0L

    @Synchronized
    fun add(delta: Long): Boolean {
        bytes += delta
        val now = clock()
        val elapsed = now - startedAt
        if (elapsed < windowNanos) return false
        val bps = if (elapsed <= 0L) 0L else bytes * 1000L * 1_000_000L / elapsed
        bytes = 0L
        startedAt = now
        return bps < floorBps
    }
}

/**
 * 素材包**分卷下载器**（dsh191；2026-11-20 改为 并行分块 + 多源选择 + 断点续传）。
 *
 * 形状仍照 [com.bigfish.dshpet.tts.VoicePackDownloader]（下到临时文件 → 校验 → 改名），
 * 但这里有四处**必须不同**：
 *
 * 1. **按卷逐个下**（core → extra1..6）：7 卷约 1.4GB，一次拉完等于"要么全成要么全废"；
 * 2. **并行分块**：GitHub release 资产是**按连接限速**的（本机实测单连接 ~0.02MB/s，
 *    16 连接 0.37MB/s）。8 路并发是本项目验证过的做法；
 * 3. **多源选择**：源之间速度差到 **315 倍**（PC 实测 直连 0.63 / gh-proxy.com 0.372 /
 *    ghproxy.net **0.002** MB/s）—— 先选源，再谈并发。每个源都带速度门槛；
 * 4. **逐卷 sha256 校验**：清单里已钉死每卷校验值，落盘前比对；不一致就删掉重下，
 *    并报出"哪一卷、期望什么、实际什么"。
 *
 * ## 断点续传怎么记
 *
 * `.part` **预分配成整卷大小**，每块下到第几 MB 记在 `<卷>.state` 里（[PackDownloadState]）。
 * 换源、重试、杀进程都能接着下。**顺序前缀兼容**：第一版单线程留下的半截 `.part`
 * 会被 [SkinPackChunkPlan.adoptPrefix] 认成已完成的块。
 */
class SkinPackDownloader(
    /** 下载目录；生产用 `cacheDir/skinpacks`。 */
    private val dir: File,
    /** 覆盖点：单测注入假校验，避免在 JVM 上真算 250MB。 */
    private val digest: (File) -> String = { sha256Of(it) },
    /** 覆盖点：单测注入"服务器支不支持 Range"，免得为一条判定联网。 */
    private val rangeProbe: (String, Long) -> RangeSupport = { url, bytes -> probeRangeSupport(url, bytes) },
) {

    /** 下载过程中的外部控制（UI 的"暂停"）。 */
    class Control {
        /** 用户点的"暂停"。 */
        @Volatile
        var cancelled: Boolean = false

        /**
         * 下载器内部的"换源"信号（**不是用户意图**）。
         *
         * 和 [cancelled] 分开是必须的：换源之后还要继续下，而用户暂停之后必须停。
         * 合成一个标志的话，换源会被当成暂停、整个下载就断在那儿了。
         */
        @Volatile
        var stopSignal: Boolean = false
    }

    /**
     * 进度。
     *
     * [source] 是**归因用**：同一个卷断了，得知道断在哪个源上。
     * 真机实测主 logcat 只有 256KB、会被 WindowManager 的 V 级日志淹掉，
     * 所以"当前走哪条路"必须能**在界面上看见**，不能只打日志。
     */
    data class Progress(val bytes: Long, val total: Long, val source: String? = null) {
        val fraction: Float
            get() = if (total <= 0L) -1f else (bytes.toDouble() / total).toFloat().coerceIn(0f, 1f)
    }

    sealed interface Outcome {
        /** 已下完并校验通过，[file] 可以直接交给 [SkinInstaller]。 */
        data class Done(val file: File) : Outcome

        /** 用户暂停；[bytes] 是已落盘字节数，下次从这接着下。 */
        data class Paused(val bytes: Long) : Outcome

        data class Failed(val code: String, val message: String) : Outcome
    }

    /**
     * 服务器怎么回应 Range。**放在类体里而不是 companion 里**：
     * companion 内的嵌套类从外面只能通过 `SkinPackDownloader.Companion.Mode` 访问，
     * 单测里写 `SkinPackDownloader.Mode` 会编译不过（踩过一次）。
     */
    enum class Mode { APPEND, RESTART, RANGE_UNSATISFIABLE, ERROR }

    enum class RangeSupport { YES, NO, UNKNOWN }

    /** 一个下载源：界面显示用 [label]，请求用 [url]。 */
    data class Source(val label: String, val url: String)

    /**
     * 这一卷要按什么顺序试哪些源。
     *
     * 顺序是**实测定的**，不是猜的：直连最快，`gh-proxy.com` 次之，
     * `ghproxy.net` **只有 0.002MB/s**（core 卷要 19 小时）——它只配当最后兜底。
     * 非 GitHub 地址不加镜像（换前缀没意义）。
     */
    fun sourcesFor(url: String, override: String? = null): List<Source> {
        if (override != null) return listOf(Source("指定地址", override))
        val list = mutableListOf(Source("直连", url))
        if (url.startsWith("https://github.com/") || url.startsWith("http://github.com/")) {
            list += Source("gh-proxy.com", GH_PROXY_COM + url)
            list += Source("ghproxy.net", GHPROXY_NET + url)
        }
        return list
    }

    private fun dirReady(): File = dir.apply { mkdirs() }

    fun finalFile(v: PackVolume): File = File(dirReady(), PackVolume.fileNameOf(v.name))

    /** 临时文件：`xxx.zip.part`。**不带 `.zip` 后缀**，免得被自己的"已有 zip"判断当成完整包。 */
    fun partFile(v: PackVolume): File = File(dirReady(), PackVolume.fileNameOf(v.name) + ".part")

    fun stateFile(v: PackVolume): File =
        File(dirReady(), PackVolume.fileNameOf(v.name) + PackDownloadState.FILE_SUFFIX)

    /** 已完成并校验过的卷：直接返回，不重复下载。 */
    fun completed(v: PackVolume): File? {
        val f = finalFile(v)
        return f.takeIf { it.isFile && it.length() == v.bytes }
    }

    /**
     * 本地已下多少字节（"继续"时的进度显示）。
     *
     * **不能拿 `.part` 的长度算** —— 它被预分配成整卷大小，长度永远等于总量。
     */
    fun existingBytes(v: PackVolume): Long {
        val state = PackDownloadState.fromJson(
            runCatching { stateFile(v).readText() }.getOrNull(),
        )
        val chunks = SkinPackChunkPlan.plan(v.bytes, state?.chunkBytes ?: SkinPackChunkPlan.DEFAULT_CHUNK_BYTES)
        val done = state?.done ?: legacyPrefix(v, chunks)
        return writtenBytesOf(chunks, done, state?.partial.orEmpty())
    }

    /**
     * **已完成字节 = 整块字节 + 每个未完成块自己写到哪儿**（唯一算式）。
     *
     * 两个调用方：界面上的"已下多少"（[existingBytes]）与分块路径的起点（[downloadChunked]）。
     * 以前这是抄在两处的同一个式子 —— 改一处忘了另一处，进度和续传起点就会对不上。
     */
    private fun writtenBytesOf(
        chunks: List<PackChunk>,
        done: Set<Int>,
        partial: Map<Int, Long>,
    ): Long {
        val inChunks = partial.entries.sumOf { (i, written) ->
            chunks.firstOrNull { it.index == i }?.let { minOf(it.length, written) } ?: 0L
        }
        return SkinPackChunkPlan.doneBytes(chunks, done) + inChunks
    }

    /**
     * 第一版单线程留下的**半截**文件 → 已完成的块。
     *
     * ⚠️ 只在 `0 < 长度 < 总量` 时才算：现在 `.part` 会被预分配成整卷大小，
     * 长度 == 总量时**不代表下完了**（一个字节都没校验过）。把它当成"全下完"会让
     * `pending` 变空、直接跳到 sha256 然后报校验不一致 —— 用户看到的是"下完了但说被改坏了"。
     */
    private fun legacyPrefix(v: PackVolume, chunks: List<PackChunk>): Set<Int> {
        val part = partFile(v)
        if (!part.isFile) return emptySet()
        val len = part.length()
        if (len <= 0L || len >= v.bytes) return emptySet()
        return SkinPackChunkPlan.adoptPrefix(chunks, len)
    }

    /**
     * 下载一卷。
     *
     * ## 源的选择（2026-11-20 实测重构）
     *
     * 之前只有"直连 → 镜像"两条，而且镜像就是 `ghproxy.net`。**那是错的**：
     * PC 上同一卷实测 `ghproxy.net` 只有 **0.002 MB/s**（core 卷要 19 小时，用户看到的就是"卡在 0"），
     * 而直连 **0.63 MB/s**（3.6 分钟）、`gh-proxy.com` **0.372 MB/s**（6.2 分钟）—— 源之间差 **315 倍**。
     *
     * ⇒ 先选源，再谈并发：
     * 1. **直连**（最快，且不依赖第三方）；
     * 2. **gh-proxy.com**；
     * 3. **ghproxy.net**（兜底，最慢，只在前面都不可用时才用）。
     *
     * 每个源都带**速度门槛**：连续 [SPEED_WINDOW_MS] 内平均低于 [MIN_SPEED_BPS] 就换下一个源，
     * 并且**从已下字节处继续**（断点续传在这里才是真正有用的）。
     * 没有门槛的话，一个 0.002MB/s 的源会把整个下载挂在 19 小时的慢速上，看起来和卡死一样。
     */
    fun download(
        v: PackVolume,
        control: Control = Control(),
        onProgress: (Progress) -> Unit = {},
        urlOverride: String? = null,
    ): Outcome {
        completed(v)?.let { return Outcome.Done(it) }
        val reasons = StringBuilder()
        for (source in sourcesFor(v.url, urlOverride)) {
            if (control.cancelled) return Outcome.Paused(existingBytes(v))
            control.stopSignal = false
            val outcome = attempt(v, source.url, control, onProgress, source.label)
            when (outcome) {
                is Outcome.Done -> return outcome
                is Outcome.Paused -> return outcome
                is Outcome.Failed -> {
                    if (reasons.isNotEmpty()) reasons.append("；")
                    reasons.append("${source.label}（${outcome.message}）")
                    Log.w(TAG, "volume ${v.name} source ${source.label} failed: ${outcome.message}")
                    // 用户主动暂停时不换源（他已经不想下了）。
                    if (control.cancelled) return Outcome.Paused(existingBytes(v))
                }
            }
        }
        return Outcome.Failed(
            "io_all_sources",
            "第 ${v.name} 卷没下下来：$reasons；先检查网络，再点继续",
        )
    }

    /** 单次尝试（一个源）。Range 探针 → 并行分块；不支持/探测不出来 → 单流。 */
    private fun attempt(
        v: PackVolume,
        baseUrl: String,
        control: Control,
        onProgress: (Progress) -> Unit,
        sourceLabel: String,
    ): Outcome {
        val support = runCatching { rangeProbe(baseUrl, v.bytes) }.getOrDefault(RangeSupport.UNKNOWN)
        Log.i(TAG, "volume ${v.name} range=$support source=$sourceLabel bytes=${v.bytes}")
        val outcome = when (support) {
            RangeSupport.YES -> downloadChunked(v, baseUrl, control, onProgress, sourceLabel)
            // 探测失败（超时/解析不了）时不要拿并行去撞更长的失败路径。
            RangeSupport.NO, RangeSupport.UNKNOWN -> downloadSingle(v, baseUrl, control, onProgress, sourceLabel)
        }
        // 分块途中发现 Range 没生效（代理忽略 Range 回 200）：整卷退回单流，
        // 否则每个块都会拿到"整个文件"，写进去就是坏包。
        if (outcome is Outcome.Failed && outcome.code == "range_lost") {
            Log.w(TAG, "volume ${v.name} range lost mid-flight, falling back to single stream")
            return downloadSingle(v, baseUrl, control, onProgress, sourceLabel)
        }
        return outcome
    }
    // ---------------------------------------------------------------- 并行分块

    private fun downloadChunked(
        v: PackVolume,
        baseUrl: String,
        control: Control,
        onProgress: (Progress) -> Unit,
        sourceLabel: String,
    ): Outcome {
        val chunkBytes = SkinPackChunkPlan.DEFAULT_CHUNK_BYTES
        val chunks = SkinPackChunkPlan.plan(v.bytes, chunkBytes)
        if (chunks.isEmpty()) return Outcome.Failed("bad_size", "第 ${v.name} 卷大小不合法")

        val part = partFile(v)
        val stored = PackDownloadState.fromJson(runCatching { stateFile(v).readText() }.getOrNull())
            ?.takeIf { it.chunkBytes == chunkBytes }
        val done = stored?.done ?: legacyPrefix(v, chunks)
        val partial = java.util.concurrent.ConcurrentHashMap<Int, Long>()
        stored?.partial?.forEach { (i, written) -> if (written > 0) partial[i] = written }

        // 预分配：按偏移写必须用 RandomAccessFile；顺带让"长度 == 总量"成为隐含一致性检查。
        runCatching {
            RandomAccessFile(part, "rw").use { if (it.length() != v.bytes) it.setLength(v.bytes) }
        }.onFailure {
            return Outcome.Failed(
                "preallocate_failed",
                "第 ${v.name} 卷准备本地文件失败：${it.javaClass.simpleName}",
            )
        }

        // 起点 = 已完成块的字节 + 断点块已经写进去的字节（这才是"继续"的真实进度）。
        val finished = AtomicLong(
            SkinPackChunkPlan.doneBytes(chunks, done) +
                partial.entries.sumOf { (i, written) ->
                    chunks.firstOrNull { it.index == i }?.let { minOf(it.length, written) } ?: 0L
                },
        )
        onProgress(Progress(finished.get(), v.bytes, sourceLabel))

        if (SkinPackChunkPlan.pending(chunks, done).isEmpty()) {
            return finish(v, part, onProgress, sourceLabel)
        }

        val pool = Executors.newFixedThreadPool(SkinPackChunkPlan.concurrency(chunks))
        val failure = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val succeeded = java.util.Collections.synchronizedSet(mutableSetOf<Int>())
        val stateLock = Any()
        val lastEmit = AtomicLong(0L)
        val lastStateAt = AtomicLong(0L)
        val speedWindow = SourceSpeedWindow(MIN_SPEED_BPS, SPEED_WINDOW_MS * 1_000_000L)

        // 状态落盘串行化 + 每秒最多一次（别把闪存写穿）；失败/暂停时强制落一次。
        fun persist(force: Boolean) {
            val now = System.nanoTime()
            if (!force && now - lastStateAt.get() < 1_000_000_000L) return
            synchronized(stateLock) {
                lastStateAt.set(now)
                saveState(v, chunkBytes, done + succeeded.toSet(), partial.toMap())
            }
        }

        try {
            SkinPackChunkPlan.pending(chunks, done).forEach { chunk ->
                pool.execute {
                    if (control.cancelled || control.stopSignal || failure.get() != null) return@execute
                    val alreadyWritten = partial[chunk.index] ?: 0L
                    var lastPersisted = alreadyWritten
                    val result = fetchChunk(baseUrl, chunk, part, control, alreadyWritten,
                        onWritten = { written ->
                            partial[chunk.index] = written
                            // 断点粒度 = 每块自己的偏移：每 1MB 落一次盘。
                            if (written - lastPersisted >= 1024L * 1024) {
                                lastPersisted = written
                                persist(force = false)
                            }
                        },
                        onDelta = { delta ->
                            val now = finished.addAndGet(delta)
                            val t = System.nanoTime()
                            if (t - lastEmit.get() > 130_000_000L) {
                                lastEmit.set(t)
                                onProgress(Progress(now, v.bytes, sourceLabel))
                            }
                            // **源速度看门狗**：窗口平均低于门槛就换下一条源。
                            // 没有它，ghproxy.net 的 0.002MB/s 会把 1.4GB 挂成 19 小时，
                            // 用户看到的现象和"卡在 0"一模一样。
                            if (speedWindow.add(delta) && failure.get() == null) {
                                failure.compareAndSet(null, SLOW_SOURCE)
                                control.stopSignal = true
                            }
                        },
                    )
                    if (result == null) {
                        succeeded.add(chunk.index)
                        partial.remove(chunk.index)
                        persist(force = true)
                    } else {
                        failure.compareAndSet(null, result)
                        control.stopSignal = true // 一块失败就把其它块一起停，别下完再报错
                    }
                }
            }
            pool.shutdown()
            pool.awaitTermination(6, TimeUnit.HOURS)
        } finally {
            pool.shutdownNow()
        }

        // 无论成败都把状态落盘：中途断了下次才能接着下（断点续传的全部价值所在）。
        val doneNow = done + succeeded.toSet()
        saveState(v, chunkBytes, doneNow, partial.filterKeys { it !in doneNow })

        failure.get()?.let { reason ->
            if (reason == RANGE_LOST) return Outcome.Failed("range_lost", "Range 未生效")
            return if (control.cancelled && reason == CANCELLED) {
                Outcome.Paused(finished.get())
            } else {
                Outcome.Failed("io_chunk", reason)
            }
        }
        if (control.cancelled) return Outcome.Paused(finished.get())
        if (doneNow.size != chunks.size) {
            return Outcome.Failed(
                "chunks_incomplete",
                "第 ${v.name} 卷还差 ${chunks.size - doneNow.size} 块没下完（可再点继续）",
            )
        }
        return finish(v, part, onProgress, sourceLabel)
    }

    private fun saveState(
        v: PackVolume,
        chunkBytes: Long,
        done: Set<Int>,
        partial: Map<Int, Long>,
    ) {
        runCatching {
            stateFile(v).writeText(PackDownloadState(chunkBytes, done, partial).toJson())
        }.onFailure { Log.w(TAG, "save state failed ${v.name}: ${it.javaClass.simpleName}") }
    }

    /**
     * 拉一块（带**块级重试**）。成功返回 null；失败返回原因。
     *
     * 为什么要块级重试：8 条连接并发走镜像时，**单条连接被掐断是常态**（真机实测 core 卷
     * 下到 124MB 时挂了 5 块）。一块失败就整卷失败 = 用户白下 124MB 且必须从头再来。
     * 重试 3 次（0.7s / 1.4s 退避），仍不行才让整卷失败 —— 已下完的块会落盘，点继续能接上。
     *
     * @param startOffset 这块已经写好的字节数（断点续传时 > 0）
     * @param onWritten 这块累计已写字节（给落盘用）
     * @param onDelta 本次新增字节（给总进度用）
     */
    private fun fetchChunk(
        baseUrl: String,
        chunk: PackChunk,
        part: File,
        control: Control,
        startOffset: Long,
        onWritten: (Long) -> Unit,
        onDelta: (Long) -> Unit,
    ): String? {
        var written = startOffset
        var last: String? = null
        for (attempt in 1..CHUNK_ATTEMPTS) {
            if (control.cancelled || control.stopSignal) return CANCELLED
            // 用**回调里的真实进度**更新 written：不能拿 `.part` 的长度反推 ——
            // 那个文件是预分配成整卷大小的，长度永远等于总量。
            last = fetchChunkOnce(baseUrl, chunk, part, control, written,
                onWritten = { w ->
                    written = w
                    onWritten(w)
                },
                onDelta = onDelta,
            )
            if (last == null) return null
            if (last == RANGE_LOST) return last // Range 失效要立刻退回单流，重试无意义
            if (control.cancelled || control.stopSignal) return CANCELLED
            Log.w(TAG, "chunk ${chunk.index} attempt $attempt failed: $last (written=$written)")
            if (attempt < CHUNK_ATTEMPTS) Thread.sleep(700L * attempt)
        }
        return "第 ${chunk.index} 块：${last ?: "未知原因"}"
    }

    /**
     * 拉一块的一次尝试。
     *
     * ## 写入必须被区间卡死
     *
     * `input.copyTo(raf)` 那种写法**不受 `end` 约束**：服务器多给一点就会越过自己的区间
     * 覆盖相邻块，而症状是"下完了但 sha256 不对"，极难查。
     * 所以循环用 `remaining` 限制每次读的长度，**读满区间就停**，多一个字节都不写。
     */
    private fun fetchChunkOnce(
        baseUrl: String,
        chunk: PackChunk,
        part: File,
        control: Control,
        startOffset: Long,
        onWritten: (Long) -> Unit,
        onDelta: (Long) -> Unit,
    ): String? {
        if (startOffset >= chunk.length) return null // 这块其实已经完整（状态与文件一致时）
        var conn: HttpURLConnection? = null
        return try {
            val rangeStart = chunk.start + startOffset
            conn = (URL(baseUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 20_000
                readTimeout = 45_000
                instanceFollowRedirects = true
                setRequestProperty("Range", "bytes=$rangeStart-${chunk.endInclusive}")
                setRequestProperty("Accept", "application/zip, application/octet-stream, */*")
            }
            val code = conn.responseCode
            // 分块请求只接受 206。回 200 说明服务器（或代理）无视 Range、给了整个文件：
            // 那样写进某一块会把文件写坏 ⇒ 交给外层退回单流。
            if (code == 200) return RANGE_LOST
            if (code != 206) return "HTTP $code"
            RandomAccessFile(part, "rw").use { raf ->
                raf.seek(rangeStart)
                conn.inputStream.use { input ->
                    val buf = ByteArray(128 * 1024)
                    var written = startOffset
                    var remaining = chunk.length - startOffset
                    while (remaining > 0) {
                        if (control.cancelled || control.stopSignal) return CANCELLED
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                        if (n <= 0) break
                        raf.write(buf, 0, n)
                        written += n
                        remaining -= n
                        onWritten(written)
                        onDelta(n.toLong())
                    }
                    if (remaining > 0) {
                        return "只拿到 ${chunk.length - remaining}/${chunk.length} 字节"
                    }
                }
            }
            null
        } catch (e: Exception) {
            CANCELLED.takeIf { control.cancelled } ?: "${e.javaClass.simpleName}: ${e.message}".take(80)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    // ---------------------------------------------------------------- 单流回退

    private fun downloadSingle(
        v: PackVolume,
        baseUrl: String,
        control: Control,
        onProgress: (Progress) -> Unit,
        sourceLabel: String,
    ): Outcome {
        val part = partFile(v)
        // **单流也要续传**：这条路是"代理无视 Range / 探测失败"的回退路径，
        // 走到这里照样可能被用户暂停、被网络掐断。从 0 重下 266MB 是不可接受的。
        // 起点 = 已有 .part 的长度（`.part` 在单流路径里不会被预分配，所以长度就是真实进度）。
        val partLength = if (part.isFile) part.length() else 0L
        var offset = resumeOffsetFor(partLength, v.bytes)
        val speedWindow = SourceSpeedWindow(MIN_SPEED_BPS, SPEED_WINDOW_MS * 1_000_000L)
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(baseUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 20_000
                readTimeout = 120_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/zip, application/octet-stream, */*")
                // `setRequestProperty(k, null)` 会 NPE，所以只在真要续传时设。
                resumeHeader(offset)?.let { setRequestProperty("Range", it) }
            }
            val code = conn.responseCode
            val mode = classify(code, offset)
            when (mode) {
                Mode.APPEND -> Unit
                Mode.RESTART -> offset = 0L
                Mode.RANGE_UNSATISFIABLE ->
                    return Outcome.Failed("range_unsatisfiable", "第 ${v.name} 卷请求被拒：HTTP 416")

                Mode.ERROR -> {
                    val body = conn.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
                    Log.w(TAG, "volume ${v.name} http $code: ${body.take(120)}")
                    return Outcome.Failed("http_$code", "第 ${v.name} 卷下载失败：HTTP $code")
                }
            }
            var written = offset
            conn.inputStream.use { input ->
                java.io.FileOutputStream(part, mode == Mode.APPEND).use { output ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        if (control.cancelled || control.stopSignal) {
                            output.flush()
                            return if (control.cancelled) Outcome.Paused(written)
                            else Outcome.Failed("slow", "这个源太慢，换下一个源")
                        }
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        written += n
                        onProgress(Progress(written, v.bytes, source = sourceLabel))
                        // 单流的看门狗：和分块共用 SpeedWindow（慢源换掉，别挂在 19 小时上）。
                        if (speedWindow.add(n.toLong())) control.stopSignal = true
                    }
                }
            }
            finish(v, part, onProgress, sourceLabel)
        } catch (e: Exception) {
            Log.w(TAG, "volume ${v.name} single failed: ${e.javaClass.simpleName}: ${e.message}")
            Outcome.Failed("io_single", "${e.javaClass.simpleName}: ${e.message}".take(80))
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    // ---------------------------------------------------------------- 收尾

    /** 长度 + sha256 双校验，通过才改名成正式文件。 */
    private fun finish(
        v: PackVolume,
        part: File,
        onProgress: (Progress) -> Unit,
        sourceLabel: String,
    ): Outcome {
        val length = part.length()
        if (length != v.bytes) {
            return Outcome.Failed(
                "length_mismatch",
                "第 ${v.name} 卷没下完：已下 $length 字节，应为 ${v.bytes} 字节（可再点继续）",
            )
        }
        onProgress(Progress(v.bytes, v.bytes, sourceLabel))
        val actual = runCatching { digest(part) }.getOrElse { "" }
        if (actual != v.sha256) {
            part.delete()
            stateFile(v).delete()
            return Outcome.Failed(
                "sha256_mismatch",
                "第 ${v.name} 卷校验不一致（期望 ${v.shortSha}…，实际 ${shortSha(actual)}…），已删掉重下",
            )
        }
        val out = finalFile(v)
        if (out.exists()) out.delete()
        if (!part.renameTo(out)) {
            return Outcome.Failed("rename_failed", "第 ${v.name} 卷落盘失败（改名被拒）")
        }
        stateFile(v).delete()
        Log.i(TAG, "volume ${v.name} done ${out.length()}B")
        return Outcome.Done(out)
    }

    companion object {
        private const val TAG = "SkinPackDl"

        /** 慢源的统一原因文案（分块与单流共用，好让"换了源"在两侧说法一致）。 */
        private const val SLOW_SOURCE = "这个源太慢，换下一个源"

        /** 镜像前缀：顺序与"实测速度"一致 —— 快在前，慢的（ghproxy.net）只兜底。 */
        const val GH_PROXY_COM = "https://gh-proxy.com/"
        const val GHPROXY_NET = "https://ghproxy.net/"

        /** 源速度门槛：低于这个（约 0.05MB/s）就换源。ghproxy.net 的 0.002MB/s 会一直卡在这儿。 */
        const val MIN_SPEED_BPS: Long = 52_000L

        /** 速度窗口：看 6 秒的平均值（太短会被瞬时抖动骗）。 */
        const val SPEED_WINDOW_MS: Long = 6_000L

        const val CANCELLED = "cancelled"

        /** 单块重试次数：一条连接被掐断是常态，不给重试就等于整卷白下。 */
        const val CHUNK_ATTEMPTS = 3

        /** 分块请求回 200（服务器/代理无视 Range）时的哨兵：整卷退回单流，不重试。 */
        const val RANGE_LOST = "RANGE_LOST"

        private fun probeRangeSupport(url: String, expectedBytes: Long): RangeSupport {
            var conn: HttpURLConnection? = null
            return try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                    setRequestProperty("Range", "bytes=0-0")
                }
                val code = conn.responseCode
                if (code != 206) {
                    // 200 = 这个源（常见于某些代理）无视 Range；其它 = 状态异常。
                    if (code == 200) RangeSupport.NO else RangeSupport.UNKNOWN
                } else {
                    // **光有 206 不够**：还得确认 `Content-Range` 里的总长与清单一致，
                    // 否则分块边界是按错的总长算的，下完必然尺寸不符。
                    val contentRange = conn.getHeaderField("Content-Range").orEmpty()
                    val total = contentRange.substringAfterLast('/', "?").toLongOrNull()
                    if (total == expectedBytes) RangeSupport.YES
                    else {
                        Log.w(TAG, "range probe total=$total expected=$expectedBytes → treat as NO")
                        RangeSupport.NO
                    }
                }
            } catch (e: Exception) {
                RangeSupport.UNKNOWN
            } finally {
                runCatching { conn?.disconnect() }
            }
        }

        /** `Range` 请求头：0 字节时不带（带 `bytes=0-` 有的服务器会返回 416）。 */
        fun resumeHeader(offset: Long): String? = if (offset <= 0L) null else "bytes=$offset-"

        /**
         * 本地已有字节 → 续传起点。
         *
         * 三种情况必须回到 0：负数（文件系统抽风）、**比清单还大**（坏文件）、等于清单（已下完，
         * 但那是 [completed] 的路，不该走到这里）。
         */
        fun resumeOffsetFor(partLength: Long, expectedBytes: Long): Long =
            if (partLength <= 0L || partLength > expectedBytes) 0L else partLength

        /**
         * 状态码 + 本地已有字节 → 怎么办。
         *
         * - `206`：服务器认了 Range ⇒ **追加**；
         * - `200`：服务器给了整个文件 ⇒ 本地那份作废、**重下**（追加会拼出两倍大的坏文件）；
         * - `416`：Range 不成立 ⇒ 单独一类，别混进"HTTP 错误"里（提示语完全不同）；
         * - 其它：错误。
         */
        fun classify(code: Int, offset: Long): Mode = when {
            code == 206 -> Mode.APPEND
            code == 200 -> Mode.RESTART
            code == 416 -> Mode.RANGE_UNSATISFIABLE
            else -> Mode.ERROR
        }

        fun shortSha(value: String): String =
            if (value.length >= 8) value.substring(0, 8) else value.ifEmpty { "?" }

        /** 流式 sha256（不把整个 zip 读进内存——单卷 266MB）。 */
        fun sha256Of(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
