package com.bigfish.dshpet

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.BufferedInputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Decoded frames for every pet, in one decoder and one cache.
 *
 * Three things make a 24 fps clip keep up on a phone:
 *  - a byte budget instead of a fixed frame count, so the cache holds whatever
 *    fits (about 26 frames) rather than three;
 *  - per-pet cursors planned nearest-first (all current frames, then all of
 *    their frame+1, …), so a pet that just switched clips outranks look-ahead;
 *  - bitmap reuse, so the steady state stops allocating 0.9 MB frames.
 *
 * A bitmap that any view might still be drawing is never handed back out as a
 * decode target, and nothing is ever recycled: dropping a reference is enough
 * and cannot leave a view holding a recycled bitmap.
 */
class FrameLoader(
    /**
     * 帧来源（内置 assets 或已装形象目录，见 [FrameSource]）。
     *
     * 热切换时**整个 loader 换掉**：旧的 `close()`，新的从新来源解码。
     * 缓存键只是 `clipId#index`，所以不复用旧缓存 —— 换形象时缓存必须整体作废。
     */
    private val source: FrameSource,
    private val ready: () -> Unit,
    private val failed: (Exception) -> Unit,
    private val budgetBytes: Long = DEFAULT_BUDGET_BYTES,
    private val lookahead: Int = DEFAULT_LOOKAHEAD,
    threads: Int = 1,
) : AutoCloseable {
    companion object {
        const val DEFAULT_BUDGET_BYTES = 24L * 1024 * 1024
        const val DEFAULT_LOOKAHEAD = 4

        /** Keep at most this many spare bitmaps alive for reuse (~2.7 MB). */
        private const val POOL_LIMIT = 3

        /** How many recently returned frames per pet stay off limits for reuse. */
        private const val KEEP_RECENT = 2
        private const val IDLE_WAIT_MS = 200L

        /**
         * `dsh297`：读不到一帧之后的**退避**（毫秒）。
         *
         * 没有它，缺帧的 key 会立刻被规划器重新选中 ⇒ 解码线程 100% 空转（每帧一次 open 失败）。
         * 200ms 一档与 [IDLE_WAIT_MS] 同量级，正好让 `awaitWork` 的超时把它再捞起来。
         */
        private const val STALE_RETRY_MS = 200L
    }

    class DecodedFrame(val bitmap: Bitmap, val revision: Long)

    private class Entry(val bitmap: Bitmap, val revision: Long)

    private class Decoded(val bitmap: Bitmap, val reused: Boolean)

    /**
     * 一次解码尝试的结果 —— `dsh297` 起必须**区分**「暂时打不开」和「真坏」，
     * 否则切换期的瞬时 miss 会被当成素材损坏（3 次就把服务停掉，用户丢全部桌宠）。
     */
    private sealed interface Outcome {
        class Ok(val decoded: Decoded) : Outcome

        /** `source.open` 返回 null：目录/文件暂时不在（切换、合并、删除竞态）—— 重试即可。 */
        data object Stale : Outcome

        /** 文件在但解不出来 / 抛异常：真坏。 */
        class Corrupt(val error: Exception) : Outcome
    }

    /** One pet's playback position. */
    inner class Cursor internal constructor(private val consumerId: Int) {
        fun request(clip: ClipSpec, index: Int): DecodedFrame? = requestFor(consumerId, clip, index)

        fun close() = detach(consumerId)
    }

    private val lock = ReentrantLock()
    private val workReady = lock.newCondition()
    private val handler = Handler(Looper.getMainLooper())
    private val frames = HashMap<String, Entry>()
    private val budget = FrameBudget(budgetBytes)
    private val wanted = HashMap<Int, CursorState>()
    private val recent = HashMap<Int, ArrayDeque<Bitmap>>()
    private val inFlight = HashSet<String>()

    /**
     * 已经解码进缓存的**关键帧**（`clip.keyEvery` 的整数倍帧）。
     *
     * 淘汰时它们排最后：241 帧的序列帧靠"按需 + LRU"跑，普通帧本来就是一次性消耗品，
     * 但关键帧被淘汰后，每次跳到附近都要多解一串帧才恢复画面，观感就是"越播越卡"。
     */
    private val keyframes = HashSet<String>()
    private val pool = ArrayDeque<Bitmap>()
    private val warmQueue = ArrayDeque<FrameRequest>()
    private val executor = Executors.newFixedThreadPool(threads) { runnable ->
        Thread(runnable, "pet-frame-decoder")
    }
    private var revision = 0L
    private var closed = false
    private val notifyPending = AtomicBoolean(false)

    /**
     * 「一帧读不到」要不要升级成「整个形象读不了」的判据（`dsh297`）。
     *
     * 旧实现是一个**全局** `failures` 计数（只有解码成功才清零），3 次就 `failed(...)`；
     * 快速切形象时在途请求本来就会成片 miss ⇒ 服务自杀，用户丢全部桌宠。判据见
     * [FrameFailurePolicy]：同一 clip + 连续次数 + 时间窗。
     */
    private val failurePolicy = FrameFailurePolicy()

    /** 已经报过 failed 了 —— 只报一次，别每帧都往 handler 里塞。 */
    private val failureReported = AtomicBoolean(false)

    /** 缺帧的退避截止时间（`elapsedRealtime` 基准），键是 `clipId#index`。 */
    private val staleUntil = HashMap<String, Long>()

    /** 观察用：累计"读不到"次数（切换期会涨，不代表坏）。 */
    val staleFrames = AtomicLong()

    /**
     * `dsh286` 临时诊断（定位"白厄一帧不画"，验完删）：miss / publish 各留一条限频 1s 的痕。
     * miss 的 consumer = petId（`Cursor(consumerId)`），所以能回答"哪只宠物在请求哪一帧、
     * 请求有没有发出去、解出来的帧有没有到"。
     */
    private val diagMissAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    private val diagPublishAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    val decoded = AtomicLong()
    val reused = AtomicLong()
    val cacheHits = AtomicLong()
    val cacheMisses = AtomicLong()

    init {
        repeat(threads.coerceAtLeast(1)) { executor.execute(::decodeLoop) }
    }

    fun cursor(consumerId: Int): Cursor = Cursor(consumerId)

    /** Low-priority background fill, used to have the first click frames ready. */
    fun warm(clips: Collection<ClipSpec>, framesPerClip: Int) {
        lock.withLock {
            if (closed || framesPerClip <= 0) return
            for (clip in clips) {
                for (index in 0 until minOf(framesPerClip, clip.frames)) {
                    warmQueue.addLast(FrameRequest(frameKey(clip, index), clip, index))
                }
            }
            workReady.signalAll()
        }
    }

    fun cachedFrames(): Int = lock.withLock { frames.size }

    fun cachedBytes(): Long = lock.withLock { budget.bytes }

    override fun close() {
        lock.withLock {
            closed = true
            wanted.clear()
            recent.clear()
            frames.clear()
            pool.clear()
            inFlight.clear()
            warmQueue.clear()
            workReady.signalAll()
        }
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    private fun requestFor(consumerId: Int, clip: ClipSpec, index: Int): DecodedFrame? {
        if (clip.frames <= 0) return null
        val safeIndex = index.coerceIn(0, clip.frames - 1)
        val result = lock.withLock {
            if (closed) return null
            wanted[consumerId] = CursorState(clip, safeIndex)
            workReady.signalAll()
            val key = frameKey(clip, safeIndex)
            val entry = frames[key]
            if (entry == null) {
                cacheMisses.incrementAndGet()
                // `dsh286` 临时诊断：这一只正在请求哪个 clip 的哪一帧（限频 1s/consumer）。
                val nowMs = SystemClock.elapsedRealtime()
                val lastMs = diagMissAt[consumerId] ?: 0L
                if (nowMs - lastMs >= 1000L) {
                    diagMissAt[consumerId] = nowMs
                    Log.d("PetOverlay", "frame miss: consumer=$consumerId clip=${clip.id} index=$safeIndex")
                }
                null
            } else {
                cacheHits.incrementAndGet()
                budget.markUsed(key)
                rememberLocked(consumerId, entry.bitmap)
                DecodedFrame(entry.bitmap, entry.revision)
            }
        }
        return result
    }

    private fun rememberLocked(consumerId: Int, bitmap: Bitmap) {
        val queue = recent.getOrPut(consumerId) { ArrayDeque() }
        if (queue.none { it === bitmap }) queue.addLast(bitmap)
        while (queue.size > KEEP_RECENT) queue.removeFirst()
    }

    private fun detach(consumerId: Int) {
        lock.withLock {
            wanted.remove(consumerId)
            recent.remove(consumerId)
        }
    }

    private fun decodeLoop() {
        while (true) {
            val request = nextRequest()
            if (request == null) {
                if (!awaitWork()) return
                continue
            }
            decode(request)
        }
    }

    private fun nextRequest(): FrameRequest? = lock.withLock {
        if (closed) return null
        val now = SystemClock.elapsedRealtime()
        val next = LookaheadPlanner.pending(wanted.values.toList(), lookahead) { key ->
            frames.containsKey(key) || key in inFlight || backoffLocked(key, now)
        }.firstOrNull() ?: takeWarmLocked(now)
        if (next != null) inFlight += next.key
        next
    }

    /**
     * 这个 key 是不是正处在**缺帧退避**里（`dsh297`）。过期的记录顺手清掉，避免表无限长。
     */
    private fun backoffLocked(key: String, nowMs: Long): Boolean {
        val until = staleUntil[key] ?: return false
        if (until <= nowMs) {
            staleUntil.remove(key)
            return false
        }
        return true
    }

    private fun takeWarmLocked(nowMs: Long): FrameRequest? {
        while (warmQueue.isNotEmpty()) {
            val candidate = warmQueue.removeFirst()
            if (!frames.containsKey(candidate.key) && candidate.key !in inFlight &&
                !backoffLocked(candidate.key, nowMs)
            ) return candidate
        }
        return null
    }

    private fun hasWorkLocked(): Boolean {
        val now = SystemClock.elapsedRealtime()
        return warmQueue.any {
            !frames.containsKey(it.key) && it.key !in inFlight && !backoffLocked(it.key, now)
        } || LookaheadPlanner.pending(wanted.values.toList(), lookahead) { key ->
            frames.containsKey(key) || key in inFlight || backoffLocked(key, now)
        }.isNotEmpty()
    }

    /** Returns false when the loader is closed. */
    private fun awaitWork(): Boolean = lock.withLock {
        if (closed) return false
        if (hasWorkLocked()) return true
        workReady.await(IDLE_WAIT_MS, TimeUnit.MILLISECONDS)
        !closed
    }

    private fun decode(request: FrameRequest) {
        val outcome = try {
            decodeFrame(request)
        } catch (e: Exception) {
            Outcome.Corrupt(e)
        }
        when (outcome) {
            is Outcome.Ok -> {
                failurePolicy.onDecoded()
                lock.withLock { staleUntil.remove(request.key) }
                decoded.incrementAndGet()
                if (outcome.decoded.reused) reused.incrementAndGet()
                publish(request, outcome.decoded.bitmap)
            }

            Outcome.Stale -> finishUnreadable(
                request,
                IllegalStateException("Unreadable animation frame: ${request.key}"),
                stale = true,
            )

            is Outcome.Corrupt -> finishUnreadable(request, outcome.error, stale = false)
        }
    }

    /**
     * `dsh297`：读不到一帧时**不再直接记失败**。
     *
     * 旧实现（`finishFailed`）是 `failures++`，而 `failures` 是 loader 生命周期的全局计数、
     * 只有解码成功才清零 ⇒ 快速切形象时成片 miss 三次就把整个服务停掉（用户丢全部桌宠，
     * 还留不下任何 crash 记录）。现在：
     * 1. 记一次 [staleFrames]，给这个 key 一个 200ms 的退避（别空转）；
     * 2. 交给 [FrameFailurePolicy]：**同一 clip 连续失败且跨过时间窗**才升级；
     * 3. 升级后只报一次（[failureReported]），`failed` 的回调在主线程度 post。
     */
    private fun finishUnreadable(request: FrameRequest, error: Exception, stale: Boolean) {
        val now = SystemClock.elapsedRealtime()
        staleFrames.incrementAndGet()
        lock.withLock {
            inFlight -= request.key
            if (!closed) staleUntil[request.key] = now + STALE_RETRY_MS
            workReady.signalAll()
        }
        if (isClosed()) return
        // 限频日志：切换期可能几十条/秒，限到 1s/clip，验收用 grep 找它。
        val lastLog = staleLoggedAt[request.clip.id] ?: 0L
        if (now - lastLog >= 1000L) {
            staleLoggedAt[request.clip.id] = now
            Log.d(
                "PetOverlay",
                "frame ${if (stale) "stale" else "corrupt"}: clip=${request.clip.id} " +
                    "index=${request.index} error=${error.message}",
            )
        }
        if (failurePolicy.onFailure(request.clip.id, stale = stale, nowMs = now) &&
            failureReported.compareAndSet(false, true)
        ) {
            Log.w(
                "PetOverlay",
                "frame unreadable sustained: clip=${request.clip.id} stale=$stale ⇒ report",
            )
            handler.post { if (!isClosed()) failed(error) }
        }
    }

    private fun decodeFrame(request: FrameRequest): Outcome {
        val path = request.clip.framePath(request.index)
        val spare = lock.withLock { pool.removeFirstOrNull() }
        // 有可复用的位图就先试它：尺寸不合时 BitmapFactory 会**抛** IllegalArgumentException
        // （不是返回 null），而池里混着不同 clip 的尺寸，所以这里必须接住。
        if (spare != null) {
            val options = BitmapFactory.Options().apply {
                inMutable = true
                inBitmap = spare
            }
            val reused = try {
                val input = source.open(path) ?: return Outcome.Stale
                input.use { BitmapFactory.decodeStream(BufferedInputStream(it), null, options) }
            } catch (_: IllegalArgumentException) {
                null
            }
            if (reused != null) return Outcome.Ok(Decoded(reused, true))
            // BitmapFactory refused the spare; decode into a fresh bitmap instead.
            lock.withLock { if (pool.size < POOL_LIMIT) pool.addLast(spare) }
        }
        val input = source.open(path) ?: return Outcome.Stale
        val options = BitmapFactory.Options()
        // 关键：**每一次**解码都要可变位图（否则淘汰时 releaseToPoolLocked 直接返回，
        // 池永远空 ⇒ 每帧新分配约 0.9MB）。见本文件历史注释。
        options.inMutable = true
        val bitmap = input.use { BitmapFactory.decodeStream(BufferedInputStream(it), null, options) }
        return if (bitmap != null) {
            Outcome.Ok(Decoded(bitmap, false))
        } else {
            Outcome.Corrupt(IllegalStateException("Unreadable animation frame: $path"))
        }
    }

    /** 缺帧日志的限频表（clipId → 上次打印时刻）。 */
    private val staleLoggedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun publish(request: FrameRequest, bitmap: Bitmap) {
        lock.withLock {
            inFlight -= request.key
            if (closed) return
            revision++
            frames.put(request.key, Entry(bitmap, revision))?.let { releaseToPoolLocked(it.bitmap) }
            budget.record(request.key, bitmap.allocationByteCount.toLong())
            val keyEvery = request.clip.keyEvery
            if (keyEvery > 0 && request.index % keyEvery == 0) keyframes.add(request.key)
            // The frame we just produced is never the one we drop: evicting it
            // would ask the decoder for it again, forever.
            for (key in budget.overflow(0, keepKeysLocked() + request.key, keyframes)) {
                keyframes.remove(key)
                frames.remove(key)?.let {
                    budget.remove(key)
                    releaseToPoolLocked(it.bitmap)
                }
            }
            workReady.signalAll()
        }
        // `dsh286` 临时诊断：帧真的解出来了（限频 1s/clip，避免 25fps×多只刷爆 logcat）。
        val nowMs = SystemClock.elapsedRealtime()
        val lastMs = diagPublishAt[request.clip.id] ?: 0L
        if (nowMs - lastMs >= 1000L) {
            diagPublishAt[request.clip.id] = nowMs
            Log.d("PetOverlay", "frame publish: clip=${request.clip.id} index=${request.index}" +
                " bytes=${bitmap.allocationByteCount}")
        }
        if (notifyPending.compareAndSet(false, true)) {
            handler.post {
                notifyPending.set(false)
                if (!isClosed()) ready()
            }
        }
    }

    /** The frame each pet is showing right now; never evicted. */
    private fun keepKeysLocked(): Set<String> =
        wanted.values.mapTo(HashSet()) { frameKey(it.clip, it.index) }

    /**
     * A bitmap is only kept for reuse when no live frame and no recently
     * returned frame is that same object: a view could still paint it.
     */
    private fun releaseToPoolLocked(bitmap: Bitmap) {
        if (!bitmap.isMutable || pool.size >= POOL_LIMIT) return
        if (frames.values.any { it.bitmap === bitmap }) return
        if (recent.values.any { queue -> queue.any { it === bitmap } }) return
        pool.addLast(bitmap)
    }

    private fun isClosed(): Boolean = lock.withLock { closed }
}
