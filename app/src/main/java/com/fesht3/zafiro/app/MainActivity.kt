package com.fesht3.zafiro.app

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.mutableStateOf
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.lifecycleScope
import com.niki914.logging.Logger
import com.fesht3.zafiro.app.share.IncomingShare
import com.fesht3.zafiro.app.ui.ZafiroApp
import com.fesht3.zafiro.app.ui.model.AppLaunchDecision
import com.fesht3.zafiro.app.ui.model.ThemeController
import com.fesht3.zafiro.api.AgentControl
import com.fesht3.zafiro.api.model.isRunning
import com.fesht3.zafiro.business.application.ApplicationService
import com.fesht3.zafiro.repo.XRepo
import com.fesht3.zafiro.service.requireService
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

// tag:niki914 | tag:nexus-x-log | message:niki914 | message:nexus-x-log
class MainActivity : AppCompatActivity() {
    /** 待消费的分享内容；ZafiroApp 读它并经 onIncomingShareConsumed 回执清空。 */
    private val pendingShare = mutableStateOf<IncomingShare?>(null)
    private val inMultiWindow = mutableStateOf(false)

    private fun applyLanguageTag(tag: String) {
        // 始终显式设置：空 tag = 清除应用内语言，回落系统；否则用户指定优先
        AppCompatDelegate.setApplicationLocales(
            if (tag.isBlank()) {
                LocaleListCompat.getEmptyLocaleList()
            } else {
                LocaleListCompat.forLanguageTags(tag)
            },
        )
    }

    // launcher 必须在 STARTED 前注册：MainActivity 预注册 → ApplicationService 持有结果路由
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        requireService<ApplicationService>().onRuntimePermissionResult(granted)
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        inMultiWindow.value = isInMultiWindowMode
        // 只在冷启动解析：重建（配置变化等）沿用已消费状态，不重复投递同一份分享
        if (savedInstanceState == null) {
            pendingShare.value = IncomingShare.parse(this, intent)
        }
        enableEdgeToEdge()

        // launcher 必须在 STARTED 前注册：预注册后装进 ApplicationService
        requireService<ApplicationService>()
            .installPermissionLauncher(permissionLauncher)
        val startupAssistantUi = resolveStartupAssistantUi()
        val launchDecision = runBlocking {
            val decision = AppLaunchDecision.resolve(startupAssistantUi)
            // 同步读主题偏好：深色模式冷启动首帧不能闪白
            ThemeController.load()
            // 回填型设置 flow 的冷启动回填（首帧真值，防“进设置页才生效”类 bug）
            runCatching { XRepo.hydrateSettings() }
                .onFailure { Logger.w("niki914_zafiro_Main", "hydrate failed ${it.message}") }
            decision
        }
        applyLanguageTag(launchDecision.languageTag)

        setContent {
            ZafiroApp(
                startupAssistantUi = startupAssistantUi,
                launchDecision = launchDecision,
                incomingShare = pendingShare.value,
                inMultiWindow = inMultiWindow.value,
                onIncomingShareConsumed = { id ->
                    if (pendingShare.value?.id == id) pendingShare.value = null
                },
            )
        }
        observeKeepScreenOn()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 应用已在前台/后台时再次分享：用新内容替换待消费槽
        pendingShare.value = IncomingShare.parse(this, intent)
    }

    override fun onMultiWindowModeChanged(isInMultiWindow: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindow, newConfig)
        inMultiWindow.value = isInMultiWindow
    }

    /**
     * Keep Alive：设置开关 && 回合进行中 → FLAG_KEEP_SCREEN_ON。
     * flag 只在 Activity 可见时生效，回桌面/锁屏自动失效，无泄漏风险。
     */
    private fun observeKeepScreenOn() {
        lifecycleScope.launch {
            // 设置初值：读盘失败按开启兑底（默认开）
            runCatching { XRepo.keepScreenOn() }
            val agentControl = requireService<AgentControl>()
            combine(
                XRepo.keepScreenOnSetting,
                agentControl.status,
            ) { settingOn, status -> settingOn && status.isRunning }
                .collect { keepOn ->
                    if (keepOn) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }
        }
    }

    override fun onResume() {
        super.onResume()
        // 前台跟踪由 ApplicationService 经 lifecycle callbacks 自动维护，无需手动转发
    }
}
