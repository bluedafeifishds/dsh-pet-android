package com.bigfish.dshpet.pool

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log

/**
 * SAF（Storage Access Framework）目录读取的唯一入口。
 *
 * 两条纪律：
 * ①**必须持久化读权限**。`OpenDocumentTree` 给的授权默认只在本次进程有效，
 *   不调 `takePersistableUriPermission` 的话，用户选完当场能用、**重启后全读不到**——
 *   表现就是「明明选过文件夹，第二天打开变成 0 张图」。dsh39 的两个 launcher 漏了这一步。
 * ②**任何异常都返回空列表而不是抛**。目录被删、SD 卡拔出、provider 崩溃都只该让
 *   这个事件静默不出图，不该让设置页崩掉。
 */
object SafDocuments {
    private const val TAG = "SafDocuments"

    /**
     * 把临时授权升级成跨重启有效。返回是否成功（失败不抛，调用方决定要不要提示）。
     */
    fun takeReadPermission(context: Context, treeUri: Uri): Boolean = runCatching {
        context.contentResolver.takePersistableUriPermission(
            treeUri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
        true
    }.getOrElse { e ->
        // 不是致命错误：有些 provider 不允许持久授权，当次仍然能读。
        Log.w(TAG, "takePersistableUriPermission failed: ${e.javaClass.simpleName}")
        false
    }

    /**
     * 列出该目录下的**直接子文件**（不含子目录、不递归）。
     *
     * 不递归是刻意的：用户选的是「一个图片文件夹」，递归会把 20 个子目录里上千张图
     * 全拉进来，既撞 200 张上限也拖慢首帧。
     *
     * ## 返回值为什么是 `List?`（2026-12-04，`UB-05`）
     * `null` = **读失败**（目录被删、权限被收回、provider 异常、游标结构不对）；
     * `emptyList()` = **真的读成功且目录为空**。
     *
     * 这两件事以前都返回空列表，结果「重新统计」在权限失效时被当成"目录空了"，
     * 后续 `pruneEvent(keep=空)` 把用户私有副本删光（删除红线①：读失败必须中止整次操作）。
     * 全仓**只允许这一种返回形状**，别再包一层 `?: emptyList()` 把失败抹平
     * （调用方若要"失败就什么也不做"，必须在 `null` 分支明确写出来；`VoiceImporter`
     * 就是失败时直接报"无法读取该文件夹"）。
     */
    fun children(context: Context, treeUri: Uri): List<DocumentEntry>? {
        val treeId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }
            .getOrNull() ?: return null
        val childrenUri = runCatching {
            DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeId)
        }.getOrNull() ?: return null

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val out = ArrayList<DocumentEntry>()
        val cursor: Cursor? = runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)
        }.getOrNull()
        if (cursor == null) {
            // 权限被收回 / 目录不存在时这里就是 null。**这是失败，不是空目录**。
            Log.w(TAG, "query returned null (permission revoked or folder gone)")
            return null
        }
        cursor.use { c ->
            val idIndex = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIndex = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIndex = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            if (idIndex < 0 || nameIndex < 0) return null
            while (c.moveToNext()) {
                val id = c.getString(idIndex)
                val name = c.getString(nameIndex)
                if (id.isNullOrBlank() || name.isNullOrBlank()) continue
                val mime = if (mimeIndex >= 0) c.getString(mimeIndex) else null
                // 子目录直接跳过：它既不是图片，也不该出现在「忽略了 N 个非图片文件」里。
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                val docUri = runCatching {
                    DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                }.getOrNull() ?: continue
                out += DocumentEntry(uri = docUri.toString(), name = name, mimeType = mime)
            }
        }
        return out
    }

    /**
     * 枚举 + 过滤一步到位。
     *
     * @return `null` = 目录读失败（与"空目录"区分，见 [children]）
     */
    fun scan(context: Context, treeUri: Uri, limit: Int = ImageConfig.MAX_FILES): ImageScan? {
        val entries = children(context, treeUri) ?: return null
        return ImageCatalog.scan(entries, limit)
    }
}