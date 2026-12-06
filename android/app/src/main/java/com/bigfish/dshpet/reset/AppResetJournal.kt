package com.bigfish.dshpet.reset

import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.arrayField
import com.bigfish.dshpet.pool.boolField
import com.bigfish.dshpet.pool.doubleField
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.pool.stringField
import java.io.File

/**
 * 重置的**记账本**：`filesDir/.reset-journal.json`。
 *
 * ## 为什么需要它
 * 文件删除不原子：可能在删完一半时进程被杀/断电。日记本让"这次重置到底做完了没有"
 * 在**下一次启动**还能被说出来（[Snapshot.unfinished]），而不是靠用户自己发现"设置还在"。
 *
 * ## 两条硬约束
 * 1. 它自己在 [ResetPlan.KNOWN_TOP_LEVEL] 之外 ⇒ 白名单删除不会把它删掉；
 * 2. 每次更新都**整份原子写**（`.tmp` → rename）：内容很小（≤ 20 项），简单优先。
 *
 * 纯 JVM（只碰 [File] 与 JSON），`AppResetDeleteTest` 用真文件钉住"失败要留账"。
 */
class AppResetJournal(private val file: File) {

    enum class State { PLANNED, WIPING, DONE, FAILED, ABORTED }

    data class Entry(val key: String, val status: String, val reason: String? = null)

    data class Snapshot(
        val state: State,
        val startedAt: Long,
        val wasRunning: Boolean,
        val entries: List<Entry>,
    ) {
        val failed: List<Entry> get() = entries.filter { it.status == FAILED }
        val unfinished: Boolean get() = state != State.DONE
    }

    fun write(state: State, wasRunning: Boolean, entries: List<Entry>, startedAt: Long) {
        val text = encode(state, wasRunning, entries, startedAt)
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    fun read(): Snapshot? {
        if (!file.isFile) return null
        val root = runCatching { Json.parseOrNull(file.readText(Charsets.UTF_8)) }.getOrNull() ?: return null
        val state = runCatching {
            State.valueOf((root.stringField("state") ?: "").uppercase())
        }.getOrDefault(State.ABORTED)
        val entries = root.arrayField("items").mapNotNull { node ->
            val key = node.stringField("key") ?: return@mapNotNull null
            val status = node.stringField("status") ?: SKIPPED
            val reason = node.stringField("reason")?.takeIf { it.isNotBlank() }
            Entry(key, status, reason)
        }
        return Snapshot(
            state = state,
            startedAt = root.doubleField("startedAt", 0.0).toLong(),
            wasRunning = root.boolField("wasRunning", false),
            entries = entries,
        )
    }

    fun clear() {
        runCatching { file.delete() }
    }

    private fun encode(state: State, wasRunning: Boolean, entries: List<Entry>, startedAt: Long): String =
        Json.write(
            JsonValue.Obj(
                mapOf(
                    "version" to JsonValue.Num(VERSION.toDouble()),
                    "state" to JsonValue.Str(state.name.lowercase()),
                    "startedAt" to JsonValue.Num(startedAt.toDouble()),
                    "wasRunning" to JsonValue.Bool(wasRunning),
                    "items" to JsonValue.Arr(
                        entries.map { entry ->
                            JsonValue.Obj(
                                buildMap {
                                    put("key", JsonValue.Str(entry.key))
                                    put("status", JsonValue.Str(entry.status))
                                    entry.reason?.let { put("reason", JsonValue.Str(it)) }
                                },
                            )
                        },
                    ),
                ),
            ),
        )

    companion object {
        const val VERSION = 1

        /** 删成功。 */
        const val OK = "ok"

        /** 删失败（这一项还在盘上）。 */
        const val FAILED = "failed"

        /** 本来就不存在 / 上次已删掉。 */
        const val SKIPPED = "skipped"
    }
}
