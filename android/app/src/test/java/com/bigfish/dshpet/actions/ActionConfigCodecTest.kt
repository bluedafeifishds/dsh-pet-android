package com.bigfish.dshpet.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动作配置的持久化（dsh116）。
 *
 * 配置是"用户手工整理过的成果"，所以解码必须**容错到底**：
 * 单条坏 → 跳过那条；整份坏 → 空配置。绝不能让服务启动崩在读配置上。
 */
class ActionConfigCodecTest {

    private fun cfg(id: String, kind: String, clips: List<String>, name: String = id) =
        ActionConfig(id = id, name = name, kind = kind, clipIds = clips)

    @Test
    fun `per slot thresholds survive a round trip`() {
        // dsh124：每个槽位有自己的等待阈值（"闲置 45 秒"与"闲置超 5 分钟"必须能共存）。
        val settings = ActionSettings(
            configs = listOf(
                cfg("c1", ActionConfig.KIND_IDLE, listOf("a")).copy(afterSeconds = 45),
                cfg("c2", ActionConfig.KIND_IDLE_LONG, listOf("b")).copy(afterSeconds = 300),
            ),
            selected = mapOf(ActionConfig.KIND_IDLE_LONG to "c2"),
        )
        val back = ActionConfigCodec.decode(ActionConfigCodec.encode(settings))
        assertEquals(45, back.activeAfterSeconds(ActionConfig.KIND_IDLE))
        assertEquals(300, back.activeAfterSeconds(ActionConfig.KIND_IDLE_LONG))
    }

    @Test
    fun `a missing threshold falls back to the slot default`() {
        // 老配置（dsh116/122 写的 JSON）没有 after 字段 → 用槽位默认值，不能变成 0 秒。
        val text = """{"schema":1,"configs":[{"id":"x","name":"旧配置","kind":"idle_long","clips":["a"]}]}"""
        val back = ActionConfigCodec.decode(text)
        assertEquals("闲置超 5 分钟默认 300 秒", 300, back.activeAfterSeconds(ActionConfig.KIND_IDLE_LONG))
        assertEquals("闲置默认 45 秒", 45, back.activeAfterSeconds(ActionConfig.KIND_IDLE))
        assertEquals("贴墙默认 1 秒", 1, back.activeAfterSeconds(ActionConfig.KIND_EDGE_LEFT))
        assertEquals("点击不是时间型", 0, back.activeAfterSeconds(ActionConfig.KIND_CLICK))
    }

    @Test
    fun `every slot kind maps to the right candidate pool`() {
        // 喂食槽位只能从喂食类里挑，其余槽位只能从才艺类里挑（与 ActionCatalog 的过滤同一口径）。
        assertEquals(ActionPurpose.FEEDING, ActionConfig.purposeOf(ActionConfig.KIND_FEED))
        listOf(
            ActionConfig.KIND_IDLE, ActionConfig.KIND_IDLE_LONG,
            ActionConfig.KIND_EDGE_LEFT, ActionConfig.KIND_EDGE_RIGHT, ActionConfig.KIND_CLICK,
        ).forEach { kind ->
            assertEquals("$kind 必须走才艺池", ActionPurpose.ACTION, ActionConfig.purposeOf(kind))
        }
    }

    @Test
    fun `round trip keeps configs and the selection`() {
        val settings = ActionSettings(
            configs = listOf(
                cfg("c1", ActionConfig.KIND_IDLE, listOf("a", "b"), "摸鱼"),
                cfg("c2", ActionConfig.KIND_FEED, listOf("eat_1"), "吃饭"),
            ),
            selected = mapOf(ActionConfig.KIND_IDLE to "c1"),
        )
        val back = ActionConfigCodec.decode(ActionConfigCodec.encode(settings))
        assertEquals(2, back.configs.size)
        assertEquals(listOf("a", "b"), back.configs.first().clipIds)
        assertEquals("摸鱼", back.configs.first().name)
        assertEquals("c1", back.selectedFor(ActionConfig.KIND_IDLE)?.id)
    }

    @Test
    fun `defaults are picked when nothing is selected`() {
        // 存了配置但 selected 里没有它（比如用户刚新建）→ 取该用途的第一套，而不是"空"。
        val settings = ActionSettings(
            configs = listOf(cfg("c1", ActionConfig.KIND_IDLE, listOf("a"))),
            selected = emptyMap(),
        )
        assertEquals("c1", settings.selectedFor(ActionConfig.KIND_IDLE)?.id)
        assertEquals(listOf("a"), settings.activeClips(ActionConfig.KIND_IDLE))
    }

    @Test
    fun `a selected id of another kind is ignored`() {
        val settings = ActionSettings(
            configs = listOf(
                cfg("idle1", ActionConfig.KIND_IDLE, listOf("a")),
                cfg("feed1", ActionConfig.KIND_FEED, listOf("eat_1")),
            ),
            // 脏数据：把喂食配置选给了闲置用途
            selected = mapOf(ActionConfig.KIND_IDLE to "feed1"),
        )
        assertEquals("必须是同一 kind 的配置", "idle1", settings.selectedFor(ActionConfig.KIND_IDLE)?.id)
    }

    @Test
    fun `broken entries are skipped instead of throwing`() {
        val text = """
            {"schema":1,"selected":{"idle":"ok"},"configs":[
              {"id":"ok","name":"好的","kind":"idle","clips":["a"]},
              {"id":"","name":"没 id","kind":"idle","clips":["b"]},
              {"id":"weird","name":"未知 kind","kind":"nonsense","clips":["c"]},
              {"id":"nameless","kind":"idle","clips":["d"]}
            ]}
        """.trimIndent()
        val back = ActionConfigCodec.decode(text)
        assertEquals("坏的跳过、好的留下", 2, back.configs.size)
        assertTrue(back.configs.any { it.id == "ok" })
        assertTrue("没名字的用 id 兜底", back.configs.any { it.id == "nameless" && it.name == "nameless" })
    }

    @Test
    fun `garbage text yields an empty config`() {
        assertTrue(ActionConfigCodec.decode("not json").configs.isEmpty())
        assertTrue(ActionConfigCodec.decode("").configs.isEmpty())
        assertTrue(ActionConfigCodec.decode(null).configs.isEmpty())
        assertNull(ActionSettings.EMPTY.selectedFor(ActionConfig.KIND_IDLE))
    }

    @Test
    fun `clip lists are de-duplicated and capped`() {
        val many = (1..40).map { "c$it" }
        val settings = ActionSettings(
            configs = listOf(cfg("c1", ActionConfig.KIND_IDLE, many + many)),
            selected = emptyMap(),
        )
        val back = ActionConfigCodec.decode(ActionConfigCodec.encode(settings))
        val clips = back.configs.single().clipIds
        assertEquals("去重", clips.size, clips.distinct().size)
        assertTrue("上限 ${ActionConfig.MAX_CLIPS}", clips.size <= ActionConfig.MAX_CLIPS)
    }
}