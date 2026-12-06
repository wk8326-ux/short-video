package you.deepfuck.shortvideo.ui.dualtrack

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.SystemUpdate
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import you.deepfuck.shortvideo.BuildConfig
import you.deepfuck.shortvideo.data.V1MediaSource
import you.deepfuck.shortvideo.data.V1PreflightResult
import you.deepfuck.shortvideo.data.V1ThemeMode

@Composable
internal fun SettingsScreen(
    theme: V1ThemeMode,
    sources: List<V1MediaSource>,
    pingingAll: Boolean,
    onToggleTheme: () -> Unit,
    onPingAll: () -> Unit,
    onOpenAddSource: () -> Unit,
    onOpenEditSource: (V1MediaSource) -> Unit,
    onToggleSourceEnabled: (V1MediaSource, Boolean) -> Unit,
    onDeleteSource: (V1MediaSource) -> Unit,
    onCheckUpdate: () -> Unit,
    onClearCaches: () -> Unit,
    onOpenLegacyLibrary: () -> Unit,
    onRequestLogout: () -> Unit,
) {
    val colors = LocalDualTrackColors.current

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

        LazyColumn(
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            // Appearance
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
                        text = "界面主题",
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
                        text = "双轨片源 (${sources.size})",
                        color = colors.textSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                        Text("暂无配置片源，点击右上角 + 添加 AList 或 TVBox 源", color = colors.textSecondary, fontSize = 12.sp)
                    }
                }
            } else {
                items(sources, key = { it.id }) { src ->
                    SourceListRow(
                        source = src,
                        onToggleEnabled = { onToggleSourceEnabled(src, it) },
                        onEdit = { onOpenEditSource(src) },
                        onDelete = { onDeleteSource(src) },
                    )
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
                        icon = Icons.Outlined.SystemUpdate,
                        title = "检查应用更新",
                        subtitle = "当前版本 v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                        onClick = onCheckUpdate,
                    )
                    HorizontalDivider(color = colors.borderSubtle)
                    SettingsActionRow(
                        icon = Icons.Outlined.CleaningServices,
                        title = "清除本地缓存",
                        subtitle = "清理 Media3 视频分段与海报图片缓存",
                        onClick = onClearCaches,
                    )
                    HorizontalDivider(color = colors.borderSubtle)
                    SettingsActionRow(
                        icon = Icons.AutoMirrored.Outlined.OpenInNew,
                        title = "经典服务端媒体库",
                        subtitle = "访问短视频 / 长视频 / ASMR 原有入口",
                        onClick = onOpenLegacyLibrary,
                    )
                    HorizontalDivider(color = colors.borderSubtle)
                    SettingsActionRow(
                        icon = Icons.AutoMirrored.Outlined.Logout,
                        title = "退出登录",
                        subtitle = "清除本机 Cookie 会话并返回登录页",
                        danger = true,
                        onClick = onRequestLogout,
                    )
                }
            }
        }
    }
}

@Composable
private fun SourceListRow(
    source: V1MediaSource,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    val isAlist = source.provider == "alist" || source.provider == "openlist"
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
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (isAlist) colors.accentSoft else colors.okSoft)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = if (isAlist) "AList" else "TVBox",
                        color = if (isAlist) colors.accent else colors.ok,
                        fontSize = 10.sp,
                    )
                }
            }

            Switch(
                checked = source.enabled,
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
                    text = "${source.protocol} · $circuitNote · ${source.quality}",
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
                IconButton(onClick = onEdit, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = "编辑",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "删除",
                        tint = colors.danger,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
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
    onPreflight: (provider: String, baseUrl: String, rootPath: String, token: String, anonymous: Boolean) -> Unit,
    onSave: (
        sourceId: String?,
        name: String,
        provider: String,
        baseUrl: String,
        rootPath: String,
        quality: String,
        token: String,
        anonymous: Boolean,
        enabled: Boolean,
    ) -> Unit,
    onImportJson: (String) -> Unit,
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
    var rootPath by remember(editingSource) { mutableStateOf(editingSource?.rootPath ?: "/") }
    var quality by remember(editingSource) { mutableStateOf(editingSource?.quality ?: "自动") }
    var token by remember(editingSource) { mutableStateOf("") }
    var anonymous by remember(editingSource) { mutableStateOf(editingSource?.anonymous ?: true) }
    var enabled by remember(editingSource) { mutableStateOf(editingSource?.enabled ?: true) }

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
                        text = "粘贴符合导出规范的 JSON（包含 sources 数组或 source 对象）：",
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                    )
                    OutlinedTextField(
                        value = importJsonText,
                        onValueChange = { importJsonText = it },
                        minLines = 5,
                        maxLines = 8,
                        placeholder = { Text("{\"sources\": [{\"name\": \"...\", \"provider\": \"tvbox\", \"baseUrl\": \"https://...\"}]}") },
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
                        listOf("alist" to "AList 302", "tvbox" to "TVBox CMS").forEach { (pKey, pLabel) ->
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
                                    .clickable { provider = pKey }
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
                        label = { Text("片源名称") },
                        modifier = Modifier.fillMaxWidth(),
                    )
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
                            onValueChange = { token = it; if (it.isNotBlank()) anonymous = false },
                            singleLine = true,
                            label = { Text(if (isEdit) "AList Token（留空不修改，仅存后端）" else "AList Token（可选）") },
                            modifier = Modifier.fillMaxWidth(),
                        )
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
                            onClick = { onPreflight(provider, baseUrl, rootPath, token, anonymous) },
                            enabled = !preflighting && baseUrl.isNotBlank(),
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            if (preflighting) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(6.dp))
                            }
                            Text("连通性预检", fontSize = 12.sp)
                        }

                        if (isEdit && editingSource?.provider == "tvbox") {
                            TextButton(
                                onClick = {
                                    val exported = editingSource.toRedactedExportJson()
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("tvbox-source", exported))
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
                        onSave(
                            editingSource?.id,
                            name.ifBlank { "未命名源" },
                            provider,
                            baseUrl,
                            rootPath,
                            quality,
                            token,
                            anonymous,
                            enabled,
                        )
                    }
                },
                enabled = !saving && (if (importTab && !isEdit) importJsonText.isNotBlank() else baseUrl.isNotBlank()),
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
