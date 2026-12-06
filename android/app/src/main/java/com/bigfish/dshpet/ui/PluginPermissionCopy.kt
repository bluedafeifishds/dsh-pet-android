package com.bigfish.dshpet.ui

import androidx.annotation.StringRes
import com.bigfish.dshpet.R
import com.bigfish.dshpet.plugin.api.Permission

/**
 * 权限 → 界面文案资源。
 *
 * ## 为什么界面不直接用 [Permission.label]
 *
 * `Permission` 在 `plugin/api` 里，是**纯 JVM** 的对外契约（单测要在没有 Android 的环境里跑），
 * 它装不了 `@StringRes`。而界面上那行字必须是**可翻译**的 —— 直接显示 `label` 意味着
 * 英文界面里露出中文。
 *
 * ## 为什么是 `when` 而不是 map
 *
 * `when` over enum 由**编译器**保证穷尽：199 加了 5 项权限，谁将来再加第 7 项，
 * 不补文案就编译不过。map 的缺项是运行期 null / 静默回退，那正是"看着能用其实没用"。
 *
 * ## 与 `label` 的一致性由单测钉住
 *
 * `PluginPermissionCopyTest` 读 `values/strings_plugin.xml`，逐项断言中文文案**等于**
 * `Permission.label`，并断言中英两份键集合相同。两处文案因此不会漂（漂了立刻红）。
 */
@StringRes
internal fun permissionLabelRes(permission: Permission): Int = when (permission) {
    Permission.NETWORK -> R.string.plugin_perm_network
    Permission.SPEECH -> R.string.plugin_perm_speech
    Permission.SOUND -> R.string.plugin_perm_sound
    Permission.ANIMATION -> R.string.plugin_perm_animation
    Permission.NOTIFY -> R.string.plugin_perm_notify
    Permission.FILES -> R.string.plugin_perm_files
}
