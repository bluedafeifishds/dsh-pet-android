package com.bigfish.dshpet

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 全应用**唯一**的设置来源（用户 2026-10-25 架构铁律第 5 条：「必须建立统一的
 * SettingsRepository（或 ViewModel）通过 Flow 流向 Service 和 Activity，
 * 保证两边的开关状态实时同步」）。
 *
 * 在这之前 Activity 和 Service 各自 `new PetPreferences(...)` 读盘，靠
 * `SharedPreferences.OnSharedPreferenceChangeListener` 去追对方的写入——两边各持一份
 * `PetOptions` 快照，谁的 key 写漏了就永久不一致。Bug-07（悬浮菜单只能生一只小鲸鱼）
 * 虽然不是这条造成的，但正是同一个病根：两个入口对同一件事各自解释。
 *
 * 现在只有这里持有那份快照：
 * - **读**：订阅 [options]（Activity 用 `collectAsState()`，Service 用 `collect`）；
 * - **写**：[save] 是唯一写入口，先更新内存（订阅者立刻看到）再落盘；
 * - **初始化**：[install] 幂等，Activity 与 Service 谁先起来谁装。
 *
 * 磁盘仍是 `PetPreferences`（`pet.xml`）——它只是持久层，不再是第二份事实来源。
 */
object SettingsRepository {

    private val _options = MutableStateFlow(PetOptions())

    /** 当前设置。所有消费者都订阅这一条流，不各读各的。 */
    val options: StateFlow<PetOptions> = _options.asStateFlow()

    @Volatile
    private var store: PetPreferences? = null

    /**
     * **最后一次真正落盘**的值（dsh250）。
     *
     * 为什么不能只拿 `_options.value` 判"要不要写盘"：[preview] 会把"还没确认的预览值"写进
     * `_options`，如果 [save] 仍用"和内存相等就早退"，松手时就会**直接 return、一个字节都不落盘**
     * —— 用户看到宠物变了、切页面再回来却回到旧值，是"看起来保存了"和"真的保存了"分家。
     *
     * 初值必须在 [install] 里取自 `prefs.options()`（磁盘真值），不能留空：
     * 留空的话第一次 [save] 会无条件写盘一次。
     */
    @Volatile
    private var persisted: PetOptions? = null

    /**
     * 装上持久层并读出初值。**幂等**：Activity 与 Service 都会调，只有第一次生效。
     *
     * 订阅磁盘变更不是为了「同步两端」（内存已经是唯一来源），而是为了接住
     * **绕过本仓库直接改盘**的情况（例如将来从外部导入配置包）——那时内存要跟上磁盘。
     */
    fun install(context: Context) {
        if (store != null) return
        synchronized(this) {
            if (store != null) return
            val app = context.applicationContext
            val prefs = PetPreferences(app)
            store = prefs
            val disk = prefs.options()
            _options.value = disk
            persisted = disk
            // 监听的是**持久层**而不是 SharedPreferences 类型：换成 DataStore 后这里不用改。
            prefs.watch { key ->
                if (key == null || key in PetPreferences.WATCHED_KEYS) {
                    val fresh = prefs.options()
                    // 只有磁盘真的和内存不一样才覆盖内存，避免自己 save() 引发的回环。
                    if (fresh != _options.value) {
                        _options.value = fresh
                        persisted = fresh
                    }
                }
            }
        }
    }

    /** 同步读当前值（给非协程上下文用，比如一次性的名字解析）。 */
    fun current(): PetOptions = _options.value

    /**
     * 唯一写入口：规范化 → 更新内存（订阅者立刻收到）→ 落盘。
     *
     * 顺序是刻意的：先内存后磁盘，Service 才能同一帧就吃到新值，
     * 不必等 `SharedPreferences.apply()` 的回调。
     *
     * dsh250：**判"要不要写盘"用的是 [persisted]（磁盘真值），不是内存值**。
     * 因为 [preview] 会把预览值写进内存；若还拿内存判等，松手那次 `save` 会早退，
     * 结果是"宠物变了、磁盘没变"——切页面/重启就回退（静默数据丢失）。
     */
    fun save(next: PetOptions) {
        val normalized = next.normalized()
        if (normalized != _options.value) _options.value = normalized
        if (store == null) return
        if (normalized == persisted) return
        store?.save(normalized)
        persisted = normalized
    }

    /**
     * dsh250：**只更新内存的预览值**，绝不落盘（滑块拖动中每 33ms 一次）。
     *
     * 为什么需要它：服务侧订阅的就是这条 `StateFlow`，所以"预览"与"保存"对它是同一件事
     * （`options.drop(1).collect { reloadOptions() }`），一行不用改。
     * 为什么不能直接 `save`：`save` 是原子 JSON（序列化 + fsync + rename），
     * 每帧写一次会卡顿（dsh112 就是为此把滑块改成松手才写）。
     *
     * **契约**：调用方负责在离开页面时 [save] 掉当前值（见 `ui/SliderPreview.kt`
     * 的 `SliderCommitOnDispose`），否则会出现"看到的是新的、磁盘是旧的"。
     */
    fun preview(next: PetOptions) {
        val normalized = next.normalized()
        if (normalized != _options.value) _options.value = normalized
    }

    /** 恢复默认：清盘 + 让内存回到默认值。 */
    fun reset() {
        val prefs = store ?: return
        prefs.reset()
        val fresh = prefs.options()
        _options.value = fresh
        // dsh250：`persisted` 必须跟着重置，否则"重置后的第一次 save"可能因为
        // `normalized == persisted` 早退，重置就白做了。
        persisted = fresh
    }

    /** 测试缝：本仓库是进程级单例，单测之间必须能重置。 */
    internal fun replaceForTest(next: PetOptions) {
        _options.value = next
    }
}