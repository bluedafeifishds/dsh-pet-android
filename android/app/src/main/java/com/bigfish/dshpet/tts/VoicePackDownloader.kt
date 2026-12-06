package com.bigfish.dshpet.tts

import android.content.Context
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 音色包下载器（dsh143）。
 *
 * 用户 2026-11-17 的架构裁决：「APK 带 Piper 底座 + 一键下载 VITS 大包」。
 * 本类只负责**把 zip 拉到本地**，拉完直接交给 [TtsModelStore.importZipFile]——
 * 导入/校验/空间预检/回滚这些已经在 dsh137 做扎实了，不再重复实现一套。
 *
 * 三条设计取舍：
 * 1. **下载到 `cacheDir/packs/`**：cache 被系统清理最多丢一次下载，不会污染模型目录；
 * 2. **落盘前先看 `Content-Length`**：宁可提前拒绝，也不要先占满用户空间再失败；
 * 3. **不压缩、不解析**：zip 原样落盘（用户要求「不要极限压缩 ONNX，直接打普通 zip」）。
 */
object VoicePackDownloader {

    private const val TAG = "VoicePackDl"

    /** 单个包上限：2GB（944MB 的大肥鱼包 + 余量；超过基本可以判定下错东西了）。 */
    private const val MAX_BYTES = 2048L * 1024 * 1024

    data class Result(val file: File?, val message: String, val ok: Boolean)

    /**
     * 下载 [url] 到 cache 里的 [name]。
     *
     * [onProgress] 回调 0f..1f；总长度未知时按"已下载字节数"回调 -1f（UI 显示为不确定态）。
     */
    fun download(
        context: Context,
        url: String,
        name: String = "voice_pack.zip",
        onProgress: (Float) -> Unit = {},
    ): Result {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return Result(null, "地址为空", false)
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            return Result(null, "只支持 http(s) 地址", false)
        }
        val dir = File(context.cacheDir, "packs").apply { mkdirs() }
        val out = File(dir, name)
        val tmp = File(dir, "$name.part")

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(trimmed).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 120_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/zip, application/octet-stream, */*")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val body = conn.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
                Log.w(TAG, "http $code: ${body.take(160)}")
                return Result(null, "HTTP $code", false)
            }
            val total = conn.contentLengthLong
            if (total > MAX_BYTES) {
                return Result(null, "包太大：${total / 1024 / 1024}MB（上限 2048MB）", false)
            }
            val free = dir.usableSpace
            if (total > 0 && free < total + 64L * 1024 * 1024) {
                return Result(null, "空间不足：还差约 ${(total + 64L * 1024 * 1024 - free) / 1024 / 1024}MB", false)
            }

            var written = 0L
            conn.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        written += n
                        if (written > MAX_BYTES) {
                            tmp.delete()
                            return Result(null, "超过 2048MB 上限，已中止", false)
                        }
                        onProgress(if (total > 0) (written.toFloat() / total).coerceIn(0f, 1f) else -1f)
                    }
                }
            }
            if (written < 1024) {
                tmp.delete()
                return Result(null, "下载内容只有 ${written}B，不是有效 zip", false)
            }
            if (!isZip(tmp)) {
                tmp.delete()
                return Result(null, "下载到的不是 zip（检查地址是否指向语音包）", false)
            }
            if (out.exists()) out.delete()
            if (!tmp.renameTo(out)) {
                tmp.delete()
                return Result(null, "落盘失败（改名被拒）", false)
            }
            Log.i(TAG, "downloaded ${written / 1024 / 1024}MB -> ${out.name}")
            Result(out, "已下载 ${written / 1024 / 1024}MB", true)
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            Log.w(TAG, "download failed: ${e.javaClass.simpleName}: ${e.message}")
            Result(null, "${e.javaClass.simpleName}: ${e.message}".take(160), false)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /** zip 魔数 `PK\x03\x04`：下错东西（HTML 错误页、403 页面）在这里就拦住。 */
    private fun isZip(f: File): Boolean {
        if (f.length() < 4) return false
        return runCatching {
            f.inputStream().use { s ->
                val b = ByteArray(4)
                if (s.read(b) != 4) return false
                b[0] == 0x50.toByte() && b[1] == 0x4B.toByte() &&
                    b[2] == 0x03.toByte() && b[3] == 0x04.toByte()
            }
        }.getOrDefault(false)
    }
}
