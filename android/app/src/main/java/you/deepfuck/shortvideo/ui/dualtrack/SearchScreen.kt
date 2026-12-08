package you.deepfuck.shortvideo.ui.dualtrack

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.ImageLoader
import you.deepfuck.shortvideo.data.V1MediaItem
import you.deepfuck.shortvideo.data.V1SourceFilter

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchScreen(
    query: String,
    sourceFilter: V1SourceFilter,
    recentSearches: List<String>,
    results: List<V1MediaItem>,
    loading: Boolean,
    error: String?,
    failedSources: Int,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onQueryChange: (String, Boolean) -> Unit,
    onSourceFilterChange: (V1SourceFilter) -> Unit,
    onClearRecent: () -> Unit,
    onOpenDetail: (V1MediaItem) -> Unit,
) {
    val colors = LocalDualTrackColors.current
    val keyboard = LocalSoftwareKeyboardController.current

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { onQueryChange(it, false) },
                singleLine = true,
                placeholder = { Text("聚合搜索 AList 网盘 + Emby + TVBox", fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("", true) }) {
                            Icon(Icons.Outlined.Close, contentDescription = "清除搜索词")
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    keyboard?.hide()
                    onQueryChange(query, true)
                }),
                shape = RoundedCornerShape(999.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.borderSubtle,
                    focusedContainerColor = colors.bgCard,
                    unfocusedContainerColor = colors.bgCard,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                V1SourceFilter.entries.forEach { filter ->
                    val active = filter == sourceFilter
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (active) colors.accent else colors.bgPanel)
                            .border(
                                1.dp,
                                if (active) colors.accent else colors.borderSubtle,
                                RoundedCornerShape(999.dp),
                            )
                            .clickable { onSourceFilterChange(filter) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = filter.label,
                            color = if (active) colors.textOnAccent else colors.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    }
                }
            }
        }

        if (query.trim().isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (recentSearches.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "最近搜索",
                            color = colors.textSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        IconButton(onClick = onClearRecent, modifier = Modifier.size(30.dp)) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = "清空搜索历史",
                                tint = colors.textTertiary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        recentSearches.forEach { term ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(colors.bgPanel)
                                    .border(1.dp, colors.borderSubtle, RoundedCornerShape(999.dp))
                                    .clickable { onQueryChange(term, true) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = term,
                                    color = colors.textPrimary,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                } else {
                    EmptyStateView(
                        icon = Icons.Outlined.Search,
                        title = "输入片名跨源搜索",
                        subtitle = "支持按片名/年份自动去重合并网盘、Emby 与 TVBox 线路。",
                    )
                }
            }
        } else if (loading && results.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    color = colors.accent,
                    strokeWidth = 2.dp,
                )
            }
        } else if (!error.isNullOrBlank()) {
            EmptyStateView(
                icon = Icons.Outlined.Search,
                title = "搜索失败",
                subtitle = error,
                actionLabel = "重试",
                onAction = { onQueryChange(query, true) },
            )
        } else if (results.isEmpty()) {
            EmptyStateView(
                icon = Icons.Outlined.Search,
                title = "未找到相关影视",
                subtitle = "可以换个关键词，或在设置页检查片源状态。",
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (loading) {
                    item(span = { GridItemSpan(3) }) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.accentSoft)
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(13.dp),
                                color = colors.accent,
                                strokeWidth = 1.8.dp,
                            )
                            Text(
                                text = "已返回 ${results.size} 条结果，正在继续搜索其余片源...",
                                color = colors.accent,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
                if (failedSources > 0) {
                    item(span = { GridItemSpan(3) }) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.warnSoft)
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = "部分片源（$failedSources 个）超时或熔断已跳过，其余结果正常返回",
                                color = colors.warn,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
                items(results.distinctBy { it.id }, key = { it.id }) { item ->
                    PosterCard(
                        item = item,
                        imageLoader = imageLoader,
                        resolveImageUrl = resolveImageUrl,
                        onClick = { onOpenDetail(item) },
                    )
                }
            }
        }
    }
}
