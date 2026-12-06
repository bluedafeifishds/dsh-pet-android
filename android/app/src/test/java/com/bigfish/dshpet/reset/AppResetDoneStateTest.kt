package com.bigfish.dshpet.reset

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 235 后半段：结果卡不许再占死页面，`dismiss()` 必须真的回到「可重新选」。
 *
 * 两层钉法：
 * 1. **真状态机**：`AppResetController` 的状态挂在 object 单例的 `MutableStateFlow` 上，
 *    `dismiss()` 只把 Done 收回 Idle。JVM 里没有 Activity/Context，走不到 `start()`，
 *    所以用反射把 `_state` 直接放进 Done/Running 再调用真实 `dismiss()`。
 *    （`start()` 不能真调：签名要 `android.content.Context` 且会碰 `AppResetRuntime`。）
 * 2. **源码接线**：页面在 `onDispose` 收掉 Done、「返回清理清单」按钮、DoneCard 只在
 *    `removedCount > selectedCount` 时说「含连带」——Compose 运行时不在 JVM 单测里，
 *    只能按 `AppResetWiringTest` 的既有做法用源码扫描钉形状。
 */
class AppResetDoneStateTest {

    private val module = findModuleRoot()

    private fun findModuleRoot(): File {
        val candidates = listOf(File("src"), File("app/src"), File("android/app/src"))
        return candidates.map { it.absoluteFile }.firstOrNull { it.isDirectory }
            ?: error("找不到源码根目录，当前目录=${File(".").absolutePath}")
    }

    private fun source(relative: String): String {
        val file = File(module, relative)
        assertTrue("源文件不存在：${file.path}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    /** 去掉行注释/KDoc 行，避免注释里的词也被断言命中。 */
    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    private fun oneLine(text: String): String = text.replace(Regex("\\s+"), " ")

    /**
     * Controller 的状态是单例字段，JVM 里拿不到 Done（要 Context 才能 start），
     * 用反射把状态摆到目标相位，再调用**真实**的 `dismiss()`。Kotlin 私有属性
     * `_state` 的 JVM 字段名不变，这里是唯一入口。
     */
    @Suppress("UNCHECKED_CAST")
    private fun phaseFlow(): MutableStateFlow<AppResetController.Phase> {
        val field = AppResetController::class.java.getDeclaredField("_state")
        field.isAccessible = true
        return field.get(AppResetController) as MutableStateFlow<AppResetController.Phase>
    }

    private fun doneOutcome(): ResetOutcome = ResetOutcome(
        items = emptyList(),
        releasedBytes = 0L,
        wasRunning = false,
        aborted = false,
    )

    /**
     * 只在真碰过 controller 的用例里复位，避免纯源码扫描的用例也被迫初始化
     * `AppResetController` object（它在纯 JVM 里可以初始化：`Dispatchers.Main` 在无 Looper 时
     * 退化成 MissingMainCoroutineDispatcher，访问 `.immediate` 不抛；已用独立探针验证）。
     */
    private var touchedController = false

    @After
    fun restoreIdle() {
        if (touchedController) phaseFlow().value = AppResetController.Phase.Idle
    }

    /** `dismiss()`：Done → Idle；再 dismiss 一次也必须无害（按钮和 onDispose 都会调）。 */
    @Test
    fun dismissFromDoneReturnsToIdleAndIsIdempotent() {
        touchedController = true
        phaseFlow().value = AppResetController.Phase.Done(doneOutcome())

        AppResetController.dismiss()
        assertTrue("Done ⇒ Idle：页面重新渲染清单，而不是结果卡", AppResetController.state.value is AppResetController.Phase.Idle)

        AppResetController.dismiss()
        assertTrue("重复 dismiss 必须无害（返回清单按钮 + onDispose 各调一次也不会打架）", AppResetController.state.value is AppResetController.Phase.Idle)
    }

    /** `dismiss()` 只管 Done：删到一半（Running）时离开页面，不许把进行中的状态收掉。 */
    @Test
    fun dismissMustNotDropARunningReset() {
        touchedController = true
        phaseFlow().value = AppResetController.Phase.Running

        AppResetController.dismiss()
        assertTrue("Running 时 dismiss 无效：删到一半不能因为离开页面看不到", AppResetController.state.value is AppResetController.Phase.Running)
    }

    /**
     * 状态放在哪：controller 单例的 StateFlow（不是 Composable 的 `remember`），
     * 所以「退出重进」看到的是 controller 的当前相位；`onDispose` 负责把 Done 收掉。
     */
    @Test
    fun donePhaseLivesInTheControllerAndOnDisposeDismissesIt() {
        val controller = oneLine(code(source("main/java/com/bigfish/dshpet/reset/AppResetController.kt")))
        assertTrue(
            "状态机必须是 object 单例里的 MutableStateFlow（放在 remember 里会随页面销毁）",
            controller.contains("private val _state = MutableStateFlow<Phase>(Phase.Idle)"),
        )
        assertTrue(
            "dismiss 只收 Done",
            controller.contains("fun dismiss() { if (_state.value is Phase.Done) _state.value = Phase.Idle }"),
        )
        assertTrue(
            "start 只在 Running 时被挡 ⇒ dismiss 回 Idle 后可以再次 start（JVM 里无法真调 start）",
            controller.contains("if (_state.value is Phase.Running) return"),
        )

        val page = oneLine(code(source("main/java/com/bigfish/dshpet/ui/page/AppResetPage.kt")))
        assertTrue("phase 必须订阅 controller 的单例 StateFlow", page.contains("val phase by AppResetController.state.collectAsState()"))
        assertFalse("phase 不许存进 remember：退出重进才不会被 Done 占死", page.contains("mutableStateOf<AppResetController.Phase"))
        assertTrue(
            "离开页面时把 Done 收掉（只收 Done，Running 不碰）",
            page.contains(
                "DisposableEffect(Unit) { onDispose { if (AppResetController.state.value is " +
                    "AppResetController.Phase.Done) { AppResetController.dismiss() } } }",
            ),
        )

        val done = page.substringAfter("is AppResetController.Phase.Done ->")
            .substringBefore("AppResetController.Phase.Idle ->")
        assertTrue("Done 阶段必须有「返回清理清单」按钮（在 Done 分支里，不是 Idle）", done.contains("item(key = \"back_to_list\")"))
        assertTrue("按钮文案走 reset_back_to_list", done.contains("R.string.reset_back_to_list"))
        assertTrue(
            "按钮动作必须 dismiss，并且要清掉局部勾选集（否则返回清单后残留旧 key，" +
                "确认按钮会写成「重置选中的 0 项」，还可能带着 settings 触发拒绝路径）",
            done.contains("AppResetController.dismiss()") && done.contains("selected = emptySet()"),
        )
    }

    /** DoneCard：只有 removed > selected 才说「含连带」，且连带数 = 差额。 */
    @Test
    fun doneCardOnlyClaimsLinkedItemsWhenRemovedExceedsSelected() {
        val page = oneLine(code(source("main/java/com/bigfish/dshpet/ui/page/AppResetPage.kt")))

        assertTrue("条件必须同时要求 selectedCount>0 且 removed>selected", page.contains("outcome.selectedCount > 0 && outcome.removedCount > outcome.selectedCount"))
        assertTrue("连带文案 reset_done_with_chain 必须被用上", page.contains("R.string.reset_done_with_chain"))
        assertTrue("连带项数 = removedCount - selectedCount", page.contains("outcome.removedCount - outcome.selectedCount"))
        assertTrue("普通路径仍用 reset_done（不显示连带）", page.contains("R.string.reset_done,"))
    }

    /** 中英文案缺占位符会在运行期抛 IllegalFormatException；顺序错则数字张冠李戴。 */
    @Test
    fun chainSentencePlaceholdersMatchTheirArgumentsInBothLocales() {
        // reset_done_with_chain(removed, linked, bytes)；reset_done(removed, bytes)
        assertEquals(listOf("1d", "2d", "3s"), placeholders("", "reset_done_with_chain"))
        assertEquals(listOf("1d", "2d", "3s"), placeholders("-en", "reset_done_with_chain"))
        assertEquals(listOf("1d", "2s"), placeholders("", "reset_done"))
        assertEquals(listOf("1d", "2s"), placeholders("-en", "reset_done"))
    }

    private fun placeholders(locale: String, name: String): List<String> {
        val xml = source("main/res/values$locale/strings_reset.xml")
        val line = xml.lines().firstOrNull { it.contains("name=\"$name\"") }
            ?: error("values$locale/strings_reset.xml 缺少 $name")
        // 匹配 %1$d / %2$d / %3$s 这种 Android 位置参数；$ 在正则里要转义，Kotlin 里再转义一层。
        return Regex("%(\\d)\\${'$'}([sd])").findAll(line)
            .map { it.groupValues[1] + it.groupValues[2] }
            .toList()
    }
}
