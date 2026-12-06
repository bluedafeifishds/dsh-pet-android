package com.bigfish.dshpet

import android.content.Context
import android.content.SharedPreferences

/**
 * 旧持久层：`SharedPreferences("pet")`，即 `shared_prefs/pet.xml`。
 *
 * **2026-11-07 起已不是默认实现**：默认换成 [AtomicJsonBackend]（`files/settings/pet.json`，
 * 用户裁决的方案 B）。本类保留有两个用途：
 * 1. `AtomicJsonBackend` 首次启动时靠 [LegacyPetXml] 从这份 XML 迁一次；
 * 2. 回滚验证（万一 JSON 路径有问题，改一行默认参数就能切回来）。
 *
 * 除本文件与迁移代码外，全工程不再出现 `SharedPreferences`（宪法「全面废弃」的判据）。
 */
class SharedPrefsBackend(context: Context) : SettingsBackend {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("pet", Context.MODE_PRIVATE)

    override fun read(): Map<String, Any?> = prefs.all

    override fun write(values: Map<String, Any?>) {
        val editor = prefs.edit()
        for ((key, value) in values) {
            when (value) {
                null -> editor.remove(key)
                is Boolean -> editor.putBoolean(key, value)
                is Float -> editor.putFloat(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                else -> Unit // 不认识的类型不落盘：宁可丢一次写入，也不要把脏数据写进配置
            }
        }
        editor.apply()
    }

    override fun clear() {
        prefs.edit().clear().apply()
    }

    override fun watch(onChange: (String?) -> Unit): AutoCloseable {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> onChange(key) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return AutoCloseable { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
}