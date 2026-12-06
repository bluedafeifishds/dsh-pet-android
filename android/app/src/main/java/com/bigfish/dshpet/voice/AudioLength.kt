package com.bigfish.dshpet.voice

/**
 * 从 **WAV 头**算精确时长（dsh205，纯函数，零 Android 依赖）。
 *
 * ## 为什么需要它
 *
 * 爆音排查中发现 `MediaMetadataRetriever` 这条路对两类文件不可靠：
 * - **极短片段**（TTS 出来的单字、用户剪的 100ms 音效）：`durationOf` 原本把
 *   `< 200ms` 的读数**当成读失败**，退回 4000ms 保守值 ⇒ 尾部淡出被排到 4 秒后 ⇒
 *   **等于完全没淡出**，片段在非零波形处自然结束 = 那声「咔哒」。
 * - **读不出元数据的文件**：同样退回 4000ms，同样的后果。
 *
 * 而 WAV 的时长是可以**从头部精确算出来**的（`data` 块长度 ÷ 每秒字节数），
 * 不需要解码器、不需要读整个文件。TTS 产物和我们自己合成的音频都是 WAV，
 * 这条路径覆盖了绝大多数实际会响的音频。
 *
 * ## 边界
 *
 * 不是 WAV / 头被截断 / 字段为 0 / 流式 WAV（`data` 长度为 0xFFFFFFFF）⇒ 返回 null，
 * 调用方退回原来的元数据方案。**宁可返回 null 也不要猜一个数**——猜错的数会被拿去
 * 排淡出，错得比没有更糟（见上）。
 */
object AudioLength {

    /** 只读文件开头这么多字节足够解析头（含常见 LIST/INFO 块）。 */
    const val HEADER_BYTES = 8 * 1024

    /**
     * @param header 文件**开头**的字节（建议 [HEADER_BYTES] 个）
     * @param fileLength 文件总长度（`data` 块声明得比文件大时用来兜底）
     * @return 毫秒；不是合法的 PCM WAV 时为 null
     */
    fun wavMillis(header: ByteArray, fileLength: Long): Long? {
        if (header.size < 44) return null
        if (!asciiEquals(header, 0, "RIFF")) return null
        if (!asciiEquals(header, 8, "WAVE")) return null

        var format: Int? = null
        var channels = 0
        var sampleRate = 0L
        var bits = 0

        var offset = 12
        while (offset + 8 <= header.size) {
            val id = String(header, offset, 4, Charsets.US_ASCII)
            val size = readLe32(header, offset + 4)
            if (size < 0L) return null
            val body = offset + 8

            when (id) {
                "fmt " -> {
                    if (body + 16 > header.size) return null
                    format = readLe16(header, body)
                    channels = readLe16(header, body + 2)
                    sampleRate = readLe32(header, body + 4)
                    bits = readLe16(header, body + 14)
                }

                "data" -> {
                    val declared = size
                    // 0 / 0xFFFFFFFF = 流式或长度未知；声明超过文件长度 = 尾部被截断。
                    val actual = if (declared <= 0L || declared == 0xFFFF_FFFFL || body + declared > fileLength) {
                        fileLength - body
                    } else {
                        declared
                    }
                    if (actual <= 0L) return null
                    return millisOf(actual, channels, sampleRate, bits, format)
                }
            }

            // 块之间按偶数对齐（奇数长度块后面有 1 字节填充）。
            val advance = 8L + size + (size % 2L)
            if (advance <= 0L) return null
            offset = (offset + advance).toInt()
            if (offset < 0) return null
        }
        return null
    }

    private fun millisOf(bytes: Long, channels: Int, sampleRate: Long, bits: Int, format: Int?): Long? {
        if (channels <= 0 || sampleRate <= 0L || bits <= 0) return null
        // 只认 PCM(1) 与 IEEE float(3)：其它格式（ADPCM 等）的"字节÷率"算出来不是时长。
        if (format != null && format != 1 && format != 3) return null
        val bytesPerSecond = sampleRate * channels * (bits / 8)
        if (bytesPerSecond <= 0L) return null
        return bytes * 1000L / bytesPerSecond
    }

    private fun asciiEquals(bytes: ByteArray, offset: Int, expected: String): Boolean {
        if (offset + expected.length > bytes.size) return false
        for (i in expected.indices) {
            if (bytes[offset + i] != expected[i].code.toByte()) return false
        }
        return true
    }

    private fun readLe16(bytes: ByteArray, offset: Int): Int {
        if (offset + 2 > bytes.size) return 0
        return (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun readLe32(bytes: ByteArray, offset: Int): Long {
        if (offset + 4 > bytes.size) return -1L
        var value = 0L
        for (i in 0 until 4) {
            value = value or ((bytes[offset + i].toLong() and 0xFFL) shl (8 * i))
        }
        return value
    }
}
