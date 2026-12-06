package com.bigfish.dshpet.actions

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `idle_long` 槽位的候选来源（dsh255，用户 2026-11-28 选 A）。
 *
 * 用户原话（否掉 B 的理由）：
 * > 「A，(B目前无法实现多种食物，原因之前的话)」
 *
 * ⇒ 只做「闲置超时播一遍动作」，不生成碗、不走 `FeedingModule.startEating`。
 * 本批价值：`feed` 槽位此前**没有任何消费方**（用户勾了等于白勾），现在借 `idle_long` 的时刻播出来。
 *
 * ⚠️ 边界（不许在实现里放宽）：
 * - 不改 `ActionCatalog.select` 的 `!isFood`：喂食动作仍不许进"动作"槽位；
 * - 读取侧并集，只影响 `idle_long` 这一个槽位。
 */
class IdleLongFeedCandidatesTest {

    private fun config(id: String, kind: String, clips: List<String>) =
        ActionConfig(id = id, name = id, kind = kind, clipIds = clips)

    private fun settings(
        idleLong: List<String> = emptyList(),
        feed: List<String> = emptyList(),
    ): ActionSettings {
        val configs = buildList {
            if (idleLong.isNotEmpty()) add(config("cfg-long", ActionConfig.KIND_IDLE_LONG, idleLong))
            if (feed.isNotEmpty()) add(config("cfg-feed", ActionConfig.KIND_FEED, feed))
        }
        val selected = buildMap {
            if (idleLong.isNotEmpty()) put(ActionConfig.KIND_IDLE_LONG, "cfg-long")
            if (feed.isNotEmpty()) put(ActionConfig.KIND_FEED, "cfg-feed")
        }
        return ActionSettings(configs = configs, selected = selected)
    }

    /** 本批核心价值：只勾喂食、不勾 idle_long，也要能在闲置超时时播。 */
    @Test
    fun feedOnlyReachesIdleLong() {
        val s = settings(feed = listOf("feed-a", "feed-b"))
        assertEquals(listOf("feed-a", "feed-b"), s.candidatesFor(ActionConfig.KIND_IDLE_LONG))
        assertEquals(
            "旧读法（只看 idle_long）在只勾 feed 时是空的 —— 这就是本批要修的『白勾』",
            emptyList<String>(),
            s.activeClips(ActionConfig.KIND_IDLE_LONG),
        )
    }

    /** 两边都勾：并集，不覆盖、不重复。 */
    @Test
    fun bothSidesAreMergedAndDeduped() {
        val s = settings(
            idleLong = listOf("long-a", "shared"),
            feed = listOf("shared", "feed-b"),
        )
        assertEquals(
            listOf("long-a", "shared", "feed-b"),
            s.candidatesFor(ActionConfig.KIND_IDLE_LONG),
        )
    }

    /** 两边都空：idle_long 候选为空，服务仍回退到旧的 `settings.idleActionClipId`（行为不变）。 */
    @Test
    fun bothEmptyStaysEmptySoTheLegacyFallbackStillApplies() {
        val s = ActionSettings.EMPTY
        assertEquals(emptyList<String>(), s.candidatesFor(ActionConfig.KIND_IDLE_LONG))
        // 服务侧写法：configured.randomOrNull() ?: if (kind == IDLE) settings.idleActionClipId else ""
        // ⇒ 空候选时 idle_long 拿到空串（不播），idle 槽位照旧用旧字段。
        assertEquals("", (s.candidatesFor(ActionConfig.KIND_IDLE_LONG).randomOrNull() ?: ""))
    }

    /** 别的槽位一步都不许变。 */
    @Test
    fun otherSlotsAreUnaffected() {
        val s = ActionSettings(
            configs = listOf(
                config("cfg-long", ActionConfig.KIND_IDLE_LONG, listOf("long-a")),
                config("cfg-feed", ActionConfig.KIND_FEED, listOf("feed-a")),
                config("cfg-idle", ActionConfig.KIND_IDLE, listOf("idle-a")),
                config("cfg-click", ActionConfig.KIND_CLICK, listOf("click-a")),
            ),
            selected = mapOf(
                ActionConfig.KIND_IDLE_LONG to "cfg-long",
                ActionConfig.KIND_FEED to "cfg-feed",
                ActionConfig.KIND_IDLE to "cfg-idle",
                ActionConfig.KIND_CLICK to "cfg-click",
            ),
        )
        assertEquals("idle 槽位只认同名配置，不许被 feed 污染", listOf("idle-a"), s.candidatesFor(ActionConfig.KIND_IDLE))
        assertEquals(listOf("click-a"), s.candidatesFor(ActionConfig.KIND_CLICK))
        assertEquals("feed 槽位读法也不变", listOf("feed-a"), s.activeClips(ActionConfig.KIND_FEED))
        assertEquals(listOf("long-a", "feed-a"), s.candidatesFor(ActionConfig.KIND_IDLE_LONG))
    }
}
