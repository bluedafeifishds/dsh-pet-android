package com.bigfish.dshpet.tts

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * 内置音色的两个听感参数（dsh146）。
 *
 * 用户原话：「这个内置的 8kHz 声音太虚了，像剧烈运动后没喝水……默认把语速稍微调快 1.1x，
 * 音调提高 +2，看看能不能让它听起来精神点。」
 *
 * - [speed]：走 VITS 自己的 `length_scale = 1 / speed`，只改时长，不动音高（干净）。
 * - [pitch]：模型没有音高输入，所以是**输出端移调**（重采样 + SOLA 时长补偿，见 `VitsZhEngine`）。
 *
 * 存储：`files/settings/voice_builtin.json`。和 `tts_api.json` 一样放在公共目录，
 * 因为 `:tts` 是独立进程，主进程调的滑块必须被它读到。
 */
data class BuiltinVoiceConfig(
    val speed: Float = 1.1f,
    val pitch: Float = 2f,
) {
    fun clamped(): BuiltinVoiceConfig = BuiltinVoiceConfig(
        speed = speed.coerceIn(MIN_SPEED, MAX_SPEED),
        pitch = pitch.coerceIn(MIN_PITCH, MAX_PITCH),
    )

    companion object {
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 2.0f
        const val MIN_PITCH = -12f
        const val MAX_PITCH = 12f
    }
}

object BuiltinVoiceConfigStore {

    private const val DIR = "settings"
    private const val FILE = "voice_builtin.json"

    fun file(context: Context): File = File(File(context.filesDir, DIR), FILE)

    fun load(context: Context): BuiltinVoiceConfig = runCatching {
        val f = file(context)
        if (!f.isFile) return@runCatching BuiltinVoiceConfig()
        val o = JSONObject(f.readText())
        BuiltinVoiceConfig(
            speed = o.optDouble("speed", 1.1).toFloat(),
            pitch = o.optDouble("pitch", 2.0).toFloat(),
        ).clamped()
    }.getOrDefault(BuiltinVoiceConfig())

    fun save(context: Context, config: BuiltinVoiceConfig) = runCatching {
        val f = file(context)
        f.parentFile?.mkdirs()
        val o = JSONObject()
            .put("speed", config.clamped().speed.toDouble())
            .put("pitch", config.clamped().pitch.toDouble())
        f.writeText(o.toString())
    }.isSuccess
}
