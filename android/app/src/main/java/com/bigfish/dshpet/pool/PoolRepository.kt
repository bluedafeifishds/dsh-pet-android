package com.bigfish.dshpet.pool

import android.content.Context
import android.util.Log
import com.bigfish.dshpet.PetPreferences
import com.bigfish.dshpet.config.ConfigMigrator
import com.bigfish.dshpet.config.ConfigPaths
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * 互动池的**单一数据源**（与 `SettingsRepository` 同一套语义，各自管一摊）：
 * 全进程只有一个 `StateFlow<InteractionPool>`，Activity 与 Service 都从 [pool] 订阅。
 *
 * [save] 是唯一写入口，**先更新内存再落盘**——Service 在同一帧就能读到新配置，
 * 不必等文件 IO 回来。
 *
 * ## dsh253：配置跟着形象走
 *
 * 池子现在按**当前激活的形象**存放（[ConfigPaths]）：内置 = `files/config/__builtin__/`，
 * 第三方 = `files/config/<skinId>/`。切形象由 Service 的 `onSkinSelection` 调 [switchTo]。
 *
 * ⚠️ **[current] 是"单宠物"语义**：它返回"当前激活形象"的池。多只不同形象同屏时，
 * 每只的台词/图片不一样，这个接口就不够用了 —— 届时必须改成 `forSkin(skinId)`。
 * **本批有意不实现多只同屏**，但语义先写明白，避免下一任以为它天然支持多只。
 *
 * ⚠️ **任何读取方都不许把池子缓存进自己的字段**：切形象后旧对象就是脏数据。
 * 一律每次调用 [current]（或订阅 [pool]）。
 */
object PoolRepository {

    private const val TAG = "PoolRepo"

    private val _pool = MutableStateFlow(InteractionPool.defaults())

    /** 只读视图。订阅方拿到的永远是当前生效值。 */
    val pool: StateFlow<InteractionPool> = _pool.asStateFlow()

    private var store: InteractionPoolStore? = null

    /** 当前生效配置所属的形象（`null` = 内置）。 */
    private var activeSkinId: String? = null

    /** 当前生效配置的根目录；[install]/[bootstrap] 之后才有值。 */
    private var filesDir: File? = null

    /**
     * 幂等安装。Activity / Service 谁先起谁装，同一进程共享。
     *
     * **顺序是刻意的（dsh253）：先迁移 → 再加载**。反过来的话，从 `install()` 返回到迁移完成
     * 之间有一段窗口，UI/Service 可能读到空池（"打开就是默认台词"）。
     *
     * 首次启动仍保留老迁移：`pet.xml` 里那一池台词（`PetOptions.phrases`）复制到
     * `click` / `idle` / `ramble` 三个池。**只在"内置配置目录里还没有文件"时做**——
     * 若已经从 `files/interaction/` 迁过一份，就以文件为准，不再叠加 pet.xml。
     */
    fun install(context: Context) {
        if (store != null) return
        val legacy = runCatching { PetPreferences(context).options().phrases }
            .getOrDefault(emptyList())
        bootstrap(context.filesDir, legacy)
    }

    /**
     * 安装的实际实现（纯 [File]，可在 JVM 单测里跑）。
     *
     * @param legacyPhrases 老 `pet.xml` 里那一池台词，仅在"没有任何文件配置"时使用。
     */
    internal fun bootstrap(dir: File, legacyPhrases: List<String>) {
        // ① 先迁移（copy 不 move；目标存在就跳过）——必须早于任何读取。
        ConfigMigrator.migrate(dir)
        filesDir = dir
        activeSkinId = null
        // 迁移失败时退回老路径继续能读（宁可读老文件，也不许静默给空池）。
        val store = InteractionPoolStore(ConfigMigrator.builtinPoolDir(dir))
        this.store = store
        val firstRun = !store.exists()
        var loaded = store.read()
        if (firstRun) {
            if (legacyPhrases.isNotEmpty()) loaded = migrateLegacy(loaded, legacyPhrases)
            // 落盘失败（磁盘满/权限）不许把启动路径带崩：内存里继续用这份配置。
            runCatching { store.write(loaded) }
        } else if (store.needsUpgrade()) {
            // 旧版本文件：read 已在内存里迁成 items，这里**写回落盘**（write 内部会先留 .bak）。
            runCatching { store.write(loaded) }
        }
        _pool.value = loaded
    }

    /**
     * 切到某个形象的配置（dsh253）。`null` = 内置。
     *
     * 不写文件：没配置过的形象先给默认值，用户第一次保存时才落盘（避免给每个装过的形象
     * 都造一份空配置）。调用方（Service）必须在同一个动作里接着重读动作配置并
     * `publishActionClips()`，见 `PetOverlayService.switchConfigTo`。
     */
    // 缓存失效点①（见 [forSkin]）
    fun switchTo(skinId: String?) {
        val dir = filesDir ?: return
        if (store != null && skinId == activeSkinId) return
        val next = InteractionPoolStore(ConfigPaths.dirFor(dir, skinId))
        activeSkinId = skinId
        store = next
        bySkin.clear()
        // dsh243：**切到第三方形象时，`_pool` 必须带上内置那份的全局库**（与 imagesForSkin 同一口径）。
        //
        // 为什么要在这里合并：UI 读的是 `PoolRepository.pool`（= `_pool`），不是 `imagesForSkin`。
        // 第三方形象的配置文件里通常没有全局库字段（默认空）；若 `_pool` 直接用它，
        // 用户在第三方形象下随手改个图片开关 → `save()` 会把"空全局库"镜像回内置 ⇒
        // **把用户的内置全局图库清空**（2026-12-06 写测试时发现的数据丢失级问题）。
        val own = next.read()
        _pool.value = if (skinId == null) {
            own
        } else {
            val globals = InteractionPoolStore(ConfigPaths.dirFor(dir, null)).read()
            own.copy(
                globalFolderUri = globals.globalFolderUri,
                globalFiles = globals.globalFiles,
                globalLocal = globals.globalLocal,
                globalIndex = globals.globalIndex,
            )
        }
    }

    /** 当前生效配置所属形象（`null` = 内置）。供 dump/测试观察。 */
    fun activeSkinId(): String? = activeSkinId

    /**
     * 某个形象对应的配置（**不改变** [current]，`dsh276` 3-2A）。
     *
     * ## 配置的单位是**形象**，不是宠物
     *
     * 用户 2026-11-28 拍的是「**每形象配置**」：同一形象的所有宠物（母宠 + 分身）共用一份。
     * 要改某个形象的台词/图片，**先切到那个形象、再编辑、再切回来**。
     * ⚠️ 别做"按只编辑"：那样会出现"同一形象的两只说法不一样"，比现在难解释得多。
     *
     * ## 多形象同屏怎么读
     *
     * - `skinId == activeSkinId`（最常见：内置 + 全部同形象）⇒ 直接给 [current]，零 IO、零新对象；
     * - 其它形象 ⇒ 读它自己的目录（[ConfigPaths]，与 [switchTo] 同一套路径规则）。
     *
     * ## 缓存失效点只有三处
     *
     * [save] / [reset] / [switchTo] 会 `bySkin.clear()`。
     * **外部直接手改配置文件不会重读**（没有 FileObserver）——验收/调试时改了文件要杀进程。
     * 正常用户路径都走 [save]，所以这不是 bug，是"只有这三条写入口"的必然结果。
     */
    fun forSkin(skinId: String?): InteractionPool {
        if (skinId == activeSkinId) return _pool.value
        bySkin[skinId]?.let { return it }
        val dir = filesDir ?: return _pool.value
        val loaded = InteractionPoolStore(ConfigPaths.dirFor(dir, skinId)).read()
        bySkin[skinId] = loaded
        return loaded
    }

    /**
     * 某只宠物形象**实际要读的图片池**（`dsh277` 3-2B）。
     *
     * ## 只有 `local` 按形象分
     *
     * - `images.<事件>.local`（私有副本）属于**这个形象** ⇒ 从 [forSkin] 读；
     * - `globalFolderUri` / `globalFiles` / `globalLocal` / `globalIndex` 是**全局图片库**，
     *   **固定读内置目录那一份**（`forSkin(null)`），不按形象分。
     *
     * 为什么全局库不许按形象分：它是用户从外部目录挑的**共享图库**，按形象分会让用户
     * "明明加过却没了"（换了形象就换了一套全局库）。所以这里把全局字段统一覆盖成内置那份。
     * 写入侧的对称处理见 [save]（在第三方形象下改全局库，会同步写回内置那份）。
     */
    fun imagesForSkin(skinId: String?): InteractionPool {
        val own = forSkin(skinId)
        if (skinId == null) return own
        val globals = forSkin(null)
        return own.copy(
            globalFolderUri = globals.globalFolderUri,
            globalFiles = globals.globalFiles,
            globalLocal = globals.globalLocal,
            globalIndex = globals.globalIndex,
        )
    }

    /**
     * 把某形象的池写回**它自己的文件**（不改 [current]）。
     *
     * 图片游标是低频写（一次点击/一次松手），且**必须写回图片实际所属的那一份**：
     * `local` 的游标属于该形象，全局库的游标属于内置那份，混写会让下次播放从头开始。
     */
    fun saveForSkin(skinId: String?, next: InteractionPool) {
        if (skinId == activeSkinId) {
            save(next)
            return
        }
        val dir = filesDir ?: return
        runCatching { InteractionPoolStore(ConfigPaths.dirFor(dir, skinId)).write(next) }
        bySkin.clear()
    }

    /** [forSkin] 的缓存；只有"非当前形象"才会进这里。 */
    private val bySkin = HashMap<String?, InteractionPool>()

    fun current(): InteractionPool = _pool.value

    /**
     * 唯一写入口：先内存（同帧可见），后磁盘。
     *
     * **缓存失效点②（见 [forSkin]）**：save / reset / switchTo 三处。
     *
     * 在第三方形象下保存时，**全局图片库同步写回内置那份**：全局库只有一份真相，
     * 否则用户在当前形象加完全局图、切回内置就"明明加过却没了"（`dsh277`）。
     */
    fun save(next: InteractionPool) {
        _pool.value = next
        store?.write(next)
        bySkin.clear()
        val dir = filesDir
        if (activeSkinId != null && dir != null) {
            runCatching {
                val builtin = InteractionPoolStore(ConfigPaths.dirFor(dir, null))
                val base = builtin.read()
                if (base.globalFolderUri != next.globalFolderUri ||
                    base.globalFiles != next.globalFiles ||
                    base.globalLocal != next.globalLocal ||
                    base.globalIndex != next.globalIndex
                ) {
                    builtin.write(
                        base.copy(
                            globalFolderUri = next.globalFolderUri,
                            globalFiles = next.globalFiles,
                            globalLocal = next.globalLocal,
                            globalIndex = next.globalIndex,
                        ),
                    )
                }
            }.onFailure { Log.w(TAG, "global image library mirror failed", it) }
        }
    }

    /** 恢复默认（互动池页的「恢复默认」用它，不影响其他设置项）。 */
    // 缓存失效点③（见 [forSkin]）
    fun reset() {
        val fresh = InteractionPool.defaults()
        _pool.value = fresh
        store?.also { it.clear(); it.write(fresh) }
        bySkin.clear()
    }

    /**
     * 旧台词池 → 三个最常用的池。
     *
     * 迁移完**不删** `pet.xml` 的原键：留一个版本的后悔药，且保证幂等
     * （再跑一次得到同样的结果，不会叠加也不会清空）。
     */
    internal fun migrateLegacy(pool: InteractionPool, legacy: List<String>): InteractionPool {
        val targets = listOf(PhraseState.CLICK, PhraseState.IDLE, PhraseState.RAMBLE)
        return pool.copy(
            phrases = pool.phrases + targets.associateWith { state ->
                pool.phrasesOf(state).copy(
                        items = legacy.mapIndexed { index, text ->
                            PhraseItem(PoolMigration.deterministicId(text, index), text)
                        },
                    )
            },
        )
    }

    // ── 测试缝（生产路径只用 install/switchTo/current/save/reset）─────────────

    internal fun installForTest(dir: File): InteractionPoolStore {
        val store = InteractionPoolStore(dir)
        this.store = store
        _pool.value = store.read()
        return store
    }

    internal fun replaceForTest(next: InteractionPool) {
        _pool.value = next
    }

    internal fun detachForTest() {
        store = null
        filesDir = null
        activeSkinId = null
        _pool.value = InteractionPool.defaults()
    }
}
