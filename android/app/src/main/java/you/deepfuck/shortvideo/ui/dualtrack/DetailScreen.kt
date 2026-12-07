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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.ImageLoader
import java.util.Locale
import you.deepfuck.shortvideo.data.V1MediaDetail
import you.deepfuck.shortvideo.data.V1MediaRoute
import you.deepfuck.shortvideo.data.V1WatchHistoryRecord

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetailScreen(
    detail: V1MediaDetail?,
    loading: Boolean,
    error: String?,
    activeRoute: V1MediaRoute?,
    isFavorite: Boolean,
    historyRecord: V1WatchHistoryRecord?,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onClose: () -> Unit,
    onPlay: (episode: Int, startPositionMs: Long) -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenRoutes: () -> Unit,
    onRetry: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    var reverseOrder by remember(detail?.item?.id) { mutableStateOf(false) }
    var epPage by remember(detail?.item?.id) { mutableIntStateOf(0) }
    var synopsisExpanded by remember(detail?.item?.id) { mutableStateOf(false) }

    LaunchedEffect(activeRoute?.routeId) {
        epPage = 0
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgBase),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "返回",
                    tint = colors.textPrimary,
                )
            }
            Text(
                text = detail?.item?.title ?: "影视详情",
                color = colors.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (!error.isNullOrBlank() && detail?.routes.isNullOrEmpty()) {
            EmptyStateView(
                icon = Icons.Outlined.PlayArrow,
                title = "详情加载失败",
                subtitle = error,
                actionLabel = "重试",
                onAction = onRetry,
            )
        } else if (detail == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp)
            }
        } else {
            val item = detail.item
            val episodes = activeRoute?.episodes.orEmpty()
            val orderedEpisodes = if (reverseOrder) episodes.asReversed() else episodes
            val pageSize = 50
            val pageCount = ((orderedEpisodes.size + pageSize - 1) / pageSize).coerceAtLeast(1)
            val safePage = epPage.coerceIn(0, pageCount - 1)
            val slice = orderedEpisodes.drop(safePage * pageSize).take(pageSize)
            val targetEpisode = historyRecord?.episode ?: 1
            val targetStartMs = ((historyRecord?.positionSec ?: 0.0) * 1000.0).toLong()

            LazyColumn(
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(12.dp)),
                    ) {
                        PosterArtwork(
                            item = item,
                            imageLoader = imageLoader,
                            resolveImageUrl = resolveImageUrl,
                            widescreen = true,
                            widthHint = 1080,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)),
                                    ),
                                ),
                        )
                        if (loading) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(10.dp)
                                    .size(22.dp),
                                color = Color.White,
                                strokeWidth = 2.dp,
                            )
                        }
                    }
                }

                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = item.title,
                            color = colors.textPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (item.en.isNotBlank() && !item.en.equals(item.title, ignoreCase = true)) {
                            Text(
                                text = item.en,
                                color = colors.textTertiary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = String.format(Locale.US, "%.1f 分", item.rating),
                                color = Color(0xFFFBBF24),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "${item.year} · ${item.region} · ${item.category} · ${item.qualityTag}",
                                color = colors.textSecondary,
                                fontSize = 12.sp,
                            )
                        }
                        if (item.tags.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                item.tags.distinct().take(6).forEach { tag ->
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(colors.bgPanel)
                                            .border(0.5.dp, colors.borderSubtle, RoundedCornerShape(4.dp))
                                            .padding(horizontal = 7.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = tag,
                                            color = colors.textSecondary,
                                            fontSize = 11.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Inline Action Bar: Play/Resume + Favorite + Route selector
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = { onPlay(targetEpisode, targetStartMs) },
                            enabled = activeRoute != null,
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = colors.textOnAccent,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                        ) {
                            Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (historyRecord != null) {
                                    if (item.episodesCount > 1) "续播 第${historyRecord.episode}集" else "继续播放"
                                } else {
                                    "立即播放"
                                },
                                fontWeight = FontWeight.SemiBold,
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isFavorite) colors.accentSoft else colors.bgCard)
                                .border(
                                    1.dp,
                                    if (isFavorite) colors.accentBorder else colors.borderSubtle,
                                    RoundedCornerShape(8.dp),
                                )
                                .clickable(onClick = onToggleFavorite),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (isFavorite) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder,
                                contentDescription = if (isFavorite) "取消收藏" else "加入收藏",
                                tint = if (isFavorite) colors.accent else colors.textPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                if (detail.routes.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.bgCard)
                                .border(1.dp, colors.borderSubtle, RoundedCornerShape(10.dp))
                                .clickable(onClick = onOpenRoutes)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                activeRoute?.let { HealthDot(it.health) }
                                Column {
                                    Text(
                                        text = activeRoute?.name ?: "选择播放线路",
                                        color = colors.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = activeRoute?.let {
                                            "${it.protocol} · ${it.latencyMs}ms · 共 ${detail.routes.size} 条线路"
                                        } ?: "暂无可用线路",
                                        color = colors.textSecondary,
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "切源",
                                    color = colors.accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Icon(
                                    imageVector = Icons.Outlined.ExpandMore,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }

                // Synopsis
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.bgCard)
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(10.dp))
                            .clickable { synopsisExpanded = !synopsisExpanded }
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (detail.director.isNotBlank() || detail.cast.isNotBlank()) {
                            Text(
                                text = listOfNotNull(
                                    detail.director.takeIf { it.isNotBlank() }?.let { "导演：$it" },
                                    detail.cast.takeIf { it.isNotBlank() }?.let { "主演：$it" },
                                ).joinToString("  ·  "),
                                color = colors.textTertiary,
                                fontSize = 11.sp,
                                maxLines = if (synopsisExpanded) 4 else 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = detail.synopsis,
                            color = colors.textSecondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            maxLines = if (synopsisExpanded) Int.MAX_VALUE else 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Episodes
                if (episodes.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "选集 (${episodes.size})",
                                    color = colors.textPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(colors.bgPanel)
                                        .clickable { reverseOrder = !reverseOrder }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.SwapHoriz,
                                        contentDescription = null,
                                        tint = colors.textSecondary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = if (reverseOrder) "倒序" else "正序",
                                        color = colors.textSecondary,
                                        fontSize = 11.sp,
                                    )
                                }
                            }

                            if (pageCount > 1) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items((0 until pageCount).toList()) { idx ->
                                        val start = idx * pageSize + 1
                                        val end = ((idx + 1) * pageSize).coerceAtMost(orderedEpisodes.size)
                                        val active = idx == safePage
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(999.dp))
                                                .background(if (active) colors.accentSoft else colors.bgPanel)
                                                .border(
                                                    1.dp,
                                                    if (active) colors.accentBorder else colors.borderSubtle,
                                                    RoundedCornerShape(999.dp),
                                                )
                                                .clickable { epPage = idx }
                                                .padding(horizontal = 10.dp, vertical = 4.dp),
                                        ) {
                                            Text(
                                                text = "$start-$end",
                                                color = if (active) colors.accent else colors.textSecondary,
                                                fontSize = 11.sp,
                                            )
                                        }
                                    }
                                }
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                slice.forEach { ep ->
                                    val isCurrent = historyRecord?.episode == ep.num
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (isCurrent) colors.accentSoft else colors.bgCard)
                                            .border(
                                                1.dp,
                                                if (isCurrent) colors.accent else colors.borderSubtle,
                                                RoundedCornerShape(8.dp),
                                            )
                                            .clickable {
                                                val resumeMs = if (isCurrent) targetStartMs else 0L
                                                onPlay(ep.num, resumeMs)
                                            }
                                            .padding(horizontal = 14.dp, vertical = 9.dp),
                                    ) {
                                        Text(
                                            text = ep.name.ifBlank { "${ep.num}" },
                                            color = if (isCurrent) colors.accent else colors.textPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
