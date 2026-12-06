package you.deepfuck.shortvideo.ui.dualtrack

import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.coroutines.delay
import you.deepfuck.shortvideo.data.V1MediaItem
import you.deepfuck.shortvideo.data.V1QualityFilter
import you.deepfuck.shortvideo.data.V1SortMode

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CatalogScreen(
    categories: List<String>,
    selectedCategory: String,
    sortMode: V1SortMode,
    qualityFilter: V1QualityFilter,
    heroItems: List<V1MediaItem>,
    items: List<V1MediaItem>,
    loading: Boolean,
    error: String?,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onSelectCategory: (String) -> Unit,
    onCycleSort: () -> Unit,
    onToggleQuality: () -> Unit,
    onOpenHistory: () -> Unit,
    onRefresh: () -> Unit,
    onOpenDetail: (V1MediaItem) -> Unit,
) {
    val colors = LocalDualTrackColors.current

    Column(modifier = Modifier.fillMaxSize()) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "影视片库",
                color = colors.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "刷新片库",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(onClick = onOpenHistory) {
                    Icon(
                        imageVector = Icons.Outlined.History,
                        contentDescription = "观看历史",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (heroItems.isNotEmpty()) {
                item(span = { GridItemSpan(3) }) {
                    HeroBannerCarousel(
                        heroItems = heroItems,
                        imageLoader = imageLoader,
                        resolveImageUrl = resolveImageUrl,
                        onOpenDetail = onOpenDetail,
                    )
                }
            }

            // Category + Pure-icon Sort & Quality Filter Row
            item(span = { GridItemSpan(3) }) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(categories) { category ->
                            val active = category == selectedCategory
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (active) colors.accent else colors.bgPanel)
                                    .border(
                                        1.dp,
                                        if (active) colors.accent else colors.borderSubtle,
                                        RoundedCornerShape(999.dp),
                                    )
                                    .clickable { onSelectCategory(category) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = category,
                                    color = if (active) colors.textOnAccent else colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }
                    }

                    // Sort icon toggle
                    val sortActive = sortMode != V1SortMode.HOT
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (sortActive) colors.accentSoft else colors.bgPanel)
                            .border(
                                1.dp,
                                if (sortActive) colors.accentBorder else colors.borderSubtle,
                                RoundedCornerShape(8.dp),
                            )
                            .clickable(onClick = onCycleSort),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SwapVert,
                            contentDescription = "排序：${sortMode.label}",
                            tint = if (sortActive) colors.accent else colors.textSecondary,
                            modifier = Modifier.size(17.dp),
                        )
                    }

                    // 4K quality icon toggle
                    val qualityActive = qualityFilter == V1QualityFilter.UHD_4K
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (qualityActive) colors.accentSoft else colors.bgPanel)
                            .border(
                                1.dp,
                                if (qualityActive) colors.accentBorder else colors.borderSubtle,
                                RoundedCornerShape(8.dp),
                            )
                            .clickable(onClick = onToggleQuality),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.HighQuality,
                            contentDescription = "画质筛选：${qualityFilter.label}",
                            tint = if (qualityActive) colors.accent else colors.textSecondary,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }

            if (loading && items.isEmpty()) {
                item(span = { GridItemSpan(3) }) {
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
                }
            } else if (!error.isNullOrBlank() && items.isEmpty()) {
                item(span = { GridItemSpan(3) }) {
                    EmptyStateView(
                        icon = Icons.Outlined.Movie,
                        title = "片库加载失败",
                        subtitle = error,
                        actionLabel = "重试",
                        onAction = onRefresh,
                    )
                }
            } else if (items.isEmpty()) {
                item(span = { GridItemSpan(3) }) {
                    EmptyStateView(
                        icon = Icons.Outlined.Movie,
                        title = "暂无可展示影片",
                        subtitle = "请在设置中添加并启用 AList 或 TVBox 片源，或切换筛选条件。",
                        actionLabel = "刷新片库",
                        onAction = onRefresh,
                    )
                }
            } else {
                items(items, key = { it.id }) { item ->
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HeroBannerCarousel(
    heroItems: List<V1MediaItem>,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onOpenDetail: (V1MediaItem) -> Unit,
) {
    val colors = LocalDualTrackColors.current
    val count = heroItems.size
    val loopCount = if (count > 1) Int.MAX_VALUE else 1
    val initialPage = if (count > 1) (Int.MAX_VALUE / 2) - ((Int.MAX_VALUE / 2) % count) else 0
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { loopCount })

    LaunchedEffect(count, pagerState.isScrollInProgress) {
        if (count <= 1 || pagerState.isScrollInProgress) return@LaunchedEffect
        while (true) {
            delay(4500L)
            if (!pagerState.isScrollInProgress) {
                pagerState.animateScrollToPage(pagerState.currentPage + 1)
            }
        }
    }

    val activeIndex = if (count > 0) pagerState.currentPage % count else 0

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, colors.borderSubtle, RoundedCornerShape(12.dp)),
        ) { page ->
            val item = heroItems[page % count]
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { onOpenDetail(item) },
            ) {
                PosterArtwork(
                    item = item,
                    imageLoader = imageLoader,
                    resolveImageUrl = resolveImageUrl,
                    widescreen = true,
                    widthHint = 960,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    Color.Transparent,
                                    Color.Black.copy(alpha = 0.25f),
                                    Color.Black.copy(alpha = 0.85f),
                                ),
                            ),
                        ),
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = String.format(Locale.US, "%.1f 分", item.rating),
                            color = Color(0xFFFBBF24),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "${item.year} · ${item.category} · ${item.qualityTag}",
                            color = Color.White.copy(alpha = 0.84f),
                            fontSize = 11.sp,
                        )
                    }
                    Text(
                        text = item.title,
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (count > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(count) { idx ->
                    val selected = idx == activeIndex
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 3.dp)
                            .width(if (selected) 16.dp else 6.dp)
                            .height(5.dp)
                            .clip(CircleShape)
                            .background(if (selected) colors.accent else colors.textTertiary.copy(alpha = 0.45f)),
                    )
                }
            }
        }
    }
}
