package com.bigfish.dshpet.diag

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.bigfish.dshpet.AccessibilityStatus
import com.bigfish.dshpet.IslandA11yService
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 轻量诊断日志（dsh204，**只用于排查「真我被系统判『应用异常操控行为』并关掉无障碍」**）。
 *
 * ## 三条设计约束（用户 2026-11-21 原话要求）
 *
 * 1. **不许大量影响性能**：常规事件**只累加计数**，每秒汇总成一行；只有生命周期/异常这种
 *    "次数极少但关键"的事件才逐条落盘。任何一秒钟最多落 [MAX_LINES_PER_SECOND] 行。
 * 2. **不许要求用户连电脑**：日志落在应用私有目录，界面上点一下就通过系统分享面板导出
 *    （微信 / 文件管理器 / 邮件都行）。要 adb 才能看的日志等于不存在。
 * 3. **诊断阶段不许大规模重构无障碍服务**：这里只**观察**，不改 `IslandA11yService` 的行为。
 *    （`onAccessibilityEvent` 原本是空实现，现在只是把它收到的事件记一笔。）
 *
 * ## 记录什么
 *
 * - 无障碍：服务连接 / 解绑 / 销毁 / 中断、系统开关状态变化（含变化前 10 秒的点击次数）、
 *   收到的事件类型与来源包名；
 * - 手势：`dispatchGesture` 调用次数（本项目**一次都不该有**，恒 0 本身是证据）；
 * - 桌宠：点击次数、台词触发次数；
 * - 悬浮窗：add / update / remove 次数与关键行；
 * - 异常：未捕获异常的完整堆栈。
 *
 * ## 生命周期
 *
 * `start()` 幂等，从 `MainActivity` / `PetOverlayService` / `IslandA11yService` 都能拉起。
 * 日志文件 `files/diag/diag-<pid>-<n>.log`，单文件上限 [MAX_FILE_BYTES]，最多保留 [KEEP_FILES] 个。
 */
object Diag {

    /**
     * 诊断开关。
     *
     * **2026-11-21 关掉**：GT8「应用异常操控行为」用户已确认不再复现（2026-11-21 04:36
     * 「做的非常好，真我gt8上我刚才测到现在已经没有问题了」），诊断线关闭；
     * 且下一批开始是 **5 Tab UI 重构**，带着诊断埋点跑会干扰性能基线。
     *
     * ⚠️ **要重新打开只改这一个常量**，代码路径全部保留（`start()` 幂等、各入口都已接好）。
     * 「关于」页那个「导出诊断日志」入口暂时保留 —— 它导的是**已有**的日志文件，
     * 不依赖本开关是否开着；正式发布前连同入口一起删（`Diag.export`）。
     */
    const val ENABLED = false

    private const val TAG = "PetDiag"
    private const val MAX_FILE_BYTES = 512 * 1024L
    private const val KEEP_FILES = 3
    private const val MAX_LINES_PER_SECOND = 20
    private const val MAX_PENDING = 4_000

    private val thread = HandlerThread("pet-diag").apply { start() }
    private val handler = Handler(thread.looper)

    private val counters = ConcurrentHashMap<String, AtomicInteger>()
    private val pending = AtomicInteger()
    private val dropped = AtomicInteger()

    /** 每秒聚合一次；只留最近 10 秒的点击量，用于「系统关无障碍那一刻前后发生了什么」。 */
    private val recentClicks = ArrayDeque<Int>()

    @Volatile
    private var dir: File? = null

    @Volatile
    private var started = false

    /** 已经在 `onServiceConnected` 里记过连接，避免重复。 */
    @Volatile
    private var state: AccessibilityStatus.State? = null

    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val flush = object : Runnable {
        override fun run() {
            if (!ENABLED) return
            flushCounters()
            runCatching { watchAccessibility() }
            handler.postDelayed(this, 1_000L)
        }
    }

    // ---- 对外 API -----------------------------------------------------------

    fun start(context: Context) {
        if (!ENABLED || started) return
        synchronized(this) {
            if (started) return
            started = true
        }
        val app = context.applicationContext
        dir = File(app.filesDir, "diag").apply { mkdirs() }
        rotateIfNeeded()
        handler.post {
            append(
                "==== diag start v1 ====\n" +
                    "time=${stamp()}\n" +
                    "model=${Build.MODEL} device=${Build.DEVICE} brand=${Build.BRAND}\n" +
                    "android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT}\n" +
                    "pid=${android.os.Process.myPid()}\n",
            )
        }
        installCrashHandler()
        handler.post(flush)
    }

    /** 累加计数：高频路径**只调这个**，不落盘。 */
    fun count(key: String) {
        if (!ENABLED) return
        counters.getOrPut(key) { AtomicInteger() }.incrementAndGet()
    }

    /** 逐条落盘（只给低频但关键的事件用）。 */
    fun log(category: String, message: String) {
        if (!ENABLED) return
        if (pending.get() > MAX_PENDING) {
            dropped.incrementAndGet()
            return
        }
        val line = "${stamp()} $category $message"
        handler.post {
            pending.decrementAndGet()
            append(line + "\n")
        }
        pending.incrementAndGet()
    }

    fun exception(category: String, throwable: Throwable) {
        if (!ENABLED) return
        log(category, "throwable=${throwable.javaClass.name}: ${throwable.message}")
        log(category, throwable.stackTraceToString())
    }

    /** 一行现状，给界面与导出文件的头部用。 */
    fun snapshot(context: Context): String {
        val a11yState = runCatching { currentState(context) }.getOrNull()
        val live = counters.entries.joinToString(" ") { "${it.key}=${it.value.get()}" }
        return "a11y=$a11yState counters=[$live] files=${files().size} dropped=${dropped.get()}"
    }

    /** 把已有的日志拼成一个文件，交给系统分享面板。 */
    fun export(context: Context): File? {
        if (!ENABLED) return null
        val base = dir ?: return null
        val target = File(base, "diag-export-${System.currentTimeMillis()}.txt")
        return runCatching {
            target.bufferedWriter().use { out ->
                out.write("==== 肥鱼百变盒 诊断日志导出 ====\n")
                out.write("exportedAt=${stamp()}\n")
                out.write(snapshot(context) + "\n")
                out.write("version=${versionName(context)}\n")
                for (file in files()) {
                    out.write("\n---- ${file.name} ----\n")
                    file.forEachLine { out.write(it + "\n") }
                }
            }
            target
        }.onFailure { Log.w(TAG, "export failed", it) }.getOrNull()
    }

    fun shareIntent(context: Context, file: File): Intent {
        val authority = "${context.packageName}.diag"
        val uri: Uri = FileProvider.getUriForFile(context, authority, file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "肥鱼百变盒诊断日志")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** 已经落盘的日志文件（旧的在前）。 */
    fun files(): List<File> {
        val base = dir ?: return emptyList()
        return base.listFiles { f -> f.isFile && f.name.startsWith("diag-") && f.name.endsWith(".log") }
            ?.sortedBy { it.name }
            .orEmpty()
    }

    // ---- 内部 ---------------------------------------------------------------

    private fun versionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    }.getOrDefault("?")

    private fun flushCounters() {
        if (counters.isEmpty()) return
        val parts = StringBuilder()
        var clicks = 0
        for ((key, value) in counters) {
            val n = value.getAndSet(0)
            if (n == 0) continue
            parts.append(key).append('=').append(n).append(' ')
            if (key == "pet.click") clicks += n
        }
        val lost = dropped.getAndSet(0)
        if (lost > 0) parts.append("dropped=").append(lost).append(' ')
        recentClicks.addLast(clicks)
        while (recentClicks.size > 10) recentClicks.removeFirst()
        if (parts.isEmpty()) return
        append("${stamp()} tick ${parts.toString().trim()}\n")
    }

    /**
     * 每秒看一眼无障碍状态。
     *
     * 只有**状态变化**才落盘 —— 这是本诊断最想要的一条证据：
     * 系统把无障碍关掉的那一刻，前 10 秒用户点了多少次、窗口有没有在动。
     */
    private fun watchAccessibility() {
        val context = appContext ?: return
        val now = currentState(context)
        val previous = state
        state = now
        if (previous == now) return
        if (previous == null) {
            log("a11y.state", "initial=$now")
            return
        }
        val clicks = recentClicks.sum()
        log(
            "a11y.state",
            "changed $previous -> $now clicksInLast10s=$clicks " +
                "bound=${IslandA11yService.instance != null}",
        )
    }

    private fun currentState(context: Context): AccessibilityStatus.State {
        val csv = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        )
        return AccessibilityStatus.of(
            bound = IslandA11yService.instance != null,
            enabledServicesCsv = csv,
            component = AccessibilityStatus.component(context.packageName),
        )
    }

    @Volatile
    private var appContext: Context? = null

    fun rememberContext(context: Context) {
        appContext = context.applicationContext
    }

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { Diag.exception("crash", e) }
            // 把最后几行立刻刷盘，避免进程死掉时日志还在内存里。
            runCatching { handler.post { append("${stamp()} crash thread=${t.name}\n") } }
            previous?.uncaughtException(t, e)
        }
    }

    private fun rotateIfNeeded() {
        val base = dir ?: return
        val current = currentFile(base)
        if (!current.exists() || current.length() < MAX_FILE_BYTES) return
        val old = base.listFiles { f -> f.isFile && f.name.startsWith("diag-") && f.name.endsWith(".log") }
            ?.sortedBy { it.name }
            .orEmpty()
        if (old.size >= KEEP_FILES) old.firstOrNull()?.delete()
    }

    private var fileIndex = 0

    private fun currentFile(base: File): File {
        val stamp = SystemClock.elapsedRealtime() / 3_600_000L
        return File(base, "diag-${android.os.Process.myPid()}-$fileIndex-$stamp.log")
    }

    /** 每秒钟的落盘行数预算（**性能红线**：诊断日志不许把主线程/磁盘拖慢）。 */
    private var linesSecond = 0
    private var secondBucket = 0L

    private fun append(text: String) {
        val base = dir ?: return
        val bucket = SystemClock.elapsedRealtime() / 1_000L
        if (bucket != secondBucket) {
            secondBucket = bucket
            linesSecond = 0
        }
        if (linesSecond >= MAX_LINES_PER_SECOND) {
            dropped.incrementAndGet()
            return
        }
        linesSecond += 1
        runCatching {
            if (fileIndex == 0) {
                fileIndex = (base.listFiles()?.size ?: 0) + 1
            }
            val file = currentFile(base)
            if (file.length() > MAX_FILE_BYTES) {
                fileIndex += 1
                rotateIfNeeded()
            }
            file.appendText(text)
        }
    }

    private fun stamp(): String = timeFormat.format(Date())
}
