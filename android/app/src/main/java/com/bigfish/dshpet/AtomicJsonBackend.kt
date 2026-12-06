package com.bigfish.dshpet

import android.content.Context
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * [SettingsBackend] 的**方案 B 实现**：`files/settings/pet.json` + [AtomicJsonStore]。
 *
 * 用户 2026-11-07 裁决：`androidx.datastore` 在本机拉不下来，先用「自研原子 JSON 存储」
 * 顶上，但**必须保留 [SettingsBackend] 接口隔离**——业务层完全不知道底下是 JSON，
 * 将来网络好了加一个 `DataStoreBackend` 就能无缝切回。
 *
 * ## watch 的实现口径
 * 本工程只有这一个进程会写设置（Service / Activity / BootReceiver 同进程），
 * 所以变更通知由 `write()/clear()` 写成功后直接回调，不依赖 `FileObserver`：
 * 少一个系统监听器、少一条"外部改了文件但我不知道"的模糊路径。
 * 若将来真有"外部导入配置"直接改盘，需要在这里补 `FileObserver`（注释留在此处）。
 */
class AtomicJsonBackend(private val store: AtomicJsonStore) : SettingsBackend {

    private val listeners = CopyOnWriteArrayList<(String?) -> Unit>()

    override fun read(): Map<String, Any?> = store.read()

    override fun write(values: Map<String, Any?>) {
        // 契约（dsh108 修正，真机血案）：`write` 是**部分更新**，不是整份替换。
        //
        // 起因：`PetPreferences.saveCompanionLayout()` 只写 `KEY_COMPANION_LAYOUT` 一个键
        // （这是 SharedPreferences `put` 的语义，完全合理），而 dsh107 的实现直接
        // `store.write(values)` 整份覆盖 —— 结果 644 B 的设置被写成 22 B
        // （`{"companionLayout":""}`），用户所有开关/重力/位置当场清零。
        //
        // 口径与 SharedPreferences 对齐：值 = null 表示删除该键，其余键原样保留。
        // 整份重置走 `clear()`，语义仍然明确。
        val merged = LinkedHashMap<String, Any?>(store.read())
        for ((key, value) in values) {
            if (value == null) merged.remove(key) else merged[key] = value
        }
        store.write(merged)
        notifyChanged(null)
    }

    override fun clear() {
        store.write(emptyMap())
        notifyChanged(null)
    }

    override fun watch(onChange: (String?) -> Unit): AutoCloseable {
        listeners += onChange
        return AutoCloseable { listeners -= onChange }
    }

    private fun notifyChanged(key: String?) {
        for (listener in listeners) {
            // 单个监听器炸掉不许影响其它监听器（与 SettingsRepository 的 runCatching 纪律一致）。
            runCatching { listener(key) }
        }
    }
}

/**
 * 默认持久层的选择与一次性迁移。
 *
 * 迁移只在 `pet.json` 不存在时做一次：读旧的 `shared_prefs/pet.xml`（[LegacyPetXml]），
 * 整份写进 JSON。**旧 XML 不删**——回滚到上一版 APK 时还能读到用户原来的设置。
 */
object SettingsBackendFactory {

    fun create(context: Context): SettingsBackend {
        val app = context.applicationContext
        val json = File(File(app.filesDir, DIR), FILE)
        if (!json.isFile) migrate(app, json)
        return AtomicJsonBackend(AtomicJsonStore(json))
    }

    /** 设置文件路径（测试与诊断用）。 */
    fun fileFor(context: Context): File = File(File(context.applicationContext.filesDir, DIR), FILE)

    /** 旧 XML 路径（Android 的 `shared_prefs` 在 dataDir 下，不在 filesDir 下）。 */
    fun legacyXmlFor(context: Context): File =
        File(File(context.applicationContext.dataDir, "shared_prefs"), "$LEGACY_XML.xml")

    private fun migrate(context: Context, json: File) {
        val xml = legacyXmlFor(context)
        if (!xml.isFile) return
        val text = runCatching { xml.readText(Charsets.UTF_8) }.getOrNull() ?: return
        val parsed = LegacyPetXml.parse(text)
        if (parsed.values.isEmpty()) return
        runCatching { AtomicJsonStore(json).write(parsed.values) }
    }

    private const val DIR = "settings"
    private const val FILE = "pet.json"
    private const val LEGACY_XML = "pet"
}