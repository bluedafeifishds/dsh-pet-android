package com.bigfish.dshpet

/**
 * 设置持久层的抽象（宪法「持久化标准：全面废弃 SharedPreferences，统一使用 Preferences DataStore」）。
 *
 * ## 为什么先有这一层
 * 当前工程里 `SharedPreferences` 只被 [PetPreferences] 摸到，但它的 API（同步读、同步写、
 * 监听器）是**类型级**耦合的：一旦到处都是 `prefs.getFloat(...)`，将来换存储就得改几十处。
 * 这里把「读全量 / 写全量 / 清空 / 监听」四个动作抽象出来，`PetPreferences` 只依赖这个接口：
 *
 * - 今天：[SharedPrefsBackend]（`pet.xml`）—— 行为与迁移前**逐字节等价**；
 * - 下一步：[SettingsBackend] 的 DataStore 实现（依赖 `androidx.datastore`）接上来即可，
 *   调用方一行都不用改。
 *
 * 写入语义刻意定成「写全量 map」而不是「写单个 key」：设置是一份快照（[PetOptions]），
 * 逐 key 写会让「删除某个 key」变得含糊，而 DataStore 的 `edit {}` 本来就是整块提交。
 */
interface SettingsBackend {

    /** 当前全部键值。类型只会有 Boolean / Float / Int / Long / String / Set<String>。 */
    fun read(): Map<String, Any?>

    /**
     * 用 [values] **替换**整份设置：值为 null 的键表示删除。
     *
     * 实现必须保证「一次调用 = 一次磁盘提交」，不允许逐 key 各写一遍。
     */
    fun write(values: Map<String, Any?>)

    /** 清空（恢复默认用）。 */
    fun clear()

    /**
     * 监听磁盘变更。[onChange] 的 key 为 `null` 表示「整份变了」。
     *
     * 返回句柄用于注销；不注销的话，服务重建会叠加监听器。
     */
    fun watch(onChange: (String?) -> Unit): AutoCloseable
}