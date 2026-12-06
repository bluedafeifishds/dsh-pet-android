package com.bigfish.dshpet.reset

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 235：`AppReset.execute` 写进 [ResetOutcome] 的 `selectedCount` / `removedCount`
 * 在四条路径下都必须可解释（真文件、真删除、假 Hooks；JVM 单测）。
 *
 * 用户真机抓到的是「勾 2 项 → 已清除 3 项」：不是删除错，是**两个计数的口径不同**
 * （勾选行数 vs 真实 target 数，`characters` 会连带 `config/<皮肤>`）。这里把口径钉死：
 *
 * 1. 部分选（含 characters 连带）：`selectedCount == 勾选数`，`removedCount > selectedCount`；
 * 2. 全选：`selectedCount == 清单行数`，`removedCount == target 数`（两者**不保证相等**：
 *    `characters` 在清单里两行、删除时只有一个 target）；
 * 3. 拒绝执行（settings 不是全选）：`selectedCount == 传来的 key 数`，`removedCount == 0`，
 *    且在拆除之前就返回（一个 hook 都不跑）；
 * 4. 拆除失败中止：`removedCount == 0`、一个文件都不删（`selectedCount` 现状为 0：中止分支
 *    `AppReset.kt:112` 的 `ResetOutcome(...)` 没回填它，属于待修的一致性缺口）。
 *
 * ⚠️ 这些测试只覆盖数据层；结果卡文案由 `AppResetPage`/`DoneCard` 决定，JVM 里没有 Compose
 * 运行时，所以文案接线在 `AppResetDoneStateTest` 用源码扫描钉。
 */
class AppResetSelectionOutcomeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun file(path: String, bytes: Int = 8): File {
        val f = File(tmp.root, path)
        f.parentFile?.mkdirs()
        f.writeBytes(ByteArray(bytes))
        return f
    }

    private class FakeHooks(private val teardownOk: Boolean = true) : AppReset.Hooks {
        var teardownCalls = 0

        override suspend fun teardown(): Boolean {
            teardownCalls++
            return teardownOk
        }

        override suspend fun resetSettings() = Unit

        override suspend fun reloadStores() = Unit

        override suspend fun restart() = Unit
    }

    private fun journal() = AppResetJournal(File(tmp.root, ResetPlan.JOURNAL))

    /** 一个第三方形象 + 官方动作包 + 内置池 + 该形象的 config（连带目标）。 */
    private fun seedSkinsAndConfig() {
        file("settings/pet.json")
        file("characters/third_skin/frame.webp", 100)
        file("characters/shenshen/manifest.json", 200)
        file("config/__builtin__/PhrasePool.json", 10)
        file("config/third_skin/pool.json", 20)
    }

    /** 上面再加旧版残留与图库，让全选时 rows 与 targets 的条数不同。 */
    private fun seedFullWorkspace() {
        seedSkinsAndConfig()
        file("interaction/old.json", 10)
        file("images/a.webp", 30)
    }

    /**
     * 路径 1：部分选「已导入的形象」。
     *
     * 用户勾 1 行，真实 target 是 2 个（形象目录 + 连带删除的 `config/<皮肤>`），
     * 所以结果会显示「已清除 2 项（含连带 1 项）」，绝不会把 2 说成 1。
     */
    @Test
    fun partialCharactersCountsCheckedRowsAndRemovesLinkedConfig() = runBlocking {
        seedSkinsAndConfig()

        val outcome = AppReset.execute(
            filesDir = tmp.root,
            wasRunning = false,
            hooks = FakeHooks(),
            journal = journal(),
            selectedKeys = setOf("characters"),
        )

        assertEquals("用户只勾了 1 行（已导入的形象）", 1, outcome.selectedCount)
        assertEquals("characters 连带 config/<皮肤> ⇒ 真实 target 2 个", 2, outcome.removedCount)
        assertEquals("界面文案要说的差额 = 1", 1, outcome.removedCount - outcome.selectedCount)
        assertTrue(outcome.failed.isEmpty())
        assertFalse("形象本身要删掉", File(tmp.root, "characters/third_skin").exists())
        assertFalse("形象配置必须跟着形象走（否则悬空）", File(tmp.root, "config/third_skin").exists())
        assertTrue("shenshen 归 action_pack，没勾就不许被 characters 带走", File(tmp.root, "characters/shenshen/manifest.json").isFile)
        assertTrue("内置默认池不许被连带", File(tmp.root, "config/__builtin__/PhrasePool.json").isFile)
        assertTrue("没勾的 settings 不许删", File(tmp.root, "settings/pet.json").isFile)
    }

    /**
     * 用户真机场景的精确复现：勾「已导入的形象」+「动作素材包」共 2 行，
     * 真实删除 3 个 target（皮肤、皮肤配置、动作包）⇒ 结果文案必须是 3 + 连带 1。
     */
    @Test
    fun twoCheckedRowsCanRemoveThreeTargetsExactlyLikeTheReportedBug() = runBlocking {
        seedSkinsAndConfig()

        val outcome = AppReset.execute(
            filesDir = tmp.root,
            wasRunning = false,
            hooks = FakeHooks(),
            journal = journal(),
            selectedKeys = setOf("characters", "action_pack"),
        )

        assertEquals("用户勾的 2 行", 2, outcome.selectedCount)
        assertEquals("皮肤 + 皮肤配置 + 动作包 = 3 个真实 target", 3, outcome.removedCount)
        assertEquals("含连带 1 项", 1, outcome.removedCount - outcome.selectedCount)
        assertTrue(outcome.failed.isEmpty())
        assertFalse(File(tmp.root, "characters/third_skin").exists())
        assertFalse(File(tmp.root, "config/third_skin").exists())
        assertFalse(File(tmp.root, "characters/shenshen").exists())
        assertTrue("内置池仍不在本次勾选内", File(tmp.root, "config/__builtin__").isDirectory)
    }

    /**
     * 路径 2：全选（`selectedKeys = null` 等价于界面的「重置全部」，也是结果页 retry 按钮
     * 不传 selection 时走的路）。
     *
     * 现状：`selectedCount` = 清单行数，`removedCount` = 真实 target 数。`characters` 在清单里
     * 拆成两行（形象 / 动作素材包）却只对应 1 个 target ⇒ **全选也能出现 removed < selected**。
     * 这是已知缺陷（全选方向 6 行 → 5 个 target）；本测试钉住现状，修好全选口径后同步改断言。
     */
    @Test
    fun nullSelectionMeansEverythingAndRowCountCanExceedTargetCount() = runBlocking {
        seedFullWorkspace()
        val rows = ResetPlan.rows(tmp.root)
        val targets = ResetPlan.targets(tmp.root)
        assertEquals(
            "fixture 前提：characters 在清单里是两行",
            2,
            rows.count { it.key == "characters" || it.key == "action_pack" },
        )
        assertEquals("fixture 前提：这两行只映射成 1 个 target", 1, targets.count { it.key == "characters" })

        val outcome = AppReset.execute(
            filesDir = tmp.root,
            wasRunning = false,
            hooks = FakeHooks(),
            journal = journal(),
            selectedKeys = null,
        )

        assertEquals("全选：勾选数 = 清单行数", rows.size, outcome.selectedCount)
        assertEquals("全选：删除数 = 真实 target 数", targets.size, outcome.removedCount)
        assertEquals(
            "F1：全选时 selected 比 removed 多 1（两行 → 一个 target）；界面只处理相反方向",
            1,
            outcome.selectedCount - outcome.removedCount,
        )
        assertTrue(outcome.failed.isEmpty())
        assertFalse("全选确实把 settings 也删了", File(tmp.root, "settings").exists())
        assertFalse(File(tmp.root, "characters").exists())
    }

    /**
     * 路径 3：拒绝执行。`settings` 只能跟全选走；勾了 settings 但没全选时
     * `ResetPlan.selection` 返回 null，必须在拆除/写账本之前返回，并把用户勾选数带出来。
     */
    @Test
    fun refusedSettingsSelectionFillsSelectedCountAndTouchesNothing() = runBlocking {
        seedFullWorkspace()
        val hooks = FakeHooks()

        val outcome = AppReset.execute(
            filesDir = tmp.root,
            wasRunning = true,
            hooks = hooks,
            journal = journal(),
            selectedKeys = setOf("settings", "images"),
        )

        assertTrue("settings 被单独/部分勾选 ⇒ 拒绝执行", outcome.aborted)
        assertEquals("拒绝路径也要回填用户勾选数（235 的改动）", 2, outcome.selectedCount)
        assertEquals(0, outcome.removedCount)
        assertTrue("拒绝时也没有失败项", outcome.failed.isEmpty())
        assertEquals("拒绝发生在拆除之前：teardown 一次都不许跑", 0, hooks.teardownCalls)
        assertTrue("settings 必须原封不动", File(tmp.root, "settings/pet.json").isFile)
        assertTrue("images 必须原封不动", File(tmp.root, "images/a.webp").isFile)
        assertFalse("拒绝时不该留下账本", File(tmp.root, ResetPlan.JOURNAL).exists())
    }

    /**
     * 路径 4：拆除失败中止。一个文件都不许删，`removedCount` 必须是 0
     * （UI 的 `DoneCard` 先判 `aborted`，所以不会显示「已清除 N 项」这种谎话）。
     *
     * 现状补充：这条路径的 `ResetOutcome` 没有回填 `selectedCount`（`AppReset.kt:112`），
     * 所以实际值是默认 0；本测试不断言 0，免得回填之后要改测试。
     */
    @Test
    fun teardownAbortDeletesNothingAndReportsNoRemovedItems() = runBlocking {
        seedFullWorkspace()
        var deletes = 0

        val outcome = AppReset.execute(
            filesDir = tmp.root,
            wasRunning = true,
            hooks = FakeHooks(teardownOk = false),
            journal = journal(),
            deleter = { deletes++; it.deleteRecursively() },
            selectedKeys = setOf("characters"),
        )

        assertTrue(outcome.aborted)
        assertTrue("中止 ⇒ items 为空，removedCount 只能是 0", outcome.items.isEmpty())
        assertEquals(0, outcome.removedCount)
        assertEquals(0L, outcome.releasedBytes)
        assertEquals("拆除失败：一次删除都不许发生", 0, deletes)
        assertTrue(File(tmp.root, "characters/third_skin/frame.webp").isFile)
        assertTrue(File(tmp.root, "config/third_skin/pool.json").isFile)
        assertEquals(AppResetJournal.State.ABORTED, journal().read()?.state)
    }
}
