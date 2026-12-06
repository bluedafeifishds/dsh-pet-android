package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 196「应用内隐藏桌宠」的**接线钉子**（纯源码扫描，JVM 单测）。
 *
 * ## 为什么这一批只能扫源码
 *
 * 真实行为是"`TYPE_APPLICATION_OVERLAY` 窗口的 visibility + 一位 flag"，而且只在我们自己的
 * Activity 处于前台时成立 —— 两者都只有真机能验（本项目的 `testImplementation` 只有 junit，
 * 没有 Robolectric，也没有 Compose 运行时）。这里钉的是**形状**，因为这一批最容易犯的错
 * 恰好都是形状错误：
 *
 * 1. **借错闸门**：拿 `updateVisibility()`（锁屏语义）当隐藏手段 —— 恢复路径会带上
 *    THROTTLED / freeze / heal / 岛重挂，必然出错；
 * 2. **拆窗口**：`removeView` 会被国产 ROM 记住，重建可能被拒（"锁屏 10 分钟解锁后幽灵化"）；
 * 3. **两个输入各算一半**：设置与前后台各写一条分支，组合（拨了开关但人在桌面）就会算错；
 * 4. **忘了 `LAYOUT_NO_LIMITS`**：恢复时把 flags 整体重写而漏掉它，窗口会被系统推回屏内。
 *
 * 局限（写清楚）：它**不证明**宠物真的被藏了，也不证明真机点得动按钮了。
 */
class InAppHideWiringTest {

    private fun moduleRoot(): File = listOf(File("src"), File("app/src"), File("android/app/src"))
        .map { it.absoluteFile }
        .firstOrNull { it.isDirectory }
        ?: error("找不到源码根目录，当前目录=${File(".").absolutePath}")

    private fun source(relative: String): String {
        val file = File(moduleRoot(), relative)
        assertTrue("源文件不存在：${file.path}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    /** 去掉整行注释，避免注释里的词（`updateVisibility()`、`removeView`）被当成代码。 */
    private fun code(text: String): String = text.lines()
        .filterNot { it.trimStart().startsWith("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    private val service = "main/java/com/bigfish/dshpet/PetOverlayService.kt"
    private val activity = "main/java/com/bigfish/dshpet/MainActivity.kt"

    @Test
    fun theLightPathOnlyTogglesVisibilityAndTheTouchableFlag() {
        val text = code(source(service))
        val start = text.indexOf("private fun setSurfaceHidden(")
        assertTrue("必须有独立的隐藏函数（不要把逻辑塞进 updateVisibility）", start >= 0)
        val body = text.substring(start, text.indexOf("private fun applyInAppHidden(", start))

        // 正：藏的时候必须同时"看不见"和"点不到"。
        assertTrue("藏必须置 GONE", body.contains("view.visibility = View.GONE"))
        assertTrue("藏必须加 FLAG_NOT_TOUCHABLE",
            body.contains("params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE"))
        // 正：放回来必须只清掉那一位，**不许整体重写 flags**（漏掉 LAYOUT_NO_LIMITS 会被推回屏内）。
        assertTrue("恢复必须只清我们加的那一位",
            body.contains("params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()"))
        assertTrue("恢复必须重新可见", body.contains("view.visibility = View.VISIBLE"))

        // 反：不许拆窗、不许动 alpha、不许暂停引擎、不许走锁屏闸门。
        assertFalse("隐藏路径不许拆窗（ROM 会记住并拒绝重建）", body.contains("removeView"))
        assertFalse("隐藏路径不许动窗口 alpha（那是系统可见性判定量）", body.contains(".alpha"))
        assertFalse("隐藏路径不许改 engine.paused", body.contains("paused ="))
        assertFalse("隐藏路径不许调 updateVisibility（那是锁屏语义）", body.contains("updateVisibility("))
        assertFalse("隐藏路径不许调 freezeForLock", body.contains("freezeForLock"))
    }

    @Test
    fun bothInputsAreCombinedInExactlyOnePlace() {
        val text = code(source(service))
        val start = text.indexOf("private fun applyInAppHidden(")
        assertTrue("必须有唯一的合成函数", start >= 0)
        val body = text.substring(start, text.indexOf("private fun attachPets(", start))
        // 200：算式整体搬进了纯函数 `AppHideFusion.shouldHide`（这样 16 种组合能被 JVM 单测
        // 逐行钉死）。这里钉"服务只负责取四个值、不写第二份 OR"。
        assertTrue("最终态必须由一个委托取值的调用算出",
            body.contains("val hide = hiddenByOurIntent()"))
        // ⚠️ 必须先断言函数存在再切片：`substringAfter` 找不到时**返回全文**，
        //    后面四条断言会在一片"全文"里照样通过 —— 假绿（quick-raven 指出，本批修）。
        val helperStart = text.indexOf("private fun hiddenByOurIntent(")
        assertTrue("必须有 hiddenByOurIntent 这个唯一取值口", helperStart >= 0)
        val helperEnd = text.indexOf("private fun ", helperStart + 1)
        assertTrue("切片必须有右边界（否则会一路跑到文件尾）", helperEnd > helperStart)
        val fusion = text.substring(helperStart, helperEnd)
        assertTrue("取四个值必须委托给 AppHideFusion.shouldHide",
            fusion.contains("AppHideFusion.shouldHide("))
        assertTrue("196 的开关必须参与", fusion.contains("hideInApp = settings.hideInApp"))
        assertTrue("196 的前台信号必须参与",
            fusion.contains("appForeground = PetRuntime.appForeground.get()"))
        assertTrue("200 的开关必须参与", fusion.contains("watchApps = settings.watchApps"))
        assertTrue("200 的前台信号必须参与",
            fusion.contains("watchedForeground = PetRuntime.watchedForeground.get()"))
        // ⚠️ 服务里**不许**再出现就地拼的与/或（拼了就是两个真相）。
        assertFalse("服务里不许再就地拼 196 的算式",
            fusion.contains("settings.hideInApp && PetRuntime.appForeground.get()"))
        // 幂等：命令比状态变化更频繁（每次 onResume 都来一条），不能每次重刷窗口。
        assertTrue("最终态没变必须直接返回", body.contains("if (hide == inAppHidden) return"))

        // 设置变化必须走同一个出口（拨完开关当场生效，不等重启）。
        val reload = text.substringAfter("private fun reloadOptions()").substringBefore("private fun ")
        assertTrue("reloadOptions 必须调用 applyInAppHidden()", reload.contains("applyInAppHidden()"))
        // 启动瞬间也要算一次（"在应用里点【启动】"这一路，命令还没来过）。
        assertTrue("startPet 必须先算一次再上屏", text.contains("applyInAppHidden()"))
    }

    @Test
    fun theCommandIsHandledBeforeTheCatalogGate() {
        val text = code(source(service))
        val gate = text.indexOf("if (!catalogReady() && action != START")
        val handled = text.indexOf("if (action == APP_FOREGROUND)")
        assertTrue("必须有 APP_FOREGROUND 分支", handled >= 0)
        assertTrue("必须在 catalogReady() 闸门之前处理（否则服务没跑时会打噪音日志并 stopSelf）",
            handled in 0 until gate)
        // 服务没跑时必须无害：忽略并只收掉这一次 start。
        val body = text.substring(handled, gate)
        assertTrue("服务没跑时必须用 stopSelf(startId) 收摊", body.contains("stopSelf(startId)"))
        assertTrue("服务没跑时不许碰窗口", !body.contains("setSurfaceHidden"))
    }

    @Test
    fun theActivityReportsBothLifecycleEdgesAndOnlyWhenTheServiceRuns() {
        val text = code(source(activity))
        assertTrue("onResume 必须上报前台", text.contains("notifyAppForeground(true)"))
        assertTrue("onPause 必须上报离开", text.contains("notifyAppForeground(false)"))
        val helper = text.substringAfter("private fun notifyAppForeground(")
            .substringBefore("\n    override fun ")
        assertTrue("命令只在服务在跑时发（不为一条状态把服务拉起来）",
            helper.contains("if (PetRuntime.state.value.running)"))
        assertTrue("命令必须走既有通道",
            helper.contains("PetOverlayService.command(this, PetOverlayService.APP_FOREGROUND"))
    }

    @Test
    fun theSwitchHasCopyInBothLocales() {
        val root = moduleRoot()
        for (dir in listOf("values", "values-en")) {
            // 198：开关从「外观与状态」搬到「高级 → 权限与兼容性之上」，文案跟着搬进
            // `strings_advanced.xml`。旧文件删掉（它当初只为这 3 个键而建）。
            assertTrue("旧的 strings_appearance.xml 必须删掉（它只剩这 3 个键）",
                !File(root, "main/res/$dir/strings_appearance.xml").isFile)
            val file = File(root, "main/res/$dir/strings_advanced.xml")
            assertTrue("缺文案文件：$file", file.isFile)
            val keys = Regex("<string name=\"([^\"]+)\"")
                .findAll(file.readText(Charsets.UTF_8)).map { it.groupValues[1] }.toSet()
            assertTrue("$dir 缺开关标题键", keys.contains("advanced_hide_in_app"))
            assertTrue("$dir 缺开着的说明", keys.contains("advanced_hide_in_app_hint"))
            assertTrue("$dir 缺关掉的说明（代价必须说实话）",
                keys.contains("advanced_hide_in_app_off_hint"))
        }
        // 旧键名一个都不许留（留了就是两个真相，改一处忘一处）。
        val appearance = source("main/java/com/bigfish/dshpet/ui/AppearanceSection.kt")
        assertFalse("AppearanceSection 只剩宠物大小滑杆", appearance.contains("hide_in_app"))
        assertFalse("AppearanceSection 不许再引 SettingSwitch",
            appearance.contains("SettingSwitch("))
    }

    /**
     * 198：**隐藏期间宠物不许自己开口**，但用户主动试听必须照旧出声。
     *
     * 落点选择：闸门放在 `SpeechModule.speakState()`（自动碎碎念 / 状态台词 / `sayNow` /
     * `onEvent` 全都汇进它），而 `sayKey()`（音色·台词页的试听）**直接**调
     * `host.showPhrase()`、根本不经过 `speakState` —— 所以"不拦试听"是**结构**保证，
     * 不靠每一个入口各写一次判断。
     */
    @Test
    fun thePetCannotSpeakWhileHiddenButTheUserCanStillPreview() {
        val host = code(source("main/java/com/bigfish/dshpet/modules/PetModule.kt"))
        assertTrue("ModuleHost 必须新增 petSpeechAllowed()",
            host.contains("fun petSpeechAllowed(): Boolean"))
        assertTrue("必须有默认实现（否则所有测试替身与别的宿主实现都要跟着改）",
            host.contains("fun petSpeechAllowed(): Boolean = true"))

        val speech = code(source("main/java/com/bigfish/dshpet/modules/SpeechModule.kt"))
        val speakState = speech.substringAfter("private fun speakState(")
            .substringBefore("companion object")
        assertTrue("speakState 必须先问宿主能不能说（四条入口一次拦住）",
            speakState.contains("if (!host.petSpeechAllowed())"))
        // dsh241：`sayWeather` 插在 sayKey 之后，必须切出去 —— 否则它的闸门会被误判成
        // "sayKey 判了 petSpeechAllowed"（2026-12-06 真踩过）。
        val sayKey = speech.substringAfter("fun sayKey(")
            .substringBefore("fun sayWeather(")
        assertFalse("sayKey 是用户主动试听，**不许**判这个闸门",
            sayKey.contains("petSpeechAllowed"))
        assertTrue("sayKey 必须仍然直接出声", sayKey.contains("host.showPhrase("))
        // 两条入口必须汇进 speakState，不许各自直调 showPhrase（否则闸门漏一处）。
        val sayNow = speech.substringAfter("fun sayNow(").substringBefore("fun sayKey(")
        assertTrue("sayNow 必须走 speakState", sayNow.contains("speakState("))
        assertFalse("sayNow 不许直接 showPhrase", sayNow.contains("host.showPhrase("))
        val onEvent = speech.substringAfter("override fun onEvent(")
            .substringBefore("override fun onOptionsChanged(")
        assertFalse("onEvent 不许直接 showPhrase", onEvent.contains("host.showPhrase("))
    }

    /** 198：`hushAudio()` 必须放在**幂等短路之后**，否则每次 onResume 都切一次音频。 */
    @Test
    fun hidingHushesTheAudioOnlyWhenTheStateActuallyFlips() {
        val text = code(source(service))
        // ⚠️ 切片用**下一个函数名**，不用注释标记：`code()` 会把整行注释剥掉，
        // 用 `// ---- …` 当边界等于没边界（切片会一路跑到文件尾，把别处的
        // `engine.paused = …` 也算进来 —— 这条自己踩过，别改回去）。
        val fn = text.substringAfter("private fun applyInAppHidden(")
            .substringBefore("private fun attachPets(")
        val guard = fn.indexOf("if (hide == inAppHidden) return")
        val hush = fn.indexOf("hushAudio()")
        assertTrue("必须有幂等短路", guard >= 0)
        assertTrue("隐藏态一变必须立刻安静（hushAudio）", hush >= 0)
        assertTrue("hushAudio 必须在幂等短路之后", hush > guard)
        // 196/197 的三条约束在本批同样适用。
        assertFalse("不许暂停引擎", fn.contains("paused ="))
        assertFalse("不许走锁屏闸门", fn.contains("updateVisibility("))
        assertFalse("不许 freezeForLock", fn.contains("freezeForLock"))
    }

    /** 198：「没听到」不能只靠耳朵 —— 必须能从 dump 里看到"被拦了几条"。 */
    @Test
    fun theMuteIsObservableInTheDump() {
        val speech = code(source("main/java/com/bigfish/dshpet/modules/SpeechModule.kt"))
        assertTrue("SpeechModule 必须计数被拦的条数", speech.contains("muted++"))
        assertTrue("诊断串里要能看到它", speech.contains("muted=\$muted"))
        val text = code(source(service))
        assertTrue("服务 dump 必须给出 mute/muted 两个字段",
            text.contains("mute=") && text.contains("muted="))
        assertTrue("服务必须把 inAppHidden 变成宿主闸门", text.contains("override fun petSpeechAllowed()"))
    }

    /**
     * 197：**自愈必须认识"应用内隐藏"这个自造状态**。
     *
     * 196 的漏口：隐藏态下锁屏再解锁 ⇒ `updateVisibility(forceVisible=true)` ⇒
     * `wasThrottled` ⇒ `healIfNeeded()` ⇒ 探针看到 `GONE + NOT_TOUCHABLE` ⇒
     * `UNTOUCHABLE` ⇒ `L2_RESTORE` ⇒ `restoreWindow()` 把宠物**放回应用界面且可点**。
     * 修法只有一条：把意图传给 [WindowHealth.verdict]（与岛那条同一个模式），
     * **不许**在自愈之后再补一刀（谁最后写谁赢），也不许去掉幂等短路。
     */
    @Test
    fun selfHealKnowsTheWindowIsHiddenOnPurpose() {
        val text = code(source(service))
        val call = Regex("""h\.verdict\([^)]*\)""").find(text)
        assertTrue("healIfNeeded 必须仍然通过 verdict 判定", call != null)
        assertTrue("healIfNeeded 必须把 inAppHidden 交给 verdict（否则解锁后必被修回来）",
            call!!.value.contains("inAppHidden"))
        // 岛那条豁免不能被换掉（UB-40 的修复点）。
        assertTrue("岛的 hiddenByDesign 豁免必须保留", call.value.contains("hiddenByDesign"))
    }

    @Test
    fun everyExitThatCanShowAPetWindowReAppliesTheIntent() {
        val text = code(source(service))
        // ① exitIsland：从岛里放出来的那一只，应用在前台时必须当场重新藏回去。
        val exit = text.substringAfter("private fun exitIsland(")
            .substringBefore("private fun edgeTiltFor(")
        assertTrue("exitIsland 置 VISIBLE 之后必须重新应用隐藏",
            exit.contains("if (inAppHidden) setSurfaceHidden(surface, true)"))
        // ② 气泡：宠物藏了，气泡窗口单独留着就是鬼影（两者是不同窗口）。
        val bubble = text.substringAfter("override fun showPhrase(")
            .substringBefore("override fun clearPhrase(")
        assertTrue("showPhrase 出气泡时必须尊重隐藏意图",
            bubble.contains("if (inAppHidden) View.INVISIBLE else View.VISIBLE"))
        val bubbleOnly = text.substringAfter("private fun showBubbleOnly(")
            .substringBefore("override fun squash(")
        assertTrue("showBubbleOnly 同理",
            bubbleOnly.contains("if (inAppHidden) View.INVISIBLE else View.VISIBLE"))
    }
}
