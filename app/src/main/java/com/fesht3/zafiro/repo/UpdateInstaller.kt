package com.fesht3.zafiro.repo

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.niki914.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import kotlin.coroutines.coroutineContext

/** 应用内更新的下载状态；下载完成后由 UI 直接拉起系统安装器。 */
sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState

    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : UpdateDownloadState

    data class Ready(val apk: File) : UpdateDownloadState

    data object Failed : UpdateDownloadState
}

/**
 * 应用内更新的下载器：把 release 资产里的 APK 下到私有缓存，装完即弃。
 * 下载跑在应用级 scope 上，弹窗被回收（旋转、离开首页）也不会中断。
 */
object UpdateInstaller {
    private const val TAG = "UpdateInstaller"
    private const val APK_MIME = "application/vnd.android.package-archive"
    private const val PROGRESS_STEP_BYTES = 256L * 1024

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val state: StateFlow<UpdateDownloadState> = _state.asStateFlow()

    private var job: Job? = null

    fun start(context: Context, update: UpdateCheckResult) {
        val url = update.apkUrl ?: return
        if (job?.isActive == true) return
        val appContext = context.applicationContext
        val target = apkFile(appContext)
        _state.value = UpdateDownloadState.Downloading(0L, 0L)
        job = scope.launch {
            try {
                _state.value = UpdateDownloadState.Ready(download(url, target))
            } catch (e: CancellationException) {
                throw e // 用户取消：状态已经由 reset() 复位，别再写成失败
            } catch (e: Throwable) {
                Logger.w(TAG, "download failed: ${e.message}")
                _state.value = UpdateDownloadState.Failed
            }
        }
    }

    /** 取消下载并复位（用户点了取消，或关掉了弹窗）。 */
    fun reset() {
        job?.cancel()
        job = null
        _state.value = UpdateDownloadState.Idle
    }

    fun canInstallPackages(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    /** "安装未知应用" 的授权页；授权后系统才允许安装我们自己下载的 APK。 */
    fun installPermissionIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        )

    /** 系统安装器界面：APK 通过 FileProvider 临时授权给它读。 */
    fun installIntent(context: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun apkFile(context: Context): File =
        File(File(context.cacheDir, "updates").apply { mkdirs() }, "zafiro-update.apk")

    private suspend fun download(url: String, target: File): File {
        // 上一版残留（含下坏的文件）先清掉，避免安装器拿到旧包
        target.parentFile?.listFiles()?.forEach { it.delete() }
        val request = Request.Builder().url(url).build()
        try {
            return SharedHttp.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                val body = response.body ?: error("empty body")
                val total = body.contentLength()
                var downloaded = 0L
                var reported = 0L
                target.outputStream().use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            downloaded += read
                            if (downloaded - reported >= PROGRESS_STEP_BYTES) {
                                reported = downloaded
                                _state.value = UpdateDownloadState.Downloading(downloaded, total)
                            }
                        }
                    }
                }
                // 断流时 contentLength 还在，靠它对账，别让安装器去解析半个包
                if (total > 0 && downloaded != total) {
                    error("incomplete download: $downloaded/$total")
                }
                _state.value = UpdateDownloadState.Downloading(downloaded, total)
                target
            }
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }
}
