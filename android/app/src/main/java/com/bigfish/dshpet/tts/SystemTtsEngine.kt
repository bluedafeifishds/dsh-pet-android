package com.bigfish.dshpet.tts

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 系统语音兜底引擎（dsh143）。
 *
 * ## 为什么需要它
 * 用户要求「装完立马能出声」。端上 ONNX 需要用户下载 944MB 音色包，网页接口需要一台有卡的服务器，
 * 两者都可能在第一时间不可用。Android 自带 TTS **零字节、装完即用**，正好补这个空档——
 * 音质当然比不了大肥鱼，但它保证"桌宠不会是个哑巴"。
 *
 * ## 契约
 * `synthesizeToFile` 把结果写到 cache 里的临时 wav，读完立刻删。整条流程用
 * [UtteranceProgressListener] + latch 等完成事件（轮询文件大小会在慢设备上读到半个文件）。
 *
 * 注意：`TextToSpeech` 必须在有 Looper 的线程初始化；`:tts` 是 Service 进程，没这个问题。
 */
class SystemTtsEngine(private val context: Context) : TtsEngine {

    private var tts: TextToSpeech? = null
    private val ready = AtomicBoolean(false)

    override fun name(): String = "system-tts"

    override fun available(): Boolean = init()

    private fun init(): Boolean {
        if (ready.get()) return true
        synchronized(this) {
            if (ready.get()) return true
            val latch = CountDownLatch(1)
            val engine = TextToSpeech(context) { status ->
                if (status == TextToSpeech.SUCCESS) ready.set(true)
                latch.countDown()
            }
            tts = engine
            // 初始化是异步的：等 4 秒，等不到就当这台机器没有可用系统语音。
            if (!latch.await(4, TimeUnit.SECONDS) || !ready.get()) {
                Log.w(TAG, "system tts not available")
                runCatching { engine.shutdown() }
                tts = null
                return false
            }
            runCatching {
                val zh = Locale.CHINA
                if (engine.isLanguageAvailable(zh) >= TextToSpeech.LANG_AVAILABLE) {
                    engine.language = zh
                }
            }
            Log.i(TAG, "system tts ready")
            return true
        }
    }

    override fun synthesize(text: String, voiceId: String): ByteArray? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        if (!init()) return null
        val engine = tts ?: return null
        val out = File(context.cacheDir, "sys-tts-${System.nanoTime()}.wav")
        val done = CountDownLatch(1)
        val failed = AtomicBoolean(false)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                done.countDown()
            }

            @Deprecated("legacy callback", ReplaceWith("onError(String?, Int)"))
            override fun onError(utteranceId: String?) {
                failed.set(true)
                done.countDown()
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                failed.set(true)
                done.countDown()
            }
        })
        val code = engine.synthesizeToFile(clean, Bundle(), out, "utt-${System.nanoTime()}")
        if (code != TextToSpeech.SUCCESS) {
            out.delete()
            return null
        }
        // 一句 10 个字通常 2~3 秒；给 30 秒余量，超时就当失败（不要卡住整个队列）。
        if (!done.await(30, TimeUnit.SECONDS) || failed.get()) {
            Log.w(TAG, "synthesize timeout/failed")
            out.delete()
            return null
        }
        val bytes = runCatching { out.readBytes() }.getOrNull()
        out.delete()
        if (bytes == null || bytes.size <= 44) return null
        Log.i(TAG, "ok ${bytes.size}B for ${clean.length} chars")
        return bytes
    }

    fun close() {
        runCatching { tts?.shutdown() }
        tts = null
        ready.set(false)
    }

    private companion object {
        const val TAG = "SystemTts"
    }
}
