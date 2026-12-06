package com.bigfish.dshpet.voice

/**
 * 语音包导入的**纯规则**部分（P3.1，用户 2026-10-25 清债指令第 4 条）。
 *
 * 只做筛选与命名，不碰文件系统，所以可以在 JVM 单测里逐条钉死。
 * 真正的复制在 [VoiceImporter] 里做。
 *
 * 三条规则：
 * 1. **只收 ogg / mp3 / wav**——SoundPool 能解的格式。别的一律拒绝，不猜。
 * 2. **单文件 ≤ 5 MB、一次总量 ≤ 20 MB**——SoundPool 会把整个文件解进内存，
 *    不设上限就是给低端机埋雷。超限**整体拒绝**而不是悄悄截一半。
 * 3. **文件名必须能对上 key**（`lore1` / `click3`…）。对不上的文件不导入——
 *    导了也永远不会被播到，属于垃圾数据。
 */
object VoiceRules {

    /** SoundPool 能解的容器格式。 */
    val ALLOWED_EXTENSIONS = setOf("ogg", "mp3", "wav")

    const val MAX_FILE_BYTES = 5L * 1024 * 1024

    const val MAX_TOTAL_BYTES = 20L * 1024 * 1024

    data class Candidate(val name: String, val bytes: Long, val key: String?)

    data class Plan(
        val accepted: List<Candidate> = emptyList(),
        val rejected: List<Rejected> = emptyList(),
    ) {
        val totalBytes: Long get() = accepted.sumOf { it.bytes }
    }

    data class Rejected(val name: String, val reason: Reason)

    enum class Reason {
        /** 扩展名不是 ogg/mp3/wav。 */
        UNSUPPORTED_FORMAT,

        /** 大于单文件上限。 */
        FILE_TOO_LARGE,

        /** 对不上任何已知 key，导了也不会播。 */
        UNKNOWN_KEY,

        /** 空文件或读不出体积。 */
        EMPTY,
    }

    /** 文件名去掉扩展名就是 key。 */
    fun keyOf(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot <= 0) fileName else fileName.substring(0, dot)
    }

    fun extensionOf(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot < 0) "" else fileName.substring(dot + 1).lowercase()
    }

    /**
     * 给一批候选文件出导入计划。
     *
     * 总量按**接受集**累加，一旦超过总上限，后面的全部按 `FILE_TOO_LARGE` 拒掉
     * （不偷偷降级成部分导入，用户得知道哪些没进去）。
     */
    fun plan(candidates: List<Candidate>): Plan {
        val accepted = ArrayList<Candidate>()
        val rejected = ArrayList<Rejected>()
        var bytes = 0L
        for (c in candidates) {
            when {
                c.bytes <= 0L -> rejected += Rejected(c.name, Reason.EMPTY)
                extensionOf(c.name) !in ALLOWED_EXTENSIONS ->
                    rejected += Rejected(c.name, Reason.UNSUPPORTED_FORMAT)
                c.bytes > MAX_FILE_BYTES -> rejected += Rejected(c.name, Reason.FILE_TOO_LARGE)
                c.key == null -> rejected += Rejected(c.name, Reason.UNKNOWN_KEY)
                bytes + c.bytes > MAX_TOTAL_BYTES -> rejected += Rejected(c.name, Reason.FILE_TOO_LARGE)
                else -> {
                    accepted += c
                    bytes += c.bytes
                }
            }
        }
        return Plan(accepted, rejected)
    }

    /** 按已知 key 表检查候选文件名。 */
    fun planFiles(entries: List<Pair<String, Long>>): Plan = plan(
        entries.map { (name, size) ->
            val key = keyOf(name).takeIf { VoiceLines.LINES.containsKey(it) }
            Candidate(name, size, key)
        },
    )
}