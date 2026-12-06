package com.bigfish.dshpet.skin

import com.bigfish.dshpet.assets.pipeline.AssetLayout
import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.arrayField
import com.bigfish.dshpet.pool.doubleField
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.pool.intField
import com.bigfish.dshpet.pool.stringField

/**
 * `part.json`：**4.4 官方素材包**的清单文件（dsh152）。
 *
 * 为什么需要它：官方的 shenshen 素材包是**分卷**的（`core` / `extra1`…`extra6`），每个卷里
 * 有两份 JSON——
 * - `manifest.json`：**只有** `body_box` / `head_box`（92 字节，没有 id、没有 version、没有 clips）；
 * - `part.json`：id / name / canvas / fps / 本卷包含的 `clips[]`（真正能播的动作清单）。
 *
 * 旧实现只认 `manifest.json`，于是：
 * ① 包一进去就在 `id 非法：''` 这一步被拒（用户看到的就是「动作素材装不上」）；
 * ② 就算装上了，包里这条分卷的动作也不会被登记。
 *
 * 这一层只做**解析**，不做决策：装/并/拒由 [SkinInstaller] 决定。
 */
data class PartInfo(
    val id: String,
    val name: String?,
    val canvas: List<Int>?,
    val fps: Double?,
    /** 本卷名，例如 `["core"]` / `["extra1"]`。用于判断"这是主卷还是增补卷"。 */
    val parts: List<String>,
    val clips: List<ClipDecl>,
) {

    /**
     * 主卷还是增补卷。
     *
     * 判据：卷名里出现 `core`/`base`/`main` 就是主卷；其它（extra1、extra2…）都是增补。
     * 认不出来时**按增补处理更安全**——增补只会并入既有形象，不会覆盖用户已经在用的那份。
     */
    val isCore: Boolean
        get() = parts.isEmpty() || parts.any { it.lowercase() in CORE_NAMES }

    companion object {
        const val FILE = "part.json"

        private val CORE_NAMES = setOf("core", "base", "main", "full")

        /** 解析；结构不合法返回 null（由调用方回退到旧路径）。 */
        fun fromJson(text: String): PartInfo? {
            val root = Json.parseOrNull(text) ?: return null
            val id = root.stringField("id")?.trim().orEmpty()
            if (id.isEmpty() || !AssetLayout.isSafeRelative(id)) return null
            val clips = (root.arrayField("clips") ?: emptyList()).mapNotNull { clipOf(it) }
            val parts = (root.arrayField("parts") ?: emptyList())
                .mapNotNull { (it as? JsonValue.Str)?.value?.trim() }
                .filter { it.isNotEmpty() }
            val canvas = (root.field("canvas") as? JsonValue.Arr)?.items
                ?.mapNotNull { (it as? JsonValue.Num)?.value?.toInt() }
                ?.takeIf { it.size == 2 && it[0] > 0 && it[1] > 0 }
            return PartInfo(
                id = id,
                name = root.stringField("name")?.trim()?.takeUnless { it.isEmpty() },
                canvas = canvas,
                fps = (root.doubleField("fps", 0.0)).takeIf { it > 0.0 },
                parts = parts,
                clips = clips,
            )
        }

        private fun clipOf(node: JsonValue): ClipDecl? {
            val dir = node.stringField("dir")?.trim().orEmpty()
            if (dir.isEmpty() || !AssetLayout.isSafeRelative(dir)) return null
            val name = node.stringField("name")?.trim()?.takeUnless { it.isEmpty() }
                ?: dir.substringAfterLast('/')
            val category = node.stringField("category")?.trim()?.takeUnless { it.isEmpty() }
            val fps = node.doubleField("fps", 0.0).takeIf { it > 0.0 }
            val keyEvery = node.intField("key_every", 0).coerceAtLeast(0)
            // dsh169：`frames` 是"这段动作应该有多少张图"的**声明值**。
            // 以前没读它，于是"清单说 241 帧、目录里只有 10 张"这种半残包能一路装进去，
            // 装的时候不报错、切过去点一下才崩（UB-36 那类事故的形状）。0 = 包里没声明。
            val frames = node.intField("frames", 0).coerceAtLeast(0)
            return ClipDecl(
                name = name,
                category = category,
                dir = dir,
                fps = fps,
                keyEvery = keyEvery,
                frames = frames,
            )
        }
    }
}

/** 一个可播动作的声明（与 `manifest.json` 里 `clips[]` 的字段一一对应）。 */
data class ClipDecl(
    val name: String,
    val category: String?,
    val dir: String,
    val fps: Double?,
    val keyEvery: Int,
    /** 包里声明的帧数（0 = 没声明，自检时跳过数量比对，只查目录非空）。 */
    val frames: Int = 0,
) {
    fun toJson(): JsonValue = JsonValue.Obj(
        linkedMapOf(
            "name" to JsonValue.Str(name),
            // 显示给用户看的分组名；缺了就退回动作名（与旧包兼容）。
            "category" to JsonValue.Str(category ?: name),
            "dir" to JsonValue.Str(dir),
            "fps" to JsonValue.Num(fps ?: 24.0),
            "key_every" to JsonValue.Num(keyEvery.toDouble()),
            // 原样写回：合并增补卷时靠它保住"这段动作本来有几帧"的声明。
            "frames" to JsonValue.Num(frames.toDouble()),
        ),
    )

    companion object {
        /** 从已落盘的 `manifest.json` 反向读出（合并增补卷时用）。 */
        fun of(node: JsonValue): ClipDecl? {
            val dir = node.stringField("dir")?.trim().orEmpty()
            if (dir.isEmpty()) return null
            return ClipDecl(
                name = node.stringField("name")?.trim()?.takeUnless { it.isEmpty() }
                    ?: dir.substringAfterLast('/'),
                category = node.stringField("category")?.trim()?.takeUnless { it.isEmpty() },
                dir = dir,
                fps = node.doubleField("fps", 0.0).takeIf { it > 0.0 },
                keyEvery = node.intField("key_every", 0).coerceAtLeast(0),
                frames = node.intField("frames", 0).coerceAtLeast(0),
            )
        }
    }
}
