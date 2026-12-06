package com.bigfish.dshpet.reset

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import com.bigfish.dshpet.PetOverlayService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 让运行中的宠物"拆除但**不销毁服务**"，并等它确认。
 *
 * 为什么不用 `STOP` + 等 `onDestroy`：那条路的销毁是异步投递的，且 `onDestroy` 会把旧位置
 * 写回 `settings/pet.json`（见 `AppReset` 类注释）。这里要的是"主线程同步拆完、服务还活着"。
 *
 * 回执用 [ResultReceiver]（不是 `postDelayed` 猜时间）：3 秒没回执就当拆除失败，
 * 上层**一个文件都不删**（`AppReset.execute` 的 ① 分支）。
 */
object ServiceTeardown {

    /** 超时给 3 秒：拆除全是主线程同步操作，正常远小于 100ms；卡住就是真出问题了。 */
    private const val TIMEOUT_MS = 3_000L

    suspend fun begin(context: Context, timeoutMs: Long = TIMEOUT_MS): Boolean =
        withContext(Dispatchers.Main.immediate) {
            val acked = CompletableDeferred<Boolean>()
            val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                    acked.complete(resultCode == Activity.RESULT_OK)
                }
            }
            PetOverlayService.command(context, PetOverlayService.RESET_BEGIN, resetAck = receiver)
            withTimeoutOrNull(timeoutMs) { acked.await() } == true
        }
}
