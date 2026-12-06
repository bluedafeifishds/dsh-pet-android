package com.bigfish.dshpet.reset

import android.content.Context
import com.bigfish.dshpet.PetOverlayService
import com.bigfish.dshpet.SettingsRepository
import com.bigfish.dshpet.pool.PoolRepository
import com.bigfish.dshpet.plugin.PluginStore
import com.bigfish.dshpet.skin.SkinStore
import com.bigfish.dshpet.tts.TtsClient
import com.bigfish.dshpet.tts.TtsModelStore
import com.bigfish.dshpet.tts.VoiceBindingStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 把 [AppReset] 接到真实 Android 世界的那一层（薄，故意不含任何业务判断）。
 *
 * 服务私有的那几项（`reloadActionSettings` / `syncWatchedApps` / `applyInAppHidden`）
 * **不在这里调**——它们是 `private`，而且 `startPet()` 本来就会重做
 * （`PetOverlayService.kt:1356,1358,1425-1426`）。这里只碰 Activity 能调的进程内单例。
 */
object AppResetRuntime {

    suspend fun reset(context: Context, wasRunning: Boolean,
                      selectedKeys: Set<String>? = null): ResetOutcome {
        val app = context.applicationContext
        val filesDir = app.filesDir
        val journal = AppResetJournal(File(filesDir, ResetPlan.JOURNAL))

        val hooks = object : AppReset.Hooks {

            override suspend fun teardown(): Boolean {
                // ① 插件宿主先松手：dex/数据马上要被删，会话还挂着只会读到空目录。
                runCatching { disableLoadedPlugins(app) }
                // ② 语音引擎：断开本进程的绑定；`:tts` 进程里的引擎句柄由它自己的 60s 空闲释放兜底
                //    （关掉文件句柄不是删除的前提：Linux 上 unlink 打开中的文件也能成功）。
                runCatching { TtsClient(app).release() }
                // ③ 宠物：拆除但保留服务，见 ServiceTeardown 的注释。
                return if (wasRunning) ServiceTeardown.begin(app) else true
            }

            override suspend fun resetSettings() {
                SettingsRepository.install(app)
                SettingsRepository.reset()
            }

            override suspend fun cleanup(selectedKeys: Set<String>) {
                withContext(Dispatchers.Main.immediate) {
                    if (selectedKeys.any { it in setOf("characters", "action_pack", "config",
                            "images", "audio", "background") }) {
                        runCatching { SkinStore.install(app) }
                        val state = runCatching { SkinStore.reload() }.getOrNull()
                        if (state?.activeId != null && state.find(state.activeId) == null) {
                            runCatching { SkinStore.activate(null) }
                        }
                        runCatching {
                            AppReset.restoreBuiltinPool(
                                switchTo = { PoolRepository.switchTo(it) },
                                reset = { PoolRepository.reset() },
                            )
                        }
                    }
                    if ("custom_voices" in selectedKeys) {
                        // 已删除的录音 id 不许继续被绑定表引用。
                        runCatching {
                            val models = TtsModelStore.list(app).filter { it.complete }
                                .map { it.id }.toSet()
                            val current = VoiceBindingStore.load(app)
                            fun valid(v: String?): Boolean =
                                v == null || v == VoiceBindingStore.BUILTIN || v in models
                            VoiceBindingStore.save(app, current.copy(
                                global = current.global.takeIf { valid(it) },
                                skins = current.skins.filterValues { valid(it) },
                            ))
                        }
                    }
                    if ("tts_models" in selectedKeys) {
                        // 删模型必须释放 :tts 引擎；下次合成按剩余模型重建。
                        runCatching { TtsClient(app).release() }
                        runCatching { TtsClient(app).reload() }
                    }
                    if ("plugins" in selectedKeys || "dress" in selectedKeys) {
                        runCatching { PluginStore.install(app).reload() }
                    }
                }
            }

            override suspend fun audit(selectedKeys: Set<String>): List<String> =
                withContext(Dispatchers.Main.immediate) {
                    val out = ArrayList<String>()
                    val skins = runCatching { SkinStore.reload() }.getOrNull()
                    skins?.entries?.forEach { entry ->
                        if (!File(filesDir, "characters/${entry.id}").exists()) {
                            out += "悬空形象：${entry.id} 已不在 characters/"
                        }
                    }
                    skins?.activeId?.let { active ->
                        if (skins.find(active) == null) out += "活动形象仍指向已删的 $active"
                    }
                    val models = runCatching { TtsModelStore.list(app) }.getOrDefault(emptyList())
                        .filter { it.complete }.map { it.id }.toSet()
                    runCatching {
                        val b = VoiceBindingStore.load(app)
                        fun bad(id: String?) = id != null &&
                            id != VoiceBindingStore.BUILTIN && id !in models
                        if (bad(b.global)) out += "音色绑定悬空：global=${b.global}"
                        b.skins.forEach { (skin, id) -> if (bad(id)) out += "音色绑定悬空：$skin=$id" }
                    }
                    runCatching {
                        PluginStore.install(app).registry.load().entries.forEach { record ->
                            if (record.enabled && !File(filesDir, "plugins/libs/${record.id}").exists()) {
                                out += "插件悬空：${record.id}"
                            }
                        }
                    }
                    out
                }

            override suspend fun reloadStores() {
                withContext(Dispatchers.Main.immediate) {
                    // 登记簿必须"装过"才能 reload；install 是幂等的。
                    runCatching { SkinStore.install(app) }
                    runCatching { SkinStore.reload() }
                    // ⚠️ 池子**必须先切回内置**再 reset（顺序与理由见 `AppReset.restoreBuiltinPool`）：
                    // reset 写的是"当前形象"那份配置，重置前若用第三方形象，那份目录刚被删，
                    // 直接 reset 会把它重建出来，而内置默认池反而没被重建。
                    runCatching {
                        AppReset.restoreBuiltinPool(
                            switchTo = { PoolRepository.switchTo(it) },
                            reset = { PoolRepository.reset() },
                        )
                    }
                    runCatching { PluginStore.install(app).reload() }
                }
            }

            override suspend fun restart() {
                withContext(Dispatchers.Main.immediate) {
                    PetOverlayService.command(app, PetOverlayService.START)
                }
            }
        }

        return AppReset.execute(filesDir, wasRunning, hooks, journal, selectedKeys = selectedKeys)
    }

    /** 已加载的插件先卸载掉（文件马上要被删；不卸载会留下指向空目录的会话）。 */
    private fun disableLoadedPlugins(context: Context) {
        val store = PluginStore.install(context)
        store.host.loadedIds().forEach { id -> runCatching { store.host.disable(id) } }
    }
}
