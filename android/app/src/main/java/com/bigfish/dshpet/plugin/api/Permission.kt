package com.bigfish.dshpet.plugin.api

/**
 * 插件**需要宿主允许的事情**（permission）。导入时逐项列给用户，用户点过才生效。
 *
 * ## 用户口径（2026-11-18，不能改）
 *
 * > 「对应插件的权限由用户自己授权，不能直接调用我们应用已授权的应用权限…
 * > 用户自己在我们应用内去给对应插件授权需要的权限，不授权则插件无法调用那个权限…
 * > 发现有不对的地方直接进应用给对应权限关了，实时秒切断。」
 *
 * ⇒ 权限是**运行时开关**：关掉之后，门面（`PluginGate`）立刻拒绝，不需要重启应用。
 *
 * ## 每条权限都必须写清「谁执行」
 *
 * Android 上**没法给插件进程单独发权限**，所以"插件不继承宿主权限"的真实含义是
 * **宿主代为执行**：宿主用自己的权限去跑，但只在插件被授权的白名单内。
 */
enum class Permission(
    val id: String,
    /** 给用户看的一句话（授权页左列用它，别再让界面自己拼文案）。 */
    val label: String,
    /**
     * **第一级**：这项权限要求应用自己先具备哪个系统权限（见 [SystemPermission]）。
     *
     * 插件能用的权限 = ①系统给了应用 ∩ ②用户授给了这个插件。
     * 这条字段就是①，界面据此决定"画成开关"还是"置灰 + 去系统设置"。
     */
    val needs: SystemPermission,
) {
    /**
     * 网络访问。**真正的 id 是 `NETWORK:<host>`**（见 [NetworkPermission]）。
     *
     * 这个枚举项只代表"网络这一类权限"，**不代表已经被授予**任何域名；
     * 判"能不能访问某个域名"一律走 [NetworkPermission]。
     */
    NETWORK("NETWORK", "网络访问", SystemPermission.INTERNET),

    /**
     * 替插件说话（气泡 + 语音）。宿主**只作用于母宠**，且**隐藏期间会被静音**。
     *
     * 这是 199 新加的五项之一，来历见 `docs\05_方案与对账\SPEC_批D-插件能力对齐.md`：
     * 桌面版 `mod.json` 的 `capabilities[]` 在那边是"插件请求宿主做某事"，语义等于本仓的
     * permission；**不是**本仓的 [Capability]（那是"插件向外提供什么"）。
     */
    SPEECH("SPEECH", "说话与气泡", SystemPermission.NONE),

    /** 播放宿主内置音效（目前只有 `click` 一个，其余名字会被拒 —— 见 `SoundChannel` 的 KDoc）。 */
    SOUND("SOUND", "播放音效", SystemPermission.NONE),

    /** 请宿主播一段动作（按动作名或 id 匹配当前形象的动作表）。 */
    ANIMATION("ANIMATION", "播放动作", SystemPermission.NONE),

    /**
     * 发一条系统通知。
     *
     * ⚠️ 它是**唯一需要运行时系统权限**的新增项：Android 13+ 没授 `POST_NOTIFICATIONS` 时
     * 授权页那一行会落进 `PermissionUiState.NEEDS_SYSTEM`（整行可点、去系统页授权），
     * 而不是画成一个点了没用的开关。
     */
    NOTIFY("NOTIFY", "发送提醒", SystemPermission.POST_NOTIFICATIONS),

    /** 插件自己的一个私有目录（宿主管，插件只拿到读写删的四个方法，永远看不到 `File`）。 */
    FILES("FILES", "自己的存储空间", SystemPermission.NONE),
    ;

    companion object {
        /** `manifest.json` 里的简单字符串 → 枚举；不认识返回 null（必须拒绝安装，不许静默忽略）。 */
        fun of(id: String): Permission? = entries.firstOrNull { it.id == id.trim().uppercase() }

        /**
         * **原始权限 id → 归属的枚举**。这是"某个 id 属于哪一类权限"的**唯一真源**。
         *
         * 为什么要它：网络权限的真实 id 是 `NETWORK:<host>`（每域名一条），枚举装不下域名，
         * 于是"这个 id 归哪一类"这件事以前被手写了三遍
         * （`PluginManifest` 的归一化两处、`PluginGrantsScreen.permissionGroupsOf` 的 `when`、
         * `PluginPage.permissionLabel` 的 `if`）。加 5 个权限就会变成 8 处 —— 必漂。
         *
         * 返回 null = 宿主不认识这个 id（调用方必须当成"拒绝"，不是"放过"）。
         */
        fun resolve(rawId: String): Permission? {
            of(rawId)?.let { return it }
            return if (NetworkPermission.hostOf(rawId) != null) NETWORK else null
        }

        /**
         * 原始权限 id → **规范化 id**（简单权限是大写 id，网络权限是 `NETWORK:<小写 host>`）。
         *
         * `manifest.json` 里的写法允许大小写与空白（如 `network:API.Example.COM`），落库前必须统一，
         * 否则同一个域名会在授权页出现两行、而用户只能关掉其中一行。
         */
        fun canonicalId(rawId: String): String? {
            of(rawId)?.let { return it.id }
            val host = NetworkPermission.hostOf(rawId) ?: return null
            return NetworkPermission.idOf(host)
        }
    }
}

/**
 * 网络权限的 id 规则：`NETWORK:<host>`。
 *
 * ## 为什么按域名而不是一个总开关
 *
 * 用户要的是「发现有不对的地方直接进应用给对应权限关了，实时秒切断」。
 * 一个笼统的"允许联网"没法秒切断到具体对象 —— 关掉就整个插件废掉，用户只能在"全开"和"全关"里选。
 * 按域名授权后，授权页会列出**具体域名**（`api.github.com`、`example.com`…），每个一个开关。
 *
 * ## 校验规则（宽松但明确，不做 DNS 解析）
 *
 * host 必须：非空、≤253 字符、只含 `a-z0-9.-_`、不含 `/`、不含 `:`、不含 `@`（防 `user@host` 混淆）、
 * 不含 `*`（v1 **不支持通配符**：通配符等于"整个域名族"，和"逐个域名"的承诺矛盾）。
 */
object NetworkPermission {
    const val PREFIX = "NETWORK:"

    /** `host` → 权限 id。host 会先做 trim + 小写（域名大小写不敏感）。 */
    fun idOf(host: String): String = PREFIX + host.trim().lowercase()

    /** 权限 id → host；不是网络权限返回 null。 */
    fun hostOf(id: String): String? {
        val trimmed = id.trim()
        if (!trimmed.startsWith(PREFIX, ignoreCase = true)) return null
        val host = trimmed.substring(PREFIX.length).lowercase()
        return if (isValidHost(host)) host else null
    }

    /** 这条 id 是不是一个**合法**的网络权限（不是网络前缀就返回 false）。 */
    fun isValid(id: String): Boolean = hostOf(id) != null

    /** 域名本身是否合法（见对象注释的规则）。 */
    fun isValidHost(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        if (!host.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }) return false
        // 至少要有一个点，且不能以点/横线开头结尾：否则 "localhost" / ".x" 这类会被当成域名混过去。
        if (!host.contains('.')) return false
        if (host.startsWith(".") || host.endsWith(".") || host.startsWith("-") || host.endsWith("-")) return false
        return host.split('.').all { part -> part.isNotEmpty() && part.length <= 63 }
    }
}

/** `manifest.json` 里 `permissions` 的一项是不是宿主认识的（简单权限或合法网络权限）。 */
fun isKnownPermissionId(id: String): Boolean = Permission.resolve(id) != null
