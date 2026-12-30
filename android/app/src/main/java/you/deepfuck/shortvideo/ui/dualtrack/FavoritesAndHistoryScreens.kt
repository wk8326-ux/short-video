package you.deepfuck.shortvideo.ui.dualtrack

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.ImageLoader
import you.deepfuck.shortvideo.data.V1FavoriteRecord
import you.deepfuck.shortvideo.data.V1MediaItem
import you.deepfuck.shortvideo.data.V1WatchHistoryRecord

@Composable
internal fun FavoritesScreen(
    favorites: List<V1FavoriteRecord>,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onOpenDetail: (V1MediaItem) -> Unit,
    onOpenHistory: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "我的收藏",
                    color = colors.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "${favorites.size}",
                    color = colors.textTertiary,
                    fontSize = 13.sp,
                )
            }
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .skinBounceClickable(onClick = onOpenHistory),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.History,
                    contentDescription = "观看历史",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        if (favorites.isEmpty()) {
            EmptyStateView(
                icon = Icons.Outlined.BookmarkBorder,
                title = "暂无收藏内容",
                subtitle = "在影片详情或播放页点击收藏图标，即可云端同步到这里。",
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(favorites.distinctBy { it.itemId }, key = { it.itemId }) { fav ->
                    PosterCard(
                        item = fav.toMediaItem(),
                        imageLoader = imageLoader,
                        resolveImageUrl = resolveImageUrl,
                        onClick = { onOpenDetail(fav.toMediaItem()) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun HistoryScreen(
    history: List<V1WatchHistoryRecord>,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onClose: () -> Unit,
    onPlayRecord: (V1WatchHistoryRecord) -> Unit,
    onOpenDetail: (V1MediaItem) -> Unit,
    onDeleteItem: (String) -> Unit,
    onRequestClearAll: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgBase),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .skinBounceClickable(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "返回",
                        tint = colors.textPrimary,
                    )
                }
                Text(
                    text = "观看历史",
                    color = colors.textPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "${history.size}",
                    color = colors.textTertiary,
                    fontSize = 13.sp,
                )
            }
            if (history.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .skinBounceClickable(onClick = onRequestClearAll),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "清空历史",
                        tint = colors.danger,
                    )
                }
            }
        }

        if (history.isEmpty()) {
            EmptyStateView(
                icon = Icons.Outlined.History,
                title = "暂无观看历史",
                subtitle = "开始播放任意影片后，进度与集数会自动同步到这里。",
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(history.distinctBy { it.itemId }, key = { it.itemId }) { record ->
                    val item = record.toMediaItem()
                    val dur = record.durationSec.coerceAtLeast(1.0)
                    val pct = (record.positionSec / dur).toFloat().coerceIn(0f, 1f)
                    val epLabel = if (record.episodesCount > 1) "第 ${record.episode} 集" else "正片"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.bgCard)
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(10.dp))
                            .skinBounceClickable(isCard = true) { onOpenDetail(item) }
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(116.dp)
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onPlayRecord(record) },
                        ) {
                            PosterArtwork(
                                item = item,
                                imageLoader = imageLoader,
                                resolveImageUrl = resolveImageUrl,
                                widescreen = true,
                                widthHint = 360,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.28f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PlayArrow,
                                    contentDescription = "续播",
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .align(Alignment.BottomCenter)
                                    .background(Color.White.copy(alpha = 0.25f)),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(pct)
                                        .height(3.dp)
                                        .background(colors.accent),
                                )
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = record.title,
                                color = colors.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "$epLabel · 已看 ${formatDurationShort(record.positionSec.toInt())}",
                                color = colors.textSecondary,
                                fontSize = 12.sp,
                            )
                            Text(
                                text = formatRelativeTime(record.updatedAt),
                                color = colors.textTertiary,
                                fontSize = 11.sp,
                            )
                        }

                        IconButton(onClick = { onDeleteItem(record.itemId) }) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "删除记录",
                                tint = colors.textTertiary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
