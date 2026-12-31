package you.deepfuck.shortvideo.ui.dualtrack

import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Forward5
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Replay5
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import you.deepfuck.shortvideo.R
import you.deepfuck.shortvideo.TvBoxFeedUiState
import you.deepfuck.shortvideo.data.TvBoxCategory
import you.deepfuck.shortvideo.data.TvBoxFeedItem
import you.deepfuck.shortvideo.data.V1MediaSource
import you.deepfuck.shortvideo.media.FeedPlayerSnapshot

/**
 * Short-video browser landing screen (Douyin-style 2-column staggered waterfall grid).
 * Shares the exact same top header, category strip rhythm, and bottom 4-Tab shell as Movie Wall
 * so users clearly distinguish short-video browsing from instant playback.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DualTrackFeedBrowserScreen(
    sources: List<V1MediaSource>,
    selectedSource: V1MediaSource,
    feed: TvBoxFeedUiState,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onSelectSource: (String?) -> Unit,
    onSelectCategory: (TvBoxCategory?) -> Unit,
    onSearch: (String) -> Unit,
    onReloadFeed: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenItem: (Int) -> Unit,
    onPlayRandom: () -> Unit,
    onOpenMotionSourcePanel: (() -> Unit)? = null,
    onOpenMotionCategoryPanel: (() -> Unit)? = null,
) {
    val colors = LocalDualTrackColors.current
    val motionSkin = LocalMotionSkin.current
    var channelMenuExpanded by remember { mutableStateOf(false) }
    var searchBarOpen by remember { mutableStateOf(false) }
    var searchDraft by remember(feed.searchQuery) { mutableStateOf(feed.searchQuery) }
    val maxChannelMenuHeight = (LocalConfiguration.current.screenHeightDp * 0.68f).dp

    val gridState = rememberLazyStaggeredGridState()
    val categoryRowState = rememberLazyListState()

    BackHandler(enabled = searchBarOpen || feed.searchQuery.isNotBlank()) {
        if (searchBarOpen) {
            searchBarOpen = false
        } else {
            onSearch("")
        }
    }

    LaunchedEffect(selectedSource.id, feed.selectedCategoryId, feed.searchQuery) {
        gridState.scrollToItem(0)
    }
    LaunchedEffect(feed.selectedCategoryId, feed.categories) {
        val idx = if (feed.selectedCategoryId.isBlank()) {
            0
        } else {
            feed.categories.indexOfFirst { it.id == feed.selectedCategoryId }.let { if (it >= 0) it + 1 else 0 }
        }
        categoryRowState.animateScrollToItem(idx)
    }
    LaunchedEffect(gridState, feed.hasMore, feed.loading, feed.loadingMore, feed.items.size) {
        snapshotFlow {
            val layoutInfo = gridState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.maxOfOrNull { it.index } ?: -1
            lastVisible to layoutInfo.totalItemsCount
        }
            .distinctUntilChanged()
            .collect { (lastVisible, totalCount) ->
                if (feed.hasMore && !feed.loading && !feed.loadingMore && totalCount > 0 && lastVisible >= totalCount - 6) {
                    onLoadMore()
                }
            }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Unified Top Header: Left e· Logo (Source Switcher) + Center F░░K (Random Quick-Play) + Right 4-Square Icon (Category Dropdown)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .padding(horizontal = 14.dp),
        ) {
            SourceSwitcherButtonAndMenu(
                sources = sources,
                selectedSourceId = selectedSource.id,
                onSelectSource = onSelectSource,
                onOpenMotionPanel = onOpenMotionSourcePanel,
                modifier = Modifier.align(Alignment.CenterStart),
            )

            BrandFuckQuickPlayBadge(
                loading = false,
                listLoading = feed.loading,
                onClick = onPlayRandom,
                modifier = Modifier.align(Alignment.Center),
            )

            Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                val categoryActive = feed.selectedCategoryId.isNotBlank()
                val useMotionCategoryPanel = motionSkin.enabled && onOpenMotionCategoryPanel != null
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .skinBounceClickable(haptic = useMotionCategoryPanel) {
                            if (useMotionCategoryPanel) {
                                onOpenMotionCategoryPanel?.invoke()
                            } else {
                                channelMenuExpanded = true
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.GridView,
                        contentDescription = "切换短视频分类",
                        tint = if (categoryActive) colors.accent else colors.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                    if (categoryActive) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 6.dp, end = 6.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(colors.accent),
                        )
                    }
                }

                if (!useMotionCategoryPanel) DropdownMenu(
                    expanded = channelMenuExpanded,
                    onDismissRequest = { channelMenuExpanded = false },
                    modifier = Modifier
                        .background(colors.bgCard)
                        .heightIn(max = maxChannelMenuHeight),
                ) {
                    val isRandom = feed.selectedCategoryId.isBlank() && feed.searchQuery.isBlank()
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "随机推荐",
                                color = if (isRandom) colors.accent else colors.textPrimary,
                                fontWeight = if (isRandom) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        trailingIcon = if (isRandom) {
                            {
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            channelMenuExpanded = false
                            onSelectCategory(null)
                        },
                    )
                    feed.categories.forEach { cat ->
                        val active = feed.selectedCategoryId == cat.id
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = cat.name,
                                    color = if (active) colors.accent else colors.textPrimary,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            trailingIcon = if (active) {
                                {
                                    Icon(
                                        imageVector = Icons.Outlined.Check,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = {
                                channelMenuExpanded = false
                                onSelectCategory(cat)
                            },
                        )
                    }
                }
            }
        }

        // Category Strip + Unified Search Trigger (matches Movie Wall category + filter row rhythm)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
        ) {
            if (searchBarOpen) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.bgPanel)
                        .border(1.dp, colors.borderSubtle, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(16.dp),
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchDraft.isEmpty()) {
                            Text(
                                text = "搜索「${selectedSource.name}」短视频...",
                                color = colors.textTertiary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = searchDraft,
                            onValueChange = { searchDraft = it },
                            singleLine = true,
                            textStyle = TextStyle(color = colors.textPrimary, fontSize = 13.sp),
                            cursorBrush = SolidColor(colors.accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    searchBarOpen = false
                                    onSearch(searchDraft)
                                },
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (searchDraft.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "清空",
                            tint = colors.textSecondary,
                            modifier = Modifier
                                .size(16.dp)
                                .clickable {
                                    searchDraft = ""
                                    if (feed.searchQuery.isNotBlank()) onSearch("")
                                },
                        )
                    }
                    Text(
                        text = "搜索",
                        color = colors.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable {
                            searchBarOpen = false
                            onSearch(searchDraft)
                        },
                    )
                    Text(
                        text = "取消",
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.clickable { searchBarOpen = false },
                    )
                }
            } else {
                val searchActive = feed.searchQuery.isNotBlank()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp),
                    ) {
                        LazyRow(
                            state = categoryRowState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(end = 32.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            item(key = "__random__") {
                                val active = feed.selectedCategoryId.isBlank() && feed.searchQuery.isBlank()
                                FeedCategoryTab(
                                    label = "随机推荐",
                                    active = active,
                                    onClick = { onSelectCategory(null) },
                                )
                            }
                            items(feed.categories, key = { it.id }) { cat ->
                                val active = feed.selectedCategoryId == cat.id && feed.searchQuery.isBlank()
                                FeedCategoryTab(
                                    label = cat.name,
                                    active = active,
                                    onClick = { onSelectCategory(cat) },
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .width(34.dp)
                                .fillMaxHeight()
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(
                                            Color.Transparent,
                                            colors.bgBase.copy(alpha = 0.72f),
                                            colors.bgBase,
                                        ),
                                    ),
                                ),
                        )
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { searchBarOpen = true }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Search,
                                contentDescription = "搜索",
                                tint = if (searchActive) colors.accent else colors.textSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "搜索",
                                color = if (searchActive) colors.accent else colors.textSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        if (searchActive) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(colors.accent),
                            )
                        }
                    }
                }
            }
        }

        if (feed.searchQuery.isNotBlank() && !searchBarOpen) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "搜索「${feed.searchQuery}」的结果",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "清除",
                    color = colors.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clickable { onSearch("") }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }

        var userPullRefreshing by remember { mutableStateOf(false) }
        LaunchedEffect(feed.loading) {
            if (!feed.loading) userPullRefreshing = false
        }

        PullToRefreshBox(
            isRefreshing = userPullRefreshing,
            onRefresh = {
                userPullRefreshing = true
                onReloadFeed()
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            when {
                feed.loading && feed.items.isEmpty() -> {
                    FeedWaterfallSkeleton()
                }
                feed.error != null && feed.items.isEmpty() -> {
                    EmptyStateView(
                        icon = Icons.Outlined.VideoLibrary,
                        title = "短视频加载失败",
                        subtitle = feed.error,
                        actionLabel = "重试",
                        onAction = onReloadFeed,
                    )
                }
                feed.items.isEmpty() -> {
                    EmptyStateView(
                        icon = Icons.Outlined.VideoLibrary,
                        title = if (feed.searchQuery.isNotBlank()) "未找到相关短视频" else "当前分类暂无短视频",
                        subtitle = if (feed.searchQuery.isNotBlank()) "试试更换关键词或返回随机推荐。" else "可下拉刷新或切换其他分类查看。",
                        actionLabel = if (feed.searchQuery.isNotBlank()) "返回随机推荐" else "刷新试试",
                        onAction = {
                            if (feed.searchQuery.isNotBlank()) onSearch("") else onReloadFeed()
                        },
                    )
                }
                else -> {
                    LazyVerticalStaggeredGrid(
                        state = gridState,
                        columns = StaggeredGridCells.Fixed(2),
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalItemSpacing = 12.dp,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(
                            items = feed.items,
                            key = { _, item -> item.id },
                        ) { index, item ->
                            Box(
                                modifier = Modifier.skinWaterfallStagger(
                                    index = index,
                                    resetKey = "${selectedSource?.id}:${feed.selectedCategoryId}:${feed.searchQuery}",
                                ),
                            ) {
                                FeedWaterfallCard(
                                    item = item,
                                    imageLoader = imageLoader,
                                    resolveImageUrl = resolveImageUrl,
                                    onClick = { onOpenItem(index) },
                                )
                            }
                        }

                        item(span = StaggeredGridItemSpan.FullLine) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                when {
                                    feed.loadingMore -> {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                color = colors.accent,
                                                strokeWidth = 2.dp,
                                            )
                                            Text(
                                                text = "正在加载更多...",
                                                color = colors.textTertiary,
                                                fontSize = 12.sp,
                                            )
                                        }
                                    }
                                    feed.hasMore -> {
                                        Text(
                                            text = "加载更多短视频",
                                            color = colors.accent,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(999.dp))
                                                .background(colors.bgPanel)
                                                .border(1.dp, colors.borderSubtle, RoundedCornerShape(999.dp))
                                                .clickable(onClick = onLoadMore)
                                                .padding(horizontal = 14.dp, vertical = 6.dp),
                                        )
                                    }
                                    else -> {
                                        Text(
                                            text = "已展示全部 ${feed.items.size} 条短视频",
                                            color = colors.textTertiary,
                                            fontSize = 11.sp,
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

@Composable
private fun FeedCategoryTab(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = label,
            color = if (active) colors.textPrimary else colors.textSecondary,
            fontSize = 14.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
        Box(
            modifier = Modifier
                .width(16.dp)
                .height(2.5.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(if (active) colors.accent else Color.Transparent),
        )
    }
}

@Composable
private fun FeedWaterfallCard(
    item: TvBoxFeedItem,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onClick: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    val context = LocalContext.current
    val posterUrl = remember(item.posterUrl) { resolveImageUrl(item.posterUrl, 540) }
    // Deterministic gentle height variance (Douyin-style staggered waterfall rhythm)
    val aspectRatio = remember(item.id) {
        when (abs(item.id.hashCode()) % 3) {
            0 -> 0.72f
            1 -> 0.80f
            else -> 0.88f
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.bgCard)
            .border(1.dp, colors.borderSubtle, RoundedCornerShape(10.dp))
            .bounceClickable(pressedScale = 0.97f, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .background(colors.bgPanel),
        ) {
            if (posterUrl.isNotBlank()) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(posterUrl)
                        .crossfade(true)
                        .build(),
                    imageLoader = imageLoader,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }

            // Subtle bottom gradient for badge legibility
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f)),
                        ),
                    ),
            )

            // Minimalist top-right play badge marking short-video stream card
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(7.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.48f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(14.dp),
                )
            }

            if (item.remarks.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(7.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.56f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = item.remarks,
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Text(
            text = item.title,
            color = colors.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            lineHeight = 18.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun FeedWaterfallSkeleton() {
    val colors = LocalDualTrackColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        repeat(2) { rowIdx ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                repeat(2) { colIdx ->
                    val ratio = if ((rowIdx + colIdx) % 2 == 0) 0.72f else 0.86f
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.bgCard)
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(10.dp)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(ratio)
                                .background(colors.bgPanel.copy(alpha = 0.65f)),
                        )
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 9.dp, vertical = 10.dp)
                                .fillMaxWidth(0.75f)
                                .height(12.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.bgPanel.copy(alpha = 0.65f)),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Clean, immersive vertical short-video player modeled directly on the user's reference:
 * - Pure uninterrupted video viewport with TextureView + 2-slot pre-decoded ExoPlayer switching.
 * - Always-visible slim scrubbable progress bar directly beneath the video frame.
 * - Solid black 5-button bottom control bar: Close (X), Rewind 5s, Play/Pause, Forward 5s, Speed (1x).
 */
@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DualTrackFeedPlayerScreen(
    feed: TvBoxFeedUiState,
    snapshot: FeedPlayerSnapshot,
    playerForItem: (String) -> ExoPlayer?,
    firstFrameRenderedForItem: (String) -> Boolean,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onPageChanged: (Int) -> Unit,
    onRetryItem: (Int) -> Unit,
    onTogglePlayback: () -> Unit,
    onPausePlayback: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekBy: (Long) -> Unit,
    onCycleSpeed: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val initialPage = feed.activeIndex.coerceIn(0, (feed.items.size - 1).coerceAtLeast(0))
    val pagerState = rememberPagerState(
        initialPage = initialPage,
        pageCount = { feed.items.size },
    )

    var scrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }

    BackHandler(onBack = onClose)

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                onPausePlayback()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Trigger swap immediately on currentPage change (short 60ms debounce) instead of waiting for settledPage
    LaunchedEffect(pagerState, feed.items.size) {
        snapshotFlow { pagerState.currentPage }
            .distinctUntilChanged()
            .collect { pageIdx ->
                delay(60L)
                onPageChanged(pageIdx)
            }
    }

    val safeDuration = snapshot.durationMs.coerceAtLeast(0L)
    val liveFraction = if (safeDuration > 0L) (snapshot.positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f) else 0f
    val bufferedFraction = if (safeDuration > 0L) (snapshot.bufferedMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f) else 0f
    val displayFraction = if (scrubbing) scrubFraction else liveFraction
    val displayPositionMs = if (scrubbing && safeDuration > 0L) (scrubFraction * safeDuration).toLong() else snapshot.positionMs

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // Pure unobstructed video viewport
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color.Black),
        ) {
            VerticalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                key = { idx -> feed.items.getOrNull(idx)?.id ?: idx },
                modifier = Modifier.fillMaxSize(),
            ) { pageIndex ->
                val item = feed.items[pageIndex]
                val isCurrentPage = pageIndex == pagerState.currentPage
                val isActiveMedia = isCurrentPage && snapshot.activeItemId == item.id
                val slotPlayer = if (pageIndex == pagerState.currentPage || pageIndex == pagerState.currentPage + 1) {
                    playerForItem(item.id)
                } else {
                    null
                }
                val firstFrameReady = if (isActiveMedia) {
                    (snapshot.firstFrameRendered || firstFrameRenderedForItem(item.id)) && snapshot.error == null
                } else {
                    firstFrameRenderedForItem(item.id)
                }
                val itemError = when {
                    isCurrentPage && item.playUrl.isBlank() -> "当前视频缺少可播直链"
                    isActiveMedia && snapshot.error != null -> snapshot.error
                    else -> null
                }
                val isPaused = isActiveMedia &&
                    !snapshot.playWhenReady &&
                    snapshot.error == null &&
                    (snapshot.isReady || firstFrameReady)

                FeedImmersivePage(
                    item = item,
                    player = slotPlayer,
                    firstFrameReady = firstFrameReady,
                    isBuffering = isActiveMedia && snapshot.isBuffering && itemError == null,
                    isPaused = isPaused,
                    itemError = itemError,
                    accentColor = colors.accent,
                    imageLoader = imageLoader,
                    resolveImageUrl = resolveImageUrl,
                    onTap = {
                        if (isCurrentPage) {
                            if (itemError != null) onRetryItem(pageIndex) else onTogglePlayback()
                        }
                    },
                    onRetry = { onRetryItem(pageIndex) },
                )
            }

            // Floating scrub time tooltip appears strictly while dragging the seek bar
            if (scrubbing && safeDuration > 0L) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 14.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = "${formatDurationShort((displayPositionMs / 1000L).toInt())} / ${formatDurationShort((safeDuration / 1000L).toInt())}",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        // Always-visible slim scrubbable progress bar docked directly under the video frame
        FeedSlimProgressBar(
            progress = displayFraction,
            buffered = bufferedFraction,
            scrubbing = scrubbing,
            enabled = safeDuration > 0L,
            onScrubChange = { frac ->
                scrubbing = true
                scrubFraction = frac
            },
            onScrubFinish = {
                if (safeDuration > 0L) {
                    onSeekTo((scrubFraction * safeDuration).toLong())
                }
                scrubbing = false
            },
        )

        // Solid black 5-button control bar matching the reference image exactly
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black)
                .navigationBarsPadding()
                .height(56.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "退出播放",
                    tint = Color.White,
                    modifier = Modifier.size(24.dp),
                )
            }

            IconButton(
                onClick = { onSeekBy(-5_000L) },
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Replay5,
                    contentDescription = "快退5秒",
                    tint = Color.White,
                    modifier = Modifier.size(24.dp),
                )
            }

            IconButton(
                onClick = onTogglePlayback,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = if (snapshot.playWhenReady) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (snapshot.playWhenReady) "暂停" else "播放",
                    tint = Color.White,
                    modifier = Modifier.size(32.dp),
                )
            }

            IconButton(
                onClick = { onSeekBy(5_000L) },
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Forward5,
                    contentDescription = "快进5秒",
                    tint = Color.White,
                    modifier = Modifier.size(24.dp),
                )
            }

            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onCycleSpeed),
                contentAlignment = Alignment.Center,
            ) {
                val speedText = if (abs(feed.speed % 1f) < 0.01f) {
                    "${feed.speed.toInt()}x"
                } else {
                    "${feed.speed}x"
                }
                Text(
                    text = speedText,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun FeedImmersivePage(
    item: TvBoxFeedItem,
    player: ExoPlayer?,
    firstFrameReady: Boolean,
    isBuffering: Boolean,
    isPaused: Boolean,
    itemError: String?,
    accentColor: Color,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onTap: () -> Unit,
    onRetry: () -> Unit,
) {
    val context = LocalContext.current
    val posterUrl = remember(item.posterUrl) { resolveImageUrl(item.posterUrl, 720) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTap,
            ),
    ) {
        if (player != null && item.playUrl.isNotBlank()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val view = LayoutInflater.from(ctx)
                        .inflate(R.layout.view_feed_player_texture, null, false) as PlayerView
                    view.player = player
                    view
                },
                update = { view ->
                    if (view.player !== player) view.player = player
                },
            )
        }

        AnimatedVisibility(
            visible = !firstFrameReady,
            enter = fadeIn(tween(60)),
            exit = fadeOut(tween(120)),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (posterUrl.isNotBlank()) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(posterUrl)
                        .crossfade(false)
                        .build(),
                    imageLoader = imageLoader,
                    contentDescription = item.title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black),
                )
            } else {
                Box(modifier = Modifier.fillMaxSize().background(Color.Black))
            }
        }

        if (isBuffering && !firstFrameReady) {
            CircularProgressIndicator(
                color = Color.White.copy(alpha = 0.85f),
                strokeWidth = 2.4.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(32.dp),
            )
        }

        if (isPaused && itemError == null) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.42f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = "继续播放",
                    tint = Color.White.copy(alpha = 0.94f),
                    modifier = Modifier.size(34.dp),
                )
            }
        }

        if (itemError != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = itemError,
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(accentColor)
                        .clickable(onClick = onRetry)
                        .padding(horizontal = 16.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "重试",
                        tint = Color.White,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = "重试（可上滑看下一条）",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun FeedSlimProgressBar(
    progress: Float,
    buffered: Float,
    scrubbing: Boolean,
    enabled: Boolean,
    onScrubChange: (Float) -> Unit,
    onScrubFinish: () -> Unit,
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    val clampedProgress = progress.coerceIn(0f, 1f)
    val clampedBuffered = buffered.coerceIn(clampedProgress, 1f)
    val trackHeight = if (scrubbing) 4.dp else 2.5.dp
    val thumbSize = if (scrubbing) 12.dp else 8.dp

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(22.dp)
            .background(Color.Black)
            .onSizeChanged { widthPx = it.width.coerceAtLeast(1).toFloat() }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    onScrubChange((offset.x / widthPx).coerceIn(0f, 1f))
                    onScrubFinish()
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        onScrubChange((offset.x / widthPx).coerceIn(0f, 1f))
                    },
                    onDragEnd = { onScrubFinish() },
                    onDragCancel = { onScrubFinish() },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        onScrubChange((change.position.x / widthPx).coerceIn(0f, 1f))
                    },
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        // Inactive track
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .height(trackHeight)
                .clip(RoundedCornerShape(999.dp))
                .background(Color.White.copy(alpha = 0.24f)),
        ) {
            // Buffered track
            Box(
                modifier = Modifier
                    .fillMaxWidth(clampedBuffered)
                    .fillMaxHeight()
                    .background(Color.White.copy(alpha = 0.36f)),
            )
            // Played track
            Box(
                modifier = Modifier
                    .fillMaxWidth(clampedProgress)
                    .fillMaxHeight()
                    .background(Color.White.copy(alpha = 0.94f)),
            )
        }
        // Subtle scrub thumb
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (clampedProgress > 0.001f) {
                    Spacer(modifier = Modifier.weight(clampedProgress))
                }
                Box(
                    modifier = Modifier
                        .size(thumbSize)
                        .clip(CircleShape)
                        .background(Color.White),
                )
                if (clampedProgress < 0.999f) {
                    Spacer(modifier = Modifier.weight(1f - clampedProgress))
                }
            }
        }
    }
}
