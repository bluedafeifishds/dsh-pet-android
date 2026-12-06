package com.bigfish.dshpet.plugin

import com.bigfish.dshpet.plugin.api.Balance
import com.bigfish.dshpet.plugin.api.BalanceProvider
import com.bigfish.dshpet.plugin.api.Capability
import com.bigfish.dshpet.plugin.api.FeedController
import com.bigfish.dshpet.plugin.api.Permission

/**
 * 插件调用的**时间常数**。放在一处，因为它们是协议的一部分（界面上要显示、单测要钉）。
 *
 * ## 为什么超时要能"按能力覆盖"，而不是一个全局常量
 *
 * v1 只有 `BALANCE`（本地读，2 秒足够）。但将来加 `NETWORK` 能力时，网络往返要 10 秒以上 ——
 * 到那时才发现全局常量把所有网络插件判成超时，改起来要动所有调用点。
 * 所以形状定成"默认值 + 按能力覆盖"，v1 只是没人覆盖而已。
 */
object PluginTimeouts {

    /** 默认单次调用上限。2 秒已经是 ANR 阈值（5 秒）的 40%，所以**绝不允许在主线程上等**。 */
    const val DEFAULT_CALL_TIMEOUT_MS = 2_000L

    /** `onLoad` 的上限。**故意与能力超时分开**：给 BALANCE 调超时时不该悄悄改掉加载的超时。 */
    const val LOAD_TIMEOUT_MS = 2_000L

    /**
     * `onUnload` 的上限。比别的都短：用户点了「停用」按钮，不能卡 2 秒；
     * 而且 `disable()` 会被"连续失败自动停用"调用 —— 在最该快的地方不能最慢。
     */
    const val UNLOAD_TIMEOUT_MS = 400L

    /** 连续多少次超时/抛异常后自动停用（并在列表里写明原因）。 */
    const val MAX_CONSECUTIVE_FAILURES = 3

    /** 余额超过多久算"可能已过期"（界面要给用户标出来，而不是装作刚读到）。 */
    const val STALE_AFTER_MS = 15L * 60L * 1000L

    /**
     * 同一个插件的余额最短拉取间隔（**由宿主决定频率**，插件无权自己决定）。
     *
     * ## ⚠️ 与将来「查询余额」菜单项的直接冲突（2026-11-28 记录，做那批之前先解决）
     *
     * 用户将来要的交互是：长按菜单点「查询余额」⇒ **立刻**弹气泡显示余额。
     * 但这条 5 分钟节流会让**第二次点**直接被 `PluginStore.readBalance` 拒掉
     * （界面显示「刚刚才读过，约 N 分钟后可以再读」），也就是"点了不出泡泡"。
     * 开工时必须先选一条：给**用户手动查询**开一个不节流的口子（风险：可被连点刷接口），
     * 或者界面/菜单项明确写出"还要等 N 分钟"。**不要留到实现时才发现。**
     */
    const val MIN_PULL_INTERVAL_MS = 5L * 60L * 1000L

    /**
     * 联网类调用的上限（15 秒）。
     *
     * **必须与本地取值分开**：一个全局 2 秒会把所有网络插件在"用户什么都没做错"的情况下判成超时，
     * 而失败还会累计到"连续 3 次自动停用"里 —— 那等于把联网插件写死成不可用。
     */
    const val NETWORK_CALL_TIMEOUT_MS = 15_000L

    /**
     * 按能力取超时。`networked` = 这个插件**确实**被授予了某个 `NETWORK:<host>`。
     *
     * 为什么按"插件是否联网"而不是按能力：同一个 `BALANCE` 能力，本地算 2000ms 就够，
     * 联网读却可能需要十几秒；能力本身说不清这件事，授予状态才说得清。
     */
    fun timeoutFor(capability: Capability, networked: Boolean = false): Long = when {
        networked -> NETWORK_CALL_TIMEOUT_MS
        capability == Capability.BALANCE -> DEFAULT_CALL_TIMEOUT_MS
        else -> DEFAULT_CALL_TIMEOUT_MS
    }
}

/** 门面拒绝的原因（每一种都要能变成一句人话，不许只给"拒绝"）。 */
enum class PluginDeny {
    /** 插件没装/已被删。 */
    NOT_INSTALLED,

    /** 用户停用了它（停用 = 不加载、不调用，但授权不动）。 */
    DISABLED,

    /** 用户没给这条权限（或刚点了"一键切断"）。 */
    PERMISSION_MISSING,

    /** 这次拉取离上次太近，宿主主动跳过（不是错误，是频率控制）。 */
    // 曾经还有一个 TOO_SOON（"太频繁，先用上一次的值"）：已删。
    // 它描述的行为（拿旧值冒充新值）已被用户否决，而且节流已在
    // `PluginStore.readBalance` 提前拦住并给出"何时能再读"，这条分支永远到不了。

    /**
     * 插件**自己说"这次读不到"**（返回 null）。
     *
     * 为什么不是 `Ok(null)`：`null` 是个没有信息量的返回值，界面只能说"暂时读不到"，
     * 分不出"插件返回空"和"门面拒绝"。而"为什么没读到"恰恰是用户和我们要知道的。
     */
    PLUGIN_RETURNED_NOTHING,
}

/**
 * **能力门面**：插件能碰到宿主的唯一入口，也是唯一真正的安全边界。
 *
 * ## 为什么安全边界在这里而不是在类加载器
 *
 * `DexClassLoader` 的 parent **必须**是宿主 ClassLoader（否则插件连 [BalanceProvider] 都实现不了），
 * 所以插件理论上能反射到宿主任何 public 类 —— Android 上做不到细粒度类隔离。
 * 真正起作用的是：**每次能力调用都过这里，这里查权限表**。
 *
 * ⇒ **任何"绕过门面直接调插件方法"的代码都是安全漏洞**，包括"我只在内部用一次"。
 * 所以本类只提供 `pullBalance` / `nextFood` 这类**语义化**方法。
 *
 * 关于 `pullBalance(pluginId, provider)` 里那个 provider 参数，准确的说法是：
 * **provider 只作为一次性参数传入，门面不保存、不缓存、不返回它**；调用方每次都必须经过
 * `check()` + 频率控制，**没有任何路径能拿到一个可以自己反复调用的实例**。
 * （别把它读成"以后要改成从 map 里取" —— 那样就真的绕开门面了。）
 *
 * ## 线程
 *
 * 本类**不负责线程与超时**（那是 `PluginHost` 的事），只做"能不能调"的判定。
 * 这样判定逻辑是纯 JVM 的，能在单测里跑，也不依赖 Android Looper。
 */
class PluginGate(
    private val registry: PluginRegistry,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /** 上一次成功拉取余额的时间（按插件 id）。 */
    private val lastPullAt = mutableMapOf<String, Long>()

    /** 最近一次成功拉到的余额（按插件 id）；插件报错时界面显示它并标注"暂时读不到"。 */
    private val cached = mutableMapOf<String, Balance>()

    /** 这次能不能拉余额（频率控制）。 */
    fun shouldPullBalance(pluginId: String): Boolean {
        val last = lastPullAt[pluginId] ?: return true
        return clock() - last >= PluginTimeouts.MIN_PULL_INTERVAL_MS
    }

    fun cachedBalance(pluginId: String): Balance? = cached[pluginId]

    /**
     * 还要等多少毫秒才允许再问一次（0 = 现在就可以）。
     *
     * 这个值存在的唯一理由：界面上的「读一次余额」被节流时，必须能说
     * 「刚刚才读过，约 X 分钟后可以再读」——**不能悄悄返回上一次的值**，
     * 那会让用户以为手里是新数字（"看着能用其实没用"的另一张脸）。
     */
    fun pullCooldownRemainingMs(pluginId: String): Long {
        val last = lastPullAt[pluginId] ?: return 0L
        val elapsed = clock() - last
        return (PluginTimeouts.MIN_PULL_INTERVAL_MS - elapsed).coerceAtLeast(0L)
    }

    fun balanceIsStale(pluginId: String): Boolean {
        val value = cached[pluginId] ?: return false
        return clock() - value.updatedAt > PluginTimeouts.STALE_AFTER_MS
    }

    /**
     * 门面：拉一次余额。
     *
     * 返回**已授权时**才真正调用 [provider]；调用抛出的任何异常都被归类成 [PluginResult.Fail]，
     * **绝不吞掉**（项目红线：严禁空 catch）。
     */
    fun pullBalance(pluginId: String, provider: BalanceProvider?): PluginResult<Balance?> {
        // 余额是**能力**不是权限：控制"给不给余额"的是启用/停用，不是授权开关。
        val deny = checkEnabled(pluginId)
        if (deny != null) return PluginResult.Fail(PluginError.LOAD_FAILED, denyText(deny))
        // 频率控制**不在这里**：它由宿主（PluginHost.balance）判，因为"太频繁"不是错误，
        // 更不该进失败计数（否则 3 次频率控制就能把插件自动停用）。
        if (provider == null) {
            return PluginResult.Fail(PluginError.LOAD_FAILED, "这个插件说能报余额，但没有实现余额接口")
        }
        // 真正调用插件的那一句交给 [guarded]：宿主的超时线程要包住它，权限检查也必须在同一侧。
        val result = guarded(pluginId) { provider.currentBalance() }
        if (result is PluginResult.Fail) return result
        val raw = (result as PluginResult.Ok).value
        if (raw == null) {
            // 仍然记一次拉取时间（见 recordBalance 的 KDoc），但不覆盖缓存。
            recordBalance(pluginId, null)
            return PluginResult.Fail(
                PluginError.LOAD_FAILED,
                "插件这次没给出余额（它自己说读不到）",
            )
        }
        val checked = sanitize(pluginId, raw)
        if (checked is PluginResult.Fail) {
            recordBalance(pluginId, null)
            return checked
        }
        val value = (checked as PluginResult.Ok).value
        recordBalance(pluginId, value)
        return PluginResult.Ok(value)
    }

    /**
     * **语义校验**（不只校验类型）：插件给的东西要能拿去用，否则宁可不收。
     *
     * 三个字段都是"坏了会让界面或动作分支出错"的：
     * - `amount`：NaN/Infinity 会让「余额相关」的分支比较全乱（`NaN < 0` 恒 false）；上限 1e12 挡手滑多写几个 0；
     * - `currency`：空或超长会把界面撑坏，也没法显示；
     * - `source`：空就失去"这数是从哪来的"这个信息（展示时宿主还会加「插件自述：」前缀）。
     *
     * `updatedAt` 在这里就**钳到当前时间**：插件给一个未来时间（时钟错乱或故意）会让
     * `clock() - updatedAt` 恒为负 ⇒ 永远判不出过期，一份三小时前的假数据会永远显示"刚读到"。
     */
    private fun sanitize(pluginId: String, value: Balance): PluginResult<Balance> {
        if (!value.amount.isFinite() || kotlin.math.abs(value.amount) > 1e12) {
            return PluginResult.Fail(
                PluginError.LOAD_FAILED,
                "插件给的余额不是一个有效数字（${value.amount}）",
            )
        }
        val currency = value.currency.trim().uppercase()
        if (currency.isEmpty() || currency.length > 8) {
            return PluginResult.Fail(
                PluginError.LOAD_FAILED,
                "插件给的币种无效（「${value.currency.take(12)}」）",
            )
        }
        val source = value.source.trim().take(32)
        if (source.isEmpty()) {
            return PluginResult.Fail(PluginError.LOAD_FAILED, "插件没说明余额是从哪来的（source 是空的）")
        }
        return PluginResult.Ok(
            value.copy(
                currency = currency,
                source = source,
                updatedAt = value.updatedAt.coerceAtMost(clock()),
            ),
        )
    }

    /**
     * **门面的原语**：查权限 → 调 [block] → 归类异常。宿主的所有插件调用都必须经过它。
     *
     * 注意它**不负责线程与超时**：那两项由 `PluginHost` 包在外面（`Future.get`）。
     * 这么分工的理由：判定是纯逻辑（能在单测里跑），超时是线程管理（必须有真实线程池）。
     *
     * @param block 真正调用插件方法的那一句。返回 `null` 表示"这次拿不到"，不是错误。
     */
    fun <T> guarded(pluginId: String, block: () -> T?): PluginResult<T?> {
        val deny = checkEnabled(pluginId)
        if (deny != null) return PluginResult.Fail(PluginError.LOAD_FAILED, denyText(deny))
        val value = runCatching { block() }.getOrElse { error ->
            return PluginResult.Fail(
                PluginError.LOAD_FAILED,
                "插件执行时出错（${error.javaClass.simpleName}）",
            )
        }
        return PluginResult.Ok(value)
    }

    /**
     * 记下一次**成功的拉取**（时间戳 + 缓存值）。
     *
     * `null` = 这次读不到：**不覆盖缓存**，但**会更新 `lastPullAt`**（这是刻意的，别当 bug 修掉）——
     * 插件临时故障时，反复戳它没有意义，5 分钟内不再问能防止"一个抖动的插件把宿主每次唤醒都拖一下"。
     * 但失败**不写缓存**：界面继续显示上一次的值，并标出"暂时读不到"。
     */
    fun recordBalance(pluginId: String, value: Balance?) {
        lastPullAt[pluginId] = clock()
        if (value != null) cached[pluginId] = value
    }

    /**
     * 门面：问插件"该喂什么"。
     *
     * **不含频率控制** —— 喂食本身由用户/宿主触发，插件只回答内容，不存在"插件偷偷喂"的通路。
     * 返回的食物名宿主还要自己核（在不在已装素材里），插件给的名字不认识就不喂。
     */
    fun nextFood(pluginId: String, controller: FeedController?): PluginResult<String?> {
        val deny = checkEnabled(pluginId)
        if (deny != null) return PluginResult.Fail(PluginError.LOAD_FAILED, denyText(deny))
        if (controller == null) {
            return PluginResult.Fail(PluginError.LOAD_FAILED, "这个插件说能决定喂什么，但没有实现喂食接口")
        }
        val raw = guarded(pluginId) { controller.nextFood() }
        if (raw is PluginResult.Fail) return raw
        val food = (raw as PluginResult.Ok).value
        return PluginResult.Ok(food?.trim()?.takeUnless { it.isEmpty() })
    }

    /**
     * 判断"这个插件现在能不能被调用"。
     *
     * 返回 null = 可以；否则是第一个不满足的条件。
     * **每次都读登记表**（不缓存授权结果）：用户点"一键切断"之后必须**立刻**生效，
     * 缓存一个 `granted` 集合就等于把"秒切断"变成了"下次重启才切断"。
     */
    fun check(pluginId: String, permission: Permission): PluginDeny? = checkId(pluginId, permission.id)

    /**
     * 只判"插件在不在、跑不跑"（不看授权）。
     *
     * 余额/喂食走这条：它们是**能力**（插件提供什么），由启用/停用控制；
     * 权限只用于"插件向设备索取什么"（v1 = 联网的某个域名）。
     */
    fun checkEnabled(pluginId: String): PluginDeny? {
        val record = registry.current().find(pluginId) ?: return PluginDeny.NOT_INSTALLED
        if (!record.enabled) return PluginDeny.DISABLED
        return null
    }

    /**
     * 按**原始权限 id** 校验（网络权限是 `NETWORK:<host>`）。
     *
     * 每次调用都重新读登记表：用户关掉开关之后**下一次调用就拒**，不需要重启应用 ——
     * 这就是用户说的「秒切断」，也是这个函数不做缓存的原因。
     */
    fun checkId(pluginId: String, permissionId: String): PluginDeny? {
        val record = registry.current().find(pluginId) ?: return PluginDeny.NOT_INSTALLED
        if (!record.enabled) return PluginDeny.DISABLED
        if (permissionId !in record.granted) return PluginDeny.PERMISSION_MISSING
        return null
    }

    /**
     * 网络门面：请求 `host` 之前必须先过这里。
     *
     * 三道：①插件在跑 ② `NETWORK:<host>` 被**逐个**授权 ③（不含通配符 —— v1 明确不支持）。
     * 失败返回 [PluginDeny]，调用方据此决定"一个字节都不发出去"。
     */
    fun checkNetwork(pluginId: String, host: String): PluginDeny? {
        val record = registry.current().find(pluginId) ?: return PluginDeny.NOT_INSTALLED
        if (!record.enabled) return PluginDeny.DISABLED
        val id = com.bigfish.dshpet.plugin.api.NetworkPermission.idOf(host)
        if (id !in record.granted) return PluginDeny.PERMISSION_MISSING
        return null
    }

    private fun denyText(deny: PluginDeny): String = when (deny) {
        PluginDeny.NOT_INSTALLED -> "这个插件已经不在了"
        PluginDeny.DISABLED -> "这个插件被停用了，先启用它"
        PluginDeny.PERMISSION_MISSING -> "这个插件没有联网到该域名的权限：去插件授权里给它打开"
        PluginDeny.PLUGIN_RETURNED_NOTHING -> "插件这次没给出余额（它自己说读不到）"
    }
}
