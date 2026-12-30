package you.deepfuck.shortvideo.ui.dualtrack

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import you.deepfuck.shortvideo.BuildConfig
import you.deepfuck.shortvideo.data.TvBoxSubscription
import you.deepfuck.shortvideo.data.V1MediaSource
import you.deepfuck.shortvideo.data.V1PreflightResult
import you.deepfuck.shortvideo.data.V1ThemeMode

@Composable
internal fun SettingsScreen(
    theme: V1ThemeMode,
    sources: List<V1MediaSource>,
    subscriptions: List<TvBoxSubscription> = emptyList(),
    syncingSubscriptions: Boolean = false,
    syncingSubscriptionUrls: Set<String> = emptySet(),
    busySourceIds: Set<String>,
    pingingAll: Boolean,
    onToggleTheme: () -> Unit,
    onPingAll: () -> Unit,
    onRefreshAllSubscriptions: () -> Unit = {},
    onRefreshSubscription: (String) -> Unit = {},
    onRemoveSubscription: (TvBoxSubscription) -> Unit = {},
    onOpenAddSource: () -> Unit,
    onOpenEditSource: (V1MediaSource) -> Unit,
    onToggleSourceEnabled: (V1MediaSource, Boolean) -> Unit,
    onDeleteSource: (V1MediaSource) -> Unit,
    onRestoreBundledSources: () -> Unit,
    onCheckUpdate: () -> Unit,
    onClearCaches: () -> Unit,
    onOpenRuntimeLogs: () -> Unit,
    onOpenBackup: () -> Unit = {},
    cloudMultiRangeEnabled: Boolean = false,
    onToggleCloudMultiRange: (Boolean) -> Unit = {},
    motionSkinEnabled: Boolean = false,
    onToggleMotionSkin: (Boolean) -> Unit = {},
) {
    val colors = LocalDualTrackColors.current
    val motionSkin = LocalMotionSkin.current
    var activeSettingsTab by remember { mutableStateOf(0) } // 0 = 片源管理, 1 = 通用设置

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "设置与片源",
                color = colors.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp)
                .height(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.bgPanel)
                .padding(4.dp),
        ) {
            val segWidth = maxWidth / 2
            val sliderOffset by animateDpAsState(
                targetValue = if (activeSettingsTab == 0) 0.dp else segWidth,
                animationSpec = if (motionSkin.enabled) {
                    spring(dampingRatio = motionSkin.bounceDampingRatio, stiffness = motionSkin.bounceStiffness)
                } else {
                    spring(dampingRatio = 0.72f, stiffness = 520f)
                },
                label = "settings_seg_slider",
            )
            Box(
                modifier = Modifier
                    .offset(x = sliderOffset)
                    .width(segWidth)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(7.dp))
                    .background(colors.bgCard),
            )
            Row(modifier = Modifier.fillMaxSize()) {
                listOf("片源管理 (${sources.size})", "通用设置").forEachIndexed { idx, label ->
                    val selected = activeSettingsTab == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(7.dp))
                            .clickable { activeSettingsTab = idx },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            color = if (selected) colors.textPrimary else colors.textSecondary,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        LazyColumn(
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (activeSettingsTab == 0) {
                if (subscriptions.isNotEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.bgCard)
                                .border(1.dp, colors.borderSubtle, RoundedCornerShape(10.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "已订阅链接 (${subscriptions.size})",
                                    color = colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = if (syncingSubscriptions) "同步中..." else "全部刷新",
                                    color = if (syncingSubscriptions) colors.textTertiary else colors.accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable(enabled = !syncingSubscriptions, onClick = onRefreshAllSubscriptions)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            subscriptions.forEachIndexed { idx, sub ->
                                if (idx > 0) HorizontalDivider(color = colors.borderSubtle)
                                val rowSyncing = syncingSubscriptions || sub.url in syncingSubscriptionUrls
                                SubscriptionListRow(
                                    subscription = sub,
                                    syncing = rowSyncing,
                                    onRefresh = { onRefreshSubscription(sub.url) },
                                    onDelete = { onRemoveSubscription(sub) },
                                )
                            }
                        }
                    }
                }

                // Sources header + list
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "已配置片源 (${sources.size})",
                            color = colors.textSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (subscriptions.isNotEmpty()) {
                                IconButton(
                                    onClick = onRefreshAllSubscriptions,
                                    enabled = !syncingSubscriptions,
                                ) {
                                    if (syncingSubscriptions) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            color = colors.accent,
                                            strokeWidth = 2.dp,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Outlined.Sync,
                                            contentDescription = "刷新订阅",
                                            tint = colors.textPrimary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                            IconButton(onClick = onPingAll, enabled = !pingingAll) {
                                if (pingingAll) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = colors.accent,
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.Speed,
                                        contentDescription = "全源测速",
                                        tint = colors.textPrimary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            IconButton(onClick = onOpenAddSource) {
                                Icon(
                                    imageVector = Icons.Outlined.Add,
                                    contentDescription = "新增片源",
                                    tint = colors.accent,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }
                }

                if (sources.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.bgCard)
                                .border(1.dp, colors.borderSubtle, RoundedCornerShape(10.dp))
                                .padding(18.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("暂无配置片源，点击右上角 + 添加 AList、Emby 或 TVBox 源", color = colors.textSecondary, fontSize = 12.sp)
                        }
                    }
                } else {
                    items(sources.distinctBy { it.id }, key = { it.id }) { src ->
                        SourceListRow(
                            source = src,
                            busy = src.id in busySourceIds,
                            onToggleEnabled = { onToggleSourceEnabled(src, it) },
                            onEdit = { onOpenEditSource(src) },
                            onDelete = { onDeleteSource(src) },
                        )
                    }
                }
            } else {
                // General Preferences & Maintenance
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.bgCard)
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(12.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "外观与播放",
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onToggleTheme)
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = if (theme == V1ThemeMode.DARK) Icons.Outlined.DarkMode else Icons.Outlined.LightMode,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = if (theme == V1ThemeMode.DARK) "深色极夜模式" else "浅色纸墨模式",
                                    color = colors.textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            Text(
                                text = "切换",
                                color = colors.accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        HorizontalDivider(color = colors.borderSubtle)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "动效皮肤（丝滑模式）",
                                    color = colors.textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = if (motionSkinEnabled) {
                                        "当前：原地虚化悬浮面板、微弹触感与丝滑转场（左右滑可快速切换片源与栏目）"
                                    } else {
                                        "当前：默认轻量模式（零额外动画层，随时可一键切换）"
                                    },
                                    color = colors.textSecondary,
                                    fontSize = 11.sp,
                                )
                            }
                            Switch(
                                checked = motionSkinEnabled,
                                onCheckedChange = onToggleMotionSkin,
                            )
                        }
                        HorizontalDivider(color = colors.borderSubtle)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "网盘多线程分片加速",
                                    color = colors.textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = if (cloudMultiRangeEnabled) {
                                        "当前：6 路并发分片（适合低延迟直链，高延迟或限流网盘建议关闭）"
                                    } else {
                                        "当前：原生 HTTP/2 单条长连接 + 302 缓存 + 128MB 缓冲（推荐）"
                                    },
                                    color = colors.textSecondary,
                                    fontSize = 11.sp,
                                )
                            }
                            Switch(
                                checked = cloudMultiRangeEnabled,
                                onCheckedChange = onToggleCloudMultiRange,
                            )
                        }
                    }
                }

                // App updates & maintenance
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.bgCard)
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(12.dp)),
                    ) {
                        SettingsActionRow(
                            icon = Icons.Outlined.RestartAlt,
                            title = "恢复默认 TVBox 片源",
                            subtitle = "重置应用内置 5 个默认片源（保留你的 Emby 与 AList 配置）",
                            onClick = onRestoreBundledSources,
                        )
                    HorizontalDivider(color = colors.borderSubtle)
                    SettingsActionRow(
                        icon = Icons.Outlined.SystemUpdate,
                        title = "检查应用更新",
                        subtitle = "当前版本 v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                        onClick = onCheckUpdate,
                    )
                    HorizontalDivider(color = colors.borderSubtle)
                    SettingsActionRow(
                        icon = Icons.Outlined.CleaningServices,
                        title = "清除本地缓存",
                        subtitle = "清理本地片源索引、Media3 视频分段与封面缓存",
                        onClick = onClearCaches,
                    )
                    HorizontalDivider(color = colors.borderSubtle)
                    SettingsActionRow(
                        icon = Icons.Outlined.Backup,
                        title = "全量配置备份与恢复",
                        subtitle = "一键导出/导入全部片源、收藏与观看历史",
                        onClick = onOpenBackup,
                    )
                    HorizontalDivider(color = colors.borderSubtle)
                        SettingsActionRow(
                            icon = Icons.Outlined.BugReport,
                            title = "播放诊断日志",
                            subtitle = "查看起播分段耗时、网速与异常日志，支持一键复制",
                            onClick = onOpenRuntimeLogs,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceListRow(
    source: V1MediaSource,
    busy: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    val isAlist = source.provider == "alist" || source.provider == "openlist"
    val isFeed = source.provider == "tvbox" && source.layout == "feed"
    val circuitNote = when {
        source.circuitState == "OPEN" -> "已熔断"
        source.circuitState == "HALF-OPEN" -> "半开探测"
        source.latencyMs != null -> "${source.latencyMs}ms"
        else -> "未测速"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.bgCard)
            .border(1.dp, colors.borderSubtle, RoundedCornerShape(10.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                HealthDot(source.health)
                Text(
                    text = source.name,
                    color = colors.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(
                            when {
                                isAlist || isFeed -> colors.accentSoft
                                source.provider == "emby" -> colors.warnSoft
                                else -> colors.okSoft
                            },
                        )
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = when {
                            isAlist -> "AList"
                            source.provider == "emby" -> "Emby"
                            isFeed -> "短视频"
                            else -> "TVBox"
                        },
                        color = when {
                            isAlist || isFeed -> colors.accent
                            source.provider == "emby" -> colors.warn
                            else -> colors.ok
                        },
                        fontSize = 10.sp,
                    )
                }
            }

            Switch(
                checked = source.enabled,
                enabled = !busy,
                onCheckedChange = onToggleEnabled,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${if (isFeed) "TVBox · 短视频流" else source.protocol} · $circuitNote · ${source.quality}",
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                )
                Text(
                    text = source.baseUrl,
                    color = colors.textTertiary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row {
                IconButton(onClick = onEdit, enabled = !busy, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = "编辑",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onDelete, enabled = !busy, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "删除",
                        tint = if (busy) colors.textTertiary else colors.danger,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SubscriptionListRow(
    subscription: TvBoxSubscription,
    syncing: Boolean,
    onRefresh: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    val syncLabel = remember(subscription.lastSyncedAtMs) {
        formatRelativeSyncTime(subscription.lastSyncedAtMs)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = subscription.name.ifBlank { subscription.url },
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.accentSoft)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = "${subscription.siteCount} 源",
                        color = colors.accent,
                        fontSize = 10.sp,
                    )
                }
            }
            Text(
                text = "$syncLabel · ${subscription.url}",
                color = colors.textTertiary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = onRefresh,
                enabled = !syncing,
                modifier = Modifier.size(32.dp),
            ) {
                if (syncing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        color = colors.accent,
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Sync,
                        contentDescription = "刷新此订阅",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
            IconButton(
                onClick = onDelete,
                enabled = !syncing,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = "移除订阅",
                    tint = if (syncing) colors.textTertiary else colors.danger,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
}

private fun formatRelativeSyncTime(syncedAtMs: Long): String {
    if (syncedAtMs <= 0L) return "未同步"
    val diffSec = ((System.currentTimeMillis() - syncedAtMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "刚刚同步"
        diffSec < 3600L -> "${diffSec / 60L} 分钟前"
        diffSec < 86_400L -> "${diffSec / 3600L} 小时前"
        else -> "${diffSec / 86_400L} 天前"
    }
}

@Composable
private fun SettingsActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (danger) colors.danger else colors.textSecondary,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (danger) colors.danger else colors.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = subtitle,
                color = colors.textTertiary,
                fontSize = 11.sp,
            )
        }
    }
}

@Composable
internal fun SourceEditorDialog(
    open: Boolean,
    editingSource: V1MediaSource?,
    saving: Boolean,
    preflighting: Boolean,
    preflightResult: V1PreflightResult?,
    onDismiss: () -> Unit,
    onPreflight: (
        provider: String,
        baseUrl: String,
        rootPath: String,
        token: String,
        username: String,
        password: String,
        anonymous: Boolean,
        scheme: String,
        host: String,
        portText: String,
        sourceId: String?,
    ) -> Unit,
    onSave: (
        sourceId: String?,
        name: String,
        provider: String,
        baseUrl: String,
        rootPath: String,
        quality: String,
        token: String,
        username: String,
        password: String,
        anonymous: Boolean,
        enabled: Boolean,
        scheme: String,
        host: String,
        portText: String,
        layout: String?,
    ) -> Unit,
    onImportJson: (String) -> Unit,
    onExportSource: (V1MediaSource) -> String,
    onToast: (String) -> Unit,
) {
    if (!open) return
    val colors = LocalDualTrackColors.current
    val context = LocalContext.current
    val isEdit = editingSource != null

    var importTab by remember(editingSource) { mutableStateOf(false) }
    var importJsonText by remember(editingSource) { mutableStateOf("") }

    var provider by remember(editingSource) { mutableStateOf(editingSource?.provider ?: "alist") }
    var name by remember(editingSource) { mutableStateOf(editingSource?.name ?: "") }
    var baseUrl by remember(editingSource) { mutableStateOf(editingSource?.baseUrl ?: "") }
    var scheme by remember(editingSource) { mutableStateOf(editingSource?.scheme ?: "http") }
    var host by remember(editingSource) { mutableStateOf(editingSource?.host ?: "") }
    var portText by remember(editingSource) {
        mutableStateOf(
            if (editingSource?.provider == "emby") {
                editingSource.port?.toString() ?: ""
            } else {
                "8096"
            },
        )
    }
    var portManuallyEdited by remember(editingSource) { mutableStateOf(editingSource != null) }
    var rootPath by remember(editingSource) { mutableStateOf(editingSource?.rootPath ?: "/") }
    var quality by remember(editingSource) { mutableStateOf(editingSource?.quality ?: "自动") }
    var token by remember(editingSource) { mutableStateOf("") }
    var username by remember(editingSource) { mutableStateOf(editingSource?.username ?: "") }
    var password by remember(editingSource) { mutableStateOf("") }
    var passwordVisible by remember(editingSource) { mutableStateOf(false) }
    var anonymous by remember(editingSource) { mutableStateOf(editingSource?.anonymous ?: true) }
    var enabled by remember(editingSource) { mutableStateOf(editingSource?.enabled ?: true) }
    var layout by remember(editingSource) {
        mutableStateOf(
            when (editingSource?.layout) {
                "feed" -> "feed"
                "live" -> "live"
                else -> "grid"
            },
        )
    }

    val canSubmitCurrentForm = if (provider == "emby") {
        host.isNotBlank() && username.isNotBlank()
    } else {
        baseUrl.isNotBlank()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgCard,
        title = {
            Text(
                text = if (isEdit) "编辑片源" else "新增片源",
                color = colors.textPrimary,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!isEdit) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(false to "单源配置", true to "批量导入 JSON").forEach { (tabVal, label) ->
                            val active = importTab == tabVal
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (active) colors.accentSoft else colors.bgPanel)
                                    .border(
                                        1.dp,
                                        if (active) colors.accentBorder else colors.borderSubtle,
                                        RoundedCornerShape(8.dp),
                                    )
                                    .clickable { importTab = tabVal }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    color = if (active) colors.accent else colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }

                if (importTab && !isEdit) {
                    Text(
                        text = "支持标准 TVBox JSON（含 sites）、订阅链接 URL、Base64/Hex 或本应用导出 JSON：",
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                    )
                    OutlinedTextField(
                        value = importJsonText,
                        onValueChange = { importJsonText = it },
                        minLines = 5,
                        maxLines = 8,
                        placeholder = { Text("https://... 或 {\"sites\": [...]} 或 {\"sources\": [...]}") },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.borderSubtle,
                            focusedTextColor = colors.textPrimary,
                            unfocusedTextColor = colors.textPrimary,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("alist" to "AList 302", "emby" to "Emby 服", "tvbox" to "TVBox CMS").forEach { (pKey, pLabel) ->
                            val active = provider == pKey || (pKey == "alist" && provider == "openlist")
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (active) colors.accentSoft else colors.bgPanel)
                                    .border(
                                        1.dp,
                                        if (active) colors.accentBorder else colors.borderSubtle,
                                        RoundedCornerShape(8.dp),
                                    )
                                    .clickable {
                                        provider = pKey
                                        if (pKey == "emby" && !portManuallyEdited && portText.isBlank()) {
                                            portText = if (scheme == "https") "8920" else "8096"
                                        }
                                    }
                                    .padding(vertical = 7.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = pLabel,
                                    color = if (active) colors.accent else colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text(if (provider == "emby") "片源名称（可选，留空自动用服务器名）" else "片源名称") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (provider == "emby") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            listOf("http" to "HTTP", "https" to "HTTPS").forEach { (sKey, sLabel) ->
                                val active = scheme.equals(sKey, ignoreCase = true)
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (active) colors.accentSoft else colors.bgPanel)
                                        .border(
                                            1.dp,
                                            if (active) colors.accentBorder else colors.borderSubtle,
                                            RoundedCornerShape(8.dp),
                                        )
                                        .clickable {
                                            scheme = sKey
                                            if (!portManuallyEdited) {
                                                portText = if (sKey == "https") "8920" else "8096"
                                            }
                                        }
                                        .padding(horizontal = 12.dp, vertical = 14.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = sLabel,
                                        color = if (active) colors.accent else colors.textSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = portText,
                                onValueChange = { input ->
                                    portManuallyEdited = true
                                    portText = input.filter { it.isDigit() }.take(5)
                                },
                                singleLine = true,
                                label = { Text("端口（可留空）") },
                                placeholder = { Text(if (scheme == "https") "8920 / 443" else "8096 / 80") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f),
                            )
                        }
                        OutlinedTextField(
                            value = host,
                            onValueChange = { host = it },
                            singleLine = true,
                            label = { Text("服务器地址（IP 或域名）") },
                            placeholder = { Text("例如 192.168.1.10 或 emby.example.com") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = username,
                            onValueChange = { username = it },
                            singleLine = true,
                            label = { Text("用户名") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            singleLine = true,
                            label = { Text(if (isEdit) "密码（留空保持原密码）" else "密码（免密账号可留空）") },
                            visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                    Icon(
                                        imageVector = if (passwordVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                        contentDescription = if (passwordVisible) "隐藏密码" else "显示密码",
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("启用此片源", color = colors.textSecondary, fontSize = 12.sp)
                            Switch(checked = enabled, onCheckedChange = { enabled = it })
                        }
                    } else {
                        OutlinedTextField(
                            value = baseUrl,
                            onValueChange = { baseUrl = it },
                            singleLine = true,
                            label = { Text(if (provider == "tvbox") "CMS API / 订阅地址" else "AList 站点地址") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (provider != "tvbox") {
                            OutlinedTextField(
                                value = rootPath,
                                onValueChange = { rootPath = it },
                                singleLine = true,
                                label = { Text("根目录路径") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = token,
                                onValueChange = {
                                    token = it
                                    if (it.isNotBlank()) anonymous = false
                                },
                                singleLine = true,
                                label = { Text(if (isEdit) "AList Token（留空保持原有，仅存本机）" else "AList Token（可选，仅存本机直连）") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = username,
                                    onValueChange = {
                                        username = it
                                        if (it.isNotBlank()) anonymous = false
                                    },
                                    singleLine = true,
                                    label = { Text("用户名（可选）") },
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = password,
                                    onValueChange = {
                                        password = it
                                        if (it.isNotBlank()) anonymous = false
                                    },
                                    singleLine = true,
                                    label = { Text("密码（可选）") },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "展示形态",
                                    color = colors.textSecondary,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(end = 4.dp),
                                )
                                listOf("grid" to "电影墙", "feed" to "短视频流", "live" to "直播流").forEach { (lKey, lLabel) ->
                                    val active = layout == lKey
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (active) colors.accentSoft else colors.bgPanel)
                                            .border(
                                                1.dp,
                                                if (active) colors.accentBorder else colors.borderSubtle,
                                                RoundedCornerShape(8.dp),
                                            )
                                            .clickable { layout = lKey }
                                            .padding(vertical = 7.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = lLabel,
                                            color = if (active) colors.accent else colors.textSecondary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("启用此片源", color = colors.textSecondary, fontSize = 12.sp)
                                Switch(checked = enabled, onCheckedChange = { enabled = it })
                            }
                        }
                    }
                    OutlinedTextField(
                        value = quality,
                        onValueChange = { quality = it },
                        singleLine = true,
                        label = { Text("画质标签（如 自动 / 4K / 1080P）") },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = {
                                val effectiveAnon = anonymous && token.isBlank() && username.isBlank() && password.isBlank()
                                onPreflight(
                                    provider,
                                    baseUrl,
                                    rootPath,
                                    token,
                                    username,
                                    password,
                                    effectiveAnon,
                                    scheme,
                                    host,
                                    portText,
                                    editingSource?.id,
                                )
                            },
                            enabled = !preflighting && canSubmitCurrentForm,
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            if (preflighting) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(6.dp))
                            }
                            Text("连通性预检", fontSize = 12.sp)
                        }

                        if (editingSource != null) {
                            TextButton(
                                onClick = {
                                    val exported = onExportSource(editingSource)
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("media-source", exported))
                                    onToast("已复制脱敏配置 JSON（不含凭据）")
                                },
                            ) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("导出配置", fontSize = 12.sp)
                            }
                        }
                    }

                    preflightResult?.let { res ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (res.ok) colors.okSoft else colors.dangerSoft)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = if (res.ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                                contentDescription = null,
                                tint = if (res.ok) colors.ok else colors.danger,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = if (res.ok) "预检通过 · ${res.latencyMs}ms · ${res.detail}" else "预检失败：${res.detail}",
                                color = if (res.ok) colors.ok else colors.danger,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (importTab && !isEdit) {
                        onImportJson(importJsonText)
                    } else {
                        val effectiveAnon = anonymous && token.isBlank() && username.isBlank() && password.isBlank()
                        val resolvedName = if (provider == "emby") name else name.ifBlank { "未命名源" }
                        onSave(
                            editingSource?.id,
                            resolvedName,
                            provider,
                            baseUrl,
                            rootPath,
                            quality,
                            token,
                            username,
                            password,
                            effectiveAnon,
                            enabled,
                            scheme,
                            host,
                            portText,
                            if (provider == "tvbox") layout else null,
                        )
                    }
                },
                enabled = !saving && (if (importTab && !isEdit) importJsonText.isNotBlank() else canSubmitCurrentForm),
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.textOnAccent,
                ),
            ) {
                Text(if (saving) "保存中..." else if (importTab && !isEdit) "导入" else "保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = colors.textSecondary)
            }
        },
    )
}

private val PLAYBACK_LOG_EVENTS = listOf(
    "play_info_resolved",
    "startup_302",
    "startup_head_open",
    "startup_tail_seek",
    "player_first_frame",
    "player_prepare",
    "player_pwr_changed",
    "player_suppressed",
    "player_autoplay_recover",
    "player_error",
    "stream_redirect_retry",
)

@Composable
internal fun RuntimeLogsDialog(
    open: Boolean,
    rawLogText: String,
    onRefresh: () -> Unit,
    onClear: () -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!open) return
    val colors = LocalDualTrackColors.current
    val context = LocalContext.current
    var onlyPlaybackMetrics by remember { mutableStateOf(true) }

    val displayText = remember(rawLogText, onlyPlaybackMetrics) {
        val lines = rawLogText.lineSequence()
            .map { it.trimEnd() }
            .filter { it.isNotBlank() }
            .toList()
        val filtered = if (onlyPlaybackMetrics) {
            lines.filter { line -> PLAYBACK_LOG_EVENTS.any { event -> line.contains(event) } }
        } else {
            lines
        }
        filtered.asReversed().joinToString("\n")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgCard,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textPrimary,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("播放诊断日志", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                TextButton(onClick = onRefresh) {
                    Text("刷新", color = colors.accent, fontSize = 12.sp)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        true to "仅看播放耗时",
                        false to "全部日志",
                    ).forEach { (metricsOnly, label) ->
                        val selected = onlyPlaybackMetrics == metricsOnly
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) colors.accentSoft else colors.bgCard)
                                .border(1.dp, if (selected) colors.accent else colors.borderSubtle, RoundedCornerShape(8.dp))
                                .clickable { onlyPlaybackMetrics = metricsOnly }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                color = if (selected) colors.accent else colors.textSecondary,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.bgCard)
                        .border(1.dp, colors.borderSubtle, RoundedCornerShape(8.dp))
                        .padding(10.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    SelectionContainer {
                        Text(
                            text = displayText.ifBlank {
                                if (onlyPlaybackMetrics) "暂无播放耗时记录，播放一部视频后再来查看" else "暂无运行日志"
                            },
                            color = if (displayText.isBlank()) colors.textTertiary else colors.textPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = {
                        onClear()
                        onDismiss()
                    },
                ) {
                    Text("清空", color = colors.danger)
                }
                Button(
                    onClick = {
                        val content = displayText.ifBlank { rawLogText }
                        if (content.isBlank()) {
                            onToast("当前没有可复制的日志")
                        } else {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("播放诊断日志", content))
                            onToast("已复制日志到剪贴板")
                        }
                    },
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.textOnAccent,
                    ),
                ) {
                    Text("复制")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = colors.textSecondary)
            }
        },
    )
}


@Composable
internal fun FullBackupDialog(
    exportedJson: String,
    onDismiss: () -> Unit,
    onToast: (String) -> Unit,
    onImport: (String) -> Unit,
) {
    val colors = LocalDualTrackColors.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var importText by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgCard,
        title = {
            Text(
                text = "全量配置备份与恢复",
                color = colors.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "备份包含全部 Emby / AList / TVBox 片源、收藏夹与观看历史（含凭据，请妥善保管）。",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                )
                Button(
                    onClick = {
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(exportedJson))
                        onToast("已复制全量备份 JSON")
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.textOnAccent,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("一键复制全量备份 JSON", fontSize = 13.sp)
                }
                OutlinedTextField(
                    value = importText,
                    onValueChange = { importText = it },
                    label = { Text("粘贴备份 JSON 以恢复", fontSize = 12.sp) },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onImport(importText) },
                enabled = importText.isNotBlank(),
            ) {
                Text("导入恢复", color = colors.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = colors.textSecondary)
            }
        },
    )
}
