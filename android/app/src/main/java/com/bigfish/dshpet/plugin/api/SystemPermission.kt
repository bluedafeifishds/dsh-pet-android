package com.bigfish.dshpet.plugin.api

/**
 * **设备 → 应用**这一级的权限（`SystemPermission`），只有宿主能查。
 *
 * ## 为什么需要它
 *
 * 用户 2026-11-20 给的权限模型是两级的：
 *
 * > 「权限调度大约就是**手机内授权的权限→应用→应用内二次授权→插件**，这样插件才可以调用对应的权限。
 * > 如果不授权的话会是这样：**应用内二次授权→不授权给对应插件→插件无法获取对应的权限**。」
 *
 * 所以**插件能用的权限 = ①设备给了应用 ∩ ②用户授给了这个插件**，缺任一级都不行。
 * 插件永远不直接持有系统权限（Android 上也不可能给它单独发），始终由宿主代发。
 *
 * ## 为什么插件查不到
 *
 * `PluginContext` 不给 `Context`（见 [PluginContext] 的 KDoc）。插件**不该**知道自己手机里还有没有别的权限，
 * 它只需要知道"我能用/我不能用"。判据永远在宿主这一侧算。
 *
 * ## ⚠️ 声明了 ≠ 能用
 *
 * 这是本类最重要的一条：清单里写了 `MANAGE_EXTERNAL_STORAGE` 只代表"声明过"，
 * 用户没去系统页开就仍然用不了。如果把"声明了"当成"有"，界面会显示「①有」并把开关画成可点，
 * 用户点开、插件调用**仍然失败**，而界面不会告诉他为什么 —— 正是项目反复踩的"看着能用其实没用"。
 *
 * 所以每个条目自带 [isGranted]，**"能不能用"只有这一处真源**，调用点不许自己判。
 */
/**
 * 权限的**分组**（用户 2026-11-20 给的形态，授权页按它分两段）。
 *
 * - `NORMAL`：应用内那个开关就能决定（应用已具备，开关只控制"给不给这个插件"）；
 * - `SPECIAL`：要跳系统设置页去授权（应用可能还没拿到，所以要"点击授权"）。
 *
 * 归属由 [SystemPermission.kind] 回答，**界面不许按名字判断** —— 那样每加一项权限都要回去改 `if`。
 */
enum class PermissionKind { NORMAL, SPECIAL }

enum class SystemPermission(
    /** 对应的 `android.permission` 名字；`NONE` 为空串。 */
    val manifest: String,
    /**
     * **唯一的"能不能用"判据**（只有宿主能调，需要 `Context`）。
     *
     * 放在枚举自己身上，而不是散到调用点：同一个判断出现在 N 个地方，漏一个就是
     * 「开关点亮了但调用还是失败」。
     */
    val isGranted: (android.content.Context) -> Boolean,
    /**
     * 这个权限该跳到哪个系统页去授权。
     *
     * v1 全用默认的应用详情页；将来要给某个权限换专用页（如
     * `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION`）**只改这一行的数据，不用回头改 `when` 分支**。
     */
    val settingsAction: String = android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
    /** 这一项在授权页归"普通权限"还是"特殊权限"。 */
    val kind: PermissionKind = PermissionKind.NORMAL,
) {
    /** 不需要任何系统权限（宿主的内部能力，如把余额交给展示层）。 */
    NONE("", { true }),

    /**
     * 联网。**普通权限，装包即授予**，所以这里恒 true —— 写死 true 是有意的：
     * 用 `checkSelfPermission` 查它永远返回 GRANTED，查了等于没查。
     * 真正的控制在第二级（逐域名授权），第一级只用来把模型补完整。
     */
    INTERNET("android.permission.INTERNET", { true }),

    /**
     * 读取已安装应用列表（`QUERY_ALL_PACKAGES`）。
     *
     * 同属"声明即授予"档：运行时没有授权对话框，门槛在商店审核，不在运行时。
     */
    QUERY_ALL_PACKAGES("android.permission.QUERY_ALL_PACKAGES", { true }),

    /**
     * 读写手机文件（`MANAGE_EXTERNAL_STORAGE`）。
     *
     * **危险权限**：清单里声明了，用户没去系统页开就仍然用不了。
     * ⇒ 判据必须是 `Environment.isExternalStorageManager()`，不能是"声明过就算有"。
     */
    MANAGE_EXTERNAL_STORAGE(
        "android.permission.MANAGE_EXTERNAL_STORAGE",
        { android.os.Environment.isExternalStorageManager() },
        android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        // 特殊权限：必须用户去系统页手动开，应用内开关决定不了。
        PermissionKind.SPECIAL,
    ),

    /**
     * 发通知（`POST_NOTIFICATIONS`）。
     *
     * ## 为什么 `isGranted` 必须先判版本
     *
     * 它是 **API 33 才出现的运行时权限**。在 API 30~32 上 `checkSelfPermission` 恒返回
     * `PERMISSION_DENIED`（这个权限名在那两个版本里根本不存在），若直接拿它当判据，
     * 授权页会显示「应用还未得到该权限」并把整行灰掉 —— **用户在那里永远授不上**，
     * 而通知其实完全能发。所以 `SDK_INT < 33` 一律为 true。
     *
     * ## 为什么归 NORMAL 而不是 SPECIAL
     *
     * 它走的是**应用内弹的运行时授权框**（`registerForActivityResult(RequestPermission)`），
     * 不是"跳系统页手动开"的路径。真要跳系统页的话应用详情页里也能改，所以它仍是 NORMAL。
     */
    POST_NOTIFICATIONS(
        "android.permission.POST_NOTIFICATIONS",
        { context ->
            android.os.Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission("android.permission.POST_NOTIFICATIONS") ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        },
    ),
}

/**
 * 权限行在界面上的**三种形态**（用户 2026-11-20 定的；第三种最容易做错）。
 *
 * | ①系统给了应用 | ②授给了插件 | 形态 |
 * |---|---|---|
 * | 有 | 是 | 开关**开** |
 * | 有 | 否 | 开关**关**，可点 |
 * | **没有** | — | **置灰 + 「去系统设置授权」**，不许画成可点的开关 |
 *
 * 为什么第三种必须置灰：用户把开关点亮、插件调用**仍然失败**，而界面不会告诉他为什么 ——
 * 这正是项目反复踩的"看着能用其实没用"。
 *
 * ## 为什么做成纯函数
 *
 * 散在 Compose 里写 `if` 的话，"第三种状态被画成可点开关"这种错**结构上就挡不住**。
 * 抽成 [of] 之后，它进 JVM 单测，改坏了立刻红。
 */
enum class PermissionUiState {
    /** 两级都通过：开关开着。 */
    GRANTED,

    /** 系统有、只是没授给这个插件：开关关着，**可以点开**。 */
    AVAILABLE,

    /** 系统那一级没有：**置灰**，并给一个「去系统设置授权」的入口。 */
    NEEDS_SYSTEM,
    ;

    /** 这一行的开关能不能点（`NEEDS_SYSTEM` 不能点 —— 点了也不会有任何效果）。 */
    val switchEnabled: Boolean get() = this != NEEDS_SYSTEM

    /** 开关是不是"开"的状态（`NEEDS_SYSTEM` 一律显示关：它连授权的前提都不成立）。 */
    val switchOn: Boolean get() = this == GRANTED

    companion object {
        /**
         * 唯一的映射真源。**任何界面都不许自己再写一遍这三个分支。**
         *
         * @param hasSystem 设备是否**真的能让应用用**这个权限（= 声明了 **且** [SystemPermission.isGranted] 为真）
         * @param grantedToPlugin 用户是否已经把这个权限授给了**这个**插件
         */
        fun of(hasSystem: Boolean, grantedToPlugin: Boolean): PermissionUiState = when {
            // 顺序有意义：系统那一级缺失时，第二级是不是开着都无关紧要 —— 它一定用不了。
            !hasSystem -> NEEDS_SYSTEM
            grantedToPlugin -> GRANTED
            else -> AVAILABLE
        }
    }
}
