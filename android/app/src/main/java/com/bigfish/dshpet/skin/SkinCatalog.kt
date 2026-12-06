package com.bigfish.dshpet.skin

import android.content.Context
import android.util.Log
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.bigfish.dshpet.AssetCatalog
import com.bigfish.dshpet.ClipSpec
import com.bigfish.dshpet.SourceBox
import com.bigfish.dshpet.assets.pipeline.AssetLayout
import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.field
import java.io.File

/** 一个已装形象展开后的渲染数据：catalog + 帧目录（给 [com.bigfish.dshpet.DirFrameSource] 用）。 */
class SkinAsset(val catalog: AssetCatalog, val dir: File)

/**
 * 把 `files/characters/<id>/` 解释成渲染层能直接吃的 [AssetCatalog]（P3.2 第 4 步）。
 *
 * ## 两件事必须在这里做完，不能甩给渲染层
 * 1. **动作名映射**：包里的动作是 `idle/walk/daze/feed…`，引擎要的是
 *    `idle/move/turn/click/drag/eat`。缺的动作按用户 2026-11-01 第 3 条拍的兜底链降级，
 *    绝不出现「点了没反应」的空组（`PetEngine` 用 `groups.getValue()`，缺组会直接崩）。
 * 2. **alpha bbox 裁剪**：包里的帧是整张 1024×1536 画布。若照抄成 crop，
 *    窗口会变成 1024×1536×scale ≈ 1274×1912 —— 比屏幕还宽，既盖住半屏又让触摸穿透失效
 *    （用户原话：「绝对不能用全画布，否则触摸穿透就废了」）。所以这里解几张首帧、
 *    量出**不透明像素的外接框**，全形象共用这一个 crop（共用才不会有跨动作的窗口跳动）。
 *
 * ## 量不出来怎么办
 * 解码失败不是致命错：退回 `head_box ∪ body_box` 外扩 25%。包里的两个 box 是必填字段
 * （`SkinManifest` 已强制），所以这条兜底永远有值。
 */
object SkinCatalog {

    /**
     * 目标组 ← 包里的候选动作（按顺序取第一个存在的）。
     *
     * 与用户拍板的降级表一致：turn←walk、click/drag←daze、eat←feed；
     * 最后一律能落到 idle，所以 5 个必需组（idle/turn/move/click/drag）永远齐全。
     */
    private val GROUPS: Map<String, List<String>> = linkedMapOf(
        "idle" to listOf("idle"),
        "move" to listOf("walk", "move", "idle"),
        "turn" to listOf("walk", "turn", "idle"),
        "click" to listOf("daze", "click", "idle"),
        "drag" to listOf("daze", "drag", "idle"),
        "eat" to listOf("feed", "eat", "idle"),
    )

    /** 兜底用：包里的 bbox 之外再放一点，避免压着边缘裁掉抗锯齿那一圈。 */
    private const val FALLBACK_MARGIN = 0.25

    /** alpha 阈值：8/255 以下算全透明（与素材管线 measure 的口径一致）。 */
    private const val ALPHA_FLOOR = 8

    /** 声明的 box 之外再放一点余量（10%），避免贴着边缘切掉描边。 */
    private const val DECLARED_MARGIN = 0.10

    /** 不透明区超过画布的这么多比例，就认为素材**没有透明背景**、alpha 不可信。 */
    private const val OPAQUE_SUSPECT = 0.90

    /**
     * 复测（[alphaBoxRefined]）用的 alpha 阈值。
     *
     * 与 [ALPHA_FLOOR] 有意不同：主路径 8/255 是"抗锯齿那圈也算内容"的口径，
     * 复测要回答的是"到底是**内容**撑满画布，还是**导出边框线**撑满画布"，
     * 所以只认实心像素（128 = 桌面版 `pet/catalog.py` 量 body_box 的口径）。
     */
    private const val REFINE_ALPHA_FLOOR = 128

    /**
     * 某一行/列的不透明像素占比 ≥ 这个值，就判它是**导出边框线**（整行/整列被填满），
     * 不是角色内容。导出工具加边线/底色条时，就是这种形状。
     */
    private const val EDGE_LINE_RATIO = 0.90

    /**
     * 量 bbox 的**算法版本**，进 [measureKey] 前缀。
     *
     * 必须进键：测量算法一变，旧缓存里的框就不是新算法会给出的值；不改键的话
     * 新代码会继续命中旧条目，症状是"代码改了、日志正常、画面不变"。
     */
    private const val MEASURE_ALGO = "v2"

    /**
     * `dsh289`（185）B 方案的判据：声明框面积 < 外壳面积 × 这个比例 ⇒ 作者声明的"位置"不可信，
     * 物理占位改用实测外壳（[AssetCatalog.anchor]）；否则 `anchor == declared`，与老版本逐位相同。
     *
     * 为什么用**面积比**而不是坐标：正常包的 declared ≈ crop（比值 ~1），声明框可信；
     * 而"body_box 只写了一小块、head_box 又和内容不重合"的包，declared 面积会远小于外壳。
     * 白厄 declared 只占外壳 11.2% —— 0.5 把影响面锁死在"声明框严重偏小"的包上，
     * 这是本改动的安全边界：正常第三方形象 / 内置形象的 `anchor` 恒等于 `body`。
     */
    private const val ANCHOR_TRUST_RATIO = 0.5

    /** 量 bbox 时把长边缩到这么多像素以内（1024×1536 → 256×384，一张 0.1M 像素）。 */
    private const val MEASURE_MAX_PX = 512

    /**
     * 首帧 alpha 外接框的**持久缓存**（dsh203）。
     *
     * 为什么要有它：`build()` 会为**每个动作**解一张首帧（官方包 106 段）来量不透明外接框，
     * 首启要解 100+ 张 512px ARGB 位图，全部在主线程 —— 用户报的「每次启动桌宠都很卡」
     * 就是这一坨。缓存键带文件长度与 mtime，素材换了自动失效，所以它不会给出过期结果。
     */
    private const val MEASURE_CACHE = "measure_cache.json"

    /**
     * 帧文件名索引（dsh203）。
     *
     * 为什么必须有它：`readActions` 要枚举 106 个动作目录共 **25,423 个文件**，
     * 真机实测这一句占 **839ms**（整个启动里最大的一块），而帧列表**在一次安装内是不变的**。
     * 现在第一次枚举完写索引，之后启动只做「目录 mtime 相等 + 首末帧存在」这两项廉价校验。
     * 安装/增补卷合并会往目录里加文件 ⇒ 目录 mtime 变 ⇒ 自动重扫，不会用到过期清单。
     */
    private const val FRAMES_INDEX = "frames_index.bin"

    /** 索引文件格式版本；结构一变就 +1，旧文件会被当成"没有缓存"重扫。 */
    private const val FRAMES_INDEX_VERSION = 1

    /** 默认帧率：包里 `actions.<name>.fps` 缺失时用它（与桌面端素材一致）。 */
    private const val DEFAULT_FPS = 24.0

    /** 帧名里的第一段数字（`0007.webp` → 7，`f_0242.webp` → 242）。 */
    private val DIGITS = Regex("\\d+")

    /**
     * 构建一个形象的 catalog。参数 [fallbackPhrases] 是**内置形象的台词**：
     * 形象包不带台词，而 `phrasesFor` 在没有自定义台词时会回落到这里，
     * 传空会让换了形象之后宠物一句话都不说（用户 2026-10-25 的降级口径同理）。
     *
     * 失败（目录不存在 / manifest 坏 / 没有任何可播动作）返回 null，由调用方退回内置形象。
     */
    /**
     * 拒绝一个形象时**必须留下原因**。
     *
     * 这条是 2026-11-20 加的：素材包七卷全装好、`manifest.json` 里 106 段动作都在，
     * 但列表里根本没有这个形象 —— `build()` 一路 `return null`，界面只能显示"没装"，
     * 排查时**没有任何线索**（典型静默降级）。现在每次拒绝都有一行 Why。
     */
    private fun reject(id: String, why: String): SkinAsset? {
        Log.w(TAG, "skin rejected id=$id reason=$why")
        return null
    }

    private const val TAG = "SkinCatalog"

    /**
     * @param onStage 每段耗时的旁路回调（dsh231：合并特性要把 `manifest` / `readActions` /
     *   `measureAll` 三段搬到 `startup: merged:*` 打点下，和内置基线用同一组字段对照）。
     *   不传就是纯日志，行为不变。
     */
    fun build(
        context: Context,
        id: String,
        fallbackPhrases: List<String>,
        onStage: ((String, Long) -> Unit)? = null,
    ): SkinAsset? {
        val tBuild = android.os.SystemClock.elapsedRealtime()
        var tStage = tBuild
        fun stage(name: String) {
            val now = android.os.SystemClock.elapsedRealtime()
            Log.i(TAG, "build: $name +${now - tStage}ms total=${now - tBuild}ms")
            onStage?.invoke(name, now - tStage)
            tStage = now
        }
        val root = AssetLayout.characterRoot(context.filesDir, id)
        if (!root.isDirectory) return reject(id, "root is not a directory: ${root.path}")
        // dsh170：导入中途被打断的形象**一律不许被接受**。
        // 用户实测确认过 UB-36 的真根因：core 导入中断 → 目录里有 manifest、有 idle 组、
        // 但部分帧缺失 → 切形象成功（切换只验 idle）→ 点击要播 click 组 → 缺帧 → 崩。
        // 标记残留说明"上次导入没跑完"，此时目录看起来可能是好的，**不能信**。
        if (AssetLayout.installingMarker(context.filesDir, id).exists()) {
            return reject(id, "installing marker left behind (last import was interrupted)")
        }
        val manifestFile = File(root, AssetLayout.MANIFEST)
        if (!manifestFile.isFile) return reject(id, "manifest.json missing")
        val manifest = when (val parsed = SkinManifest.fromJson(manifestFile.readText())) {
            is SkinResult.Ok -> parsed.value
            is SkinResult.Fail -> return reject(id, "manifest unreadable: ${parsed.issue.message}")
        }
        stage("manifest")
        val actions = readActions(root) ?: return reject(id, "no playable action found under ${root.path}")
        stage("readActions(actions=${actions.size})")
        val canvas = manifest.effectiveCanvas
        // P4 裁决（用户 2026-11-07）：外壳收拢到 body_box ∪ head_box ∪ 最大动作盒。
        // 三者取并集而不是「谁优先」——动作会甩到身体声明之外（挥手/跳跃），只按
        // body_box 裁会把手臂切掉；只按动作盒裁又会被某些包的整画布首帧撑爆。
        val declared = declaredCrop(manifest)
        // 每个动作的首帧 alpha 框**只量一次**，union 与每段动作的 crop 共用这批结果。
        // 旧实现量了两遍（measuredActionUnion 里一遍、下面 clips 循环里再一遍）——
        // 106 段动作 = 212 次位图解码，全是主线程做的。
        val boxes = measureAll(root, actions, manifest)
        stage("measureAll")
        val crop = unionCropOf(
            declared,
            unionOf(boxes, canvas.width, canvas.height),
            canvas.width,
            canvas.height,
        )
        // dsh287 临时诊断（lead 2026-12-02；第三方形象"在画但看不到"，只观察不改逻辑）：
        // 把"声明框 / 实测并集 / 最终外壳"一次打全，配合下面每个 clip 的 box 是否 null，
        // 一轮就能确认 actionBoxOf 的 OPAQUE_SUSPECT 守卫到底把这个包的 crop 退到了哪一步。
        val diagUnion = unionOf(boxes, canvas.width, canvas.height)
        // dsh290（186）：物理锚点要的是"典型身体"，取各动作实测框的逐维中位数；
        // 样本 < 3 段（== null）时退回并集，保持老行为。并集 `crop` 一行不动 —— 窗口外壳继续用它。
        val median = medianBoxOf(boxes.values)
        Log.d(TAG, "catalog crop: skin=" + id +
            " declared=" + (declared?.let { "[${it.left},${it.top},${it.right},${it.bottom}]" } ?: "null") +
            " boxed=" + boxes.values.count { it != null } + "/" + boxes.size +
            " union=" + (diagUnion?.let { "[${it.left},${it.top},${it.right},${it.bottom}]" } ?: "null") +
            " median=" + (median?.let { "[${it.left},${it.top},${it.right},${it.bottom}]" } ?: "null") +
            " crop=[${crop.left},${crop.top},${crop.right},${crop.bottom}]")
        // dsh152（用户 2026-11-18「剩下的动作素材没有装上去」）：**每个动作都上架**。
        //
        // 旧实现按 category 建 Map，`if (out.containsKey(key)) continue` 让同一分组只留
        // 第一段——官方 shenshen 包有 100 段动作，但 random 分组里有九十多段，界面上永远
        // 只看得到一个。现在按 `dir`（唯一）做键，动作名与分组都保留下来，动作选择器能看到
        // 全部；六个必需组再单独兜一层（见下面 `requiredGroups`）。
        val clips = ArrayList<ClipSpec>(actions.size + GROUPS.size)
        val idOf = HashMap<String, String>(actions.size) // 动作键 → ClipSpec.id（供兜底组复用）
        for ((key, action) in actions) {
            val spec = ClipSpec(
                // id 必须全局唯一：它是 FrameLoader 的缓存键前缀，两个形象同名会读到对方的帧。
                id = "$id#${clipKey(key)}",
                group = action.group,
                // dsh122：形象包的动作名（如「待机呼吸休闲」）只作**显示名**用，
                // 不进 id、不参与取帧缓存——改显示名不会让已有配置失效。
                name = action.name,
                fps = action.fps,
                frames = action.files.size,
                // 与内置素材同量级；move 会按 stride 排序取一段，够用即可。
                stride = 180.0,
                curve = emptyList(),
                path = "",
                // 关键（dsh108，Bug 3）：**每段动作画自己的框，不是共用整个外壳**。
                // 窗口仍然是 crop（常量，不 resize），但绘制矩形与 contentInsets 都取这一段
                // 自己的不透明框 —— 否则并集外壳的透明边会变成可点区，把底层 App 的点击吃掉，
                // 系统就会弹「可能造成部分操作无响应」。
                crop = clipCropOf(
                    declared,
                    boxes[key],
                    canvas.width,
                    canvas.height,
                    crop,
                ),
                noMirror = false,
                files = action.files,
                keyEvery = action.keyEvery,
            )
            clips += spec
            idOf[key] = spec.id
            // dsh287 临时诊断：每段 clip 的框 + 传进 clipCropOf 的 boxes[key] 是不是 null。
            val b = boxes[key]
            Log.d(TAG, "catalog clip: key=$key crop=[${spec.crop.left},${spec.crop.top}," +
                "${spec.crop.right},${spec.crop.bottom}] box=" +
                (if (b == null) "null" else "[${b.left},${b.top},${b.right},${b.bottom}]"))
        }
        // 六个「引擎必需组」（idle/move/turn/click/drag/eat）：包里没有同名分组时，
        // 用兜底链挑一段动作**共享同一个 id**（同 id = 同一份帧缓存，不会因为多一个组
        // 就多解一遍 241 张图）。这也是旧 `mapGroups` 的语义，只是从"只保留一个"改成"补一个"。
        val required = mapGroupsByGroup(actions)
        for ((group, fromKey) in required) {
            if (clips.any { it.group == group }) continue
            val target = clips.firstOrNull { it.id == idOf[fromKey] } ?: continue
            clips += target.copy(group = group, synthetic = true)
        }
        stage("clips(${clips.size})")
        if (clips.none { it.group == "idle" }) return reject(id, "no idle clip after group fallback (clips=${clips.size})")
        return SkinAsset(
            AssetCatalog(
                canvasWidth = canvas.width,
                canvasHeight = canvas.height,
                // body 是重力/贴边的锚点：包声明了 body_box 就用它，否则退回外壳。
                // 它必须比 unionCrop 稳定——窗口可以因为某个动作变大，锚点不能跟着抖
                // （dsh103 的"极小"就是锚点被动作/画布撑爆导致的）。
                // dsh289（185）B：body 继续只当体型分母（scaleFor 的分母，换掉=改所有形象大小）；
                // anchor 才是物理占位框（贴地/贴墙/窗口摆放/旋转/分身偏移）。
                body = declared ?: crop,
                // 装扮 v2：HEADWEAR/HAIR/FACE 的锚框。第三方包两个 box 必填，直接带进来；
                // 内置形象没有 head_box，走 AssetCatalog 的默认值（= body）。
                head = manifest.headBox.let { SourceBox(it.left.toDouble(), it.top.toDouble(), it.right.toDouble(), it.bottom.toDouble()) },
                // dsh290（186）：anchor 吃中位数（典型身体），样本不足才退回并集。
                anchor = anchorBoxFor(declared, median ?: crop),
                unionCrop = crop,
                clips = clips,
                phrases = fallbackPhrases,
                // dsh253：包自带台词（没有就是空表）。
                phrasesByState = manifest.phrases,
            ),
            root,
        )
    }

    // ---- 动作表 ------------------------------------------------------------

    /**
     * 纯映射：目标组 ← 包里实际可用的动作名（用户第 3 条拍板的兜底链）。
     *
     * 抽成独立函数是为了能单测：这段逻辑出错的表现是「点了没反应」或引擎直接崩
     * （`PetEngine` 用 `groups.getValue()`），但它自己是零 Android 依赖的。
     */
    internal fun mapGroups(available: Collection<String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((group, chain) in GROUPS) {
            val pick = chain.firstOrNull { it in available } ?: continue
            out[group] = pick
        }
        return out
    }

    /**
     * dsh152：按**动作自己的分组**做同一套兜底链，返回 `目标组 → 动作键`。
     *
     * 与 [mapGroups] 的区别：那个函数把"动作键"当分组名用（旧的数据结构就是按分组做键，
     * 同组只留一段）；现在动作键是目录、分组单独存，所以这里按 `Action.group` 匹配。
     */
    internal fun mapGroupsByGroup(actions: Map<String, Action>): Map<String, String> {
        val known = actions.values.map { it.group }.toSet()
        val out = LinkedHashMap<String, String>()
        for ((group, chain) in GROUPS) {
            val pick = chain.firstOrNull { it in known } ?: continue
            val entry = actions.entries.firstOrNull { it.value.group == pick } ?: continue
            out[group] = entry.key
        }
        return out
    }

    /**
     * 动作键 → ClipSpec.id 的安全片段。
     *
     * 目录名里常有中文与空格（`anim/click/点击回应-傲娇生气`），而 id 还要被
     * `#`/`/` 切分（`"$skinId#$group"`），所以非 ASCII 一律转成 `x<hex>`——
     * **必须保持一一对应**：两个不同目录变成同一个 key，就会读到对方形象的帧缓存。
     */
    internal fun clipKey(key: String): String = buildString(key.length * 2) {
        for (ch in key) {
            when {
                ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' -> append(ch)
                ch == '-' || ch == '.' -> append(ch)
                else -> append('x').append(ch.code.toString(16))
            }
        }
    }.ifEmpty { "clip" }

    internal class Action(
        val name: String,
        val fps: Double,
        val files: List<String>,
        /** 关键帧间隔（4.4 素材包 `key_every`）；0 = 包里没声明，LRU 不做关键帧优先。 */
        val keyEvery: Int = 0,
        /**
         * dsh152：动作分组（4.4 包里的 `category`，如 idle/click/move/random/events）。
         *
         * 以前这个值只当 Map 的**键**用，同组只保留一段；现在它跟着动作走进 ClipSpec，
         * 于是 100 段动作能同时存在，引擎仍按 idle/move/… 这些组名取默认动作。
         */
        val group: String = name,
    )

    /**
     * 读动作表，两条来源都能吃（用户 2026-11-07 提供的真实素材包结构）：
     *
     * 1. `videos/manifest.json` 的 `actions{}` —— 安卓侧导出的形象包；
     * 2. 根 `manifest.json` 的 `clips[]`（`name`/`category`/`dir`/`frames`/`key_every`）——
     *    4.4 素材包经 [com.bigfish.dshpet.assets.pipeline.FramePackImporter] 落盘后的形状。
     *
     * 两条都**不取 manifest 里的帧数**，而是数真实文件并按数字前缀排序：
     * 导出工具写错一两个数字很常见，数文件永远等于实际能解码的张数。
     */
    private fun readActions(root: File): Map<String, Action>? =
        readVideosActions(root) ?: readManifestClips(root)

    private fun readVideosActions(root: File): Map<String, Action>? {
        val manifestFile = File(root, "videos/manifest.json")
        if (!manifestFile.isFile) return null
        val node = Json.parseOrNull(manifestFile.readText())?.field("actions") ?: return null
        if (node !is JsonValue.Obj) return null
        val out = LinkedHashMap<String, Action>()
        val index = loadFramesIndex(root)
        var dirty = false
        for ((name, value) in node.fields) {
            val dirRel = "frames/$name"
            val dir = File(root, dirRel)
            if (!dir.isDirectory) continue
            val frames = framesOf(root, dirRel, dir, index) ?: continue
            if (frames.isEmpty()) continue
            if (index.changed) dirty = true
            val fps = when (val raw = (value as? JsonValue.Obj)?.field("fps")) {
                is JsonValue.Num -> raw.value
                else -> DEFAULT_FPS
            }.takeIf { it.isFinite() && it in 1.0..60.0 } ?: DEFAULT_FPS
            out[name] = Action(name, fps, frames, 0, (value as? JsonValue.Obj)
                ?.field("group")?.let { (it as? JsonValue.Str)?.value } ?: name)
        }
        if (dirty) saveFramesIndex(root, index)
        return out.ifEmpty { null }
    }

    /**
     * 根 `manifest.json` 的 `clips[]`：`dir` 是**已落盘**的相对目录，直接按它枚举，
     * 不再假设 `frames/<action>/` 这层结构（4.4 包是 `frames/<category>/<name>/`）。
     */
    internal fun readManifestClips(root: File): Map<String, Action>? {
        val manifestFile = File(root, AssetLayout.MANIFEST)
        if (!manifestFile.isFile) return null
        val clips = Json.parseOrNull(manifestFile.readText())?.field("clips") as? JsonValue.Arr ?: return null
        val out = LinkedHashMap<String, Action>()
        val index = loadFramesIndex(root)
        var dirty = false
        for (item in clips.items) {
            val obj = item as? JsonValue.Obj ?: continue
            val dirRel = (obj.field("dir") as? JsonValue.Str)?.value ?: continue
            if (!AssetLayout.isSafeRelative(dirRel)) continue
            // 分组只作标签；**键必须唯一**，否则同组的第 2..N 段动作会被丢掉（dsh152 的坑）。
            val category = (obj.field("category") as? JsonValue.Str)?.value
            val name = (obj.field("name") as? JsonValue.Str)?.value ?: dirRel.substringAfterLast('/')
            val key = dirRel
            val dir = File(root, dirRel)
            if (!dir.isDirectory) continue
            val frames = framesOf(root, dirRel, dir, index) ?: continue
            if (frames.isEmpty()) continue
            if (index.changed) dirty = true
            if (out.containsKey(key)) continue
            val fps = ((obj.field("fps") as? JsonValue.Num)?.value ?: DEFAULT_FPS)
                .takeIf { it.isFinite() && it in 1.0..60.0 } ?: DEFAULT_FPS
            val keyEvery = ((obj.field("key_every") as? JsonValue.Num)?.value ?: 0.0)
                .toInt().coerceAtLeast(0)
            out[key] = Action(name, fps, frames, keyEvery, category ?: name)
        }
        if (dirty) saveFramesIndex(root, index)
        return out.ifEmpty { null }
    }

    // ---- 帧索引 ------------------------------------------------------------

    /** `目录相对路径 → (目录 mtime, 帧文件相对路径列表)`。 */
    private class FramesIndex {
        val entries = HashMap<String, Entry>()
        /** 这一轮有没有「新查/查失败」的目录；有才需要写回盘。 */
        var changed = false
        class Entry(val dirMtime: Long, val files: List<String>)
    }

    /**
     * 取一个目录的帧列表：命中索引就直接返回，否则枚举一次并记进索引。
     *
     * 校验只用两件事：**目录 mtime 没变** + **首末帧文件仍存在**。
     * 不做全量 stat（那正是要避免的开销）；漏检的极端情形（mtime 精度内同秒增删且首末不变）
     * 由解码失败的兜底路径接住，不会崩。
     */
    private fun framesOf(root: File, dirRel: String, dir: File, index: FramesIndex): List<String>? {
        val mtime = dir.lastModified()
        val cached = index.entries[dirRel]
        if (cached != null && cached.dirMtime == mtime && cached.files.isNotEmpty() &&
            File(root, cached.files.first()).isFile && File(root, cached.files.last()).isFile
        ) {
            return cached.files
        }
        val names = dir.list()
            ?.filter { it.endsWith(".webp", true) }
            ?.sortedBy { numericPrefix(it) }
            .orEmpty()
        if (names.isEmpty()) return null
        val files = names.map { "$dirRel/$it" }
        index.entries[dirRel] = FramesIndex.Entry(mtime, files)
        index.changed = true
        return files
    }

    private fun loadFramesIndex(root: File): FramesIndex {
        val index = FramesIndex()
        val file = File(root, FRAMES_INDEX)
        if (!file.isFile) return index
        // 二进制而不是 JSON：25,423 个短字符串走手写 JSON 解析器要 400ms（真机实测），
        // 二进制读回来是 30~60ms。缓存损坏一律当"没有缓存"处理，不影响正确性。
        runCatching {
            java.io.DataInputStream(java.io.BufferedInputStream(file.inputStream(), 64 * 1024)).use { input ->
                if (input.readInt() != FRAMES_INDEX_VERSION) return@use
                repeat(input.readInt()) {
                    val dirRel = input.readUTF()
                    val mtime = input.readLong()
                    val count = input.readInt()
                    val files = ArrayList<String>(count)
                    repeat(count) { files += input.readUTF() }
                    if (files.isNotEmpty()) index.entries[dirRel] = FramesIndex.Entry(mtime, files)
                }
            }
        }
        return index
    }

    private fun saveFramesIndex(root: File, index: FramesIndex) {
        // 写失败不是错误：下次再枚举一遍而已（索引是加速，不是数据源）。
        runCatching {
            val tmp = File(root, "$FRAMES_INDEX.tmp")
            java.io.DataOutputStream(java.io.BufferedOutputStream(tmp.outputStream(), 64 * 1024)).use { out ->
                out.writeInt(FRAMES_INDEX_VERSION)
                out.writeInt(index.entries.size)
                for ((dirRel, entry) in index.entries) {
                    out.writeUTF(dirRel)
                    out.writeLong(entry.dirMtime)
                    out.writeInt(entry.files.size)
                    for (f in entry.files) out.writeUTF(f)
                }
            }
            // 先写临时文件再改名：中途被杀不会留下半个索引。
            if (!tmp.renameTo(File(root, FRAMES_INDEX))) {
                tmp.copyTo(File(root, FRAMES_INDEX), overwrite = true)
                tmp.delete()
            }
        }
    }

    /**
     * `0007.webp` → 7、`f_0242.webp` → 242；名字里没数字的排到最后（不猜，按字典序）。
     *
     * 必须取**第一段连续数字**而不是"从头开始的数字"：4.4 素材包的帧名是 `f_0001.webp`，
     * 旧写法 `takeWhile { it.isDigit }` 对它返回 null → 全排到最后 → 动作顺序全乱。
     */
    internal fun numericPrefix(name: String): Int =
        DIGITS.find(name.substringBeforeLast('.'))?.value?.toIntOrNull() ?: Int.MAX_VALUE

    // ---- alpha bbox --------------------------------------------------------

    /**
     * P4：外壳 = `body_box ∪ head_box ∪ 最大动作盒`。
     *
     * - 声明的两 box 由 [declaredCrop] 给（外扩 10%，不合理时 null）；
     * - 动作盒由 [measuredActionUnion] 给（跨动作取最大，实测 alpha；不可信时 null）；
     * - 都拿不到才退回整画布。
     *
     * 只在并集比画布还大时夹到画布内，不做额外裁剪：裁掉就等于把动作手臂切了。
     * 入参用裸宽高而不是 `SkinManifest`，是为了让这段并集逻辑能脱离 Android 位图单测。
     */
    internal fun unionCropOf(
        declared: SourceBox?,
        actionUnion: SourceBox?,
        canvasWidth: Int,
        canvasHeight: Int,
    ): SourceBox {
        if (declared == null && actionUnion == null) {
            // 两条路都断了：整画布是唯一不会被切的答案（box 已判无效，再用它只会得到退化矩形）。
            return SourceBox(0.0, 0.0, canvasWidth.toDouble(), canvasHeight.toDouble())
        }
        val left = minOf(declared?.left ?: Double.MAX_VALUE, actionUnion?.left ?: Double.MAX_VALUE)
        val top = minOf(declared?.top ?: Double.MAX_VALUE, actionUnion?.top ?: Double.MAX_VALUE)
        val right = maxOf(declared?.right ?: -1.0, actionUnion?.right ?: -1.0)
        val bottom = maxOf(declared?.bottom ?: -1.0, actionUnion?.bottom ?: -1.0)
        return clampBox(left, top, right, bottom, canvasWidth, canvasHeight)
    }

    /**
     * 单段动作用哪块矩形画（也决定这段动画的可点区）。
     *
     * **不许直接返回整个外壳**（dsh108 Bug 3 的根因）：外壳是「所有动作的并集」，
     * 它一定比单个动作大，共用它就等于把透明边也算成可点区 —— 窗口越大死区越大，
     * 系统会判「悬浮窗挡住底层操作」并弹黑框警告。
     *
     * 口径：`body_box ∪ head_box`（声明）+ 这段动作自己的 alpha 框，取并集；
     * 两者都没有才退回外壳 [fallback]。这样既不会切掉挥手甩出去的手臂，
     * 也不会把别的动作的余量算进来。
     */
    internal fun clipCropOf(
        declared: SourceBox?,
        actionBox: SourceBox?,
        canvasWidth: Int,
        canvasHeight: Int,
        fallback: SourceBox,
    ): SourceBox =
        if (declared == null && actionBox == null) {
            fallback
        } else {
            unionCropOf(declared, actionBox, canvasWidth, canvasHeight)
        }

    /**
     * 单个动作的外接框（首帧 alpha 实测，外扩 1% 后夹进画布）。
     *
     * 不透明区 ≥ [OPAQUE_SUSPECT] 画布 = **alpha 在整张画布上都有值**。这有两种成因，必须分开：
     * 1. 素材真的没有透明背景（占位图、纯色底）——这时 alpha 确实没有信息量；
     * 2. 导出时加了**边框线/底色条**（一整行或一整列被填满），内容的透明背景其实还在。
     * 旧实现一律当成 1、退回作者声明的 `declared`；而 `declared` 本身未经任何校验
     * （body_box 可以写得很小），于是裁出来的是画布上一条无关的带子 —— 通用缺陷，不是某个包的问题。
     *
     * 现在先做一次"剔边框线"的复测（[alphaBoxRefined]）：只有复测也救不回来才放弃。
     * 语义保持不变：真的整张不透明 ⇒ 复测什么都不剩 ⇒ 仍返回 null。
     */
    private fun actionBoxOf(root: File, action: Action, manifest: SkinManifest): SourceBox? {
        val canvas = manifest.effectiveCanvas
        val file = File(root, action.files.first())
        var box = alphaBox(file) ?: return null
        if (box.right <= box.left || box.bottom <= box.top) return null
        // 守卫：alpha 框大到覆盖几乎整个画布 ⇒ alpha 可能没有信息量（见上面的两种成因）。
        if (box.width * box.height >= canvas.width * canvas.height * OPAQUE_SUSPECT) {
            box = alphaBoxRefined(file) ?: return null
            if (box.right <= box.left || box.bottom <= box.top) return null
            if (box.width * box.height >= canvas.width * canvas.height * OPAQUE_SUSPECT) return null
        }
        val padX = box.width * 0.01
        val padY = box.height * 0.01
        return clampBox(box.left - padX, box.top - padY, box.right + padX, box.bottom + padY,
            canvas.width, canvas.height)
    }

    /**
     * 两趟"剔边框线"复测：先丢整行被填满的行，再在剩下内容里丢整列被填满的列。
     *
     * 为什么分两趟且第二趟的分母是**保留行数**：边框线是"整行 100%"或"整列 100%"的形状。
     * 若第二趟用画布高当分母，一条只出现在内容区里的竖线会被算成很小的占比，永远剔不掉 ——
     * 那这第二趟就等于没写。
     *
     * 保留空行（第一趟不丢全透明的行）是刻意的：一个实心方块内容会让"每个保留行"里
     * 每列都 100% 不透明，若先把空行丢掉、再用保留行数当分母，方块本身会被误判成竖线整列剔掉。
     * 最终 bbox 只统计**保留行 × 保留列里真正不透明的像素**，所以空行不影响结果。
     */
    internal fun edgeLineBounds(width: Int, height: Int, alphaAt: (Int, Int) -> Int): SourceBox? {
        if (width <= 0 || height <= 0) return null
        val rowKept = BooleanArray(height)
        var keptRows = 0
        for (y in 0 until height) {
            var opaque = 0
            for (x in 0 until width) if (alphaAt(x, y) >= REFINE_ALPHA_FLOOR) opaque++
            if (opaque >= width * EDGE_LINE_RATIO) continue
            rowKept[y] = true
            keptRows++
        }
        if (keptRows == 0) return null
        val colKept = BooleanArray(width)
        var keptCols = 0
        for (x in 0 until width) {
            var opaque = 0
            for (y in 0 until height) if (rowKept[y] && alphaAt(x, y) >= REFINE_ALPHA_FLOOR) opaque++
            if (opaque >= keptRows * EDGE_LINE_RATIO) continue
            colKept[x] = true
            keptCols++
        }
        if (keptCols == 0) return null
        var l = width
        var t = height
        var r = -1
        var b = -1
        for (y in 0 until height) {
            if (!rowKept[y]) continue
            for (x in 0 until width) {
                if (!colKept[x]) continue
                if (alphaAt(x, y) < REFINE_ALPHA_FLOOR) continue
                if (x < l) l = x
                if (x > r) r = x
                if (y < t) t = y
                if (y > b) b = y
            }
        }
        if (r < l || b < t) return null
        return SourceBox(l.toDouble(), t.toDouble(), (r + 1).toDouble(), (b + 1).toDouble())
    }

    /**
     * [edgeLineBounds] 的位图封装：解码/降采样与 [alphaBox] 完全同一套参数，
     * 只是 alpha 判据换成 [REFINE_ALPHA_FLOOR]，坐标再乘回 [sample]。
     */
    private fun alphaBoxRefined(file: File): SourceBox? {
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MEASURE_MAX_PX || bounds.outHeight / sample > MEASURE_MAX_PX) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return null
        return try {
            val width = bitmap.width
            val height = bitmap.height
            if (width <= 0 || height <= 0) return null
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val box = edgeLineBounds(width, height) { x, y ->
                (pixels[y * width + x] ushr 24)
            } ?: return null
            SourceBox(
                box.left * sample,
                box.top * sample,
                box.right * sample,
                box.bottom * sample,
            )
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * 每个动作的首帧 alpha 外接框（`动作键 → box | null`）。
     *
     * 命中 [MEASURE_CACHE] 就完全不碰位图：缓存键 = `文件相对路径|长度|mtime`，
     * 素材一旦变化键就变了，旧值不会被误用。
     */
    private fun measureAll(
        root: File,
        actions: Map<String, Action>,
        manifest: SkinManifest,
    ): Map<String, SourceBox?> {
        val cache = loadMeasureCache(root)
        val out = HashMap<String, SourceBox?>(actions.size)
        var measured = 0
        var dirty = false
        for ((key, action) in actions) {
            val file = File(root, action.files.first())
            val ck = measureKey(root, file)
            val cached = cache[ck]
            if (cached != null) {
                out[key] = cached
                continue
            }
            val box = actionBoxOf(root, action, manifest)
            if (box != null) {
                cache[ck] = box
                dirty = true
            }
            measured++
            out[key] = box
        }
        if (dirty) saveMeasureCache(root, cache)
        Log.i(TAG, "measure actions=${actions.size} decoded=$measured cached=${actions.size - measured}")
        return out
    }

    internal fun measureKey(root: File, file: File): String {
        val rel = runCatching { file.relativeTo(root).path }.getOrDefault(file.name)
        // 前缀是算法版本：换算法必须换键，否则旧缓存会让新算法"看起来没生效"。
        return "$MEASURE_ALGO|$rel|${file.length()}|${file.lastModified()}"
    }

    private fun loadMeasureCache(root: File): MutableMap<String, SourceBox> {
        val cacheFile = File(root, MEASURE_CACHE)
        if (!cacheFile.isFile) return HashMap()
        val node = Json.parseOrNull(runCatching { cacheFile.readText() }.getOrNull() ?: return HashMap())
        val obj = node as? JsonValue.Obj ?: return HashMap()
        val out = HashMap<String, SourceBox>(obj.fields.size)
        for ((k, v) in obj.fields) {
            val arr = v as? JsonValue.Arr ?: continue
            if (arr.items.size != 4) continue
            val nums = arr.items.map { (it as? JsonValue.Num)?.value ?: return@map Double.NaN }
            if (nums.any { !it.isFinite() }) continue
            out[k] = SourceBox(nums[0], nums[1], nums[2], nums[3])
        }
        return out
    }

    private fun saveMeasureCache(root: File, cache: Map<String, SourceBox>) {
        // 写失败不是错误：下次再量一遍而已（缓存是加速，不是数据源）。
        runCatching {
            val fields = LinkedHashMap<String, JsonValue>()
            for ((k, b) in cache) {
                fields[k] = JsonValue.Arr(listOf(b.left, b.top, b.right, b.bottom).map { JsonValue.Num(it) })
            }
            File(root, MEASURE_CACHE).writeText(Json.write(JsonValue.Obj(fields)))
        }
    }

    /** [boxes] 的并集（跨动作最大外接框），夹进画布。 */
    private fun unionOf(boxes: Map<String, SourceBox?>, canvasWidth: Int, canvasHeight: Int): SourceBox? {
        var left = Double.MAX_VALUE
        var top = Double.MAX_VALUE
        var right = -1.0
        var bottom = -1.0
        for (box in boxes.values) {
            if (box == null) continue
            if (box.left < left) left = box.left
            if (box.top < top) top = box.top
            if (box.right > right) right = box.right
            if (box.bottom > bottom) bottom = box.bottom
        }
        if (right <= left || bottom <= top) return null
        return clampBox(left, top, right, bottom, canvasWidth, canvasHeight)
    }

    /** 包里声明的角色范围（body ∪ head，外扩 10%），明显不合理时返回 null。 */
    private fun declaredCrop(manifest: SkinManifest): SourceBox? {
        val body = manifest.bodyBox
        val head = manifest.headBox
        val canvas = manifest.effectiveCanvas
        val left = minOf(body.left, head.left).toDouble()
        val top = minOf(body.top, head.top).toDouble()
        val right = maxOf(body.right, head.right).toDouble()
        val bottom = maxOf(body.bottom, head.bottom).toDouble()
        if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite()) return null
        if (right <= left || bottom <= top) return null
        val padX = (right - left) * DECLARED_MARGIN
        val padY = (bottom - top) * DECLARED_MARGIN
        val box = clampBox(left - padX, top - padY, right + padX, bottom + padY,
            canvas.width, canvas.height)
        val wRatio = box.width / canvas.width
        val hRatio = box.height / canvas.height
        // 太小 = 这份清单没标对（或用了另一套单位），太大 = 等于没标，都退回实测。
        if (wRatio < 0.05 || hRatio < 0.05) return null
        if (wRatio > 0.98 && hRatio > 0.98) return null
        return box
    }

    /**
     * `dsh289`（185）B 方案：物理占位框（[AssetCatalog.anchor]）取声明框还是实测外壳。
     *
     * 判据是**面积比**：声明框面积 < 外壳面积 × [trustRatio] ⇒ 作者写的位置不可信，用外壳；
     * 正常包的 declared ≈ crop（比值 ~1）⇒ 返回 declared，`anchor == body`，行为逐位不变。
     * 严格小于：比值正好等于阈值时仍取 declared（单测钉死了这条边界）。
     */
    internal fun anchorBoxFor(
        declared: SourceBox?,
        crop: SourceBox,
        trustRatio: Double = ANCHOR_TRUST_RATIO,
    ): SourceBox {
        if (declared == null) return crop
        val declaredArea = declared.width * declared.height
        val cropArea = crop.width * crop.height
        return if (declaredArea < cropArea * trustRatio) crop else declared
    }

    /**
     * `dsh290`（186）+ `dsh291`（187）：物理占位框的**典型身体** = 各动作实测框的**逐维中位数**。
     *
     * 为什么不能继续用 `unionCrop`（并集）：并集必须装下**所有**动作（窗口不能裁帧），
     * 所以它天生会被任何一个异常段撑爆 —— 白厄的 `ult_exit` 是整屏特效
     * `(0,418)-(1024,1522)`，一段就把并集拉到整个画布。而物理锚点要回答的是
     * "这只宠物的典型身体在哪"，两者语义不同，不能共用一个值。
     * 这正是 `dsh289` 把 `body`（体型分母）与 `anchor`（物理占位）拆开的同一原理，再拆一层：
     * **要装下最坏情况的量（窗口外壳）用并集；要代表典型形态的量（物理锚点）用中位数。**
     *
     * 三条实现约定（每条都有单测）：
     * 1. **每个动作一票，不做按框去重**（`dsh291` 更正）：`click`/`idle_blink`/`ult_enter`
     *    三个框相同，那是**三个不同动作恰好长得一样**（都是正面站姿），不是同一动作的副本；
     *    按框 dedup 等于把三个动作压成一个、人为降权，后果是左右不对称
     *    （实测去重口径下贴左墙 3.0px、贴右墙 36.6px）。**兜底副本本来就不在这里** ——
     *    [boxes] 是 `Map<clipId, SourceBox>`，key 天生唯一，六个必需组的兜底副本压根不进这张表；
     * 2. **样本 < 3 ⇒ 返回 null**，调用处退回并集（数据不够就保持老行为，不猜）；
     * 3. **四个边各自独立取中位数**，不按面积挑一个"代表框"；取 `sorted[size / 2]`
     *    （奇数取正中、偶数偏上，不插值 —— Android 侧坐标是像素，插值无意义）。
     *
     * 四个边"互不相干"是**刻意的**：left/right 来自 idle 系，bottom 来自几乎所有段，
     * top 来自中位段。每个边取各自的中位数，合起来才是"典型"的四个边界。
     *
     * ⚠️ 已知副作用（有意接受，别当缺陷修）：[clipCropOf] 给每段框加了 1% pad，
     * 而 `boxes` 里存的框**本身已带这层 pad** ⇒ 中位数也是带 pad 的，与单段 `crop` 同一口径，
     * 贴地/贴墙的剩余间隙约 3px（白厄实测左 2.7px / 右 3.4px），肉眼不可见。
     */
    internal fun medianBoxOf(boxes: Collection<SourceBox?>): SourceBox? {
        // 不按四元组去重：每个动作一票（dsh291 更正，理由见 KDoc 第 1 条）。
        val valid = boxes.filterNotNull()
        if (valid.size < 3) return null
        fun median(edge: (SourceBox) -> Double): Double {
            val sorted = valid.map(edge).sorted()
            return sorted[sorted.size / 2]
        }
        return SourceBox(
            left = median { it.left },
            top = median { it.top },
            right = median { it.right },
            bottom = median { it.bottom },
        )
    }

    /** 首帧的不透明外接框（源像素坐标）。解码失败返回 null。 */
    private fun alphaBox(file: File): SourceBox? {
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MEASURE_MAX_PX || bounds.outHeight / sample > MEASURE_MAX_PX) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return null
        return try {
            val width = bitmap.width
            val height = bitmap.height
            if (width <= 0 || height <= 0) return null
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            var l = width
            var t = height
            var r = -1
            var b = -1
            for (y in 0 until height) {
                val row = y * width
                for (x in 0 until width) {
                    if ((pixels[row + x] ushr 24) < ALPHA_FLOOR) continue
                    if (x < l) l = x
                    if (x > r) r = x
                    if (y < t) t = y
                    if (y > b) b = y
                }
            }
            if (r < l || b < t) null
            else SourceBox(
                l.toDouble() * sample,
                t.toDouble() * sample,
                (r + 1).toDouble() * sample,
                (b + 1).toDouble() * sample,
            )
        } finally {
            bitmap.recycle()
        }
    }

    private fun clampBox(
        left: Double,
        top: Double,
        right: Double,
        bottom: Double,
        canvasWidth: Int,
        canvasHeight: Int,
    ): SourceBox {
        val l = left.coerceIn(0.0, (canvasWidth - 1).toDouble())
        val t = top.coerceIn(0.0, (canvasHeight - 1).toDouble())
        val r = right.coerceIn(l + 1.0, canvasWidth.toDouble())
        val b = bottom.coerceIn(t + 1.0, canvasHeight.toDouble())
        return SourceBox(l, t, r, b)
    }
}
