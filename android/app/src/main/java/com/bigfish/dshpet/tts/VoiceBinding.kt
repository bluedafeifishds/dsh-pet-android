package com.bigfish.dshpet.tts

import android.content.Context
import android.util.Log
import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.pool.stringField
import java.io.File

/**
 * dsh149：**形象 ↔ 音色绑定**（用户 2026-11-18 的"杀手级功能"）。
 *
 * ## 用户原话（需求来源）
 * > 「单个形象可以配置专属的 TTS 模型和参数（外观与音色绑定）。比如用'大肥鱼'形象，
 * >   就自动切到大肥鱼音色；换成'昔涟'形象，就切到昔涟音色。」
 *
 * ## 三层优先级（谁的优先级最高）
 * ```
 * ① 用户给这个形象手动绑定的音色   ← voice_bindings.json 的 skins[skinId]
 * ② 形象包 manifest 里声明的推荐音色 ← "voiceId" / "default_tts"
 * ③ 全局默认音色                  ← voice_bindings.json 的 global
 * ④ 都没有 → 内置极简音色（永远能出声的兜底）
 * ```
 *
 * ## 为什么存成独立文件、不塞进形象登记簿
 * 形象包可以升级/重装，而"我给它配了哪个音色"是**用户的选择**，不该被重装冲掉；
 * 反过来卸载形象时也不该去动 `settings/skins.json`。两者生命周期不同 → 分开存。
 *
 * 纯 JSON + File，不碰 Android API（除了 [Context] 取目录），可 JVM 单测。
 */
object VoiceBindingStore {

    private const val TAG = "VoiceBinding"

    /** 绑定表位置（`filesDir/settings/voice_bindings.json`）。 */
    const val DIR = "settings"
    const val FILE = "voice_bindings.json"

    /** `builtin` = 内置极简音色；`null / ""` = 跟随全局。 */
    const val BUILTIN = "builtin"

    /** 当前绑定表。 */
    data class Bindings(
        /** 全局默认音色（模型目录名，或 [BUILTIN]，或 null = 自动）。 */
        val global: String? = null,
        /** `skinId -> 模型目录名`（[BUILTIN] 表示这个形象固定用内置音色）。 */
        val skins: Map<String, String> = emptyMap(),
    ) {
        fun of(skinId: String?): String? = skinId?.let { skins[it] }
    }

    fun fileOf(context: Context): File = File(context.filesDir, "$DIR/$FILE")

    fun load(context: Context): Bindings = loadFrom(fileOf(context))

    fun loadFrom(file: File): Bindings {
        if (!file.isFile) return Bindings()
        val root = runCatching { Json.parseOrNull(file.readText(Charsets.UTF_8)) }.getOrNull()
            ?: return Bindings()
        val global = root.stringField("global")?.trim()?.takeUnless { it.isEmpty() }
        val skins = LinkedHashMap<String, String>()
        (root.field("skins") as? JsonValue.Obj)?.fields?.forEach { (id, node) ->
            val value = (node as? JsonValue.Str)?.value?.trim().orEmpty()
            if (id.isNotEmpty() && value.isNotEmpty()) skins[id] = value
        }
        return Bindings(global, skins)
    }

    fun save(context: Context, bindings: Bindings) {
        val file = fileOf(context)
        runCatching {
            file.parentFile?.mkdirs()
            val fields = linkedMapOf<String, JsonValue>()
            bindings.global?.let { fields["global"] = JsonValue.Str(it) }
            if (bindings.skins.isNotEmpty()) {
                fields["skins"] = JsonValue.Obj(
                    bindings.skins.mapValues { JsonValue.Str(it.value) }.toMutableMap(),
                )
            }
            // 先写 tmp 再 rename：写到一半被杀也不会留下半截 JSON（与 SkinRegistry 同款做法）。
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(Json.write(JsonValue.Obj(fields)), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }.onFailure { Log.w(TAG, "save failed: ${it.javaClass.simpleName}: ${it.message}") }
    }

    /** 设置全局默认音色（[BUILTIN] / 模型目录名 / null=自动）。 */
    fun setGlobal(context: Context, modelId: String?) {
        val next = load(context).let { it.copy(global = modelId?.takeUnless { v -> v.isEmpty() }) }
        save(context, next)
    }

    /** 给形象绑定音色；[modelId] 传 null = 解除绑定（回到跟随全局）。 */
    fun bind(context: Context, skinId: String?, modelId: String?) {
        if (skinId.isNullOrEmpty()) return
        val current = load(context)
        val skins = LinkedHashMap(current.skins)
        if (modelId.isNullOrEmpty()) skins.remove(skinId) else skins[skinId] = modelId
        save(context, current.copy(skins = skins))
    }

    /**
     * 算出某个形象**实际该用**的音色。
     *
     * @param skinId 当前形象（null = 内置形象，直接走全局）
     * @param skinDefault 形象包 manifest 声明的推荐音色（没有就 null）
     * @return `null` = 没指定（调用方按"自动"处理，`:tts` 会自己挑）；[BUILTIN] = 内置音色
     */
    fun modelFor(
        bindings: Bindings,
        skinId: String?,
        skinDefault: String? = null,
    ): String? = bindings.of(skinId) ?: skinDefault?.takeUnless { it.isEmpty() } ?: bindings.global

    // ---- 生效音色（跨进程用）------------------------------------------------

    /**
     * 主进程算出来的**当前生效音色**，写成一个极小的纯文本文件给 `:tts` 读。
     *
     * ## 为什么不能只存在 `:tts` 的内存里（dsh149 真机踩到）
     * `:tts` 是独立进程，随时可能被系统回收重启。旧做法只在"切形象那一刻"通过 AIDL 告诉它，
     * 进程一重启这一句就丢了 —— 真机上表现为「给形象绑了内置音色，说完一句、进程回收后
     * 又变回大包音色」，而用户完全无从解释。
     *
     * 内容：模型目录名 / `builtin` / 空文件（= 自动）。存在 `files/settings/voice_effective.txt`。
     */
    const val EFFECTIVE = "voice_effective.txt"

    fun effectiveOf(context: Context): File = File(context.filesDir, "$DIR/$EFFECTIVE")

    /** `:tts` 侧读：传自己的 `filesDir` 即可（同一 App、同一目录）。 */
    fun readEffective(filesDir: File): String? = runCatching {
        File(filesDir, "$DIR/$EFFECTIVE").takeIf { it.isFile }?.readText(Charsets.UTF_8)
            ?.trim()?.takeUnless { it.isEmpty() }
    }.getOrNull()

    fun writeEffective(context: Context, modelId: String?) {
        val file = effectiveOf(context)
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(modelId.orEmpty(), Charsets.UTF_8)
        }.onFailure { Log.w(TAG, "write effective failed: ${it.javaClass.simpleName}") }
    }
}
