package com.bigfish.dshpet.skin

import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.PhraseState
import com.bigfish.dshpet.pool.boolField
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.pool.stringField

/**
 * 源像素矩形 `[x1, y1, x2, y2]`。
 *
 * **归一化是必须的**：真实包里 `head_box` 写成 `[358, 592, 308, 288]`（右下角在前）
 * 也照样通过——那不是坏包，只是导出工具没规范化。所以 [normalized] 读入时排序，
 * 只在「归一化后宽或高为 0」时才判非法。
 */
data class SkinBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {

    val width: Int get() = right - left

    val height: Int get() = bottom - top

    /** 脚底中心（`originX/originY` 由 body_box 推导，官方契约不再单独要求这两个字段）。 */
    val centerX: Int get() = left + width / 2

    val bottomCenterY: Int get() = bottom

    fun toJson(): JsonValue.Arr = JsonValue.Arr(
        listOf(left, top, right, bottom).map { JsonValue.Num(it.toDouble()) },
    )

    companion object {
        /** 允许任意书写顺序；退化（宽高为 0）时返回 null，由调用方报 `DSKIN_BOX_INVALID`。 */
        fun normalized(x1: Int, y1: Int, x2: Int, y2: Int): SkinBox? {
            val box = SkinBox(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2))
            return box.takeIf { it.width > 0 && it.height > 0 }
        }

        fun from(values: List<Int>): SkinBox? =
            if (values.size == 4) normalized(values[0], values[1], values[2], values[3]) else null
    }
}

/** 画布（源像素）。`canvas` 字段可选：缺省时由 `baseWidth/baseHeight` 或两个 box 的并集推导。 */
data class SkinCanvas(val width: Int, val height: Int)

/**
 * `.dshskin.zip` 的 manifest（官方 v1 契约 + 用户 2026-11-01 拍板的口径）。
 *
 * ## 三条硬规矩（用户原话）
 * 1. `manifest.json` 必须在**根目录**，缺了直接拦（[SkinError.MANIFEST_MISSING]）。
 * 2. `body_box` / `head_box` **必填**，缺一即拒（[SkinError.BOX_MISSING]）。
 * 3. 以官方手册为准：`canvas` 可选、`facing` 默认 `right`；
 *    P2 文档里的 `baseWidth/baseHeight/originX/originY` **全部由 box 推导**，
 *    包里有就忽略（真实包确实还带着 `baseWidth/baseHeight`）。
 */
data class SkinManifest(
    val id: String,
    val name: String,
    val version: String,
    val schema: Int,
    val bodyBox: SkinBox,
    val headBox: SkinBox,
    /** 包里声明的 canvas；没声明就是 null，用 [effectiveCanvas]。 */
    val canvas: SkinCanvas? = null,
    val type: String = TYPE_SKIN,
    val facing: String = FACING_RIGHT,
    val noClone: Boolean = false,
    /** `integrity.sha256`（或扁平的 `integrity`）；防覆盖要靠它区分"同版本不同内容"。 */
    val integrity: String? = null,
    /** 是否声明了 `forms`（多形态）；本轮只记录，不解释。 */
    val formCount: Int = 0,
    /**
     * dsh149：形象包声明的**推荐音色**（`voiceId` 或 `default_tts`）。
     *
     * 用户 2026-11-18 需求：「单个形象可以配置专属的 TTS 模型…比如用'大肥鱼'形象就自动
     * 切到大肥鱼音色」。这里是"包作者说了算"的那一层，优先级低于用户手动绑定
     * （见 [com.bigfish.dshpet.tts.VoiceBindingStore.modelFor]）。
     */
    val voiceId: String? = null,
    /**
     * dsh253：形象包**自带台词**（按状态）。空 = 没带（第三方形象会沉默，内置形象仍用内置语料）。
     * 解析与上限见 [SkinPhrases]。
     */
    val phrases: Map<PhraseState, List<String>> = emptyMap(),
    /** 解析 `phrases` 时产生的警告（未知状态名等）；安装方负责 `Log.w` 与展示。 */
    val phraseWarnings: List<String> = emptyList(),
) {

    /** 由 body_box 推导的基准宽（P2 的 `baseWidth`）。 */
    val baseWidth: Int get() = bodyBox.width

    /** 由 body_box 推导的基准高（P2 的 `baseHeight`）。 */
    val baseHeight: Int get() = bodyBox.height

    /** 由 body_box 推导的锚点（P2 的 `originX`）。 */
    val originX: Int get() = bodyBox.centerX

    /** 由 body_box 推导的锚点（P2 的 `originY`，脚底）。 */
    val originY: Int get() = bodyBox.bottomCenterY

    /** 真正用于校验/渲染的画布：声明值 → base 字段 → 两个 box 的并集。 */
    val effectiveCanvas: SkinCanvas
        get() = canvas ?: SkinCanvas(
            width = maxOf(bodyBox.right, headBox.right),
            height = maxOf(bodyBox.bottom, headBox.bottom),
        )

    /** 写回私有目录用（补上推导值，下游不必自己算）。 */
    fun toJson(extra: Map<String, JsonValue> = emptyMap()): JsonValue.Obj {
        val fields = linkedMapOf<String, JsonValue>(
            "id" to JsonValue.Str(id),
            "name" to JsonValue.Str(name),
            "version" to JsonValue.Str(version),
            "schema" to JsonValue.Num(schema.toDouble()),
            "type" to JsonValue.Str(type),
            "canvas" to JsonValue.Arr(
                listOf(
                    JsonValue.Num(effectiveCanvas.width.toDouble()),
                    JsonValue.Num(effectiveCanvas.height.toDouble()),
                ),
            ),
            "baseWidth" to JsonValue.Num(baseWidth.toDouble()),
            "baseHeight" to JsonValue.Num(baseHeight.toDouble()),
            "originX" to JsonValue.Num(originX.toDouble()),
            "originY" to JsonValue.Num(originY.toDouble()),
            "facing" to JsonValue.Str(facing),
            "body_box" to bodyBox.toJson(),
            "head_box" to headBox.toJson(),
            "no_clone" to JsonValue.Bool(noClone),
        )
        integrity?.let { fields["integrity"] = JsonValue.Str(it) }
        // dsh253：**必须写回**包自带台词，否则安装时 `SkinInstaller` 重写 manifest 会把它丢光。
        if (phrases.isNotEmpty()) {
            fields["phrases"] = SkinPhrases.toJson(phrases)
        }
        fields += extra
        return JsonValue.Obj(fields)
    }

    companion object {
        const val TYPE_SKIN = "skin"
        const val KIND_CONTENT = "content"
        const val FACING_LEFT = "left"
        const val FACING_RIGHT = "right"

        /** 只认 1：未来的 2 必须显式支持，不许"兼容"着过。 */
        const val SUPPORTED_SCHEMA = 1

        private const val MAX_ID_LENGTH = 64
        private const val MAX_VERSION_LENGTH = 32

        /** 从 JSON 文本解析。坏 JSON 不抛异常，返回 `Fail`。 */
        fun fromJson(
            text: String,
            /**
             * dsh152：4.4 官方分卷包的 `manifest.json` **只有两个 box**，id/version 在
             * `part.json` 里。允许调用方把那份清单里的身份传进来兜底，避免"包明明是好的
             * 却被 id 非法拒收"。传 null = 严格旧行为。
             */
            fallbackId: String? = null,
            fallbackVersion: String? = null,
            fallbackCanvas: SkinCanvas? = null,
        ): SkinResult<SkinManifest> {
            val root = Json.parseOrNull(text)
                ?: return fail(SkinError.MANIFEST_INVALID, "JSON 解析失败")
            return fromObject(root, fallbackId, fallbackVersion, fallbackCanvas)
        }

        /**
         * 解析 manifest。
         *
         * ## ⚠️ 未知字段会被**静默丢弃**（dsh253 追查，2026-11-28）
         *
         * 安装时 manifest 由我方重写（`SkinInstaller` → [toJson]），而 [toJson] 只写 data class 里的字段。
         * ⇒ 包里任何本类不认识的键，**在安装那一刻消失，无日志、无提示**；做包的人会以为字段生效了。
         *
         * **加新字段时必须同时改 [fromObject] 与 [toJson]**，否则等于加了一个"导入即删"的字段。
         * 想更稳妥的话：解析时对未知键打一行 `Log.w`（本批未做，属"包格式版本化"话题）。
         */
        fun fromObject(
            root: JsonValue,
            fallbackId: String? = null,
            fallbackVersion: String? = null,
            fallbackCanvas: SkinCanvas? = null,
        ): SkinResult<SkinManifest> {
            if (root !is JsonValue.Obj) return fail(SkinError.MANIFEST_INVALID, "根节点不是对象")

            // ---- 版本 / 类型 ----------------------------------------------------
            val schema = when (val node = root.field("schema") ?: root.field("schema_version") ?: root.field("api_version")) {
                null -> SUPPORTED_SCHEMA
                else -> intOf(node) ?: return fail(SkinError.MANIFEST_INVALID, "schema 不是整数")
            }
            if (schema != SUPPORTED_SCHEMA) {
                return fail(SkinError.SCHEMA_UNSUPPORTED, "schema=$schema")
            }

            val type = root.stringField("type") ?: TYPE_SKIN
            if (type != TYPE_SKIN) return fail(SkinError.TYPE_MISMATCH, "type=$type")

            root.stringField("kind")?.let { kind ->
                if (kind != KIND_CONTENT) return fail(SkinError.TYPE_MISMATCH, "kind=$kind")
            }

            // ---- 身份 ----------------------------------------------------------
            val id = (root.stringField("id")?.trim()?.takeUnless { it.isEmpty() } ?: fallbackId).orEmpty()
            if (!isSafeId(id)) return fail(SkinError.MANIFEST_INVALID, "id 非法：'$id'")

            val version = (root.stringField("version")?.trim()?.takeUnless { it.isEmpty() } ?: fallbackVersion).orEmpty()
            if (version.isEmpty() || version.length > MAX_VERSION_LENGTH || version.any { it.code < 0x20 }) {
                return fail(SkinError.MANIFEST_INVALID, "version 非法：'$version'")
            }

            val name = root.stringField("name")?.trim().takeUnless { it.isNullOrEmpty() } ?: id

            // ---- canvas（可选）--------------------------------------------------
            val canvas = when (val node = root.field("canvas")) {
                null, JsonValue.Null -> null
                is JsonValue.Arr -> {
                    val values = intsOf(node) ?: return fail(SkinError.CANVAS_INVALID, "canvas 含非整数")
                    if (values.size != 2 || values[0] <= 0 || values[1] <= 0) {
                        return fail(SkinError.CANVAS_INVALID, "canvas=$values")
                    }
                    SkinCanvas(values[0], values[1])
                }
                else -> return fail(SkinError.CANVAS_INVALID, "canvas 不是数组")
            }

            // baseWidth/baseHeight 只作为 canvas 的兜底来源（官方契约优先 canvas）。
            val baseCanvas = canvas ?: run {
                val w = intOf(root.field("baseWidth"))
                val h = intOf(root.field("baseHeight"))
                if (w != null && h != null && w > 0 && h > 0) SkinCanvas(w, h) else null
            }

            // ---- 两个 box（必填）-------------------------------------------------
            val body = boxField(root, "body_box", baseCanvas)
            if (body is SkinResult.Fail) return body
            val head = boxField(root, "head_box", baseCanvas)
            if (head is SkinResult.Fail) return head

            val facing = when (val raw = root.stringField("facing")?.lowercase()) {
                null -> FACING_RIGHT
                FACING_LEFT, FACING_RIGHT -> raw
                else -> FACING_RIGHT // 不认识就按官方默认，不因为一个可选字段拒包
            }

            val integrity = root.stringField("integrity")
                ?: root.field("integrity").stringField("sha256")

            // dsh253：形象包自带台词（可选）。上限/类型错误 **拒收整包**；未知状态名只警告
            // （lead 口径：为一两句台词让整个形象装不上太重），警告由安装方 `Log.w` + 导入报告展示。
            val phrases = when (val parsed = SkinPhrases.parse(root.field("phrases"))) {
                is SkinPhrases.Result.Ok -> parsed
                is SkinPhrases.Result.Fail ->
                    return fail(SkinError.MANIFEST_INVALID, "phrases：${parsed.message}")
            }

            return SkinResult.Ok(
                SkinManifest(
                    id = id,
                    name = name,
                    version = version,
                    schema = schema,
                    bodyBox = (body as SkinResult.Ok).value,
                    headBox = (head as SkinResult.Ok).value,
                    // 声明了 canvas 就用它；否则 baseWidth/baseHeight 兜底算"声明的画布"，
                    // 两者都没有才留 null，由 effectiveCanvas 用两个 box 的并集兜底。
                    canvas = canvas ?: baseCanvas ?: fallbackCanvas,
                    type = type,
                    facing = facing,
                    noClone = root.boolField("no_clone", false),
                    integrity = integrity?.trim()?.takeUnless { it.isEmpty() },
                    formCount = (root.field("forms") as? JsonValue.Arr)?.items?.size ?: 0,
                    // dsh149：`voiceId` 是官方字段名，`default_tts` 是群友包里的写法，两个都认；
                    // 空字符串/纯空白当作"没声明"，不要让它覆盖全局音色。
                    voiceId = (root.stringField("voiceId") ?: root.stringField("default_tts"))
                        ?.trim()?.takeUnless { it.isEmpty() },
                    // dsh253：包自带台词（按状态）。注意 `toJson` 里必须写回，
                    // 否则 `SkinInstaller` 重写 manifest 时会把它丢光（第 534 行的陷阱）。
                    phrases = phrases.byState,
                    phraseWarnings = phrases.warnings,
                ),
            )
        }

        // ---- 小工具 -----------------------------------------------------------

        private fun boxField(root: JsonValue, name: String, canvas: SkinCanvas?): SkinResult<SkinBox> {
            val node = root.field(name)
            if (node == null || node is JsonValue.Null) {
                return fail(SkinError.BOX_MISSING, "缺少 $name")
            }
            // 只有"数组里塞了非整数"才算数值非法；压根不是数组＝这个 box 等于没写。
            val arr = node as? JsonValue.Arr
                ?: return fail(SkinError.BOX_MISSING, "$name 不是数组")
            val values = intsOf(arr)
                ?: return fail(SkinError.BOX_INVALID, "$name 含非整数：${arr.items.size} 项")
            if (values.size != 4) {
                return fail(SkinError.BOX_INVALID, "$name 需要 4 个数，实际 ${values.size}")
            }
            val box = SkinBox.from(values)
                ?: return fail(SkinError.BOX_INVALID, "$name 宽或高为 0：$values")
            if (box.left < 0 || box.top < 0) {
                return fail(SkinError.BOX_INVALID, "$name 有负坐标：$values")
            }
            if (canvas != null && (box.right > canvas.width || box.bottom > canvas.height)) {
                return fail(SkinError.BOX_INVALID, "$name 超出画布 ${canvas.width}x${canvas.height}：$values")
            }
            return SkinResult.Ok(box)
        }

        /** 只吃整数（1.5 这种直接判非法，不允许静默取整）。 */
        private fun intsOf(node: JsonValue): List<Int>? {
            val arr = node as? JsonValue.Arr ?: return null
            val out = ArrayList<Int>(arr.items.size)
            for (item in arr.items) {
                val value = (item as? JsonValue.Num)?.value ?: return null
                if (!value.isFinite() || value != Math.floor(value)) return null
                if (value < Int.MIN_VALUE || value > Int.MAX_VALUE) return null
                out += value.toInt()
            }
            return out
        }

        private fun intOf(node: JsonValue?): Int? = when (node) {
            is JsonValue.Num -> node.value.takeIf { it.isFinite() && it == Math.floor(it) }?.toInt()
            // `api_version: "1"` 在真实包里是字符串，这里一并接住（只用于 schema 判定）
            is JsonValue.Str -> node.value.trim().toIntOrNull()
            else -> null
        }

        /**
         * id 会直接变成目录名，所以按"安全相对路径段"的标准卡：
         * 空 / 超长 / 含分隔符 / 以点开头（藏文件）/ 控制字符 → 非法。
         * 允许中间的点（官方 id 就长 `self.baie.q` 这样）。
         */
        fun isSafeId(id: String): Boolean {
            if (id.isEmpty() || id.length > MAX_ID_LENGTH) return false
            if (id == "." || id == "..") return false
            if (id.startsWith('.')) return false
            if (id.any { it == '/' || it == '\\' || it.code < 0x20 || it.code == 0x7F }) return false
            if (id.length >= 2 && id[1] == ':') return false
            // dsh253：`__builtin__` 是内置形象的配置目录名（ConfigPaths.BUILTIN_DIR）。
            // 第三方形象如果叫这个名字，它的配置会和内置的**共用一个目录**，两边互相覆盖。
            // 目录名本身已经用双下划线做防撞，这里是双保险：保留名不许当形象 id。
            if (id.equals(com.bigfish.dshpet.config.ConfigPaths.BUILTIN_DIR, ignoreCase = true)) return false
            return true
        }

        private fun fail(error: SkinError, detail: String = ""): SkinResult.Fail =
            SkinResult.Fail(SkinIssue(error, detail))
    }
}
