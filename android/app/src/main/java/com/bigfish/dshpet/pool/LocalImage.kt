package com.bigfish.dshpet.pool

/**
 * 一张**已私有化**的图片：文件就在 `filesDir/images/<事件>/` 里，与 SAF 授权无关。
 *
 * 为什么不是直接存路径字符串：动图和静态图的显示纪律不一样（动图要按
 * [ImageMedia.MAX_ANIMATED_MS] 截断、要防帧数爆炸），UI 也要显示"含几张动图"。
 * 这些信息在导入时算一次、随文件一起落盘，播放路径上就不用再探一次头部。
 *
 * [rel] 是相对 `filesDir` 的路径（`images/click/3f2a91c0.gif`），
 * 与 `AudioStore` 用同一套"只认私有相对路径"的安全规则（见 [ImageStore.fileOf]）。
 */
data class LocalImage(
    val rel: String,
    /** 原始文件名，只用于 UI 展示与排障，**不参与寻址**（重名会被 UUID 文件名化解）。 */
    val name: String = "",
    val animated: Boolean = false,
    val frames: Int = 1,
    /** 动图总时长（毫秒）；静态图恒 0。 */
    val durationMs: Long = 0L,
    val bytes: Long = 0L,
) {
    /**
     * 这张图**最长**该显示多久（毫秒）。静态图返回 0 = 交给用户的 `displayMs`；
     * 动图取「真实时长」与「10 秒上限」的较小值（P2 需求：>10 秒只播前 10 秒）。
     */
    val playMs: Long
        get() = when {
            !animated -> 0L
            durationMs > 0L -> minOf(durationMs, ImageMedia.MAX_ANIMATED_MS)
            else -> ImageMedia.MAX_ANIMATED_MS
        }

    fun toJson(): JsonValue = JsonValue.Obj(
        linkedMapOf(
            "rel" to JsonValue.Str(rel),
            "name" to JsonValue.Str(name),
            "animated" to JsonValue.Bool(animated),
            "frames" to JsonValue.Num(frames.toDouble()),
            "durationMs" to JsonValue.Num(durationMs.toDouble()),
            "bytes" to JsonValue.Num(bytes.toDouble()),
        ),
    )

    companion object {
        fun fromJson(node: JsonValue?): LocalImage? {
            val obj = node as? JsonValue.Obj ?: return null
            val rel = obj.stringField("rel")?.takeIf { it.isNotBlank() } ?: return null
            return LocalImage(
                rel = rel,
                name = obj.stringField("name").orEmpty(),
                animated = obj.boolField("animated", false),
                frames = obj.intField("frames", 1).coerceAtLeast(1),
                durationMs = obj.intField("durationMs", 0).toLong().coerceAtLeast(0L),
                bytes = obj.intField("bytes", 0).toLong().coerceAtLeast(0L),
            )
        }

        /** 数组节点 → 列表；单条坏数据只丢它自己，不连坐。 */
        fun list(nodes: List<JsonValue>): List<LocalImage> = nodes.mapNotNull { fromJson(it) }

        fun array(items: List<LocalImage>): JsonValue.Arr =
            JsonValue.Arr(items.map { it.toJson() })
    }
}
