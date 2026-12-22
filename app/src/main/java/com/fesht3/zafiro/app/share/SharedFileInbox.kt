package com.fesht3.zafiro.app.share

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 分享进来的非图片内容流 → 应用私有持久目录 `filesDir/shared_inbox/` 下的真实文件。
 *
 * 外部 URI 的临时读授权只在本次分享的 Activity 生命周期内有效，复制一份之后
 * agent 才能长期读取；文件名保留 provider 给出的显示名，冲突时追加序号。
 */
internal object SharedFileInbox {
    private const val DIRECTORY_NAME = "shared_inbox"
    private const val FALLBACK_NAME = "shared_file"
    private const val MAX_NAME_LENGTH = 120
    private const val MAX_EXTENSION_LENGTH = 16
    private const val ILLEGAL_NAME_CHARS = "\\/:*?\"<>|"

    /**
     * 读取 [uriString] 并落盘。I/O 全在 [Dispatchers.IO] 上执行；
     * 打不开或复制失败时抛异常，由调用方回吐 [com.fesht3.zafiro.app.ui.model.home.HomeChatEffect.FileAttachFailed]。
     */
    suspend fun import(context: Context, uriString: String): File = withContext(Dispatchers.IO) {
        val uri = Uri.parse(uriString)
        val resolver = context.contentResolver
        val inboxDir = File(context.filesDir, DIRECTORY_NAME)
        if (!inboxDir.isDirectory && !inboxDir.mkdirs() && !inboxDir.isDirectory) {
            throw IOException("shared inbox unavailable: ${inboxDir.absolutePath}")
        }
        val displayName = sanitizeDisplayName(resolveDisplayName(resolver, uri))
        val target = createUniqueFile(inboxDir, displayName)
        try {
            val input = resolver.openInputStream(uri)
                ?: throw IOException("no input stream for $uri")
            input.use { source ->
                target.outputStream().use { sink -> source.copyTo(sink) }
            }
            target
        } catch (throwable: Throwable) {
            target.delete()
            throw throwable
        }
    }

    private fun resolveDisplayName(resolver: ContentResolver, uri: Uri): String? {
        val queried = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0 && cursor.moveToFirst() && !cursor.isNull(column)) {
                    cursor.getString(column)
                } else {
                    null
                }
            }
        }.getOrNull()
        return queried?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')
    }

    /** 只保留单个路径段：去掉控制字符与路径分隔符等危险字符，避免逃出 shared_inbox。 */
    internal fun sanitizeDisplayName(raw: String?): String {
        val replaced = buildString {
            raw.orEmpty().forEach { ch ->
                append(if (ch.isISOControl() || ch in ILLEGAL_NAME_CHARS) '_' else ch)
            }
        }.trim()
        var name = if (replaced.isEmpty() || replaced.all { it == '.' }) FALLBACK_NAME else replaced
        if (name.length > MAX_NAME_LENGTH) {
            val dot = name.lastIndexOf('.')
            val extension = if (dot > 0 && name.length - dot <= MAX_EXTENSION_LENGTH) {
                name.substring(dot)
            } else {
                ""
            }
            name = name.substring(0, MAX_NAME_LENGTH - extension.length).trimEnd() + extension
        }
        return name.ifBlank { FALLBACK_NAME }
    }

    /** 用 createNewFile 原子占位，同名时在扩展名前追加 ` (n)`。 */
    private fun createUniqueFile(dir: File, name: String): File {
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var index = 0
        while (true) {
            val candidate = File(dir, if (index == 0) name else "$base ($index)$extension")
            if (candidate.createNewFile()) return candidate
            index++
        }
    }
}
