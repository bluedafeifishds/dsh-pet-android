package com.bigfish.dshpet.skin

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 已装形象登记簿的**进程内唯一实例**（用户 2026-11-01 拍板的热切换前置条件）。
 *
 * ## 为什么不能各处 `SkinRegistry(filesDir)` 各造一个
 * `SkinRegistry` 自己持有一份 `MutableStateFlow`，两个实例就是两份互不相干的内存状态：
 * 全屏页点了「设为使用」，服务那边订阅的是**另一个** flow，永远收不到。
 * 这和 `SettingsRepository` 当初的坑一模一样（§22.3：Activity 与 Service 各持一份快照，
 * 谁写漏一个 key 就永久不一致）。
 *
 * 所以：**实例只在这里造一次**，页面与服务都通过 [state] 读、通过本对象的方法写。
 * [SkinRegistry] 本身仍然是普通 class（`SkinRegistryTest` / `SkinInstallerTest` 直接 new 它来测，
 * 一行都不用改），本对象只负责"唯一性 + 写后广播"。
 *
 * 线程约束：写操作应在主线程（或任何单一线程）串行调用；[state] 可跨线程读。
 */
object SkinStore {

    @Volatile
    private var registry: SkinRegistry? = null

    private val _state = MutableStateFlow(SkinRegistry.State())

    /** 已装形象的当前状态；页面用 `collectAsState()`，服务用 `drop(1).collect {}`。 */
    val state: StateFlow<SkinRegistry.State> = _state.asStateFlow()

    /** 幂等：重复调用返回同一个实例（进程内只有一份登记簿）。 */
    @Synchronized
    fun install(context: Context): SkinRegistry {
        registry?.let { return it }
        val created = SkinRegistry(context.applicationContext.filesDir)
        created.load()
        _state.value = created.current()
        registry = created
        return created
    }

    /** 已经 [install] 过就取实例；没装过返回 null（不抛，调用方自己决定要不要初始化）。 */
    fun peek(): SkinRegistry? = registry

    /** 重读磁盘（安装/删除之后调用），并把新状态广播出去。 */
    fun reload(): SkinRegistry.State {
        val current = require()
        return current.load().also { _state.value = it }
    }

    fun setEnabled(id: String, enabled: Boolean): SkinResult<Unit> =
        push { it.setEnabled(id, enabled) }

    /** `null` = 切回内置形象。 */
    fun activate(id: String?): SkinResult<Unit> = push { it.activate(id) }

    fun remove(id: String) {
        require().remove(id)
        _state.value = require().current()
    }

    /**
     * dsh231：卸载一个已装形象／动作包 —— **删目录 + 摘登记簿**，两件都做。
     *
     * 为什么单独加一个而不改 [remove]：`remove` 的既有语义（只动登记簿）有单测直接对着它，
     * 而且"摘登记"和"删 1.5 GB 文件"是两种风险等级，不该被一次误调用串在一起。
     *
     * 为什么必须删目录：真机实测用户「删除」过的形象，`files/characters/<id>/` 原封不动，
     * **1.4 GB 就这么留在手机上**（存量数据泄漏）。[SkinRegistry.remove] 只改 JSON。
     *
     * @return 删掉的文件数（0 表示目录本来就不在）。
     */
    fun removeWithFiles(id: String): Int {
        val dir = require().entryDir(id)
        val files = if (dir.isDirectory) {
            val count = dir.walkTopDown().count { it.isFile }
            dir.deleteRecursively()
            count
        } else {
            0
        }
        remove(id)
        return files
    }

    fun upsert(entry: SkinEntry) {
        require().upsert(entry)
        _state.value = require().current()
    }

    /** 仅测试/迁移：把单例与广播状态都清空。 */
    fun resetForTest() {
        registry = null
        _state.value = SkinRegistry.State()
    }

    private fun require(): SkinRegistry =
        registry ?: error("SkinStore.install(context) 必须先调用")

    private inline fun push(
        block: (SkinRegistry) -> SkinResult<SkinRegistry.State>,
    ): SkinResult<Unit> = when (val result = block(require())) {
        is SkinResult.Ok -> {
            _state.value = result.value
            SkinResult.Ok(Unit)
        }
        // Fail 是 SkinResult<Nothing>，协变让它直接当 SkinResult<Unit> 返回。
        is SkinResult.Fail -> result
    }
}
