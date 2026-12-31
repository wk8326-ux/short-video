package you.deepfuck.shortvideo.ui.dualtrack

import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import kotlinx.coroutines.flow.distinctUntilChanged
import you.deepfuck.shortvideo.data.V1AlistFolderTile
import you.deepfuck.shortvideo.data.V1CatalogCategory
import you.deepfuck.shortvideo.data.V1MediaItem
import you.deepfuck.shortvideo.data.V1MediaSource
import you.deepfuck.shortvideo.data.V1QualityFilter
import you.deepfuck.shortvideo.data.V1SortMode
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun CatalogScreen(
    sources: List<V1MediaSource>,
    selectedSourceId: String?,
    categoryItems: List<V1CatalogCategory>,
    selectedCategory: String,
    selectedCategoryId: String,
    folders: List<V1AlistFolderTile>,
    currentFolderPath: String?,
    sortMode: V1SortMode,
    qualityFilter: V1QualityFilter,
    heroItems: List<V1MediaItem>,
    items: List<V1MediaItem>,
    loading: Boolean,
    loadingMore: Boolean,
    hasMore: Boolean,
    error: String?,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onSelectSource: (String?) -> Unit,
    onSelectCategory: (V1CatalogCategory) -> Unit,
    onOpenFolder: (String) -> Unit,
    onNavigateUpFolder: () -> Unit,
    onSelectSort: (V1SortMode) -> Unit,
    onToggleQuality: () -> Unit,
    onOpenHistory: () -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenDetail: (V1MediaItem) -> Unit,
    randomPlayLoading: Boolean = false,
    onPlayRandom: () -> Unit = {},
    onOpenMotionSourcePanel: (() -> Unit)? = null,
    onOpenMotionCategoryPanel: (() -> Unit)? = null,
) {
    val colors = LocalDualTrackColors.current
    val motionSkin = LocalMotionSkin.current
    val enabledSources = remember(sources) { sources.filter { it.enabled } }
    val activeSource = remember(enabledSources, selectedSourceId) {
        selectedSourceId?.let { id -> enabledSources.firstOrNull { it.id == id } }
    }
    var channelMenuExpanded by remember { mutableStateOf(false) }
    var filterSheetOpen by remember { mutableStateOf(false) }
    val maxChannelMenuHeight = (LocalConfiguration.current.screenHeightDp * 0.68f).dp

    val uniqueCategories = remember(categoryItems) {
        val seenKeys = mutableSetOf<String>()
        categoryItems.filter { cat ->
            val trimmed = cat.name.trim()
            if (trimmed.isEmpty()) return@filter false
            if (trimmed == "全部") {
                seenKeys.add("全部")
            } else {
                seenKeys.add("${cat.id}:$trimmed")
            }
        }
    }
    val categoryRowState = rememberLazyListState()
    LaunchedEffect(selectedCategoryId, selectedCategory, uniqueCategories) {
        val idx = uniqueCategories.indexOfFirst {
            (it.name == "全部" && selectedCategory == "全部") ||
                (it.id == selectedCategoryId && it.name == selectedCategory)
        }
        if (idx >= 0) {
            categoryRowState.animateScrollToItem(idx)
        }
    }

    val gridState = rememberLazyGridState()
    LaunchedEffect(selectedSourceId, selectedCategoryId, selectedCategory, currentFolderPath) {
        gridState.scrollToItem(0)
    }
    LaunchedEffect(gridState, hasMore, loading, loadingMore, items.size) {
        snapshotFlow {
            val layoutInfo = gridState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to layoutInfo.totalItemsCount
        }
            .distinctUntilChanged()
            .collect { (lastVisible, totalCount) ->
                if (hasMore && !loading && !loadingMore && totalCount > 0 && lastVisible >= totalCount - 6) {
                    onLoadMore()
                }
            }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Minimalist Top Header: Left e· Brand Logo (Source Dropdown) + Center F░░K (Random Quick-Play) + Right 4-Square Icon (Channel Dropdown)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .padding(horizontal = 14.dp),
        ) {
            SourceSwitcherButtonAndMenu(
                sources = sources,
                selectedSourceId = selectedSourceId,
                onSelectSource = onSelectSource,
                onOpenMotionPanel = onOpenMotionSourcePanel,
                modifier = Modifier.align(Alignment.CenterStart),
            )

            BrandFuckQuickPlayBadge(
                loading = randomPlayLoading,
                listLoading = loading,
                onClick = onPlayRandom,
                modifier = Modifier.align(Alignment.Center),
            )

            Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                val channelActive = selectedCategory != "全部" && selectedCategory.isNotBlank()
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
                        contentDescription = "切换源内栏目",
                        tint = if (channelActive) colors.accent else colors.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                    if (channelActive) {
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

                if (!useMotionCategoryPanel) {
                    DropdownMenu(
                        expanded = channelMenuExpanded,
                        onDismissRequest = { channelMenuExpanded = false },
                        modifier = Modifier
                            .background(colors.bgCard)
                            .heightIn(max = maxChannelMenuHeight),
                    ) {
                        uniqueCategories.forEach { category ->
                            val active = (category.name == "全部" && selectedCategory == "全部") ||
                                (category.id == selectedCategoryId && category.name == selectedCategory)
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = category.name,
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
                                    onSelectCategory(category)
                                },
                            )
                        }
                    }
                }
            }
        }

        var userPullRefreshing by remember { mutableStateOf(false) }
        LaunchedEffect(loading) {
            if (!loading) userPullRefreshing = false
        }
        PullToRefreshBox(
            isRefreshing = userPullRefreshing,
            onRefresh = {
                userPullRefreshing = true
                onRefresh()
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
            // Plan B: Hero Banner stays on top and smoothly collapses/expands when switching categories
            item(key = "home_hero_slot", span = { GridItemSpan(3) }) {
                var cachedHeroItems by remember { mutableStateOf(heroItems) }
                if (heroItems.isNotEmpty()) {
                    cachedHeroItems = heroItems
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = heroItems.isNotEmpty(),
                    enter = expandVertically(
                        animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
                    ) + fadeIn(animationSpec = tween(durationMillis = 220)),
                    exit = shrinkVertically(
                        animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
                    ) + fadeOut(animationSpec = tween(durationMillis = 170)),
                ) {
                    if (cachedHeroItems.isNotEmpty()) {
                        HeroBannerCarousel(
                            heroItems = cachedHeroItems,
                            imageLoader = imageLoader,
                            resolveImageUrl = resolveImageUrl,
                            onOpenDetail = onOpenDetail,
                        )
                    }
                }
            }

            // Borderless Category Tabs + Feathered Fade Edge + Unified Filter Trigger
            item(span = { GridItemSpan(3) }) {
                val filterActive = sortMode != V1SortMode.HOT || qualityFilter == V1QualityFilter.UHD_4K
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (motionSkin.enabled && onOpenMotionCategoryPanel != null) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(colors.bgCard)
                                    .border(1.dp, colors.borderSubtle, RoundedCornerShape(999.dp))
                                    .skinBounceClickable(haptic = true) { onOpenMotionSourcePanel?.invoke() }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(colors.accent),
                                )
                                Text(
                                    text = activeSource?.name ?: "全部聚合",
                                    color = colors.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (selectedCategory != "全部") colors.accentSoft else colors.bgPanel)
                                    .border(
                                        1.dp,
                                        if (selectedCategory != "全部") colors.accentBorder else colors.borderSubtle,
                                        RoundedCornerShape(999.dp),
                                    )
                                    .skinBounceClickable(haptic = true) { onOpenMotionCategoryPanel.invoke() }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = selectedCategory.ifBlank { "全部" },
                                    color = if (selectedCategory != "全部") colors.accent else colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Icon(
                                    imageVector = Icons.Outlined.KeyboardArrowDown,
                                    contentDescription = "切换栏目",
                                    tint = if (selectedCategory != "全部") colors.accent else colors.textTertiary,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    } else {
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
                                items(
                                    uniqueCategories,
                                    key = { "${it.id}:${it.name}" },
                                ) { category ->
                                    val active = (category.name == "全部" && selectedCategory == "全部") ||
                                        (category.id == selectedCategoryId && category.name == selectedCategory)
                                    Column(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { onSelectCategory(category) }
                                            .padding(horizontal = 2.dp, vertical = 4.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Text(
                                            text = category.name,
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
                            }
                            // Smooth feathered fade edge leading into Filter button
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
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .skinBounceClickable { filterSheetOpen = true }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Tune,
                                contentDescription = "筛选",
                                tint = if (filterActive) colors.accent else colors.textSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "筛选",
                                color = if (filterActive) colors.accent else colors.textSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        if (filterActive) {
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

            val showBreadcrumb = activeSource?.provider == "alist" &&
                !currentFolderPath.isNullOrBlank() &&
                currentFolderPath != activeSource.rootPath
            if (showBreadcrumb) {
                item(span = { GridItemSpan(3) }) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.bgPanel)
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FolderOpen,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = currentFolderPath.orEmpty(),
                                color = colors.textSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onNavigateUpFolder)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = "返回上级",
                                tint = colors.accent,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "返回",
                                color = colors.accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }

            if (folders.isNotEmpty() && !(loading && items.isEmpty())) {
                items(folders.distinctBy { it.path }, key = { "folder:${it.path}" }) { folder ->
                    FolderTileCard(
                        folder = folder,
                        onClick = { onOpenFolder(folder.path) },
                    )
                }
            }

            if (loading && items.isEmpty() && folders.isEmpty()) {
                item(span = { GridItemSpan(3) }) {
                    HomeSkeletonOverlay()
                }
            } else if (!error.isNullOrBlank() && items.isEmpty() && folders.isEmpty()) {
                item(span = { GridItemSpan(3) }) {
                    EmptyStateView(
                        icon = Icons.Outlined.Movie,
                        title = "片库加载失败",
                        subtitle = error,
                        actionLabel = "重试",
                        onAction = onRefresh,
                    )
                }
            } else if (items.isEmpty() && folders.isEmpty()) {
                val emptyTitle = when {
                    enabledSources.isEmpty() -> "尚未启用片源"
                    activeSource != null -> "当前栏目暂无影片"
                    else -> "暂无可展示影片"
                }
                val emptySubtitle = when {
                    enabledSources.isEmpty() -> "请前往「设置」添加并启用 AList、Emby 或 TVBox 片源。"
                    activeSource != null -> "「${activeSource.name} · ${selectedCategory.ifBlank { "全部" }}」返回了 0 部影片，可能是片源接口暂不可用或筛选条件过严。"
                    else -> "当前已启用的片源在该栏目下未返回影片，可尝试刷新片库或切换筛选条件。"
                }
                item(span = { GridItemSpan(3) }) {
                    EmptyStateView(
                        icon = Icons.Outlined.Movie,
                        title = emptyTitle,
                        subtitle = emptySubtitle,
                        actionLabel = "刷新片库",
                        onAction = onRefresh,
                    )
                }
            } else if (items.isNotEmpty()) {
                val waterfallKey = "${activeSource?.id}:$selectedCategory:$sortMode:$qualityFilter"
                itemsIndexed(items.distinctBy { it.id }, key = { _, it -> it.id }) { index, item ->
                    PosterCard(
                        item = item,
                        imageLoader = imageLoader,
                        resolveImageUrl = resolveImageUrl,
                        onClick = { onOpenDetail(item) },
                        modifier = Modifier.skinWaterfallStagger(index = index, resetKey = waterfallKey),
                    )
                }

                item(span = { GridItemSpan(3) }) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        when {
                            loadingMore -> {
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
                            hasMore -> {
                                Text(
                                    text = "加载更多影片",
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
                                    text = "已展示全部 ${items.size} 部内容",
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

    if (filterSheetOpen) {
        SkinDampedBottomSheet(
            onDismissRequest = { filterSheetOpen = false },
            allowHalfAnchor = true,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "排序与画质筛选",
                        color = colors.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "重置",
                        color = colors.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                if (sortMode != V1SortMode.HOT) onSelectSort(V1SortMode.HOT)
                                if (qualityFilter == V1QualityFilter.UHD_4K) onToggleQuality()
                                filterSheetOpen = false
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("排序方式", color = colors.textSecondary, fontSize = 12.sp)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        V1SortMode.entries.forEach { mode ->
                            val selected = sortMode == mode
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) colors.accentSoft else colors.bgPanel)
                                    .border(
                                        1.dp,
                                        if (selected) colors.accentBorder else colors.borderSubtle,
                                        RoundedCornerShape(8.dp),
                                    )
                                    .clickable {
                                        onSelectSort(mode)
                                        filterSheetOpen = false
                                    }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = mode.label,
                                    color = if (selected) colors.accent else colors.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("清晰度", color = colors.textSecondary, fontSize = 12.sp)
                    val uhdOnly = qualityFilter == V1QualityFilter.UHD_4K
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("全部清晰度" to false, "仅看 4K" to true).forEach { (label, targetUhd) ->
                            val selected = uhdOnly == targetUhd
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) colors.accentSoft else colors.bgPanel)
                                    .border(
                                        1.dp,
                                        if (selected) colors.accentBorder else colors.borderSubtle,
                                        RoundedCornerShape(8.dp),
                                    )
                                    .clickable {
                                        if (uhdOnly != targetUhd) onToggleQuality()
                                        filterSheetOpen = false
                                    }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = label,
                                    color = if (selected) colors.accent else colors.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

/**
 * Shared top-left brand logo source switcher used by both Movie Wall and Short-Video Browser.
 * - Uses a slower, delayed 360° spin so the user catches the motion when focus returns after picking a source.
 * - Separates sources into "影视墙" and "短视频流" sections.
 * - Clips long source names with a smooth horizontal right-fade mask so badges and checkmarks stay clean.
 */
@Composable
internal fun SourceSwitcherButtonAndMenu(
    sources: List<V1MediaSource>,
    selectedSourceId: String?,
    onSelectSource: (String?) -> Unit,
    modifier: Modifier = Modifier,
    onOpenMotionPanel: (() -> Unit)? = null,
) {
    val colors = LocalDualTrackColors.current
    val motionSkin = LocalMotionSkin.current
    val useMotionPanel = motionSkin.enabled && onOpenMotionPanel != null
    val scope = rememberCoroutineScope()
    val enabledSources = remember(sources) { sources.filter { it.enabled } }
    val wallSources = remember(enabledSources) { enabledSources.filter { it.layout != "feed" && it.layout != "live" } }
    val feedSources = remember(enabledSources) { enabledSources.filter { it.layout == "feed" } }
    val liveSources = remember(enabledSources) { enabledSources.filter { it.layout == "live" } }
    val activeSource = remember(enabledSources, selectedSourceId) {
        selectedSourceId?.let { id -> enabledSources.firstOrNull { it.id == id } }
    }
    var menuExpanded by remember { mutableStateOf(false) }
    var logoRotationTarget by remember { mutableFloatStateOf(0f) }
    val logoRotation by animateFloatAsState(
        targetValue = logoRotationTarget,
        animationSpec = tween(
            durationMillis = DualTrackMotion.LOGO_TURN_DURATION_MS,
            easing = DualTrackMotion.LogoPowerEasing,
        ),
        label = "brand_logo_rotation",
    )

    fun triggerSpinDelayed() {
        scope.launch {
            delay(DualTrackMotion.LOGO_TURN_DELAY_MS)
            logoRotationTarget += 360f
        }
    }

    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .bounceClickable(pressedScale = 0.90f, haptic = true) {
                    if (useMotionPanel) {
                        onOpenMotionPanel?.invoke()
                    } else {
                        menuExpanded = true
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            BrandEDotLogo(
                modifier = Modifier
                    .size(26.dp)
                    .graphicsLayer { rotationZ = logoRotation },
            )
        }

        if (!useMotionPanel) DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            modifier = Modifier
                .background(colors.bgCard)
                .widthIn(min = 216.dp, max = 256.dp),
        ) {
            DropdownMenuItem(
                text = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "全部聚合",
                            color = if (activeSource == null) colors.accent else colors.textPrimary,
                            fontWeight = if (activeSource == null) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.bgPanel)
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = "影视墙",
                                color = colors.textTertiary,
                                fontSize = 10.sp,
                            )
                        }
                    }
                },
                trailingIcon = if (activeSource == null) {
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
                    menuExpanded = false
                    if (activeSource != null) triggerSpinDelayed()
                    onSelectSource(null)
                },
            )

            if (wallSources.isNotEmpty()) {
                HorizontalDivider(
                    color = colors.borderSubtle,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
                Text(
                    text = "影视墙",
                    color = colors.textTertiary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
                wallSources.forEach { src ->
                    val selected = activeSource?.id == src.id
                    val isAlist = src.provider == "alist" || src.provider == "openlist"
                    val isEmby = src.provider == "emby"
                    val badgeLabel = when {
                        isAlist -> "AList"
                        isEmby -> "Emby"
                        else -> "TVBox"
                    }
                    val badgeBg = when {
                        isAlist -> colors.accentSoft
                        isEmby -> colors.warnSoft
                        else -> colors.okSoft
                    }
                    val badgeFg = when {
                        isAlist -> colors.accent
                        isEmby -> colors.warn
                        else -> colors.ok
                    }
                    SourceSwitcherMenuRow(
                        name = src.name,
                        badgeLabel = badgeLabel,
                        badgeBg = badgeBg,
                        badgeFg = badgeFg,
                        selected = selected,
                        onClick = {
                            menuExpanded = false
                            if (!selected) triggerSpinDelayed()
                            onSelectSource(src.id)
                        },
                    )
                }
            }

            if (feedSources.isNotEmpty()) {
                HorizontalDivider(
                    color = colors.borderSubtle,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
                Text(
                    text = "短视频流",
                    color = colors.textTertiary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
                feedSources.forEach { src ->
                    val selected = activeSource?.id == src.id
                    SourceSwitcherMenuRow(
                        name = src.name,
                        badgeLabel = "短视频",
                        badgeBg = colors.accentSoft,
                        badgeFg = colors.accent,
                        selected = selected,
                        onClick = {
                            menuExpanded = false
                            if (!selected) triggerSpinDelayed()
                            onSelectSource(src.id)
                        },
                    )
                }
            }

            if (liveSources.isNotEmpty()) {
                HorizontalDivider(
                    color = colors.borderSubtle,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
                Text(
                    text = "纯净直播",
                    color = colors.textTertiary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
                liveSources.forEach { src ->
                    val selected = activeSource?.id == src.id
                    SourceSwitcherMenuRow(
                        name = src.name,
                        badgeLabel = "直播",
                        badgeBg = colors.okSoft,
                        badgeFg = colors.ok,
                        selected = selected,
                        onClick = {
                            menuExpanded = false
                            if (!selected) triggerSpinDelayed()
                            onSelectSource(src.id)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SourceSwitcherMenuRow(
    name: String,
    badgeLabel: String,
    badgeBg: Color,
    badgeFg: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    DropdownMenuItem(
        text = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = name,
                        color = if (selected) colors.accent else colors.textPrimary,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    // Subtle right-edge fade mask for long source names (matches sleek compact menu aesthetic)
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(22.dp)
                            .height(20.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(Color.Transparent, colors.bgCard),
                                ),
                            ),
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(badgeBg)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = badgeLabel,
                        color = badgeFg,
                        fontSize = 10.sp,
                        maxLines = 1,
                    )
                }
            }
        },
        trailingIcon = if (selected) {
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
        onClick = onClick,
    )
}

@Composable
private fun FolderTileCard(
    folder: V1AlistFolderTile,
    onClick: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.bgCard)
            .border(1.dp, colors.borderSubtle, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.Folder,
            contentDescription = folder.name,
            tint = colors.accent,
            modifier = Modifier.size(28.dp),
        )
        Text(
            text = folder.name,
            color = colors.textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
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

    LaunchedEffect(count, heroItems.firstOrNull()?.id) {
        if (count <= 1) return@LaunchedEffect
        while (true) {
            delay(4500L)
            if (!pagerState.isScrollInProgress) {
                pagerState.animateScrollToPage(
                    page = pagerState.currentPage + 1,
                    animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
                )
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
                        if (item.rating > 0.1) {
                            Text(
                                text = String.format(Locale.US, "%.1f 分", item.rating),
                                color = Color(0xFFFBBF24),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        val heroMetaParts = listOfNotNull(
                            item.year.takeIf { it > 0 }?.toString(),
                            item.category.takeIf { it.isNotBlank() },
                            item.qualityTag.takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                        if (heroMetaParts.isNotBlank()) {
                            Text(
                                text = heroMetaParts,
                                color = Color.White.copy(alpha = 0.84f),
                                fontSize = 11.sp,
                            )
                        }
                    }
                    var logoFailed by remember(item.id, item.logoUrl) { mutableStateOf(false) }
                    if (item.logoUrl.isNotBlank() && !logoFailed) {
                        AsyncImage(
                            model = resolveImageUrl(item.logoUrl, 480),
                            imageLoader = imageLoader,
                            contentDescription = item.title,
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.CenterStart,
                            onError = { logoFailed = true },
                            modifier = Modifier
                                .heightIn(max = 42.dp)
                                .widthIn(max = 210.dp),
                        )
                    } else {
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
        }

        if (count > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(count) { idx ->
                    val selected = idx == activeIndex
                    val dotWidth by animateDpAsState(
                        targetValue = if (selected) 18.dp else 6.dp,
                        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
                        label = "hero_dot",
                    )
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 3.dp)
                            .width(dotWidth)
                            .height(5.dp)
                            .clip(CircleShape)
                            .background(if (selected) colors.accent else colors.textTertiary.copy(alpha = 0.45f)),
                    )
                }
            }
        }
    }
}
