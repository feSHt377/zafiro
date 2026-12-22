package com.fesht3.zafiro.app.share

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat

/**
 * 系统分享面板送进来的一份内容快照。
 *
 * 图片（[imageUris]）走图片管线；其余任意 MIME 的二进制 / 内容流（[fileUris]）复制成
 * 私有文件后作为文件引用；文本 / 链接（[text]）追加到输入框。
 */
data class IncomingShare(
    val id: Long = System.nanoTime(),
    val imageUris: List<String>,
    val fileUris: List<String>,
    val text: String? = null,
) {
    companion object {
        /**
         * 解析 ACTION_SEND / ACTION_SEND_MULTIPLE 分享 Intent。
         *
         * 流 URI 依次取自 EXTRA_STREAM（单条或 ArrayList）与 ClipData，保序去重；
         * MIME 以 ContentResolver 实际解析结果为准，解析不出（或只是泛化的 octet-stream）
         * 时回落到 intent.type 的 image 前缀。不是分享、或没有任何可分享内容时返回 null。
         */
        fun parse(context: Context, intent: Intent?): IncomingShare? {
            if (intent == null) return null
            val action = intent.action
            if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return null

            val uris = LinkedHashSet<Uri>()
            uris.addAll(streamUris(intent))
            intent.clipData?.let { clipData ->
                for (index in 0 until clipData.itemCount) {
                    clipData.getItemAt(index)?.uri?.let { uris.add(it) }
                }
            }

            val resolver = context.contentResolver
            val intentType = intent.type
            val imageUris = mutableListOf<String>()
            val fileUris = mutableListOf<String>()
            for (uri in uris) {
                val resolvedType = runCatching { resolver.getType(uri) }.getOrNull()
                if (isImageType(resolvedType, intentType)) {
                    imageUris.add(uri.toString())
                } else {
                    fileUris.add(uri.toString())
                }
            }

            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
                ?.toString()
                ?.takeIf { it.isNotBlank() }
            if (imageUris.isEmpty() && fileUris.isEmpty() && text == null) return null
            return IncomingShare(imageUris = imageUris, fileUris = fileUris, text = text)
        }

        private fun streamUris(intent: Intent): List<Uri> {
            val uris = mutableListOf<Uri>()
            runCatching {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            }.getOrNull()?.let { uris.add(it) }
            runCatching {
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            }.getOrNull()?.filterNotNull()?.let { uris.addAll(it) }
            return uris
        }

        private fun isImageType(resolvedType: String?, intentType: String?): Boolean {
            val resolved = resolvedType?.lowercase()
            if (resolved?.startsWith("image/") == true) return true
            val typeUnknown = resolved.isNullOrBlank() ||
                resolved == "application/octet-stream" ||
                resolved == "*/*"
            return typeUnknown && intentType?.lowercase()?.startsWith("image/") == true
        }
    }
}
