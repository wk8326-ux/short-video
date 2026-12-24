package you.deepfuck.shortvideo.ui.dualtrack

import android.graphics.Color as AndroidColor
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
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
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.request.ImageRequest
import you.deepfuck.shortvideo.TvBoxFeedUiState
import you.deepfuck.shortvideo.data.TvBoxCategory
import you.deepfuck.shortvideo.data.TvBoxFeedItem
import you.deepfuck.shortvideo.data.V1MediaSource
import you.deepfuck.shortvideo.media.PlayerSnapshot

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun DualTrackFeedScreen(
    sources: List<V1MediaSource>,
    selectedSource: V1MediaSource,
    feed: TvBoxFeedUiState,
    player: ExoPlayer,
    snapshot: PlayerSnapshot,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onSelectSource: (String?) -> Unit,
    onExitFeed: () -> Unit,
    onSelectCategory: (TvBoxCategory?) -> Unit,
    onSearch: (String) -> Unit,
    onReloadFeed: () -> Unit,
    onLoadMore: () -> Unit,
    onPlayItem: (TvBoxFeedItem, Boolean) -> Unit,
    onTogglePlayback: () -> Unit,
    onPausePlayback: () -> Unit,
    onSeekTo: (Long) -> Unit,
) {
    val colors = LocalDualTrackColors.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var sourceMenuOpen by remember { mutableStateOf(false) }
    var categoryMenuOpen by remember { mutableStateOf(false) }
    var searchBarOpen by remember { mutableStateOf(false) }
    var searchDraft by remember(feed.searchQuery) { mutableStateOf(feed.searchQuery) }

    BackHandler {
        when {
            searchBarOpen -> searchBarOpen = false
            categoryMenuOpen -> categoryMenuOpen = false
            sourceMenuOpen -> sourceMenuOpen = false
            feed.searchQuery.isNotBlank() -> onSearch("")
            else -> onExitFeed()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                onPausePlayback()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            onPausePlayback()
        }
    }

    // Single PlayerView instance moved cleanly to the active VerticalPager page to prevent OOM.
    val sharedVideoSurface = remember(player) {
        movableContentOf {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        keepScreenOn = true
                        setShutterBackgroundColor(AndroidColor.BLACK)
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        this.player = player
                    }
                },
                update = { view ->
                    if (view.player !== player) view.player = player
                    if (view.resizeMode != AspectRatioFrameLayout.RESIZE_MODE_FIT) {
                        view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    }
                },
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        when {
            feed.loading && feed.items.isEmpty() -> {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(
                        color = colors.accent,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(32.dp),
                    )
                    Text(
                        text = "正在加载短视频流...",
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 13.sp,
                    )
                }
            }

            feed.error != null && feed.items.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = feed.error,
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 14.sp,
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(colors.accent)
                            .clickable(onClick = onReloadFeed)
                            .padding(horizontal = 18.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "重试",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "重新加载",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            feed.items.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = if (feed.searchQuery.isNotBlank()) "未找到「${feed.searchQuery}」相关短视频" else "当前分类暂无短视频",
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 14.sp,
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color.White.copy(alpha = 0.14f))
                            .clickable {
                                if (feed.searchQuery.isNotBlank()) onSearch("") else onReloadFeed()
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (feed.searchQuery.isNotBlank()) "返回随机推荐" else "刷新试试",
                            color = Color.White,
                            fontSize = 13.sp,
                        )
                    }
                }
            }

            else -> {
                val pagerState = rememberPagerState(
                    initialPage = 0,
                    pageCount = { feed.items.size },
                )

                LaunchedEffect(pagerState.settledPage, feed.items.size, feed.sourceId, feed.selectedCategoryId, feed.searchQuery) {
                    val idx = pagerState.settledPage
                    val item = feed.items.getOrNull(idx) ?: return@LaunchedEffect
                    onPlayItem(item, false)
                    if (idx >= feed.items.size - 3 && feed.hasMore && !feed.loadingMore) {
                        onLoadMore()
                    }
                }

                VerticalPager(
                    state = pagerState,
                    beyondViewportPageCount = 1,
                    key = { index -> feed.items.getOrNull(index)?.id ?: index },
                    modifier = Modifier.fillMaxSize(),
                ) { pageIndex ->
                    val item = feed.items[pageIndex]
                    val isActivePage = pageIndex == pagerState.settledPage
                    val isCurrentMedia = isActivePage &&
                        feed.activeItemId == item.id &&
                        feed.activeMediaKey != null &&
                        snapshot.mediaId == feed.activeMediaKey
                    val firstFrameReady = isCurrentMedia &&
                        snapshot.renderedFirstFrameMediaId == feed.activeMediaKey &&
                        snapshot.error == null
                    val itemError = when {
                        isActivePage && item.playUrl.isBlank() -> "当前视频缺少可播直链"
                        isCurrentMedia && snapshot.error != null -> snapshot.error
                        else -> null
                    }
                    val isPausedByUser = isCurrentMedia &&
                        !snapshot.isPlaying &&
                        !snapshot.isBuffering &&
                        snapshot.error == null &&
                        (snapshot.isReady || firstFrameReady)

                    FeedVideoPage(
                        item = item,
                        isActivePage = isActivePage,
                        firstFrameReady = firstFrameReady,
                        isBuffering = isCurrentMedia && snapshot.isBuffering && itemError == null,
                        isPaused = isPausedByUser,
                        itemError = itemError,
                        positionMs = if (isCurrentMedia) snapshot.positionMs else 0L,
                        durationMs = if (isCurrentMedia) snapshot.durationMs else 0L,
                        accentColor = colors.accent,
                        imageLoader = imageLoader,
                        resolveImageUrl = resolveImageUrl,
                        videoSurface = sharedVideoSurface,
                        onTogglePlayback = {
                            if (isActivePage) {
                                if (itemError != null) onPlayItem(item, true) else onTogglePlayback()
                            }
                        },
                        onRetryItem = { onPlayItem(item, true) },
                        onSeekTo = onSeekTo,
                    )
                }
            }
        }

        // Top floating translucent bar: Back + Source Switcher + Category Dropdown + Search
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.Black.copy(alpha = 0.68f),
                            Color.Black.copy(alpha = 0.25f),
                            Color.Transparent,
                        ),
                    ),
                )
                .statusBarsPadding()
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            if (searchBarOpen) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.Black.copy(alpha = 0.62f))
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.size(18.dp),
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchDraft.isEmpty()) {
                            Text(
                                text = "搜索短视频关键词...",
                                color = Color.White.copy(alpha = 0.52f),
                                fontSize = 13.sp,
                            )
                        }
                        BasicTextField(
                            value = searchDraft,
                            onValueChange = { searchDraft = it },
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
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
                            tint = Color.White.copy(alpha = 0.75f),
                            modifier = Modifier
                                .size(18.dp)
                                .clickable {
                                    searchDraft = ""
                                    if (feed.searchQuery.isNotBlank()) onSearch("")
                                },
                        )
                    }
                    Text(
                        text = "搜索",
                        color = colors.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable {
                            searchBarOpen = false
                            onSearch(searchDraft)
                        },
                    )
                    Text(
                        text = "取消",
                        color = Color.White.copy(alpha = 0.75f),
                        fontSize = 12.sp,
                        modifier = Modifier.clickable { searchBarOpen = false },
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        IconButton(
                            onClick = onExitFeed,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.42f)),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = "返回",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        }

                        // Source switcher dropdown
                        Box {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(Color.Black.copy(alpha = 0.42f))
                                    .clickable { sourceMenuOpen = true }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = selectedSource.name,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 108.dp),
                                )
                                Icon(
                                    imageVector = Icons.Outlined.KeyboardArrowDown,
                                    contentDescription = "切换站点",
                                    tint = Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = sourceMenuOpen,
                                onDismissRequest = { sourceMenuOpen = false },
                                modifier = Modifier.background(colors.bgPanel),
                            ) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "全部片源（海报墙）",
                                            color = colors.textPrimary,
                                            fontSize = 13.sp,
                                        )
                                    },
                                    onClick = {
                                        sourceMenuOpen = false
                                        onSelectSource(null)
                                    },
                                )
                                sources.filter { it.enabled }.forEach { src ->
                                    val isCurrent = src.id == selectedSource.id
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = if (src.layout == "feed") "${src.name} · 短视频" else src.name,
                                                color = if (isCurrent) colors.accent else colors.textPrimary,
                                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                                fontSize = 13.sp,
                                            )
                                        },
                                        onClick = {
                                            sourceMenuOpen = false
                                            onSelectSource(src.id)
                                        },
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        // Category selector dropdown
                        Box {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(Color.Black.copy(alpha = 0.42f))
                                    .clickable { categoryMenuOpen = true }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = feed.selectedCategoryName,
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 96.dp),
                                )
                                Icon(
                                    imageVector = Icons.Outlined.KeyboardArrowDown,
                                    contentDescription = "切换分类",
                                    tint = Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = categoryMenuOpen,
                                onDismissRequest = { categoryMenuOpen = false },
                                modifier = Modifier.background(colors.bgPanel),
                            ) {
                                val isRandom = feed.selectedCategoryId.isBlank() && feed.searchQuery.isBlank()
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "随机推荐",
                                            color = if (isRandom) colors.accent else colors.textPrimary,
                                            fontWeight = if (isRandom) FontWeight.SemiBold else FontWeight.Normal,
                                            fontSize = 13.sp,
                                        )
                                    },
                                    onClick = {
                                        categoryMenuOpen = false
                                        onSelectCategory(null)
                                    },
                                )
                                feed.categories.forEach { cat ->
                                    val selected = feed.selectedCategoryId == cat.id
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = cat.name,
                                                color = if (selected) colors.accent else colors.textPrimary,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                fontSize = 13.sp,
                                            )
                                        },
                                        onClick = {
                                            categoryMenuOpen = false
                                            onSelectCategory(cat)
                                        },
                                    )
                                }
                            }
                        }

                        // Search trigger button
                        IconButton(
                            onClick = { searchBarOpen = true },
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.42f)),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Search,
                                contentDescription = "搜索短视频",
                                tint = if (feed.searchQuery.isNotBlank()) colors.accent else Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedVideoPage(
    item: TvBoxFeedItem,
    isActivePage: Boolean,
    firstFrameReady: Boolean,
    isBuffering: Boolean,
    isPaused: Boolean,
    itemError: String?,
    positionMs: Long,
    durationMs: Long,
    accentColor: Color,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    videoSurface: @Composable () -> Unit,
    onTogglePlayback: () -> Unit,
    onRetryItem: () -> Unit,
    onSeekTo: (Long) -> Unit,
) {
    val context = LocalContext.current
    val posterUrl = remember(item.posterUrl) { resolveImageUrl(item.posterUrl, 720) }
    var scrubbing by remember(item.id) { mutableStateOf(false) }
    var scrubFraction by remember(item.id) { mutableFloatStateOf(0f) }

    val safeDuration = durationMs.coerceAtLeast(0L)
    val liveFraction = if (safeDuration > 0L) (positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f) else 0f
    val displayFraction = if (scrubbing) scrubFraction else liveFraction
    val displayPositionMs = if (scrubbing && safeDuration > 0L) (scrubFraction * safeDuration).toLong() else positionMs

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTogglePlayback,
            ),
    ) {
        // Active video surface (single shared PlayerView instance)
        if (isActivePage && item.playUrl.isNotBlank()) {
            videoSurface()
        }

        // Poster cover shown until onRenderedFirstFrame fires to prevent black-screen flashes
        AnimatedVisibility(
            visible = !firstFrameReady,
            enter = fadeIn(tween(80)),
            exit = fadeOut(tween(180)),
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

        // Buffering spinner
        if (isBuffering && !firstFrameReady) {
            CircularProgressIndicator(
                color = Color.White.copy(alpha = 0.88f),
                strokeWidth = 2.5.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(34.dp),
            )
        }

        // Paused center play indicator
        if (isPaused && itemError == null) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = "继续播放",
                    tint = Color.White.copy(alpha = 0.92f),
                    modifier = Modifier.size(34.dp),
                )
            }
        }

        // Per-item error overlay (non-blocking: user can still swipe vertically to next item)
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
                        .clickable(onClick = onRetryItem)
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

        // Bottom info & lightweight scrubbable progress bar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.Transparent,
                            Color.Black.copy(alpha = 0.48f),
                            Color.Black.copy(alpha = 0.82f),
                        ),
                    ),
                )
                .navigationBarsPadding()
                .padding(start = 14.dp, end = 14.dp, top = 28.dp, bottom = 12.dp),
        ) {
            if (item.remarks.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(accentColor.copy(alpha = 0.86f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = item.remarks,
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            }

            Text(
                text = item.title,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            if (item.content.isNotBlank() && item.content != item.title) {
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = item.content,
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Slider(
                    value = displayFraction,
                    onValueChange = { frac ->
                        scrubbing = true
                        scrubFraction = frac.coerceIn(0f, 1f)
                    },
                    onValueChangeFinished = {
                        if (safeDuration > 0L) {
                            onSeekTo((scrubFraction * safeDuration).toLong())
                        }
                        scrubbing = false
                    },
                    enabled = safeDuration > 0L,
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = accentColor,
                        inactiveTrackColor = Color.White.copy(alpha = 0.28f),
                        disabledThumbColor = Color.White.copy(alpha = 0.4f),
                        disabledActiveTrackColor = Color.White.copy(alpha = 0.35f),
                        disabledInactiveTrackColor = Color.White.copy(alpha = 0.18f),
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(24.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "${formatDurationShort((displayPositionMs / 1000L).toInt())} / ${formatDurationShort((safeDuration / 1000L).toInt())}",
                    color = Color.White.copy(alpha = 0.78f),
                    fontSize = 11.sp,
                )
            }
        }
    }
}
