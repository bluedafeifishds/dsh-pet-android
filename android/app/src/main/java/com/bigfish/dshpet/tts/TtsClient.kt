package com.bigfish.dshpet.tts

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 主进程侧的 TTS 客户端（dsh125）：绑定 `:tts` 进程、把同步 AIDL 调用包成挂起函数。
 *
 * 三条约束：
 * 1. **只在需要时绑定**（第一次合成 / 查可用性），空闲时 `unbind` —— 一个常驻的 :tts
 *    进程会让系统更容易把整包判定成"重型后台"。
 * 2. **所有调用都在 IO 线程**，绝不在主线程调 `synthesize`（假引擎有 280ms 延迟，
 *    真引擎可能是几秒）。`onServiceConnected` 也在主线程，所以**回调里一次 binder 调用都不做**
 *    （dsh280：vits 首次建引擎 10s，曾因此触发 ANR —— 见 `connection` 上的注释）。
 * 3. **绑定超时要能返回 null**，而不是让队列卡死：调用方拿到 null 就标记该条失败。
 */
class TtsClient(private val context: Context) {

    private var service: ITtsService? = null
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = ITtsService.Stub.asInterface(binder)
            // ⚠️ **回调里禁止任何 binder 调用**（dsh280）。这里跑在**主线程**：
            // 之前第 33 行顺手调了 `service.engineName()`，而 `:tts` 侧 `engineName()` →
            // `engineOrCreate()` 会现场创建内置 vits 引擎（真机实测 **10 秒**），
            // 主线程被同步 binder 卡死 ⇒ 5 秒判定 ANR（dropbox 08:26 `Input dispatching timed out`）。
            // 下一任若想"顺手查一下引擎名也无所谓"：它不是 fast-path，它会建整个引擎。
            Log.i(TAG, "connected")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            Log.w(TAG, "disconnected")
        }
    }

    /** 绑定（幂等）。失败不抛，只是让后续 `available()` 返回 false。 */
    suspend fun bind(timeoutMs: Long = 5_000L): Boolean = withContext(Dispatchers.IO) {
        if (service != null) return@withContext true
        runCatching {
            context.bindService(
                Intent(context, TtsService::class.java).setAction(ACTION),
                connection,
                Context.BIND_AUTO_CREATE,
            ).also { bound = it }
        }.getOrDefault(false)
        if (!bound) return@withContext false
        // 等 onServiceConnected 回来（最多 timeout），别无限等。
        withTimeoutOrNull(timeoutMs) {
            while (service == null) {
                kotlinx.coroutines.delay(20)
            }
            true
        } ?: false
    }

    suspend fun available(): Boolean = withContext(Dispatchers.IO) {
        if (!bind()) return@withContext false
        runCatching { service?.isAvailable() == true }.getOrDefault(false)
    }

    /** dsh147：让 `:tts` 丢掉当前引擎，下次合成时重新选（导入/删除音色包后调用 = 自动加载）。 */
    suspend fun reload() = withContext(Dispatchers.IO) {
        if (!bind()) return@withContext
        runCatching { service?.shutdown() }
            .onFailure { Log.w(TAG, "reload failed: ${it.javaClass.simpleName}") }
    }

    /**
     * dsh149：切换音色（形象 ↔ 音色绑定）。
     *
     * @param modelId 模型目录名 / [VoiceBindingStore.BUILTIN] / null=自动
     * @return 切换后的状态一行（`:tts` 未起来时返回 null，调用方按"静默失败"处理）
     *
     * 全在 `Dispatchers.IO`：AIDL 那侧只记意愿 + 关旧引擎（不建图），所以不会卡住 UI；
     * 真正建图推迟到下一次合成。
     */
    suspend fun selectVoice(modelId: String?): String? = withContext(Dispatchers.IO) {
        if (!bind()) return@withContext null
        runCatching { service?.selectVoice(modelId.orEmpty()) }
            .onFailure { Log.w(TAG, "selectVoice failed: ${it.javaClass.simpleName}") }
            .getOrNull()
    }

    suspend fun engineName(): String = withContext(Dispatchers.IO) {
        if (!bind()) return@withContext "none"
        runCatching { service?.engineName() }.getOrNull() ?: "none"
    }

    /** dsh127：引擎 + 模型状态（BYOM 验收用；`:tts` 未起来时返回 none）。 */
    suspend fun status(): String = withContext(Dispatchers.IO) {
        if (!bind()) return@withContext "none"
        runCatching { service?.status() }.getOrNull() ?: "none"
    }

    /**
     * dsh173：上一次合成的语义码个数；`-1` = 未知/失败。
     *
     * 判定 UB-30 用它：`== TtsPipeline.MAX_STEPS` 就是「这句被截断」的铁证。
     * **不依赖字数阈值** —— 那个数跨版本/跨模型包就失效。
     */
    suspend fun lastCodes(): Int = withContext(Dispatchers.IO) {
        if (!bind()) return@withContext -1
        // `service?.lastCodes()` 是 `Int?`（service 可能为 null），所以用 getOrNull 再兜底。
        runCatching { service?.lastCodes() }.getOrNull() ?: -1
    }

    /** 合成；失败/超时返回 null。 */
    suspend fun synthesize(text: String, voiceId: String = DEFAULT_VOICE): ByteArray? =
        withContext(Dispatchers.IO) {
            if (!bind()) return@withContext null
            runCatching { service?.synthesize(text, voiceId) }
                .onFailure { Log.w(TAG, "synthesize threw: ${it.javaClass.simpleName}") }
                .getOrNull()
        }

    suspend fun release() = withContext(Dispatchers.IO) {
        if (bound) {
            runCatching { context.unbindService(connection) }
            bound = false
            service = null
        }
    }

    companion object {
        private const val TAG = "TtsClient"
        private const val ACTION = "com.bigfish.dshpet.tts.BIND"
        const val DEFAULT_VOICE = "builtin"
    }
}