package com.bigfish.dshpet.weather

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * dsh246 粗定位（用户拍板：「加：能真定位；权限只在你点「更新定位」那一刻才弹，不点不弹」）。
 *
 * ## 硬约束
 * - **只在页面按钮 onClick 之后的授权回调里调用**；启动/进页/自动/定时/后台一律不调 ——
 *   这条由 `WeatherPage` 的调用点和源码扫描测试保证；
 * - 只申请 `ACCESS_COARSE_LOCATION`，**不引 GMS/FusedLocation**；
 * - 顺序（用户 2026-12-06 拍）：`getCurrentLocation` **5 秒** → `getLastKnownLocation`
 *   （network/passive）→ 都拿不到返回 null（调用方退缓存城市）；
 * - 本函数会阻塞至多 [DEFAULT_TIMEOUT_MS]，**只能在 IO 线程调用**。
 */
object WeatherLocation {

    const val DEFAULT_TIMEOUT_MS = 5_000L

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun current(context: Context, timeoutMs: Long = DEFAULT_TIMEOUT_MS): Pair<Double, Double>? {
        if (!hasPermission(context)) return null
        val manager = runCatching { context.getSystemService(LocationManager::class.java) }
            .getOrNull() ?: return null
        val providers = listOf(
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
        ).filter { p -> runCatching { manager.isProviderEnabled(p) }.getOrDefault(false) }

        // ① 请求一次当前定位（5 秒）；超时/回调空 ⇒ ② 用上次已知。
        for (provider in providers) {
            val latch = CountDownLatch(1)
            var found: Location? = null
            val signal = CancellationSignal()
            runCatching {
                manager.getCurrentLocation(provider, signal, context.mainExecutor) { loc ->
                    found = loc
                    latch.countDown()
                }
            }
            runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
            if (latch.count > 0) runCatching { signal.cancel() }
            found?.let { return it.latitude to it.longitude }
        }

        // ② 上次已知（可能为空/很旧，但比没有强；顺序：network → passive）。
        providers.asSequence()
            .mapNotNull { p -> runCatching { manager.getLastKnownLocation(p) }.getOrNull() }
            .maxByOrNull { it.time }
            ?.let { return it.latitude to it.longitude }
        return null
    }
}
