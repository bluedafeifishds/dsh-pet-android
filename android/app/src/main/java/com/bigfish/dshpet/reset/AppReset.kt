package com.bigfish.dshpet.reset

import androidx.annotation.StringRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 删不掉的原因（界面只显示归类后的一句话，原始异常只进 log）。 */
enum class ResetFailure {
    PERMISSION,
    UNKNOWN,
}

enum class ResetStatus { OK, FAILED, SKIPPED }

/**
 * 唯一会走到 `aborted` 的三种原因（239/F5）。
 *
 * 之前三者共用一句「没能停下正在运行的桌宠」，可"勾选集不合法被拒"根本没跑拆除 ——
 * 那是把两件事实说成一件。UI 必须按 [ResetOutcome.abortReason] 分别显示。
 */
enum class ResetAbort {
    /** 勾选集不合法（空、或 settings 被单独勾）。一个文件都没碰。 */
    REJECTED,

    /** 拆除运行中的桌宠失败 ⇒ 按红线一个文件都不删。 */
    TEARDOWN_FAILED,

    /** 编排本身抛了（理论上不该发生）⇒ 已停下，结果以后端账本为准。 */
    CRASHED,
}

/** 一项的结局：删了什么、成功没有、为什么。 */
data class ResetItemResult(
    val key: String,
    @StringRes val label: Int,
    val bytes: Long,
    val status: ResetStatus,
    val failure: ResetFailure? = null,
)

data class ResetOutcome(
    val items: List<ResetItemResult>,
    val releasedBytes: Long,
    val wasRunning: Boolean,
    /** 拆除没成功 ⇒ 一个文件都没删。 */
    val aborted: Boolean,
    /** 234：删除后的引用审计；空 = 没发现悬空。 */
    val auditFindings: List<String> = emptyList(),
    /** 235：用户勾选的类目数（与真实 target 数可能不同，差额是连带项）。 */
    val selectedCount: Int = 0,
    /** 239：为什么中止；`aborted == false` 时为 null。UI 按它分文案，不许共用一句。 */
    val abortReason: ResetAbort? = null,
) {
    val failed: List<ResetItemResult> get() = items.filter { it.status == ResetStatus.FAILED }
    val removedCount: Int get() = items.count { it.status == ResetStatus.OK }
}

/**
 * 重置的编排：**拆除 → 删 → 重建 → 重启**，顺序就是安全边界本身。
 *
 * ## 为什么顺序不能换
 * - 拆除必须在删除之前：`PetOverlayService.onDestroy` 的 `rememberPositions()` 会把旧位置写回
 *   `settings/pet.json`（`PetOverlayService.kt:2558`）；`stopSelf()` 的销毁是异步投递的，
 *   与删除没有先后保证。所以走"拆除但不销毁"，见 `PetOverlayService.teardownForReset`。
 * - `SettingsRepository.reset()` 必须在删除**之后**：`settings/pet.json` 不存在时，
 *   下次启动 `SettingsBackendFactory` 会从 `dataDir/shared_prefs/pet.xml` 迁回旧设置
 *   （`AtomicJsonBackend.kt:68-75`）。删完立刻重建空对象把这条路堵死。
 * - 重启在最后：它要让服务按新数据（空形象 = 内置）重新建窗口，早一步就会读到旧缓存。
 *
 * ## 线程
 * 协程在**主线程**启动（`Hooks.teardown/resetSettings/reloadStores/restart` 都要在主线程碰单例）；
 * 只有删除走 `Dispatchers.IO`。删除期间主线程只挂着协程，不阻塞。
 *
 * ## 失败可见
 * 每项单独 `runCatching`，一项失败不影响其它项；结果逐项带回 [ResetItemResult]，
 * 同时写进 `AppResetJournal`（进程被杀后下次启动还能说出来）。
 */
object AppReset {

    /**
     * 外部动作。做成接口而不是直接调用 Android API，是为了单测能注入假实现钉住**顺序**。
     */
    interface Hooks {
        /** 拆除运行中的宠物（不销毁服务）。返回 false = 拆除失败，**一个文件都不许删**。 */
        suspend fun teardown(): Boolean

        /** 删除之后的设置重建（必须调 `SettingsRepository.reset()`）。 */
        suspend fun resetSettings()

        /** 其余进程内单例重建。 */
        suspend fun reloadStores()

        /** 按新数据重新启动桌宠（只有重置前在跑才调）。 */
        suspend fun restart()

        /** 234：部分删除后的引用清理；selectedKeys 决定哪些 store 需要收尾。 */
        suspend fun cleanup(selectedKeys: Set<String>) {}

        /** 234：删除 + cleanup 后的一致性审计；返回人话违规项，空 = 无悬空。 */
        suspend fun audit(selectedKeys: Set<String>): List<String> = emptyList()
    }

    suspend fun execute(
        filesDir: File,
        wasRunning: Boolean,
        hooks: Hooks,
        journal: AppResetJournal,
        deleter: (File) -> Boolean = { it.deleteRecursively() },
        now: () -> Long = { System.currentTimeMillis() },
        selectedKeys: Set<String>? = null,
    ): ResetOutcome {
        val selection = ResetPlan.selection(
            filesDir,
            selectedKeys ?: ResetPlan.selectableKeys(filesDir),
        ) ?: return ResetOutcome(
            items = emptyList(), releasedBytes = 0L,
            wasRunning = wasRunning, aborted = true,
            // 239/F5：别再把"拒绝执行"塞进 auditFindings 冒充引用审计。
            selectedCount = selectedKeys?.size ?: 0,
            abortReason = ResetAbort.REJECTED,
        )
        val targets = selection.targets
        val startedAt = now()
        val planned = targets.map { AppResetJournal.Entry(it.key, AppResetJournal.SKIPPED) }
        journal.write(AppResetJournal.State.PLANNED, wasRunning, planned, startedAt)

        // ① 拆除：失败就中止，绝不半删。
        if (!runCatching { hooks.teardown() }.getOrDefault(false)) {
            journal.write(AppResetJournal.State.ABORTED, wasRunning, planned, startedAt)
            return ResetOutcome(
                items = emptyList(), releasedBytes = 0L, wasRunning = wasRunning, aborted = true,
                selectedCount = selection.keys.size,
                abortReason = ResetAbort.TEARDOWN_FAILED,
            )
        }

        journal.write(AppResetJournal.State.WIPING, wasRunning, planned, startedAt)

        // ② 删除（IO）。逐项记账，单项失败不影响其它项。
        val items = withContext(Dispatchers.IO) {
            targets.map { target ->
                // 体积**按 target 现算**，不能按 key 聚合：同一个 key 可能对应多个 target
                // （characters 的每个皮肤、legacy 的两个路径），聚合后所有同 key 项都会
                // 借用最后一个的体积 ⇒ 界面上的"释放 X"是假的（dsh338 review 抓到的真缺陷）。
                val bytes = ResetPlan.bytesOf(target.file)
                val ok = runCatching { deleter(target.file) }.getOrDefault(false)
                if (ok && !target.file.exists()) {
                    ResetItemResult(target.key, target.label, bytes, ResetStatus.OK)
                } else {
                    ResetItemResult(
                        target.key,
                        target.label,
                        bytes,
                        ResetStatus.FAILED,
                        failureOf(target.file),
                    )
                }
            }
        }

        val state = if (items.any { it.status == ResetStatus.FAILED }) {
            AppResetJournal.State.FAILED
        } else {
            AppResetJournal.State.DONE
        }
        journal.write(
            state,
            wasRunning,
            items.map { item ->
                AppResetJournal.Entry(
                    item.key,
                    if (item.status == ResetStatus.OK) AppResetJournal.OK else AppResetJournal.FAILED,
                    item.failure?.name?.lowercase(),
                )
            },
            startedAt,
        )

        // ③ 重建（主线程）：settings 只有全选才 reset；部分删只做受影响 store 的清理。
        if (selection.full) runCatching { hooks.resetSettings() }
        runCatching { hooks.cleanup(selection.keys) }
        if (selection.full) runCatching { hooks.reloadStores() }
        val auditFindings = runCatching { hooks.audit(selection.keys) }.getOrDefault(
            listOf("审计本身失败（保留为可见失败，不假装通过）"),
        )

        // ④ 重启：只有重置前在跑才拉起来，绝不顺手替用户启动。
        if (wasRunning) runCatching { hooks.restart() }

        if (items.none { it.status == ResetStatus.FAILED }) journal.clear()

        return ResetOutcome(
            items = items,
            releasedBytes = items.filter { it.status == ResetStatus.OK }.sumOf { it.bytes },
            wasRunning = wasRunning,
            aborted = false,
            auditFindings = auditFindings,
            selectedCount = selection.keys.size,
        )
    }

    private fun failureOf(file: File): ResetFailure {
        val parent = file.parentFile
        return if (parent != null && !parent.canWrite()) ResetFailure.PERMISSION else ResetFailure.UNKNOWN
    }

    /**
     * 重置时的互动池恢复：**先切回内置，再 reset**。
     *
     * `PoolRepository.reset()` 写的是"当前形象"那份配置（`PoolRepository.kt:225`）。
     * 重置前若在用第三方形象，那份 `config/<skinId>/` 目录刚被删：
     * - **不切回** ⇒ reset 把它**重建**出来（留下指向已消失形象的 config 残留），
     *   而真正的内置默认池（`config/__builtin__/`）反而没被重建；
     * - `switchTo(null)`（`PoolRepository.kt:100`）只改内存指针
     *   （`activeSkinId`/`store`/`bySkin`/`_pool`），**不写盘** ⇒ 放在 reset 之前是安全的。
     *
     * 用注入的两个 lambda 而不是直接调 `PoolRepository`：这段顺序因此能在 JVM 单测里断言
     * （`AppResetOrderTest.restoreBuiltinPoolSwitchesBeforeReset`），
     * 下一任就不会把 `switchTo` 当"冗余调用"删掉。
     */
    internal fun restoreBuiltinPool(switchTo: (String?) -> Unit, reset: () -> Unit) {
        switchTo(null)
        reset()
    }
}
