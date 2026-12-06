package com.bigfish.dshpet

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONObject

data class SourceBox(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width get() = right - left
    val height get() = bottom - top
}

data class ClipSpec(
    val id: String,
    val group: String,
    val fps: Double,
    val frames: Int,
    val stride: Double = 180.0,
    val curve: List<Double> = emptyList(),
    val path: String = "",
    val crop: SourceBox = SourceBox(0.0, 0.0, 640.0, 360.0),
    /**
     * 这段片子**不许镜像**（PC 侧 `library.no_mirror` 的同一口径）：
     * 含文字/方向性画面的动画朝右时也不能翻，否则字会反显。桌面版在
     * `pet/window.py` 里是「facing=='right' 且 clip 不在 no_mirror 才 mirrored」。
     */
    val noMirror: Boolean = false,
    /**
     * 已装形象的**帧文件清单**（相对 `files/characters/<id>/` 的路径，已按帧序排好）。
     *
     * 内置形象为空，走 [framePath] 的老规则 `pet/clips/<id>/f_0001.webp`。
     * 形象包不能套老规则：它的目录是 `frames/<action>/`、文件名是裸的 `0001.webp`，
     * 而且不同导出工具补零位数不统一 —— 与其在运行时猜格式，不如**安装后枚举一次**，
     * 把真实文件名钉在 [files] 里（用户 2026-11-01 第 1 条"绝不能占满全画布"同一批工作）。
     */
    val files: List<String> = emptyList(),
    /**
     * 关键帧间隔（4.4 素材包 `key_every`，如 12 表示每 12 帧一张关键帧）；0 = 不启用。
     *
     * 用途只有一个：LRU 淘汰时**优先保留关键帧**。否则 241 帧的片子来回踩缓存，
     * 每次回跳都要重解一串帧，观感就是"卡一下"。
     */
    val keyEvery: Int = 0,
    /**
     * 素材里的**显示名**（manifest `clips[].name`，例如「待机呼吸休闲」）。
     *
     * dsh122：只用于 UI 显示，**绝不参与取帧/缓存/匹配**——`id` 才是唯一键。
     * 用户原话：「动作显示名称尽量还是用 dsh-pet 中所对应的名字……**不改文件名**，
     * 不然对应的动作可能会丢失，**只修改显示的名称**」。空串表示素材没给名字，
     * 显示侧自行回退成 id。
     *
     * 刻意放在**参数表最后**：这个类有大量位置实参调用（manifest 解析、形象包解析），
     * 插在中间会把 `crop_box` 顶到 `name` 的位置上（dsh122 实测编译错，别再犯）。
     */
    val name: String = "",
    /**
     * **引擎占位的合成副本**（dsh231）：`SkinCatalog` 的必需组兜底会复制一段真实动作、
     * 只改 `group`、`id` 不变，让 `PetEngine` 拿得到 `idle/move/turn/click/drag/eat`。
     *
     * 它**不是用户可选的动作**（与被复制的那段同名），所以
     * `ActionCatalog.select(ACTION/FEEDING)` 会排掉它；`ALL` 保留。
     * 放在参数表最后，理由同 [name]（这个类有大量位置实参调用）。
     */
    val synthetic: Boolean = false,
) {
    val duration get() = frames / fps

    /**
     * 这一帧到底要不要镜像：[facingRight] 且不在 `no_mirror` 名单里。
     *
     * 渲染与命中判定必须用同一个结果（[SpriteHit.sourcePoint] 的 mirrored 参数
     * 就是它），否则点中的位置会和看到的精灵错位。
     */
    fun mirroredFor(facingRight: Boolean): Boolean = facingRight && !noMirror

    fun framePath(index: Int): String {
        // 形象包：安装时枚举出的真实文件名，逐帧直读（不做任何字符串拼装）。
        if (files.isNotEmpty()) return files[index.coerceIn(0, files.size - 1)]
        return "pet/$path/f_${(index.coerceIn(0, frames - 1) + 1).toString().padStart(4, '0')}.webp"
    }
}

data class AssetCatalog(
    val canvasWidth: Int,
    val canvasHeight: Int,
    val body: SourceBox,
    val unionCrop: SourceBox,
    val clips: List<ClipSpec>,
    val phrases: List<String>,
    /**
     * dsh253：**形象包自带**的台词（按状态）。
     *
     * 与 [phrases] 分开：`phrases` 是"内置通用短语"，第三方形象的这份**永远是内置短语**
     * （`SkinCatalog.build` 的 `fallbackPhrases`）—— 所以**不能**用 `phrases` 空不空判断
     * "这个形象有没有自带台词"，必须用 [hasAnyOwnPhrases] / [hasOwnPhrases]。
     */
    val phrasesByState: Map<com.bigfish.dshpet.pool.PhraseState, List<String>> = emptyMap(),
    /**
     * `dsh289`（185）B 方案：**物理占位框**（贴地 / 贴墙 / 窗口摆放 / 旋转 / 分身偏移）。
     *
     * 与 [body] 分开的原因：[body] 同时被 `scaleFor(size, bodyHeight)` 当**体型分母**用，
     * 而有些包的声明框（body ∪ head + 10%）只覆盖画布一小块、和真实内容差很远 ——
     * 拿它贴地会把真实脚底推到屏幕外；可它又是"体型"的唯一合法口径（换掉就等于改所有已装形象的大小）。
     * 于是拆成两个：`body` 只做分母，`anchor` 只做物理占位。
     *
     * **默认值 = [body]**：内置形象与"声明框可信"的第三方包读到的 `anchor` 与老行为逐位相同；
     * 只有 [com.bigfish.dshpet.skin.SkinCatalog] 判出"声明框面积不足外壳一半"时才显式给不同的值。
     */
    val anchor: SourceBox = body,
    /**
     * 头部框（装扮 v2 的 HEADWEAR/HAIR/FACE 锚框）。
     *
     * 来源：内置与第三方都读各自 manifest 的 `head_box`（内置 210 起已补实测值）；
     * 缺失时才回退 [body]。渲染层只读它，不做第二套回退。
     */
    val head: SourceBox = body,
) {
    fun clipsIn(group: String): List<ClipSpec> = clips.filter { it.group == group }

    /** 该形象有没有为某个状态自带台词。 */
    fun hasOwnPhrases(state: com.bigfish.dshpet.pool.PhraseState): Boolean =
        phrasesByState[state]?.isNotEmpty() == true

    /** 该形象有没有任何自带台词（"没有台词时提示"用它）。 */
    val hasAnyOwnPhrases: Boolean
        get() = phrasesByState.values.any { it.isNotEmpty() }

    companion object {
        private fun JSONArray.box() = SourceBox(getDouble(0), getDouble(1), getDouble(2), getDouble(3))
        fun load(assets: AssetManager): AssetCatalog {
            val root = assets.open("pet/manifest.json").bufferedReader(Charsets.UTF_8).use {
                JSONObject(it.readText())
            }
            require(root.getInt("schema_version") == 1) { "Unsupported asset schema" }
            val canvas = root.getJSONArray("canvas")
            val body = root.getJSONArray("body_box").box()
            require(body.width > 0 && body.height > 0)
            // 装扮 210：头部框与第三方包同源（`manifest.head_box`）；缺失才回退 body。
            val head = root.optJSONArray("head_box")?.box() ?: body
            require(head.width > 0 && head.height > 0)
            val entries = root.getJSONArray("clips")
            // 不许镜像的名单（可写 clip id、也可写 group 名），与桌面版 manifest 的
            // 根级 `no_mirror` 同一口径；缺省为空 = 全部可镜像（当前角色即如此）。
            val noMirror = root.optJSONArray("no_mirror")?.let { list ->
                (0 until list.length()).map { list.getString(it) }.toSet()
            } ?: emptySet()
            val clips = (0 until entries.length()).map { index ->
                val entry = entries.getJSONObject(index)
                val curve = entry.optJSONArray("curve") ?: JSONArray()
                val id = entry.getString("id")
                val group = entry.getString("group")
                ClipSpec(id, group, entry.getDouble("fps"),
                    entry.getInt("frames"), entry.getDouble("stride"),
                    (0 until curve.length()).map { curve.getDouble(it) },
                    entry.getString("path"), entry.getJSONArray("crop_box").box(),
                    entry.optBoolean("no_mirror", false) ||
                        id in noMirror || group in noMirror).copy(
                    // 显示名只在 UI 用；manifest 没有就留空，显示侧回退成 id。
                    name = runCatching { entry.optString("name", "") }.getOrDefault(""),
                ).also {
                    require(it.frames in 1..10000 && it.fps.isFinite() && it.fps in 1.0..120.0)
                    require(it.path.matches(Regex("clips/[a-z]+_[a-f0-9]{12}")))
                    require(it.crop.width > 0 && it.crop.height > 0)
                }
            }
            require(clips.map { it.id }.distinct().size == clips.size)
            require(clips.map { it.group }.containsAll(listOf("idle", "turn", "move", "click", "drag")))
            val phrases = root.getJSONArray("phrases")
            return AssetCatalog(canvas.getInt(0), canvas.getInt(1), body,
                WindowGeometry.union(clips), clips,
                (0 until phrases.length()).map { phrases.getString(it) }, head = head)
        }
    }
}
