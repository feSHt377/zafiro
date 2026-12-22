package com.fesht3.zafiro.app.ui.content

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fesht3.zafiro.app.R
import com.fesht3.zafiro.app.conversation.ConversationFormatter
import com.fesht3.zafiro.app.conversation.ConversationRepo
import com.fesht3.zafiro.app.conversation.ConversationSummary

/** 当前窗口是否启用了平板/宽屏自适应布局（全量侧边栏或紧凑导航栏）。 */
internal val LocalTabletSidebarActive = compositionLocalOf { false }

/** 窗口宽度达到该值（dp）后启用完整侧边栏（含最近会话列表）。 */
internal val TabletSidebarMinWindowWidth = 840.dp

/** 窗口宽度达到该值（dp）后启用紧凑导航栏，适配较窄的横屏浮窗/分屏窗口。 */
internal val TabletRailMinWindowWidth = 600.dp

/** 平板/宽屏侧边栏宽度。 */
internal val TabletSidebarWidth = 280.dp

/** 紧凑导航栏宽度。 */
internal val TabletSidebarCompactWidth = 80.dp

internal enum class TabletLayoutMode { Phone, Rail, Sidebar }

/**
 * 根据应用窗口宽度与设置决定导航布局（Android 窗口尺寸类：<600dp compact、600–839dp medium、≥840dp expanded）。
 * 系统分屏/浮窗（inMultiWindow=true）下还受「浮窗自动横板」开关控制：关闭后仅缩放当前手机布局。
 */
internal fun resolveTabletLayoutMode(
    adaptiveTabletLayout: Boolean,
    floatingWindowAutoLayout: Boolean,
    inMultiWindow: Boolean,
    windowWidthDp: Float,
): TabletLayoutMode {
    if (!adaptiveTabletLayout) return TabletLayoutMode.Phone
    if (inMultiWindow && !floatingWindowAutoLayout) return TabletLayoutMode.Phone
    return when {
        windowWidthDp >= TabletSidebarMinWindowWidth.value -> TabletLayoutMode.Sidebar
        windowWidthDp >= TabletRailMinWindowWidth.value -> TabletLayoutMode.Rail
        else -> TabletLayoutMode.Phone
    }
}

/**
 * 主界面平板/宽屏侧边栏：新对话、最近会话列表、全部对话与设置入口。
 * 只在宽窗口且设置开启时由 ZafiroApp 装配，窄窗口不参与组合。
 */
@Composable
internal fun HomeTabletSidebar(
    activeConversationId: String?,
    activeConversationTitle: String?,
    navigationKey: Any?,
    compact: Boolean = false,
    settingsActive: Boolean,
    onNewConversation: () -> Unit,
    onConversationClick: (String) -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var conversations by remember { mutableStateOf<List<ConversationSummary>>(emptyList()) }
    var isLoaded by remember { mutableStateOf(false) }

    LaunchedEffect(compact, activeConversationId, activeConversationTitle, navigationKey) {
        if (compact) return@LaunchedEffect
        conversations = runCatching { ConversationRepo.listConversations() }.getOrDefault(emptyList())
        isLoaded = true
    }

    Surface(
        modifier = modifier.fillMaxHeight(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        if (compact) {
            CompactSidebarContent(
                settingsActive = settingsActive,
                onNewConversation = onNewConversation,
                onOpenHistory = onOpenHistory,
                onOpenSettings = onOpenSettings,
            )
            return@Surface
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 12.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, top = 14.dp, bottom = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
                Text(
                    text = stringResource(R.string.ui_home_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            SidebarActionRow(
                icon = Icons.Default.Add,
                label = stringResource(R.string.ui_home_menu_new_conversation),
                selected = false,
                prominent = true,
                onClick = onNewConversation,
            )

            Spacer(modifier = Modifier.height(22.dp))

            Text(
                text = stringResource(R.string.ui_sidebar_recent_conversations),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 10.dp, bottom = 6.dp),
            )

            if (conversations.isEmpty()) {
                Text(
                    text = stringResource(
                        if (isLoaded) R.string.ui_conversation_history_empty_title
                        else R.string.ui_conversation_history_loading
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 10.dp, top = 10.dp),
                )
                Spacer(modifier = Modifier.weight(1f))
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    items(items = conversations, key = { it.id }) { conversation ->
                        SidebarConversationRow(
                            conversation = conversation,
                            selected = conversation.id == activeConversationId,
                            onClick = { onConversationClick(conversation.id) },
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
                    .height(1.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            )

            SidebarActionRow(
                icon = Icons.Default.History,
                label = stringResource(R.string.ui_sidebar_all_conversations),
                selected = false,
                onClick = onOpenHistory,
            )
            SidebarActionRow(
                icon = Icons.Default.Settings,
                label = stringResource(R.string.ui_settings_menu_entry),
                selected = settingsActive,
                onClick = onOpenSettings,
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun CompactSidebarContent(
    settingsActive: Boolean,
    onNewConversation: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 10.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = Icons.Default.AutoAwesome,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(26.dp),
        )
        Spacer(modifier = Modifier.height(6.dp))
        CompactSidebarButton(
            icon = Icons.Default.Add,
            label = stringResource(R.string.ui_home_menu_new_conversation),
            prominent = true,
            selected = false,
            onClick = onNewConversation,
        )
        Spacer(modifier = Modifier.weight(1f))
        CompactSidebarButton(
            icon = Icons.Default.History,
            label = stringResource(R.string.ui_sidebar_all_conversations),
            selected = false,
            onClick = onOpenHistory,
        )
        CompactSidebarButton(
            icon = Icons.Default.Settings,
            label = stringResource(R.string.ui_settings_menu_entry),
            selected = settingsActive,
            onClick = onOpenSettings,
        )
    }
}

@Composable
private fun CompactSidebarButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    prominent: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val container = when {
        prominent -> MaterialTheme.colorScheme.primary
        selected -> MaterialTheme.colorScheme.secondaryContainer
        else -> Color.Transparent
    }
    val content = when {
        prominent -> MaterialTheme.colorScheme.onPrimary
        selected -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        modifier = Modifier
            .size(if (prominent) 52.dp else 48.dp)
            .clip(shape)
            .background(container)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = content,
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
private fun SidebarConversationRow(
    conversation: ConversationSummary,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val fallback = stringResource(R.string.ui_conversation_history_untitled)
    val title = ConversationFormatter.sanitizeDisplayTitle(conversation.title).ifBlank { fallback }
    val shape = RoundedCornerShape(12.dp)
    val container = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    val content = if (selected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(container)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.Chat,
            contentDescription = null,
            tint = content.copy(alpha = 0.78f),
            modifier = Modifier.size(17.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SidebarActionRow(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    prominent: Boolean = false,
) {
    val shape = RoundedCornerShape(14.dp)
    val container = when {
        prominent -> MaterialTheme.colorScheme.primary
        selected -> MaterialTheme.colorScheme.secondaryContainer
        else -> Color.Transparent
    }
    val content = when {
        prominent -> MaterialTheme.colorScheme.onPrimary
        selected -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(container)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = if (prominent) 13.dp else 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            style = if (prominent) {
                MaterialTheme.typography.titleSmall
            } else {
                MaterialTheme.typography.bodyMedium
            },
            color = content,
            fontWeight = if (prominent) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
