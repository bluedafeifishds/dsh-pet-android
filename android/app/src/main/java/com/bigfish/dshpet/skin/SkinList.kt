package com.bigfish.dshpet.skin

import com.bigfish.dshpet.MergedBuiltinCatalog

/**
 * 形象列表的**一行**（纯数据，含渲染需要的全部判断，页面层不再算"能不能点"）。
 *
 * `id == null` 代表内置形象 —— 它在列表里**永远排第一**，因为用户必须随时有一条退路：
 * 无论第三方包坏成什么样，点它就能回到出厂形象（对应 [SkinRegistry.activate] 的 `null`）。
 */
data class SkinRow(
    /** `null` = 内置形象。 */
    val id: String?,
    val title: String,
    val subtitle: String,
    val enabled: Boolean,
    val active: Boolean,
    /** 内置形象不可删、不可停用。 */
    val removable: Boolean,
) {
    val builtin: Boolean get() = id == null

    /** 停用按钮是否可用：正在使用中的那个必须先切走（登记簿的不变量 1，见 [SkinRegistry]）。 */
    val canDisable: Boolean get() = removable && !active

    /** 启用/停用按钮该显示哪两个字。 */
    fun toggleIsDisable(): Boolean = enabled
}

/**
 * 列表数据的纯逻辑层（零 Android 依赖，可 JVM 单测）。
 *
 * 把「顺序 / 当前使用 / 按钮可用性」三件事都钉在这里，页面只负责画 —— 这样
 * 「列表里内置形象永远第一」「使用中的不能被停用」这类规则不会随 UI 重写而丢失。
 */
object SkinList {

    /** 内置形象那一行的标题/副标题由调用方从 strings 传进来（UI 文案不进纯逻辑层）。 */
    fun rows(
        state: SkinRegistry.State,
        builtinTitle: String,
        builtinHint: String,
    ): List<SkinRow> {
        // dsh231（用户 2026-11-21 拍板 4）：「shenshen 从形象列表移除」。
        //
        // 理由：官方动作包已经**并进内置形象**（见 `MergedBuiltinCatalog`），它不再是"另一个形象"。
        // 判据用**登记 id == 官方包 id**（= 包内 manifest 的 `id`），**不许按显示名硬编码** ——
        // 用户/素材方改个名字不该把这条行为改掉。
        val officialPack = MergedBuiltinCatalog.OFFICIAL_PACK_ID
        val visible = state.entries.filterNot { it.id == officialPack }
        val builtin = SkinRow(
            id = null,
            title = builtinTitle,
            subtitle = builtinHint,
            enabled = true,
            // 隐藏掉的官方包如果还挂在 activeId 上，界面上要显示成"内置"，
            // 否则会出现"没有任何一行是使用中"的怪状态（服务侧同样把它当内置，见 startPet）。
            active = state.activeId == null || state.activeId == officialPack,
            removable = false,
        )
        // 登记簿内部按 name 排好序（`SkinRegistry.upsert`），这里不再重排，保持稳定。
        return listOf(builtin) + visible.map { entry ->
            SkinRow(
                id = entry.id,
                title = "${entry.name} ${entry.version}",
                subtitle = subtitleOf(entry),
                enabled = entry.enabled,
                active = state.activeId == entry.id,
                removable = true,
            )
        }
    }

    /**
     * 副标题：文件数 · 体积。
     *
     * dsh150：**不再把 `id=` 摆到界面上**。用户 2026-11-18 的原话是这批「强行开发者化」的
     * 文案要全部改成普通用户能看懂的，`id=self.baie.q` 只对做包的人有用，对玩家是噪音
     * （排查时仍然能从登记簿 JSON 里查到 id）。
     */
    fun subtitleOf(entry: SkinEntry): String =
        "${entry.fileCount} 个文件 · ${size(entry.bytes)}"

    fun size(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / 1048576.0)
        bytes >= 1024L -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }

    /** 当前是否真的在用第三方形象（服务侧查询"要不要换 catalog"用的就是它）。 */
    fun activeEntry(state: SkinRegistry.State): SkinEntry? =
        state.activeId?.let { id -> state.entries.firstOrNull { it.id == id } }
}
