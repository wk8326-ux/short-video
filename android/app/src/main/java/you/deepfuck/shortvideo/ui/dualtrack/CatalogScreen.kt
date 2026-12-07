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
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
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
) {
    val colors = LocalDualTrackColors.current
    val enabledSources = remember(sources) { sources.filter { it.enabled } }
    val activeSource = remember(enabledSources, selectedSourceId) {
        selectedSourceId?.let { id -> enabledSources.firstOrNull { it.id == id } }
    }
    var sourceMenuExpanded by remember { mutableStateOf(false) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var categoryJumpOpen by remember { mutableStateOf(false) }

    val uniqueCategories = remember(categoryItems) {
        categoryItems.distinctBy { "${it.id}:${it.name}" }
    }
    val categoryRowState = rememberLazyListState()
    LaunchedEffect(selectedCategoryId, selectedCategory, uniqueCategories) {
        val idx = uniqueCategories.indexOfFirst { it.id == selectedCategoryId && it.name == selectedCategory }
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
        // Top Header with compact Source Switcher + Refresh & History icon buttons
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Box {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { sourceMenuExpanded = true }
                        .padding(vertical = 6.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = activeSource?.name ?: "全部聚合",
                        color = colors.textPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = "切换片源",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(19.dp),
                    )
                }

                DropdownMenu(
                    expanded = sourceMenuExpanded,
                    onDismissRequest = { sourceMenuExpanded = false },
                    modifier = Modifier.background(colors.bgCard),
                ) {
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "全部聚合",
                                    color = if (activeSource == null) colors.accent else colors.textPrimary,
                                    fontWeight = if (activeSource == null) FontWeight.SemiBold else FontWeight.Normal,
                                )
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
                            sourceMenuExpanded = false
                            onSelectSource(null)
                        },
                    )
                    enabledSources.forEach { src ->
                        val selected = activeSource?.id == src.id
                        val isAlist = src.provider == "alist" || src.provider == "openlist"
                        val isEmby = src.provider == "emby"
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = src.name,
                                        color = if (selected) colors.accent else colors.textPrimary,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(
                                                when {
                                                    isAlist -> colors.accentSoft
                                                    isEmby -> colors.warnSoft
                                                    else -> colors.okSoft
                                                },
                                            )
                                            .padding(horizontal = 5.dp, vertical = 1.dp),
                                    ) {
                                        Text(
                                            text = when {
                                                isAlist -> "AList"
                                                isEmby -> "Emby"
                                                else -> "TVBox"
                                            },
                                            color = when {
                                                isAlist -> colors.accent
                                                isEmby -> colors.warn
                                                else -> colors.ok
                                            },
                                            fontSize = 10.sp,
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
                            onClick = {
                                sourceMenuExpanded = false
                                onSelectSource(src.id)
                            },
                        )
                    }
                }
            }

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
                Box {
                    val filterOrSortActive = sortMode != V1SortMode.HOT || qualityFilter == V1QualityFilter.UHD_4K
                    IconButton(onClick = { sortMenuExpanded = true }) {
                        Icon(
                            imageVector = Icons.Outlined.SwapVert,
                            contentDescription = "排序与画质筛选",
                            tint = if (filterOrSortActive) colors.accent else colors.textSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = sortMenuExpanded,
                        onDismissRequest = { sortMenuExpanded = false },
                        modifier = Modifier.background(colors.bgCard),
                    ) {
                        V1SortMode.entries.forEach { mode ->
                            val selected = sortMode == mode
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = mode.label,
                                        color = if (selected) colors.accent else colors.textPrimary,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    )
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
                                onClick = {
                                    sortMenuExpanded = false
                                    onSelectSort(mode)
                                },
                            )
                        }
                        HorizontalDivider(color = colors.borderSubtle)
                        val uhdOnly = qualityFilter == V1QualityFilter.UHD_4K
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.HighQuality,
                                        contentDescription = null,
                                        tint = if (uhdOnly) colors.accent else colors.textSecondary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "仅看 4K",
                                        color = if (uhdOnly) colors.accent else colors.textPrimary,
                                        fontWeight = if (uhdOnly) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                }
                            },
                            trailingIcon = if (uhdOnly) {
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
                                sortMenuExpanded = false
                                onToggleQuality()
                            },
                        )
                    }
                }
            }
        }

        LazyVerticalGrid(
            state = gridState,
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

            // Dynamic Category Row + Quick Category Jump Entry
            item(span = { GridItemSpan(3) }) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LazyRow(
                        state = categoryRowState,
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            uniqueCategories,
                            key = { "${it.id}:${it.name}" },
                        ) { category ->
                            val active = category.id == selectedCategoryId && category.name == selectedCategory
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
                                    text = category.name,
                                    color = if (active) colors.textOnAccent else colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }
                    }

                    if (uniqueCategories.size > 1) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.bgPanel)
                                .border(1.dp, colors.borderSubtle, RoundedCornerShape(8.dp))
                                .clickable { categoryJumpOpen = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.GridView,
                                contentDescription = "全部栏目跳转",
                                tint = colors.textSecondary,
                                modifier = Modifier.size(17.dp),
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
                item(span = { GridItemSpan(3) }) {
                    EmptyStateView(
                        icon = Icons.Outlined.Movie,
                        title = "暂无可展示影片",
                        subtitle = "请在设置中添加并启用 AList 或 TVBox 片源，或切换筛选条件。",
                        actionLabel = "刷新片库",
                        onAction = onRefresh,
                    )
                }
            } else if (items.isNotEmpty()) {
                items(items.distinctBy { it.id }, key = { it.id }) { item ->
                    PosterCard(
                        item = item,
                        imageLoader = imageLoader,
                        resolveImageUrl = resolveImageUrl,
                        onClick = { onOpenDetail(item) },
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

    if (categoryJumpOpen) {
        AlertDialog(
            onDismissRequest = { categoryJumpOpen = false },
            containerColor = colors.bgCard,
            title = {
                Text(
                    text = "全部栏目 (${uniqueCategories.size})",
                    color = colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        uniqueCategories.forEach { category ->
                            val active = category.id == selectedCategoryId && category.name == selectedCategory
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (active) colors.accent else colors.bgPanel)
                                    .border(
                                        1.dp,
                                        if (active) colors.accent else colors.borderSubtle,
                                        RoundedCornerShape(8.dp),
                                    )
                                    .clickable {
                                        categoryJumpOpen = false
                                        onSelectCategory(category)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                            ) {
                                Text(
                                    text = category.name,
                                    color = if (active) colors.textOnAccent else colors.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { categoryJumpOpen = false }) {
                    Text("关闭", color = colors.textSecondary)
                }
            },
        )
    }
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
