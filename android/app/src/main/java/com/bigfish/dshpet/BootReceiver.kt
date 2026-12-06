package com.bigfish.dshpet

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log

/**
 * 开机自启（需求 6）。
 *
 * 系统开机广播到达、且用户在设置里打开「开机自动启动」时，把桌宠重新放出来。
 * 这里只做一件事：把 START 命令转交给前台服务——能不能真的起来交给服务自己判断
 * （悬浮窗授权、系统后台启动限制），不在广播里假装成功，也不静默吞掉失败。
 *
 * 只有持有「显示在其他应用上层」授权时才动手：授权不在的话，服务起来也只能立刻
 * 失败并弹一条错误，不如让用户在应用里自己点。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in TRIGGERS) return
        Log.i(TAG, "Boot trigger received: $action")
        // 问题 6：每一步都留下可查的结论，绝不静默。
        PetRuntime.bootNote.set("received:$action")

        val options = PetPreferences(context).options()
        if (!options.bootStart) {
            Log.i(TAG, "Boot start is switched off in settings")
            PetRuntime.bootNote.set("off:bootStart")
            return
        }
        if (!Settings.canDrawOverlays(context)) {
            Log.i(TAG, "Boot start skipped: overlay permission is not granted")
            PetRuntime.bootNote.set("nooverlay:$action")
            return
        }
        runCatching { PetOverlayService.command(context, PetOverlayService.START, fromBoot = true) }
            .onSuccess {
                Log.i(TAG, "Boot start requested by $action")
                PetRuntime.bootNote.set("ok:$action")
            }
            .onFailure {
                // 真我/ColorOS 的后台启动拦截会以 ForegroundServiceStartNotAllowedException
                // 的形式在这里炸出来。必须把类型和消息留下来，不能只写一句"失败了"。
                Log.e(TAG, "Boot start was refused by the system", it)
                PetRuntime.bootNote.set("refused:${it.javaClass.simpleName}:${it.message ?: ""}")
            }
    }

    private companion object {
        const val TAG = "PetBoot"

        /**
         * 四条触发路径，按系统放行概率从低到高排列——国产 ROM（ColorOS/realme UI 等）的
         * 「自启动管理」会拦掉第三方应用的开机广播，所以不能只赌 BOOT_COMPLETED：
         *
         * - `BOOT_COMPLETED`：标准开机广播。首次解锁后才投递（文件级加密），也正是我们
         *   想要的时机。
         * - `QUICKBOOT_POWERON`：HTC 起源、后被多家沿用，部分 ROM 用它代替标准广播。
         * - `USER_UNLOCKED`：用户首次解锁那一刻。语义上最贴合「你回来了？」，且不在多数
         *   ROM 的自启动拦截名单里。
         * - `MY_PACKAGE_REPLACED`：应用被覆盖安装后，系统**显式**发给本包，拦截名单通常
         *   不覆盖它——升级后桌宠能自己回来。
         *
         * 到底哪条真的到达由日志 `Boot trigger received:` 说话，不做静默假设。
         */
        val TRIGGERS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
            Intent.ACTION_USER_UNLOCKED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
    }
}