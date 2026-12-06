package com.bigfish.dshpet.state

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 架构红线（静态扫描）。
 *
 * 为什么用扫源码而不是靠 code review：项目里 `grep Socket` 那条红线就是这么落地的，
 * 它比人记得住。这里守的是"单向流"的三条边界：
 *
 * 1. 物理层不许自己造/改 [PetState]（否则又变成双向耦合）；
 * 2. 状态层不许碰 Android 的 View/Bitmap（否则状态机就没法单测了）；
 * 3. 状态层不许自己做线程调度（它必须能被同步调用、被穷举）。
 */
class ArchitectureTest {

    private val srcRoot = File("src/main/java/com/bigfish/dshpet")

    @Test
    fun `physics layer never writes pet state directly`() {
        val dir = File(srcRoot, "physics")
        if (!dir.isDirectory) return          // 阶段 D 还没建 physics 包
        val offenders = dir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { f ->
                val text = f.readText()
                // 只许读（import + 类型引用），不许构造、不许赋值
                text.contains("PetState(") || text.contains("_state.value =")
            }
            .map { it.name }
            .toList()
        assertTrue("physics 包不允许构造或改写 PetState：$offenders", offenders.isEmpty())
    }

    @Test
    fun `state layer stays free of android views`() {
        val dir = File(srcRoot, "state")
        val banned = listOf("android.view.View", "Bitmap", "WindowManager", "compose")
        val offenders = mutableListOf<String>()
        dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            val text = f.readText()
            for (token in banned) if (text.contains(token)) offenders += "${f.name}:$token"
        }
        assertTrue("state 包必须与 Android 视图无关：$offenders", offenders.isEmpty())
    }

    @Test
    fun `state layer does no threading of its own`() {
        val dir = File(srcRoot, "state")
        val banned = listOf("Dispatchers", "Thread(", "Handler(", "runOnUi")
        val offenders = mutableListOf<String>()
        dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            val text = f.readText()
            for (token in banned) if (text.contains(token)) offenders += "${f.name}:$token"
        }
        assertTrue("state 包必须能被同步调用、可穷举：$offenders", offenders.isEmpty())
    }

    @Test
    fun `pet state constructor is not public`() {
        val text = File(srcRoot, "state/PetState.kt").readText()
        assertTrue(
            "PetState 构造器必须私有，外部只能通过 of() 造",
            text.contains("private constructor"),
        )
    }
}