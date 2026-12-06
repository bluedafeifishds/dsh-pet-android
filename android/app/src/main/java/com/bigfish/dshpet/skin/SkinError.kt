package com.bigfish.dshpet.skin

/**
 * 形象包校验的错误码（P3.2）。
 *
 * 为什么要有**码**而不只是异常消息：UI 要显示、日志要能 grep、单测要能断言，
 * 三处都需要一个稳定的字符串。`detail` 放人话补充（文件名/数值），不进码。
 *
 * 命名沿用 `.dshskin.zip` 官方契约的 `DSKIN_` 前缀；用户 2026-11-01 点名的
 * `DSKIN_BOX_MISSING` 就在这里。
 */
enum class SkinError(val code: String, val zh: String) {

    /** 根目录没有 `manifest.json`（或只在子目录里有）。 */
    MANIFEST_MISSING("DSKIN_MANIFEST_MISSING", "这个包里找不到根目录的 manifest.json"),

    /** JSON 坏了，或根节点不是对象。 */
    MANIFEST_INVALID("DSKIN_MANIFEST_INVALID", "manifest.json 不是合法的 JSON 对象"),

    /** `schema` / `schema_version` 不是我们认识的版本。 */
    SCHEMA_UNSUPPORTED("DSKIN_SCHEMA_UNSUPPORTED", "不支持的包格式版本"),

    /** `type` 不是 skin（例如把装扮包当形象包选了）。 */
    TYPE_MISMATCH("DSKIN_TYPE_MISMATCH", "这不是形象包"),

    /** `canvas` 存在但不合法（缺省是允许的，由 box 推导）。 */
    CANVAS_INVALID("DSKIN_CANVAS_INVALID", "canvas 必须是两个正整数"),

    /** 用户红线：`body_box` / `head_box` 必填，缺失直接拒收。 */
    BOX_MISSING("DSKIN_BOX_MISSING", "形象包缺少 body_box 或 head_box"),

    /** box 不是 4 个数、或几何非法（x1≥x2 / 越出 canvas）。 */
    BOX_INVALID("DSKIN_BOX_INVALID", "body_box / head_box 数值非法"),

    /** 包内有 `..`、绝对路径、反斜杠、控制字符等。 */
    PATH_UNSAFE("DSKIN_PATH_UNSAFE", "包内含不安全的文件路径"),

    /** 同名条目出现两次（后一条会覆盖前一条，绝不能放过）。 */
    ENTRY_DUPLICATE("DSKIN_ENTRY_DUPLICATE", "包内有重复条目"),

    /** 条目数量超出上限。 */
    TOO_MANY_ENTRIES("DSKIN_TOO_MANY_ENTRIES", "包内文件数量超出上限"),

    /** 单文件（压缩前）超出上限。 */
    ENTRY_TOO_LARGE("DSKIN_ENTRY_TOO_LARGE", "单个文件超出体积上限"),

    /** 解压后总体积超出上限（Zip Bomb 的硬墙）。 */
    EXPANDED_TOO_LARGE("DSKIN_EXPANDED_TOO_LARGE", "解压后总体积超出上限"),

    /** 扩展名不在白名单，或命中黑名单（音色 / 可执行 / 音频一律拒收）。 */
    ENTRY_EXTENSION("DSKIN_ENTRY_EXTENSION", "包内含不允许的文件类型"),

    /** 文件头（magic number）与扩展名不符。 */
    ENTRY_MAGIC("DSKIN_ENTRY_MAGIC", "文件头与扩展名不符"),

    /** manifest 声明了帧数，包内却没有对应文件。 */
    FRAME_MISSING("DSKIN_FRAME_MISSING", "manifest 声明的帧文件缺失"),

    /** 同 id 同 version 已安装（防覆盖）。 */
    ALREADY_EXISTS("DSKIN_ALREADY_EXISTS", "已安装过这个版本的形象包"),

    /** 正在使用的形象不能直接停用/删除，必须先切换。 */
    IN_USE("DSKIN_IN_USE", "这个形象正在使用，请先切换到别的形象"),

    /** 同 id 但版本更新：装之前要用户确认。 */
    CONFIRM_UPDATE("DSKIN_CONFIRM_UPDATE", "确认更新到这个新版本吗"),

    /** 同 id 但版本更旧：默认取消。 */
    CONFIRM_DOWNGRADE("DSKIN_CONFIRM_DOWNGRADE", "这是降级，确认要装这个旧版本吗"),

    /** 读文件 / 落盘失败。 */
    IO("DSKIN_IO", "读写文件失败"),

    /**
     * 解压前空间预检不通过（宪法第一部分第 1 条：`可用 < 解压大小×1.5` 直接拒绝）。
     *
     * 必须在**解压之前**报这个码：写满磁盘再失败会让用户看到「安装失败」而不是
     * 「空间不够」，而且 staging 里会留下半份文件。
     */
    NO_SPACE("DSKIN_NO_SPACE", "手机可用空间不足，装不下这个形象包"),
}

/** 一次失败：码 + 人话补充。 */
data class SkinIssue(val error: SkinError, val detail: String = "") {
    val code: String get() = error.code

    /** UI 直接显示这一句；码单独展示给排障。 */
    val message: String get() = if (detail.isEmpty()) error.zh else "${error.zh}：$detail"

    companion object {
        fun of(error: SkinError, detail: String = ""): SkinIssue = SkinIssue(error, detail)
    }
}

/**
 * 校验结果。**不抛异常**：坏包是常态，调用方拿 `Fail` 画提示即可。
 *
 * 这与 4.4 素材包导入器的 `require(...)` 风格不同——那个是开发者工具，
 * 这个是面向用户的入口，任何一条异常逃到 UI 都是崩溃。
 */
sealed class SkinResult<out T> {
    data class Ok<out T>(val value: T) : SkinResult<T>()
    data class Fail(val issue: SkinIssue) : SkinResult<Nothing>()

    val ok: Boolean get() = this is Ok

    fun valueOrNull(): T? = (this as? Ok)?.value

    fun issueOrNull(): SkinIssue? = (this as? Fail)?.issue
}

inline fun <T, R> SkinResult<T>.mapOk(transform: (T) -> R): SkinResult<R> = when (this) {
    is SkinResult.Ok -> SkinResult.Ok(transform(value))
    is SkinResult.Fail -> this
}
