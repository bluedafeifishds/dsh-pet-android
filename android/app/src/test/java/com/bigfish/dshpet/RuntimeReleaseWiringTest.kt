package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `dsh292` C4：形象运行包的**释放 / 卸载 / 对账**接线判据（源码扫描）。
 *
 * 这一批的 bug 形态都很隐蔽 —— 释放失败**不报错、不崩、只占内存**，所以判据必须落在源码上：
 * 1. 退出分身时必须在 `detachSurface` **之后**才判"能不能关"（反了 = 游标挂在已关闭的 loader 上，
 *    `dsh269` 的冻屏）；
 * 2. 删除/停用形象必须在**同一次状态变化**里先归一 companion、再关运行包（设计稿 §6 顺序红线）；
 * 3. 关闭必须留一行带 loader 计数的审计日志（否则"真的释放了吗"只能靠感觉）；
 * 4. 撞顶必须对用户说话，且文案里不许出现路径 / id / 目录名（dsh150）。
 */
class RuntimeReleaseWiringTest {

    private fun service(): String = listOf(
        "src/main/java/com/bigfish/dshpet/PetOverlayService.kt",
        "app/src/main/java/com/bigfish/dshpet/PetOverlayService.kt",
    ).map { File(it) }.firstOrNull { it.isFile }!!.readText(Charsets.UTF_8)

    /** 1. 退出分身：先关游标 → 再关运行包 → 再 publish；顺序不许反。 */
    @Test
    fun exitingACompanionReleasesTheRuntimeAfterDetaching() {
        val body = service().substringAfter("override fun exitCompanion(pet: PetHandle)")
            .substringBefore("private fun priorityOf(")
        val detach = body.indexOf("detachSurface(id)")
        val close = body.indexOf("closeRuntimeIfIdle(handle.skinId, \"exit-companion\")")
        val publish = body.indexOf("publishState()")
        assertTrue("退出分身必须关运行包（C4 的洞 1）", close > 0)
        assertTrue("必须先 detachSurface（关游标）再关包，否则冻屏", detach in 0 until close)
        assertTrue("关闭要在 publish 之前完成，界面拿到的状态才是已经释放后的", close < publish)
    }

    /** 2. `closeRuntimeIfIdle` 的四条守卫与审计日志格式。 */
    @Test
    fun closeRuntimeIfIdleGuardsAndAudit() {
        val body = service().substringAfter("private fun closeRuntimeIfIdle(skinId: String?, reason: String)")
            .substringBefore("private fun warmFrames(")
        assertTrue("母宠正在用的绝不能关", body.contains("if (activeSkinId == skinId) return"))
        assertTrue("还有宠物在用就不能关", body.contains("petMap.values.any { it.skinId == skinId }"))
        assertTrue("在途建包不许关（否则建完是孤儿包）", body.contains("runtimeBuilding.containsKey(skinId)"))
        assertTrue("关闭必须走 closeLoader（计数并入全局累计）", body.contains("closeLoader(skinId)"))
        listOf("runtime closed: skin=", "reason=", "decoded=", "reused=", "hits=", "misses=",
            "skins=", "budgetMB=", "inUse=").forEach {
            assertTrue("审计行必须带 $it（真机验收靠它证明释放了）", body.contains(it))
        }
    }

    /** 3. 删除/停用形象：同一次状态变化里 算差集 → 归一 companion → 关包。 */
    @Test
    fun uninstallClosesTheRuntimeInTheSameStateChange() {
        val body = service().substringAfter("SkinStore.state.drop(1).collect")
            .substringBefore("ContextCompat.registerReceiver")
        assertTrue("必须留上一份形象集才能算差集", body.contains("knownSkinIds"))
        val reconcile = body.indexOf("reconcileCompanionSkins()")
        val close = body.indexOf("closeRuntimeIfIdle(it, \"uninstalled\")")
        assertTrue("被删形象的运行包必须关（C4 的洞 2）", close > 0)
        assertTrue("先归一 companion（①②顺序红线），再关包", reconcile in 0 until close)
        assertTrue("必须只对差集动手，不能对所有形象乱关", body.contains("removed.forEach"))
    }

    /**
     * 4（`dsh292` 真机踩到的那条）：**分身被回落之后必须热切包**，不能只改 `skinId`。
     *
     * 只改 id 的后果：引擎里还挂着旧形象的动作表 ⇒ 渲染按旧 clip id 向新 loader 要帧、永远要不到，
     * `drawn` 不再增长而宠物还在世界里走（2026-12-02 真机实测：`drawn` 冻结 8002、
     * `clip=self.baie.q#walk` 而 `skin=builtin`）。
     */
    @Test
    fun fallingBackACompanionAlsoReappliesItsRuntime() {
        val reconcile = service().substringAfter("private fun reconcileCompanionSkins()")
            .substringBefore("private fun priorityOf(")
        assertTrue("回落之后必须逐只热应用", reconcile.contains("applyRuntimeToPet(handle)"))
        val reload = service().substringAfter("private fun applyRuntimeToPet(handle: PetHandle)")
            .substringBefore("private fun runtimeFor(")
        assertTrue("热应用必须换动作表（这条就是冻帧的根因）", reload.contains("handle.engine.reloadClips("))
        assertTrue("热应用必须换游标", reload.contains("surface.cursor = cursorFor(handle)"))
        assertTrue("热应用必须换窗口外壳", reload.contains("configure(rt.catalog.unionCrop"))
    }

    /** 5. dump 必须给运行包登记表的对账字段（否则"释放了吗"只能靠感觉）。 */
    @Test
    fun dumpReportsTheRuntimeRegistry() {
        val text = service()
        listOf("runtimes=\${runtimes.skinCount()}", "inUse=\${runtimes.inUse()}", "budgetMB=").forEach {
            assertTrue("dump 缺对账字段：$it", text.contains(it))
        }
    }

    /**
     * 6（`dsh292` 验收期真机崩的那条）：`RESCAN_ASSETS` 是 **`startService` 语义**，
     * 它会把服务拉起来，而它的第一个消费者第一行读 `catalog`（`lateinit`）⇒
     *   `Unable to start service … Intent { act=pet.RESCAN_ASSETS }`
     *   `Caused by: UninitializedPropertyAccessException: lateinit property catalog has not been initialized`
     * 触发路径极普通：**桌宠已停 → 删掉一个形象 → 客户端顺手发一条 RESCAN_ASSETS**（2026-12-02 GT2 实证）。
     *
     * 判据是"机制级"而不是"给 rescan 补一个 if"：
     * ① 闸门必须在 `onStartCommand` 的**分派之前**，这样以后新增 action 忘了判断也进不来；
     * ② 闸门必须点名放行能自举的 `START` / `FEED` / `STOP`（否则桌宠永远启动不了、也停不掉）；
     * ③ 这个先决条件**全文件只许出现一处**（`catalogReady()`），两处必漂移。
     */
    @Test
    fun commandsThatNeedTheServiceAreGatedBeforeDispatch() {
        val text = service()
        assertEquals("先决条件只许有一处定义（catalogReady）", 1, Regex("isInitialized").findAll(text).count())
        // ⚠️ 两个坑：①`onStartCommand` 体内有**两处** `return START_NOT_STICKY`（闸门早退 + 方法末尾），
        // 切到 return 会只切出闸门那一小段；②全文件别处也有 `when (action)`（别的方法），
        // 必须在 `onStartCommand` 的切片里找，否则比到的是相隔两万字符的另一处。
        val start = text.substringAfter("override fun onStartCommand(")
        val gate = start.indexOf("!catalogReady() && action != START")
        val dispatch = start.indexOf("when (action)")
        assertTrue("分派前必须有闸门（否则下一个 action 又会崩）", gate > 0)
        assertTrue("切片里应能找到分派语句", dispatch > 0)
        assertTrue("闸门必须写在分派之前，写在分支里等于没写", gate < dispatch)
        val before = start.substring(0, dispatch)
        listOf("action != START", "action != FEED", "action != STOP").forEach {
            assertTrue("闸门必须放行能自己把服务跑起来的指令：$it", before.contains(it))
        }
        assertTrue(
            "被丢掉的指令要留一行审计（否则「点了没反应」查不出来）",
            before.contains("command dropped: service not started"),
        )
    }

    /** 5. 撞顶要说人话，且文案里不许有路径 / id / 目录名（dsh150 口径）。 */
    @Test
    fun theCapMessageIsUserFacingAndSaysItOnce() {
        val text = service()
        val cap = text.substringAfter("private fun skinCapText()").substringBefore("}")
        assertTrue("撞顶必须明说（不许静默降级）", cap.contains("最多同时显示"))
        listOf("files/", "/data/", "characters", "manifest", "skinId", ".zip").forEach {
            assertFalse("文案里不许出现开发者措辞：$it", cap.contains(it))
        }
        assertTrue("同一次撞顶只说一遍", text.contains("if (capWarned.add(id))"))
    }
}
