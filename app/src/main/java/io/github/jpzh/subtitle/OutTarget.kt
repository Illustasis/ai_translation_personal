package io.github.jpzh.subtitle

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import io.github.jpzh.Prefs

/**
 * 输出位置：优先写用户选定的文件夹（SAF），没选就退到 Download/JpZhSub。
 */
object OutTarget {

    const val FALLBACK_DIR = "Download/JpZhSub"

    fun label(): String {
        val name = Prefs.outTreeName
        return if (name.isNotBlank()) name else FALLBACK_DIR
    }

    fun save(context: Context, fileName: String, mime: String, bytes: ByteArray): String {
        val treeStr = Prefs.outTreeUri
        if (treeStr.isNotBlank()) {
            try {
                return saveToTree(context, Uri.parse(treeStr), fileName, mime, bytes)
            } catch (_: Throwable) {
                // 授权失效或文件夹被删，退回默认目录
            }
        }
        return saveToDownload(context, fileName, mime, bytes)
    }

    private fun saveToTree(context: Context, tree: Uri, name: String, mime: String, bytes: ByteArray): String {
        val resolver = context.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree)
        )
        val doc = DocumentsContract.createDocument(resolver, parent, mime, name)
            ?: throw IllegalStateException("目标文件夹建不了文件")
        resolver.openOutputStream(doc)?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: throw IllegalStateException("目标文件夹打不开输出流")
        return "${label()}/$name"
    }

    private fun saveToDownload(context: Context, name: String, mime: String, bytes: ByteArray): String {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/JpZhSub")
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("建不了文件")
        resolver.openOutputStream(uri)?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: throw IllegalStateException("打不开输出流")
        return "$FALLBACK_DIR/$name"
    }

    /** 从 tree 的 documentId 里抠一个能看的名字，例如 "primary:Movies/Anime" -> "Movies/Anime" */
    fun readableTreeName(tree: Uri): String {
        val id = DocumentsContract.getTreeDocumentId(tree)
        val path = id.substringAfter(':', id)
        return if (path.isBlank() || path == "/") "所选文件夹" else path.trimStart('/')
    }
}
