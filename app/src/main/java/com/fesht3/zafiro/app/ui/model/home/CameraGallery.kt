package com.fesht3.zafiro.app.ui.model.home

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.niki914.logging.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "CameraGallery"

/** 相机照片在相册里的子目录（Pictures/Zafiro）。 */
private const val ALBUM_NAME = "Zafiro"

/**
 * 把相机拍下的原图保存到系统相册，返回是否已写入。
 *
 * Q+ 走 MediaStore（scoped storage：插入自己的记录无需存储权限）；Q 以下直接写公共
 * Pictures 目录并通知媒体扫描，需要写外置存储权限（没有权限返回 false）。
 * 保存相册是附加动作：失败只记日志，不打断附件链路。
 */
internal suspend fun saveCameraCaptureToGallery(context: Context, source: File): Boolean =
    withContext(Dispatchers.IO) {
        if (!source.isFile || source.length() == 0L) return@withContext false
        val displayName = "Zafiro_${System.currentTimeMillis()}.jpg"
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                insertIntoMediaStore(context, source, displayName)
            } else {
                writeLegacyPictures(context, source, displayName)
            }
        }.onFailure {
            Logger.w(TAG, "save camera capture failed error=${it.message}")
        }.getOrDefault(false)
    }

private fun insertIntoMediaStore(context: Context, source: File, displayName: String): Boolean {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM_NAME")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val uri = resolver.insert(collection, values) ?: return false
    return try {
        val output = resolver.openOutputStream(uri) ?: error("openOutputStream returned null")
        output.use { out ->
            source.inputStream().use { input -> input.copyTo(out) }
        }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        true
    } catch (e: Throwable) {
        runCatching { resolver.delete(uri, null, null) }
        throw e
    }
}

private fun writeLegacyPictures(context: Context, source: File, displayName: String): Boolean {
    val granted = context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
        PackageManager.PERMISSION_GRANTED
    if (!granted) return false
    val dir = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
        ALBUM_NAME,
    )
    if (!dir.exists() && !dir.mkdirs()) return false
    val dest = File(dir, displayName)
    source.copyTo(dest, overwrite = true)
    MediaScannerConnection.scanFile(
        context,
        arrayOf(dest.absolutePath),
        arrayOf("image/jpeg"),
        null,
    )
    return true
}
