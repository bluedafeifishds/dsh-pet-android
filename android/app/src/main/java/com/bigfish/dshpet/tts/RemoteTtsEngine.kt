package com.bigfish.dshpet.tts

import android.util.Log
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 网页端 TTS 接口引擎（dsh142）。
 *
 * 协议对齐 **GPT-SoVITS 官方 `api_v2.py`** 的 `GET /tts`（也是社区最常见的自建部署形态）：
 *
 * ```
 * GET {base}/tts?text=..&text_lang=zh&ref_audio_path=..&prompt_lang=zh
 *              &prompt_text=..&text_split_method=cut5&batch_size=1&media_type=wav
 * ```
 *
 * 返回体就是 WAV 字节，本类只做三件事：拼 URL、发请求、校验返回确实是 RIFF/WAVE。
 * 失败一律返回 null（上层按"合成失败"处理），不抛异常——和 [TtsEngine] 的契约一致。
 *
 * 为什么不用 OkHttp：工程里一个网络库都没有，加依赖会改 `build.gradle` 和打包体积；
 * `HttpURLConnection` 够用，且能在 `:tts` 进程里随便用。
 */
class RemoteTtsEngine(
    private val config: TtsApiConfig,
) : TtsEngine {

    override fun name(): String = "web-api"

    override fun available(): Boolean = config.ready()

    override fun synthesize(text: String, voiceId: String): ByteArray? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        if (!config.ready()) return null
        val url = buildUrl(clean) ?: return null
        val started = System.currentTimeMillis()
        val bytes = runCatching { fetch(url) }
            .onFailure { Log.w(TAG, "request failed: ${it.javaClass.simpleName}: ${it.message}") }
            .getOrNull() ?: return null
        if (!isWav(bytes)) {
            // 服务端报错时返回的是 JSON，这里把前 200 字节打出来，比"静默失败"好排查得多。
            Log.w(TAG, "not a wav (${bytes.size}B): ${head(bytes)}")
            return null
        }
        Log.i(TAG, "ok ${bytes.size}B in ${System.currentTimeMillis() - started}ms text=${clean.length}")
        return bytes
    }

    /** 拼接请求 URL；任何一段拼不出来就返回 null（宁可不发，也不要发一个半截请求）。 */
    private fun buildUrl(text: String): String? {
        val base = config.baseUrl.trimEnd('/')
        if (base.isBlank()) return null
        val sb = StringBuilder(base)
        sb.append("/tts?text=").append(enc(text))
        sb.append("&text_lang=zh")
        if (config.refAudioPath.isNotBlank()) {
            sb.append("&ref_audio_path=").append(enc(config.refAudioPath))
        }
        sb.append("&prompt_lang=zh")
        if (config.promptText.isNotBlank()) {
            sb.append("&prompt_text=").append(enc(config.promptText))
        }
        sb.append("&text_split_method=cut5&batch_size=1&media_type=wav")
        return sb.toString()
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun fetch(url: String): ByteArray {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = config.timeoutMs
            instanceFollowRedirects = true
            setRequestProperty("Accept", "audio/wav, */*")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { s ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = s.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    // 防御：单句音频不该超过 20MB，超了说明对面回的不是音频。
                    if (out.size() > MAX_BYTES) break
                }
                out.toByteArray()
            } ?: ByteArray(0)
            if (code !in 200..299) {
                Log.w(TAG, "http $code: ${head(body)}")
            }
            return body
        } finally {
            conn.disconnect()
        }
    }

    private fun isWav(b: ByteArray): Boolean =
        b.size > 44 &&
            b[0] == 'R'.code.toByte() && b[1] == 'I'.code.toByte() &&
            b[2] == 'F'.code.toByte() && b[3] == 'F'.code.toByte() &&
            b[8] == 'W'.code.toByte() && b[9] == 'A'.code.toByte() &&
            b[10] == 'V'.code.toByte() && b[11] == 'E'.code.toByte()

    private fun head(b: ByteArray): String =
        runCatching { String(b, 0, minOf(b.size, 200), Charsets.UTF_8) }.getOrDefault("")

    private companion object {
        const val TAG = "RemoteTts"

        /** 单次返回体上限：20MB（32kHz 单声道 16bit 约等于 5 分钟）。 */
        const val MAX_BYTES = 20 * 1024 * 1024
    }
}
