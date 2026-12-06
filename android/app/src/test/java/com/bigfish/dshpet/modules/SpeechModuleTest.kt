package com.bigfish.dshpet.modules

import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.pool.InteractionPool
import com.bigfish.dshpet.pool.PhraseState
import com.bigfish.dshpet.pool.PoolRepository
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechModuleTest {
    private fun fixture(options: PetOptions = PetOptions()): Pair<FakeHost, SpeechModule> {
        // P3.1 起碎碎念默认关（主动发声要用户明确打开），这些用例验证的是定时器本身，
        // 所以必须显式打开——**测试不该依赖默认值**，默认值一改就集体误报。
        PoolRepository.replaceForTest(
            InteractionPool.defaults().let { it.copy(ramble = it.ramble.copy(auto = true)) },
        )
        val host = FakeHost(options)
        host.pets += FakeHost.pet(0)
        host.pets += FakeHost.pet(1)
        val module = SpeechModule(Random(5))
        module.enable(host)
        return host to module
    }

    @Test
    fun aClickShowsOneOfTheUsersLines() {
        val (host, module) = fixture(PetOptions(phrases = listOf("只属于我的台词")))
        module.onEvent(PetEvent.Clicked(host.pets[0]))
        assertEquals(listOf("只属于我的台词"), host.phrases)
    }

    @Test
    fun anEmptyUserPoolFallsBackToTheBuiltInLines() {
        val (host, module) = fixture(PetOptions(phrases = emptyList()))
        module.onEvent(PetEvent.Clicked(host.pets[0]))
        assertEquals(listOf("好女孩……"), host.phrases)
    }

    @Test
    fun nothingIsShownWhenEvenTheBuiltInsAreGone() {
        val host = FakeHost(PetOptions())
        host.builtinPhrases.clear()
        val module = SpeechModule(Random(5))
        module.enable(host)
        module.onFrame(FakeHost.pet(), .016)
        module.onEvent(PetEvent.Clicked(FakeHost.pet()))
        assertEquals(0, host.phrases.size)
    }

    @Test
    fun theConfiguredGapGatesTheTimedLines() {
        val (host, module) = fixture(PetOptions(speechMinSeconds = 10f, speechMaxSeconds = 10f))
        module.onFrame(host.pets[0], .016)
        assertEquals(0, host.phrases.size)
        host.clock += 9_000
        module.onFrame(host.pets[0], .016)
        assertEquals(0, host.phrases.size)
        host.clock += 1_500
        module.onFrame(host.pets[0], .016)
        assertEquals(1, host.phrases.size)
    }

    @Test
    fun companionsNeverSpeakOnTheirOwnButAnswerClicks() {
        // P2.4 之后语义更细了：分身**不参与**定时碎碎念与状态台词（onFrame 里直接返回），
        // 但被点一下要走自己的「分身互动」池，不能跟主形象共用点击池。
        val (host, module) = fixture(PetOptions(speechMinSeconds = 1f, speechMaxSeconds = 1f))
        host.statePhrases[PhraseState.COMPANION] = listOf("小鲸鱼台词")
        host.clock += 10_000
        module.onFrame(host.pets[1], .016)
        assertEquals(0, host.phrases.size)
        module.onEvent(PetEvent.Clicked(host.pets[1]))
        assertEquals(listOf("小鲸鱼台词"), host.phrases)
    }

    @Test
    fun disablingClearsWhatIsOnScreenAndForgetsTheSchedule() {
        val (host, module) = fixture(PetOptions(speechMinSeconds = 5f, speechMaxSeconds = 5f))
        module.onFrame(host.pets[0], .016)
        host.clock += 6_000
        module.onFrame(host.pets[0], .016)
        assertEquals(1, host.phrases.size)
        module.disable()
        assertTrue(host.cleared.containsAll(listOf(0, 1)))
    }

    @Test
    fun aNewIntervalAppliesFromTheNextLine() {
        val (host, module) = fixture(PetOptions(speechMinSeconds = 600f, speechMaxSeconds = 600f))
        module.onFrame(host.pets[0], .016)
        host.clock += 601_000
        module.onFrame(host.pets[0], .016)
        assertEquals(1, host.phrases.size)
        host.options = host.options.copy(speechMinSeconds = 5f, speechMaxSeconds = 5f)
        module.onOptionsChanged()
        module.onFrame(host.pets[0], .016)
        assertEquals(1, host.phrases.size)
        host.clock += 6_000
        module.onFrame(host.pets[0], .016)
        assertEquals(2, host.phrases.size)
    }

    /**
     * 198：**隐藏期间宠物不许自己开口**（用户：「需要在隐藏期间默认关闭语音语气包
     * （不然隐藏了还能说话就有点奇怪。）」）。
     *
     * 四条入口一次验完：点击（`onEvent`）、菜单「立即说一句」（`sayNow`）、
     * 生气事件、定时碎碎念（`onFrame` → `ramble`）。它们都汇进 `speakState`，
     * 所以闸门只该有一处。
     */
    @Test
    fun whileThePetIsMutedNothingItInitiatesGoesOut() {
        val (host, module) = fixture(PetOptions(phrases = listOf("这句不许出来"),
            speechMinSeconds = 1f, speechMaxSeconds = 1f))
        host.speechAllowed = false
        module.onEvent(PetEvent.Clicked(host.pets[0]))
        module.sayNow(0)
        module.onEvent(PetEvent.AngerStarted(host.pets[0]))
        host.clock += 10_000
        module.onFrame(host.pets[0], .016)
        assertEquals("隐藏期间一句都不许出去", 0, host.phrases.size)
        assertTrue("被拦的每一条都要计数（真机上不靠耳朵）", module.mutedCount >= 3)
    }

    /**
     * 198：**用户在音色/台词页点「播放」必须仍然出声**。
     *
     * `sayKey` 直接走 `host.showPhrase`，不经过 `speakState` 的闸门 ——
     * 这条测试保护的就是这个结构：有人把闸门挪进 `showPhrase` 之前时它会红。
     */
    @Test
    fun aUserPreviewStillPlaysWhileThePetIsMuted() {
        val (host, module) = fixture()
        host.speechAllowed = false
        module.sayKey("idle1")
        assertEquals("试听不受隐藏闸门影响", 1, host.phrases.size)
        assertEquals("试听不该被算成被拦", 0L, module.mutedCount)
    }

    /** 198：切回桌面后立刻恢复（闸门是读宿主状态，不是一次性开关）。 */
    @Test
    fun speechComesBackAsSoonAsTheHostAllowsItAgain() {
        val (host, module) = fixture(PetOptions(phrases = listOf("我回来了")))
        host.speechAllowed = false
        module.onEvent(PetEvent.Clicked(host.pets[0]))
        assertEquals(0, host.phrases.size)
        host.speechAllowed = true
        module.onEvent(PetEvent.Clicked(host.pets[0]))
        assertEquals(listOf("我回来了"), host.phrases)
    }
}
