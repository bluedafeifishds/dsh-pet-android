package com.bigfish.dshpet.assets.pipeline

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * 内容寻址引用：**只认 sha256，不认路径**。
 *
 * 路径是易变的（用户可能移动、包可能改名、快照可能被导出到别处），sha 不会。
 * 同一张图被 10 套装扮引用时，物理上只存一份（去重）。
 */
data class AssetRef(
    val sha256: String,
    val ext: String,
    val bytes: Long,
) {
    init {
        require(sha256.length == 64 && sha256.all { it.isDigit() || it in 'a'..'f' }) {
            "bad sha256: $sha256"
        }
        require(ext.isNotEmpty() && !ext.contains('/')) { "bad ext: $ext" }
        require(bytes >= 0) { "bad bytes: $bytes" }
    }
}

/**
 * 共享图层库：`root/<sha[0:2]>/<sha>.<ext>`。
 *
 * 三条纪律（都是踩出来的）：
 * 1. **写入走 `.part` + rename**：直接写目标路径，中断会留下「文件名对、内容坏」的文件，
 *    而 sha 校验会通过（因为名字对），直到解码才炸——这是最难查的一类。
 * 2. **fsync 后再 rename**：Android 上 rename 不等于落盘，掉电会得到 0 字节文件。
 * 3. **`resolve` 同时校验存在性与长度**：sha 相同而长度不同在数学上不可能，
 *    一旦不等就说明文件被截断或被替换。
 */
class AssetStore(private val root: File) {

    fun pathOf(sha256: String, ext: String): File =
        File(root, "${sha256.take(2)}/$sha256.$ext")

    fun pathOf(ref: AssetRef): File = pathOf(ref.sha256, ref.ext)

    /**
     * 存入一个文件，返回引用。**已存在同内容时直接返回，不重复写**。
     *
     * 先算 sha 再决定要不要复制：命中时省掉一次完整拷贝，
     * 而内容寻址的常态就是高命中（同一身体帧被所有装扮共用）。
     */
    fun put(source: File, ext: String): AssetRef {
        require(source.isFile) { "source is not a file: ${source.absolutePath}" }
        require(!ext.contains('/') && !ext.contains('\\')) { "bad ext: $ext" }

        val sha = sha256Of(source)
        val target = pathOf(sha, ext)

        // 已存在且长度一致 → 直接复用
        if (target.isFile && target.length() == source.length()) {
            return AssetRef(sha, ext, target.length())
        }
        // 存在但长度不一致 → 是被截断的残留，删掉重写
        if (target.isFile) target.delete()

        val parent = target.parentFile ?: throw IOException("no parent for ${target.path}")
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw IOException("mkdirs failed: ${parent.path}")
        }

        val part = File(parent, "$sha.$ext.part")
        try {
            source.inputStream().use { input ->
                FileOutputStream(part).use { out ->
                    input.copyTo(out, DEFAULT_BUFFER)
                    out.fd.sync()          // 纪律 2：先落盘再改名
                }
            }
            if (!part.renameTo(target)) throw IOException("rename failed: ${part.name}")
        } catch (t: Throwable) {
            part.delete()                  // 任何失败都不许留半成品
            throw t
        }
        return AssetRef(sha, ext, target.length())
    }

    /** 找不到、或长度不符 → null（调用方负责把它当成"缺图"处理）。 */
    fun resolve(ref: AssetRef): File? {
        val file = pathOf(ref)
        return file.takeIf { it.isFile && it.length() == ref.bytes }
    }

    /** 库内已占用的字节数（配额判定用）。 */
    fun usedBytes(): Long {
        if (!root.isDirectory) return 0L
        return root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    companion object {
        private const val DEFAULT_BUFFER = 64 * 1024

        /** 流式计算 sha256，不把整个文件读进内存。 */
        fun sha256Of(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().toHex()
        }

        fun sha256Of(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

        private fun ByteArray.toHex(): String {
            val sb = StringBuilder(size * 2)
            for (b in this) {
                val v = b.toInt() and 0xFF        // 必须掩码，否则负 byte 会输出 8 位
                sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
            }
            return sb.toString()
        }

        private const val HEX = "0123456789abcdef"
    }
}