package com.bigfish.dshpet.plugin.api

/**
 * 插件能发起的**唯一**网络入口。
 *
 * ## 为什么是"一个方法"而不是给插件一个 HTTP 客户端
 *
 * 插件拿不到 `Socket`、`OkHttp`、`Context`（`PluginContext` 里连 `Context` 都没有），所以它**只能**走这里。
 * 每次调用都过能力门面（`PluginGate`）：
 * ①按 `NETWORK:<host>` 逐域名查用户授权；②宿主用自己的 HTTP 实现代发；③异常归类后回报。
 *
 * ## 谁执行
 *
 * **宿主代发**。项目红线「除统一网络层外禁一切网络请求」约束的是**主程序自发**的请求，
 * 不影响"用户逐个域名点过同意的插件"——插件自己没有联网能力，全部走宿主这一条路径。
 */
interface PluginNet {
    /**
     * GET 一个 URL，**同步返回**（和本插件 API 的其它方法一样，不做 `suspend`）。
     *
     * 判定顺序（宿主侧）：`host` 没被授权 ⇒ 立刻 `NetReply.Denied`，**一个字节都不会发出去**；
     * 授权了才真正发请求。
     *
     * 超时由宿主给（网络类调用 15 秒），插件不能自己定。
     */
    fun get(url: String): NetReply

    /** 没配网络实现时的兜底（单测/无网络能力场景）；插件拿到它调 `get` 会得到 [NetReply.Unavailable]。 */
    object Unavailable : PluginNet {
        override fun get(url: String): NetReply = NetReply.Unavailable
    }
}

/**
 * 一次网络请求的结局。**只有四种**，每一种都必须能变成一句人话。
 *
 * 用 sealed class 而不是"body + errorCode"：插件作者不该需要判断 `error == null && code == 200`。
 */
sealed class NetReply {
    /** 成功。`status` 是 HTTP 状态码（2xx 才算成功，其余会被宿主归到 [Failed]）。 */
    data class Ok(val status: Int, val body: String) : NetReply()

    /** 域名没有授权（**请求没有发出**）。这是"用户关掉了开关"的正常结局，不是错误。 */
    data object Denied : NetReply()

    /** 发了但失败：连不上、超时、非 2xx。`reason` 是给用户看的短句。 */
    data class Failed(val reason: String) : NetReply()

    /** 宿主没有可用的网络实现（单测/降级）。 */
    data object Unavailable : NetReply()
}
