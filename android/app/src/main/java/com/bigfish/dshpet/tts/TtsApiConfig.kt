package com.bigfish.dshpet.tts

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * 网页端 TTS 接口的配置（dsh142）。
 *
 * 背景：用户 2026-11-17 的裁决是「只需要给我们的应用装个语音生成的 tts/RVC 的 api 接入接口就行」。
 * 也就是说**端上不再强制跑 ONNX**：只要配好一个 HTTP 地址，App 就把文字 POST/GET 过去，
 * 拿回 WAV 直接播——推理在服务端（可以是用户自己的 GPT-SoVITS `api_v2.py`，也可以是 RVC 链路）。
 *
 * 为什么单独用一个 JSON 文件而不是塞进 [com.bigfish.dshpet.PetOptions]：
 * `:tts` 是**独立进程**，它只关心这一小块配置；走 SettingsBackend 会把整个配置对象搬进子进程，
 * 而且那边的键名/迁移规则跟 TTS 无关，耦合不划算。
 */
data class TtsApiConfig(
    /** 服务基址，如 `http://192.168.1.10:9880`；空串表示未配置。 */
    val baseUrl: String = "",
    /** 参考音频路径（服务端可见的路径，不是手机上的路径）。留空则不传。 */
    val refAudioPath: String = "",
    /** 参考音频的转写文本。 */
    val promptText: String = "",
    /** 总开关：开=优先走网页接口，关=走端上 ONNX。 */
    val enabled: Boolean = false,
    /** 单次请求超时（毫秒）。端到端合成 10s 内的句子通常 2~8s。 */
    val timeoutMs: Int = 60_000,
) {
    fun ready(): Boolean = enabled && baseUrl.isNotBlank()
}

/**
 * `TtsApiConfig` 的落盘/读取。
 *
 * 路径 `files/settings/tts_api.json`：主进程写、`:tts` 进程读，两边同一个 `filesDir`。
 */
object TtsApiConfigStore {

    private const val TAG = "TtsApi"
    private const val DIR = "settings"
    private const val FILE = "tts_api.json"

    fun file(context: Context): File = File(File(context.filesDir, DIR), FILE)

    fun load(context: Context): TtsApiConfig {
        val f = file(context)
        if (!f.isFile) return TtsApiConfig()
        return runCatching {
            val o = JSONObject(f.readText())
            TtsApiConfig(
                baseUrl = o.optString("baseUrl", "").trim(),
                refAudioPath = o.optString("refAudioPath", "").trim(),
                promptText = o.optString("promptText", "").trim(),
                enabled = o.optBoolean("enabled", false),
                timeoutMs = o.optInt("timeoutMs", 60_000).coerceIn(5_000, 300_000),
            )
        }.onFailure { Log.w(TAG, "load failed: ${it.javaClass.simpleName}") }
            .getOrDefault(TtsApiConfig())
    }

    fun save(context: Context, config: TtsApiConfig) {
        val f = file(context)
        f.parentFile?.mkdirs()
        val o = JSONObject()
            .put("baseUrl", config.baseUrl.trim())
            .put("refAudioPath", config.refAudioPath.trim())
            .put("promptText", config.promptText.trim())
            .put("enabled", config.enabled)
            .put("timeoutMs", config.timeoutMs)
        runCatching { f.writeText(o.toString()) }
            .onFailure { Log.w(TAG, "save failed: ${it.javaClass.simpleName}") }
    }
}
