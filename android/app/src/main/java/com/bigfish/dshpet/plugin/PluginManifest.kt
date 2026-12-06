package com.bigfish.dshpet.plugin

import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.pool.intField
import com.bigfish.dshpet.pool.stringField

/**
 * `manifest.json` 解析结果（**只放"合法的包"，非法包一律走 [PluginError]**）。
 *
 * 纯数据、零 Android 依赖，能在 JVM 单测里真跑。
 */
data class PluginManifest(
    val schema: Int,
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Int,
    val author: String,
    val description: String,
    val minHostVersion: Int,
    val entryClass: String,
    val capabilities: List<com.bigfish.dshpet.plugin.api.Capability>,
    /** 权限 id 的**原始字符串**：简单权限如 READ_BALANCE，网络权限如 NETWORK:api.github.com。 */
    val permissions: List<String>,
    /**
     * 权限 → **插件作者写的用途**（可选字段 `reasons`）。
     *
     * 用户口径：「需要由插件作者提供。因为**我们根本不知道插件作者制作的插件到底需要什么权限**。」
     * 不写不算错，也不因此拒绝安装 —— 详情页显示一句"作者没有说明用途"。
     */
    val reasons: Map<String, String> = emptyMap(),
    /**
     * 作者声明的**插件设置项**（可选字段 `settings`，保序 ⇒ 界面按这个顺序渲染）。
     *
     * ## ⚠️ 刻意**不升** [SCHEMA]（仍是 1）
     *
     * 旧宿主 `parse` 只读它认识的键，未知键被忽略 ⇒ 带 `settings` 的新插件在**旧版应用**里照样装得上，
     * 只是没有设置项可填。若升到 2，旧版应用会直接 `BAD_SCHEMA` 拒装 —— 为一个可选功能把插件
     * 挡在旧版外面，不划算。
     *
     * 代价（作者必须知道）：**旧版应用会静默忽略 `settings`**，插件要按"这些值可能是 null"写。
     */
    val settings: List<SettingSpec> = emptyList(),
) {

    fun toJson(): JsonValue = JsonValue.Obj(
        linkedMapOf(
            "schema" to JsonValue.Num(schema.toDouble()),
            "id" to JsonValue.Str(id),
            "name" to JsonValue.Str(name),
            "version" to JsonValue.Str(version),
            "versionCode" to JsonValue.Num(versionCode.toDouble()),
            "author" to JsonValue.Str(author),
            "description" to JsonValue.Str(description),
            "minHostVersion" to JsonValue.Num(minHostVersion.toDouble()),
            "entryClass" to JsonValue.Str(entryClass),
            "capabilities" to JsonValue.Arr(capabilities.map { JsonValue.Str(it.id) }),
            "permissions" to JsonValue.Arr(permissions.map { JsonValue.Str(it) }),
            "reasons" to JsonValue.Obj(reasons.mapValues { JsonValue.Str(it.value) }),
            "settings" to JsonValue.Arr(settings.map { it.toJson() }),
        ),
    )

    companion object {
        /** 当前宿主认识的包格式版本。**只接受这一个值**，以后加字段靠它分支，不靠猜。 */
        const val SCHEMA = 1

        /**
         * 解析并校验。
         *
         * 每一条失败都带**给用户看的中文原因** + 机器可判的 [PluginError]：
         * 用户看到的必须能指导他下一步（"去更新应用" / "让作者改"），而不是"导入失败"。
         *
         * @param hostVersionCode 当前宿主的 `versionCode`（`BuildConfig.VERSION_CODE`），
         *   用来判 `minHostVersion`。传 0 = 不检查（只在单测里用）。
         */
        fun parse(text: String, hostVersionCode: Int = 0): PluginResult<PluginManifest> {
            val root = Json.parseOrNull(text) as? JsonValue.Obj
                ?: return PluginResult.Fail(PluginError.BAD_JSON, "插件描述文件读不出来（不是合法 JSON）")

            val schema = root.intField("schema", 0)
            if (schema != SCHEMA) {
                return PluginResult.Fail(
                    PluginError.BAD_SCHEMA,
                    "插件格式版本不支持：它写的是 $schema，当前应用只认 $SCHEMA",
                )
            }

            val id = root.stringField("id")?.trim().orEmpty()
            if (!isSafeId(id)) {
                return PluginResult.Fail(
                    PluginError.BAD_ID,
                    "插件标识不合法：只允许字母、数字、点和下划线，且不能为空（现在是「$id」）",
                )
            }

            val name = root.stringField("name")?.trim()?.takeUnless { it.isEmpty() }
                ?: return PluginResult.Fail(PluginError.MISSING_FIELD, "插件缺少显示名（name）")

            val version = root.stringField("version")?.trim()?.takeUnless { it.isEmpty() }
                ?: return PluginResult.Fail(PluginError.MISSING_FIELD, "插件缺少版本号（version）")

            val versionCode = root.intField("versionCode", 0)
            if (versionCode <= 0) {
                return PluginResult.Fail(
                    PluginError.MISSING_FIELD,
                    "插件缺少整数版本号（versionCode）：升级判断只认它",
                )
            }

            val entryClass = root.stringField("entryClass")?.trim().orEmpty()
            if (!isSafeClassName(entryClass)) {
                return PluginResult.Fail(
                    PluginError.BAD_ENTRY,
                    "插件入口类名不合法（entryClass=「$entryClass」）",
                )
            }

            val minHostVersion = root.intField("minHostVersion", 0)
            if (minHostVersion <= 0) {
                return PluginResult.Fail(
                    PluginError.MISSING_FIELD,
                    "插件没声明 minHostVersion（它要求的最低应用版本）",
                )
            }
            if (hostVersionCode > 0 && minHostVersion > hostVersionCode) {
                return PluginResult.Fail(
                    PluginError.HOST_TOO_OLD,
                    "这个插件需要更新的应用版本：它要求 $minHostVersion，当前是 $hostVersionCode",
                )
            }

            val caps = mutableListOf<com.bigfish.dshpet.plugin.api.Capability>()
            for (raw in root.stringList("capabilities")) {
                val cap = com.bigfish.dshpet.plugin.api.Capability.of(raw)
                    ?: return PluginResult.Fail(
                        PluginError.UNKNOWN_CAPABILITY,
                        "这个插件需要的能力当前版本不支持：$raw",
                    )
                if (cap !in caps) caps += cap
            }
            if (caps.isEmpty()) {
                // 一个什么都不提供的插件没有存在意义，而且会让列表里出现"装了却没用"的卡片。
                return PluginResult.Fail(PluginError.NO_CAPABILITY, "插件没有声明任何能力（capabilities 是空的）")
            }

            // 权限用**原始 id** 保存：网络权限的真实 id 是 `NETWORK:<host>`，枚举装不下域名。
            // 归一化：简单权限统一大写；网络权限的 host 统一小写（域名大小写不敏感）。
            // reasons 只收"申请过的权限"的理由：给没申请的权限写理由没意义，也不让界面显示孤儿条目。
            val reasons = mutableMapOf<String, String>()
            val rawReasons = (root.field("reasons") as? JsonValue.Obj)?.fields.orEmpty()
            for (raw in root.stringList("permissions")) {
                // 归一化只有一处真源（`Permission.canonicalId`）：这里以前是同一段三行表达式的
                // 第 1 份拷贝，加权限时必然与下面那份漂。
                val id = com.bigfish.dshpet.plugin.api.Permission.canonicalId(raw) ?: continue
                val reason = (rawReasons[id] as? JsonValue.Str)?.value?.trim().orEmpty()
                if (reason.isNotEmpty()) reasons[id] = reason.take(200)
            }

            val perms = mutableListOf<String>()
            for (raw in root.stringList("permissions")) {
                val id = com.bigfish.dshpet.plugin.api.Permission.canonicalId(raw)
                    ?: return PluginResult.Fail(
                        PluginError.UNKNOWN_PERMISSION,
                        "这个插件要的权限当前版本没有定义：$raw",
                    )
                if (id !in perms) perms += id
            }

            // 设置项：可选字段。校验在 PluginSettingsSpec 里（纯 JVM，超限/写错**整包拒收**）。
            val settings = when (val parsed = PluginSettingsSpec.parse(root.field("settings"))) {
                is PluginResult.Ok -> parsed.value
                is PluginResult.Fail -> return parsed
            }

            return PluginResult.Ok(
                PluginManifest(
                    schema = schema,
                    id = id,
                    name = name,
                    version = version,
                    versionCode = versionCode,
                    author = root.stringField("author")?.trim().orEmpty(),
                    description = root.stringField("description")?.trim().orEmpty(),
                    minHostVersion = minHostVersion,
                    entryClass = entryClass,
                    capabilities = caps,
                    permissions = perms,
                    reasons = reasons,
                    settings = settings,
                ),
            )
        }

        /** `id` 允许字母/数字/`.`/`_`/`-`，且必须以字母开头（反向域名习惯，但不强制三段）。 */
        fun isSafeId(id: String): Boolean =
            id.length in 3..96 && id.first().isLetter() &&
                id.all { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }

        /** 入口类名：包名式全限定名，不含 `/`、空格、`$`（内部类不许当入口）。 */
        fun isSafeClassName(name: String): Boolean =
            name.length in 3..200 && name.contains('.') &&
                !name.contains('/') && !name.contains(' ') && !name.contains('$') &&
                name.split('.').all { seg -> seg.isNotEmpty() && seg.all { it.isLetterOrDigit() || it == '_' } }

        /** 字符串数组字段（缺省 = 空）。 */
        private fun JsonValue.Obj?.stringList(key: String): List<String> {
            val arr = this?.field(key) as? JsonValue.Arr ?: return emptyList()
            return arr.items.mapNotNull { (it as? JsonValue.Str)?.value?.trim()?.takeUnless(String::isEmpty) }
        }
    }
}

/** 插件层的错误码。**每个都对应一句用户能看懂的话**（不许出现"导入失败"这种无信息量的文案）。 */
enum class PluginError {
    BAD_JSON,
    BAD_SCHEMA,
    BAD_ID,
    BAD_ENTRY,
    MISSING_FIELD,
    /**
     * `settings` 数组写得不对（超上限、key 重复、choice 的默认值不在候选里…）。
     *
     * **整包拒收**，不静默跳过：跳过一项 = 用户永远填不了那个参数，而作者以为写好了
     * （见 `PluginSettingsSpec` 的 KDoc）。
     */
    BAD_SETTINGS,
    HOST_TOO_OLD,
    UNKNOWN_CAPABILITY,
    UNKNOWN_PERMISSION,
    NO_CAPABILITY,

    /** zip 里没有 `manifest.json`（或不在根）。 */
    NO_MANIFEST,

    /** zip 里没有 `classes.dex`。 */
    NO_DEX,

    /** 条目数/体积超限（防 zip 炸弹）。 */
    TOO_BIG,

    /** 目录穿越（`../` 之类）。 */
    UNSAFE_PATH,

    /** 已装同 id 但版本更低（降级）。 */
    DOWNGRADE,

    /** 已装同 id 同版本。 */
    ALREADY_EXISTS,

    /** 入口类找不到 / 不是 [com.bigfish.dshpet.plugin.api.Plugin] 的实现。 */
    LOAD_FAILED,

    /** 读盘写盘失败。 */
    IO,
}

/** 极简 Result：成功带值，失败带 [PluginError] + 中文原因。 */
sealed interface PluginResult<out T> {
    data class Ok<T>(val value: T) : PluginResult<T>
    data class Fail(val error: PluginError, val message: String) : PluginResult<Nothing>
}

/** 方便链式取值；失败返回 null（调用方必须自己处理 `Fail`，这里只用于"确定成功过"的场合）。 */
fun <T> PluginResult<T>.valueOrNull(): T? = (this as? PluginResult.Ok)?.value
