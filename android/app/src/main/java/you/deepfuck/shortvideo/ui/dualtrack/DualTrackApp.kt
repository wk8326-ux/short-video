package you.deepfuck.shortvideo.ui.dualtrack

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import you.deepfuck.shortvideo.DualTrackViewModel
import you.deepfuck.shortvideo.data.TvBoxSubscription
import you.deepfuck.shortvideo.data.V1MainTab
import you.deepfuck.shortvideo.data.V1MediaSource
import you.deepfuck.shortvideo.ui.AppUpdateDialog

@Composable
internal fun DualTrackApp(
    viewModel: DualTrackViewModel,
    pipMode: Boolean,
    fullscreen: Boolean,
    onFullscreenChanged: (Boolean) -> Unit,
    onPipRequested: () -> Unit,
    onDownloadAppUpdate: () -> Unit,
    onInstallAppUpdate: (String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snapshot by viewModel.playback.snapshot.collectAsStateWithLifecycle()

    var pendingClearHistory by rememberSaveable { mutableStateOf(false) }
    var pendingDeleteSource by remember { mutableStateOf<V1MediaSource?>(null) }
    var pendingDeleteSubscription by remember { mutableStateOf<TvBoxSubscription?>(null) }
    var runtimeLogsDialogOpen by remember { mutableStateOf(false) }
    var backupDialogOpen by remember { mutableStateOf(false) }
    var backupExportJson by remember { mutableStateOf("") }
    var runtimeLogsText by remember { mutableStateOf("") }
    var inAppMiniPlayer by remember { mutableStateOf(false) }
    var showBrandSplash by remember { mutableStateOf(!BrandSplashSession.hasPlayedThisProcess) }

    LaunchedEffect(state.playerOpen, pipMode) {
        if (!state.playerOpen || pipMode) {
            inAppMiniPlayer = false
        }
    }

    val transitionCoordinator = remember { MotionTransitionCoordinator() }

    DualTrackTheme(mode = state.theme, motionSkinEnabled = state.motionSkinEnabled) {
        CompositionLocalProvider(LocalMotionTransitionCoordinator provides transitionCoordinator) {
        val colors = LocalDualTrackColors.current
        val motionSkin = LocalMotionSkin.current
        val overlayState = rememberMotionOverlayState()

        LaunchedEffect(motionSkin.enabled, state.activeTab) {
            if ((!motionSkin.enabled || state.activeTab != V1MainTab.CATALOG) && overlayState.isOpen) {
                overlayState.close()
            }
        }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = colors.bgBase,
            contentColor = colors.textPrimary,
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val rootWidthPx = with(LocalDensity.current) { maxWidth.toPx().coerceAtLeast(1f) }
                val rootHeightPx = with(LocalDensity.current) { maxHeight.toPx().coerceAtLeast(1f) }
                val detailRecess by animateFloatAsState(
                    targetValue = if (motionSkin.enabled && state.detailOpen) 1f else 0f,
                    animationSpec = tween(durationMillis = 390, easing = DualTrackMotion.FluidMorphEasing),
                    label = "detail_bg_recess",
                )
                BackHandler(enabled = motionSkin.enabled && overlayState.isOpen) {
                    overlayState.close()
                }
                BackHandler(enabled = state.drawerMode != null) {
                    viewModel.openDrawer(null)
                }
                val fullPlayerVisible = state.playerOpen && (!inAppMiniPlayer || pipMode)
                BackHandler(enabled = fullPlayerVisible && state.drawerMode == null) {
                    if (fullscreen) {
                        onFullscreenChanged(false)
                    } else {
                        viewModel.closePlayer()
                    }
                }
                BackHandler(enabled = !fullPlayerVisible && state.facetOpen) {
                    viewModel.closeFacet()
                }
                BackHandler(enabled = !fullPlayerVisible && !state.facetOpen && state.detailOpen) {
                    viewModel.closeDetail()
                }
                BackHandler(enabled = !fullPlayerVisible && !state.facetOpen && !state.detailOpen && state.historyOpen) {
                    viewModel.closeHistory()
                }
                val activeCatalogSource = state.sources.firstOrNull { it.id == state.selectedCatalogSourceId }
                val feedPlayerVisible = state.feed.playerOpen && state.feed.items.isNotEmpty()
                val livePlayerVisible = state.live.playerOpen && state.live.rooms.isNotEmpty()
                val canNavigateUpFolder = !fullPlayerVisible &&
                    !feedPlayerVisible &&
                    !livePlayerVisible &&
                    !state.facetOpen &&
                    !state.detailOpen &&
                    !state.historyOpen &&
                    state.activeTab == V1MainTab.CATALOG &&
                    activeCatalogSource?.provider == "alist" &&
                    !state.catalogFolderPath.isNullOrBlank() &&
                    state.catalogFolderPath != activeCatalogSource.rootPath
                BackHandler(enabled = canNavigateUpFolder) {
                    viewModel.navigateUpAlistFolder()
                }
                BackHandler(
                    enabled = !fullPlayerVisible &&
                        !feedPlayerVisible &&
                        !livePlayerVisible &&
                        !state.facetOpen &&
                        !state.detailOpen &&
                        !state.historyOpen &&
                        !canNavigateUpFolder &&
                        state.activeTab != V1MainTab.CATALOG,
                ) {
                    viewModel.selectTab(V1MainTab.CATALOG)
                }

                // Unified right-panel categories for the active catalog mode (used in Motion Skin)
                val overlayCategories = remember(
                    activeCatalogSource?.layout,
                    state.categoryItems,
                    state.selectedCategory,
                    state.selectedCategoryId,
                    state.feed.categories,
                    state.feed.selectedCategoryId,
                    state.feed.searchQuery,
                    state.live.categories,
                    state.live.selectedCategoryId,
                ) {
                    when (activeCatalogSource?.layout) {
                        "feed" -> {
                            val isRandom = state.feed.selectedCategoryId.isBlank() && state.feed.searchQuery.isBlank()
                            buildList {
                                add(MotionOverlayCategoryItem(id = "__random__", name = "随机推荐", selected = isRandom))
                                state.feed.categories.forEach { cat ->
                                    add(
                                        MotionOverlayCategoryItem(
                                            id = cat.id,
                                            name = cat.name,
                                            selected = state.feed.selectedCategoryId == cat.id,
                                        ),
                                    )
                                }
                            }
                        }
                        "live" -> {
                            if (state.live.categories.isEmpty()) {
                                emptyList()
                            } else {
                                buildList {
                                    add(
                                        MotionOverlayCategoryItem(
                                            id = "__all__",
                                            name = "全部",
                                            selected = state.live.selectedCategoryId.isBlank(),
                                        ),
                                    )
                                    state.live.categories.forEach { cat ->
                                        add(
                                            MotionOverlayCategoryItem(
                                                id = cat.id,
                                                name = cat.name,
                                                selected = state.live.selectedCategoryId == cat.id,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                        else -> {
                            val seenKeys = mutableSetOf<String>()
                            state.categoryItems.mapNotNull { cat ->
                                val trimmed = cat.name.trim()
                                if (trimmed.isEmpty()) return@mapNotNull null
                                val added = if (trimmed == "全部") seenKeys.add("全部") else seenKeys.add("${cat.id}:$trimmed")
                                if (!added) return@mapNotNull null
                                val active = (cat.name == "全部" && state.selectedCategory == "全部") ||
                                    (cat.id == state.selectedCategoryId && cat.name == state.selectedCategory)
                                MotionOverlayCategoryItem(id = cat.id, name = cat.name, selected = active)
                            }
                        }
                    }
                }

                val allowOverlaySwipe = motionSkin.enabled &&
                    state.activeTab == V1MainTab.CATALOG &&
                    !fullPlayerVisible &&
                    !feedPlayerVisible &&
                    !livePlayerVisible &&
                    !state.detailOpen &&
                    !state.facetOpen &&
                    !state.historyOpen

                // Base 4-Tab Shell (Direct Entry, Pure Local Dual-Track)
                // Scales smoothly into background recession during Card-to-Detail shared expansion.
                val shellCornerDp = (22f * detailRecess).dp
                val shellScale = 1f - 0.065f * detailRecess
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            if (detailRecess > 0.002f) {
                                scaleX = shellScale
                                scaleY = shellScale
                                alpha = 1f - 0.22f * detailRecess
                            }
                        }
                        .then(
                            if (detailRecess > 0.002f) Modifier.clip(RoundedCornerShape(shellCornerDp)) else Modifier,
                        )
                        .skinHomeOverlayBlur(progress = overlayState.absProgress, skin = motionSkin)
                        .skinOverlaySwipeGesture(
                            state = overlayState,
                            enabled = allowOverlaySwipe,
                            allowRightPanel = overlayCategories.isNotEmpty(),
                        )
                        .statusBarsPadding(),
                ) {
                    val density = LocalDensity.current
                    val tabSlidePx = with(density) { 14.dp.roundToPx() }
                    val renderTabContent: @Composable (V1MainTab) -> Unit = { targetTab ->
                        when (targetTab) {
                            V1MainTab.CATALOG -> {
                                val renderCatalogMode: @Composable (V1MediaSource?) -> Unit = { sourceForMode ->
                                    if (sourceForMode?.layout == "feed") {
                                        DualTrackFeedBrowserScreen(
                                            sources = state.sources,
                                            selectedSource = sourceForMode,
                                            feed = state.feed,
                                            imageLoader = viewModel.imageLoader,
                                            resolveImageUrl = viewModel::resolveImageUrl,
                                            onSelectSource = viewModel::selectCatalogSource,
                                            onSelectCategory = viewModel::selectFeedCategory,
                                            onSearch = viewModel::searchFeed,
                                            onReloadFeed = {
                                                viewModel.loadFeed(
                                                    sourceId = sourceForMode.id,
                                                    categoryId = state.feed.selectedCategoryId,
                                                    categoryName = state.feed.selectedCategoryName,
                                                    query = state.feed.searchQuery,
                                                )
                                            },
                                            onLoadMore = viewModel::loadMoreFeed,
                                            onOpenItem = viewModel::openFeedPlayerAt,
                                            onPlayRandom = viewModel::playRandomFromCurrentFeed,
                                            onOpenMotionSourcePanel = if (motionSkin.enabled) overlayState::openLeft else null,
                                            onOpenMotionCategoryPanel = if (motionSkin.enabled) overlayState::openRight else null,
                                        )
                                    } else if (sourceForMode?.layout == "live") {
                                        DualTrackLiveBrowserScreen(
                                            sources = state.sources,
                                            selectedSource = sourceForMode,
                                            live = state.live,
                                            imageLoader = viewModel.imageLoader,
                                            resolveImageUrl = viewModel::resolveImageUrl,
                                            onSelectSource = viewModel::selectCatalogSource,
                                            onSelectCategory = viewModel::selectLiveCategory,
                                            onSearch = viewModel::searchLiveRooms,
                                            onReload = {
                                                viewModel.loadLiveRooms(
                                                    sourceId = sourceForMode.id,
                                                    categoryId = state.live.selectedCategoryId,
                                                    categoryName = state.live.selectedCategoryName,
                                                    query = state.live.searchQuery,
                                                )
                                            },
                                            onLoadMore = viewModel::loadMoreLiveRooms,
                                            onOpenRoom = viewModel::openLivePlayerAt,
                                            onPlayRandom = viewModel::playRandomFromCurrentLive,
                                            onOpenMotionSourcePanel = if (motionSkin.enabled) overlayState::openLeft else null,
                                            onOpenMotionCategoryPanel = if (motionSkin.enabled && overlayCategories.isNotEmpty()) overlayState::openRight else null,
                                        )
                                    } else {
                                        CatalogScreen(
                                            sources = state.sources,
                                            selectedSourceId = state.selectedCatalogSourceId,
                                            categoryItems = state.categoryItems,
                                            selectedCategory = state.selectedCategory,
                                            selectedCategoryId = state.selectedCategoryId,
                                            folders = state.catalogFolders,
                                            currentFolderPath = state.catalogFolderPath,
                                            sortMode = state.sortMode,
                                            qualityFilter = state.qualityFilter,
                                            heroItems = state.heroItems,
                                            items = state.catalogItems,
                                            loading = state.catalogLoading,
                                            loadingMore = state.catalogLoadingMore,
                                            hasMore = state.catalogHasMore,
                                            error = state.catalogError,
                                            imageLoader = viewModel.imageLoader,
                                            resolveImageUrl = viewModel::resolveImageUrl,
                                            onSelectSource = viewModel::selectCatalogSource,
                                            onSelectCategory = viewModel::selectCategory,
                                            onOpenFolder = viewModel::openAlistFolder,
                                            onNavigateUpFolder = viewModel::navigateUpAlistFolder,
                                            onSelectSort = viewModel::selectSortMode,
                                            onToggleQuality = viewModel::toggleQualityFilter,
                                            onOpenHistory = viewModel::openHistory,
                                            onRefresh = { viewModel.loadExplore(forceRefresh = true) },
                                            onLoadMore = viewModel::loadMoreExplore,
                                            onOpenDetail = { viewModel.openDetail(it) },
                                            randomPlayLoading = state.randomPlayLoading,
                                            onPlayRandom = viewModel::playRandomFromCurrentCatalog,
                                            onOpenMotionSourcePanel = if (motionSkin.enabled) overlayState::openLeft else null,
                                            onOpenMotionCategoryPanel = if (motionSkin.enabled) overlayState::openRight else null,
                                        )
                                    }
                                }
                                if (motionSkin.enabled) {
                                    Crossfade(
                                        targetState = activeCatalogSource?.id ?: "__all__",
                                        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                                        label = "motion_source_crossfade",
                                    ) { sourceKey ->
                                        val resolvedSource = if (sourceKey == "__all__") {
                                            null
                                        } else {
                                            state.sources.firstOrNull { it.id == sourceKey }
                                        }
                                        renderCatalogMode(resolvedSource)
                                    }
                                } else {
                                    renderCatalogMode(activeCatalogSource)
                                }
                            }
                            V1MainTab.FAVORITES -> FavoritesScreen(
                                favorites = state.favorites,
                                imageLoader = viewModel.imageLoader,
                                resolveImageUrl = viewModel::resolveImageUrl,
                                onOpenDetail = { viewModel.openDetail(it) },
                                onOpenHistory = viewModel::openHistory,
                            )
                            V1MainTab.SEARCH -> SearchScreen(
                                query = state.searchQuery,
                                sourceFilter = state.searchSourceFilter,
                                recentSearches = state.recentSearches,
                                results = state.searchResults,
                                loading = state.searchLoading,
                                error = state.searchError,
                                failedSources = state.searchFailedSources,
                                imageLoader = viewModel.imageLoader,
                                resolveImageUrl = viewModel::resolveImageUrl,
                                onQueryChange = viewModel::updateSearchQuery,
                                onSourceFilterChange = viewModel::updateSearchSourceFilter,
                                onClearRecent = viewModel::clearRecentSearches,
                                onOpenDetail = { viewModel.openDetail(it) },
                            )
                            V1MainTab.SETTINGS -> SettingsScreen(
                                theme = state.theme,
                                sources = state.sources,
                                subscriptions = state.subscriptions,
                                syncingSubscriptions = state.syncingSubscriptions,
                                syncingSubscriptionUrls = state.syncingSubscriptionUrls,
                                busySourceIds = state.busySourceIds,
                                pingingAll = state.pingingAllSources,
                                onToggleTheme = viewModel::toggleTheme,
                                onPingAll = viewModel::pingAllSources,
                                onRefreshAllSubscriptions = viewModel::refreshAllSubscriptions,
                                onRefreshSubscription = viewModel::refreshSubscription,
                                onRemoveSubscription = { pendingDeleteSubscription = it },
                                onOpenAddSource = viewModel::openAddSourceModal,
                                onOpenEditSource = viewModel::openEditSourceModal,
                                onToggleSourceEnabled = viewModel::toggleSourceEnabled,
                                onDeleteSource = { pendingDeleteSource = it },
                                onRestoreBundledSources = viewModel::restoreBundledSources,
                                onCheckUpdate = viewModel::checkForAppUpdate,
                                onClearCaches = viewModel::clearLocalCaches,
                                onOpenRuntimeLogs = {
                                    runtimeLogsText = viewModel.readRuntimeLogs()
                                    runtimeLogsDialogOpen = true
                                },
                                onOpenBackup = {
                                    backupExportJson = viewModel.exportFullBackupJson()
                                    backupDialogOpen = true
                                },
                                cloudMultiRangeEnabled = state.cloudMultiRangeEnabled,
                                onToggleCloudMultiRange = viewModel::setCloudMultiRangeEnabled,
                                motionSkinEnabled = state.motionSkinEnabled,
                                onToggleMotionSkin = viewModel::setMotionSkinEnabled,
                            )
                        }
                    }

                    Box(modifier = Modifier.weight(1f)) {
                        if (motionSkin.enabled) {
                            AnimatedContent(
                                targetState = state.activeTab,
                                transitionSpec = {
                                    val dir = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                                    (slideInHorizontally(
                                        animationSpec = tween(
                                            durationMillis = motionSkin.tabSwitchDurationMs,
                                            easing = FastOutSlowInEasing,
                                        ),
                                    ) { dir * tabSlidePx } + fadeIn(
                                        animationSpec = tween(durationMillis = motionSkin.tabSwitchDurationMs),
                                    )).togetherWith(
                                        slideOutHorizontally(
                                            animationSpec = tween(
                                                durationMillis = motionSkin.collapseDurationMs,
                                                easing = FastOutSlowInEasing,
                                            ),
                                        ) { -dir * tabSlidePx } + fadeOut(
                                            animationSpec = tween(durationMillis = motionSkin.collapseDurationMs),
                                        ),
                                    )
                                },
                                label = "motion_main_tab_transition",
                            ) { targetTab ->
                                renderTabContent(targetTab)
                            }
                        } else {
                            renderTabContent(state.activeTab)
                        }
                    }

                    HorizontalDivider(color = colors.borderSubtle)
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.bgGlass)
                            .navigationBarsPadding()
                            .height(58.dp),
                    ) {
                        if (motionSkin.enabled) {
                            val tabCount = V1MainTab.entries.size
                            val tabWidth = maxWidth / tabCount
                            val indicatorWidth = 28.dp
                            val activeIndex = V1MainTab.entries.indexOf(state.activeTab).coerceAtLeast(0)
                            val indicatorOffset by animateDpAsState(
                                targetValue = tabWidth * activeIndex + (tabWidth - indicatorWidth) / 2,
                                animationSpec = spring(
                                    dampingRatio = motionSkin.bounceDampingRatio,
                                    stiffness = motionSkin.bounceStiffness,
                                ),
                                label = "bottom_tab_shared_slider",
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .offset(x = indicatorOffset)
                                    .width(indicatorWidth)
                                    .height(2.5.dp)
                                    .clip(RoundedCornerShape(bottomStart = 4.dp, bottomEnd = 4.dp))
                                    .background(colors.accent),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            V1MainTab.entries.forEach { tab ->
                                val selected = tab == state.activeTab
                                val icon = when (tab) {
                                    V1MainTab.CATALOG -> Icons.Outlined.Movie
                                    V1MainTab.FAVORITES -> Icons.Outlined.Bookmark
                                    V1MainTab.SEARCH -> Icons.Outlined.Search
                                    V1MainTab.SETTINGS -> Icons.Outlined.Settings
                                }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(58.dp)
                                        .skinBounceClickable(haptic = motionSkin.enabled) {
                                            viewModel.selectTab(tab)
                                        },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = tab.label,
                                        tint = if (selected) colors.accent else colors.textTertiary,
                                        modifier = Modifier.size(21.dp),
                                    )
                                    Text(
                                        text = tab.label,
                                        color = if (selected) colors.accent else colors.textTertiary,
                                        fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                }
                            }
                        }
                    }
                }

                // Floating Frosted-Glass Overlay Panels (Left Sources / Right Categories) for Motion Skin
                MotionSkinOverlayPanelsHost(
                    state = overlayState,
                    sources = state.sources,
                    selectedSourceId = state.selectedCatalogSourceId,
                    sourceTitle = activeCatalogSource?.name ?: "全部聚合",
                    categories = overlayCategories,
                    onSelectSource = viewModel::selectCatalogSource,
                    onSelectCategory = { selected ->
                        when (activeCatalogSource?.layout) {
                            "feed" -> {
                                if (selected.id == "__random__") {
                                    viewModel.selectFeedCategory(null)
                                } else {
                                    state.feed.categories.firstOrNull { it.id == selected.id }
                                        ?.let(viewModel::selectFeedCategory)
                                }
                            }
                            "live" -> {
                                if (selected.id == "__all__") {
                                    viewModel.selectLiveCategory(null)
                                } else {
                                    state.live.categories.firstOrNull { it.id == selected.id }
                                        ?.let(viewModel::selectLiveCategory)
                                }
                            }
                            else -> {
                                state.categoryItems.firstOrNull {
                                    it.id == selected.id && it.name == selected.name
                                }?.let(viewModel::selectCategory)
                            }
                        }
                    },
                )

                // History Fullscreen Subview
                if (motionSkin.enabled) {
                    AnimatedVisibility(
                        visible = state.historyOpen,
                        enter = slideInHorizontally(
                            animationSpec = tween(motionSkin.expandDurationMs, easing = FastOutSlowInEasing),
                        ) { it / 5 } + fadeIn(tween(180)),
                        exit = slideOutHorizontally(
                            animationSpec = tween(motionSkin.collapseDurationMs, easing = FastOutSlowInEasing),
                        ) { it / 5 } + fadeOut(tween(130)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .navigationBarsPadding(),
                        ) {
                            HistoryScreen(
                                history = state.history,
                                imageLoader = viewModel.imageLoader,
                                resolveImageUrl = viewModel::resolveImageUrl,
                                onClose = viewModel::closeHistory,
                                onPlayRecord = { rec ->
                                    viewModel.closeHistory()
                                    viewModel.openDetail(rec.toMediaItem(), autoPlayRecord = rec)
                                },
                                onOpenDetail = { item ->
                                    viewModel.closeHistory()
                                    viewModel.openDetail(item)
                                },
                                onDeleteItem = viewModel::deleteHistoryItem,
                                onRequestClearAll = { pendingClearHistory = true },
                            )
                        }
                    }
                } else if (state.historyOpen) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding(),
                    ) {
                        HistoryScreen(
                            history = state.history,
                            imageLoader = viewModel.imageLoader,
                            resolveImageUrl = viewModel::resolveImageUrl,
                            onClose = viewModel::closeHistory,
                            onPlayRecord = { rec ->
                                viewModel.closeHistory()
                                viewModel.openDetail(rec.toMediaItem(), autoPlayRecord = rec)
                            },
                            onOpenDetail = { item ->
                                viewModel.closeHistory()
                                viewModel.openDetail(item)
                            },
                            onDeleteItem = viewModel::deleteHistoryItem,
                            onRequestClearAll = { pendingClearHistory = true },
                        )
                    }
                }

                // Detail Fullscreen Subview (Seamless Card-to-Detail Shared-Element Expansion)
                val originBounds = transitionCoordinator.detailOriginBounds
                val detailPivot = if (originBounds != null) {
                    TransformOrigin(
                        pivotFractionX = ((originBounds.left + originBounds.width * 0.5f) / rootWidthPx).coerceIn(0.08f, 0.92f),
                        pivotFractionY = ((originBounds.top + originBounds.height * 0.5f) / rootHeightPx).coerceIn(0.08f, 0.92f),
                    )
                } else {
                    TransformOrigin.Center
                }
                val detailStartScale = if (originBounds != null) {
                    (originBounds.width / rootWidthPx).coerceIn(0.28f, 0.72f)
                } else {
                    0.86f
                }
                AnimatedVisibility(
                    visible = state.detailOpen,
                    enter = if (motionSkin.enabled) {
                        scaleIn(
                            initialScale = detailStartScale,
                            transformOrigin = detailPivot,
                            animationSpec = tween(durationMillis = 390, easing = DualTrackMotion.FluidMorphEasing),
                        ) + fadeIn(tween(durationMillis = 220, easing = FastOutSlowInEasing))
                    } else {
                        slideInHorizontally(animationSpec = tween(220)) { it / 5 } + fadeIn(tween(180))
                    },
                    exit = if (motionSkin.enabled) {
                        scaleOut(
                            targetScale = detailStartScale,
                            transformOrigin = detailPivot,
                            animationSpec = tween(durationMillis = 320, easing = DualTrackMotion.FluidMorphEasing),
                        ) + fadeOut(tween(durationMillis = 210, easing = FastOutSlowInEasing))
                    } else {
                        slideOutHorizontally(animationSpec = tween(180)) { it / 5 } + fadeOut(tween(150))
                    },
                ) {
                    val activeRoute = state.detail?.routes?.firstOrNull { it.routeId == state.selectedRouteId }
                        ?: state.detail?.routes?.firstOrNull()
                    val detailItem = state.detail?.item
                    val isFav = detailItem?.id?.let { it in state.favoriteIds } == true
                    val historyRec = detailItem?.id?.let { id -> state.history.firstOrNull { it.itemId == id } }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding(),
                    ) {
                        DetailScreen(
                            detail = state.detail,
                            loading = state.detailLoading,
                            error = state.detailError,
                            activeRoute = activeRoute,
                            isFavorite = isFav,
                            historyRecord = historyRec,
                            imageLoader = viewModel.imageLoader,
                            resolveImageUrl = viewModel::resolveImageUrl,
                            onClose = viewModel::closeDetail,
                            onPlay = { ep, startMs -> viewModel.startPlayback(ep, startMs) },
                            onToggleFavorite = { detailItem?.let(viewModel::toggleFavorite) },
                            onOpenRoutes = {
                                viewModel.openDrawer(you.deepfuck.shortvideo.data.V1DrawerMode.ROUTES)
                            },
                            onRetry = viewModel::retryDetail,
                            prewarmStage = state.prewarmStage,
                            onOpenTag = viewModel::openFacetByTag,
                            onOpenPerson = viewModel::openFacetByPerson,
                            onOpenStudio = viewModel::openFacetByStudio,
                            onOpenSimilar = { viewModel.openDetail(it) },
                        )
                    }
                }

                // Related Media by Tag / Actor Subview (smooth right-push slide + fade)
                AnimatedVisibility(
                    visible = state.facetOpen,
                    enter = slideInHorizontally(animationSpec = tween(if (motionSkin.enabled) motionSkin.expandDurationMs else 220)) { it / 5 } + fadeIn(tween(180)),
                    exit = slideOutHorizontally(animationSpec = tween(if (motionSkin.enabled) motionSkin.collapseDurationMs else 180)) { it / 5 } + fadeOut(tween(140)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.bgBase)
                            .statusBarsPadding()
                            .navigationBarsPadding(),
                    ) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .padding(horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .skinBounceClickable(onClick = viewModel::closeFacet),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                        contentDescription = "返回",
                                        tint = colors.textPrimary,
                                    )
                                }
                                Text(
                                    text = state.facetTitle,
                                    color = colors.textPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            HorizontalDivider(color = colors.borderSubtle)
                            when {
                                state.facetLoading -> {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp)
                                    }
                                }
                                !state.facetError.isNullOrBlank() -> {
                                    EmptyStateView(
                                        icon = Icons.Outlined.Movie,
                                        title = "加载失败",
                                        subtitle = state.facetError.orEmpty(),
                                    )
                                }
                                state.facetItems.isEmpty() -> {
                                    EmptyStateView(
                                        icon = Icons.Outlined.Movie,
                                        title = "暂无更多关联影片",
                                        subtitle = "当前片库中未找到匹配该标签或演职员的其他影片。",
                                    )
                                }
                                else -> {
                                    LazyVerticalGrid(
                                        columns = GridCells.Fixed(3),
                                        contentPadding = PaddingValues(
                                            start = 14.dp,
                                            end = 14.dp,
                                            top = 12.dp,
                                            bottom = 20.dp,
                                        ),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(14.dp),
                                        modifier = Modifier.fillMaxSize(),
                                    ) {
                                        items(
                                            state.facetItems.distinctBy { it.id },
                                            key = { it.id },
                                        ) { media ->
                                            PosterCard(
                                                item = media,
                                                imageLoader = viewModel.imageLoader,
                                                resolveImageUrl = viewModel::resolveImageUrl,
                                                onClick = {
                                                    viewModel.closeFacet()
                                                    viewModel.openDetail(media)
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Fullscreen Immersive Short-Video Feed Player Overlay (2-slot prewarmed TextureView)
                if (feedPlayerVisible) {
                    val feedSnapshot by viewModel.feedPool.snapshot.collectAsStateWithLifecycle()
                    LaunchedEffect(feedPlayerVisible) {
                        while (isActive) {
                            viewModel.feedPool.refreshPosition()
                            delay(250L)
                        }
                    }
                    DualTrackFeedPlayerScreen(
                        feed = state.feed,
                        snapshot = feedSnapshot,
                        playerForItem = viewModel.feedPool::playerForItem,
                        firstFrameRenderedForItem = viewModel.feedPool::firstFrameRenderedForItem,
                        imageLoader = viewModel.imageLoader,
                        resolveImageUrl = viewModel::resolveImageUrl,
                        onPageChanged = viewModel::onFeedPageChanged,
                        onRetryItem = viewModel::retryFeedItem,
                        onTogglePlayback = viewModel::toggleFeedPlayback,
                        onPausePlayback = viewModel::pauseFeedPlayback,
                        onSeekTo = viewModel::seekFeedTo,
                        onSeekBy = viewModel::seekFeedBy,
                        onCycleSpeed = viewModel::cycleFeedSpeed,
                        onClose = viewModel::closeFeedPlayer,
                    )
                }

                // Fullscreen Pure-Live Player Overlay (single persistent frameless WebView engine)
                if (livePlayerVisible) {
                    DualTrackLivePlayerScreen(
                        live = state.live,
                        imageLoader = viewModel.imageLoader,
                        resolveImageUrl = viewModel::resolveImageUrl,
                        onPageChanged = viewModel::onLivePageChanged,
                        onRoomUnavailable = viewModel::removeUnavailableLiveRoom,
                        onClose = viewModel::closeLivePlayer,
                    )
                }

                // Native Media3 Video Player Subview
                // Mini floating player stays alive across Detail navigation and switches videos in-place when active.
                val activePlayerDetail = state.playingDetail ?: state.detail
                if (state.playerOpen && activePlayerDetail != null && inAppMiniPlayer && !pipMode) {
                    LaunchedEffect(state.playerOpen) {
                        while (isActive) {
                            viewModel.playback.refreshPosition()
                            delay(350L)
                        }
                    }
                    InAppFloatingMiniPlayer(
                        player = viewModel.playback.player,
                        snapshot = snapshot,
                        playerState = state.playerState,
                        aspectMode = state.aspectMode,
                        onExpand = { inAppMiniPlayer = false },
                        onTogglePlayback = viewModel.playback::togglePlayback,
                        onClose = {
                            inAppMiniPlayer = false
                            viewModel.closePlayer()
                        },
                    )
                } else {
                    val showFullPlayer = state.playerOpen && activePlayerDetail != null && (!inAppMiniPlayer || pipMode)
                    if (motionSkin.enabled) {
                        val capsuleMorph = remember { Animatable(0f) }
                        var lastRenderedDetail by remember { mutableStateOf(activePlayerDetail) }
                        if (activePlayerDetail != null) { lastRenderedDetail = activePlayerDetail }
                        LaunchedEffect(showFullPlayer) {
                            if (showFullPlayer) {
                                capsuleMorph.animateTo(
                                    targetValue = 1f,
                                    animationSpec = tween(durationMillis = 440, easing = DualTrackMotion.FluidMorphEasing),
                                )
                            } else {
                                capsuleMorph.animateTo(
                                    targetValue = 0f,
                                    animationSpec = tween(durationMillis = 360, easing = DualTrackMotion.FluidMorphEasing),
                                )
                            }
                        }
                        val p = capsuleMorph.value
                        if ((showFullPlayer || p > 0.005f) && lastRenderedDetail != null) {
                            val detail = lastRenderedDetail!!
                            LaunchedEffect(showFullPlayer) {
                                if (!showFullPlayer) return@LaunchedEffect
                                while (isActive) {
                                    viewModel.playback.refreshPosition()
                                    delay(350L)
                                }
                            }
                            val activeRoute = detail.routes.firstOrNull { it.routeId == state.selectedRouteId }
                                ?: detail.routes.firstOrNull()
                            val isFav = detail.item.id in state.favoriteIds
                            val density = LocalDensity.current
                            val capsule = transitionCoordinator.playCapsuleBounds
                            val startLeft = capsule?.left ?: (rootWidthPx * 0.08f)
                            val startTop = capsule?.top ?: (rootHeightPx * 0.44f)
                            val startW = capsule?.width ?: (rootWidthPx * 0.68f)
                            val startH = capsule?.height ?: with(density) { 44.dp.toPx() }
                            val curLeft = startLeft * (1f - p)
                            val curTop = startTop * (1f - p)
                            val curW = startW + (rootWidthPx - startW) * p
                            val curH = startH + (rootHeightPx - startH) * p
                            val startRadiusDp = with(density) { (startH * 0.5f).toDp() }
                            val curRadiusDp = startRadiusDp * (1f - p)
                            val veilColor = lerp(colors.accent, Color(0xFF07080B), (p * 1.45f).coerceIn(0f, 1f))
                            val contentAlpha = ((p - 0.35f) / 0.65f).coerceIn(0f, 1f)

                            Box(
                                modifier = Modifier
                                    .offset { IntOffset(curLeft.roundToInt(), curTop.roundToInt()) }
                                    .size(
                                        width = with(density) { curW.toDp() },
                                        height = with(density) { curH.toDp() },
                                    )
                                    .clip(RoundedCornerShape(curRadiusDp))
                                    .background(veilColor),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer { alpha = contentAlpha },
                                ) {
                                    DualTrackPlayerScreen(
                                        detail = detail,
                                        snapshot = snapshot,
                                        player = viewModel.playback.player,
                                        playerState = state.playerState,
                                        statusText = state.playerStatusText,
                                        fatalErrorCode = state.fatalErrorCode,
                                        episode = state.playerEpisode,
                                        activeRoute = activeRoute,
                                        playInfo = state.playInfo,
                                        hasSubtitles = state.subtitleTracks.isNotEmpty(),
                                        isFavorite = isFav,
                                        aspectMode = state.aspectMode,
                                        fullscreen = fullscreen,
                                        pipMode = pipMode,
                                        fallbackNotice = state.fallbackNotice,
                                        onClose = {
                                            if (fullscreen) onFullscreenChanged(false)
                                            inAppMiniPlayer = false
                                            viewModel.closePlayer()
                                        },
                                        onTogglePlayback = viewModel.playback::togglePlayback,
                                        onSeekTo = viewModel.playback::seekTo,
                                        onSeekBy = viewModel.playback::seekBy,
                                        onSetSpeed = viewModel.playback::setPlaybackSpeed,
                                        onSetVolume = viewModel.playback::setVolume,
                                        onNextEpisode = { viewModel.switchEpisode(state.playerEpisode + 1) },
                                        onToggleFavorite = { viewModel.toggleFavorite(detail.item) },
                                        onCycleAspect = viewModel::cycleAspectMode,
                                        onToggleFullscreen = { onFullscreenChanged(!fullscreen) },
                                        onRequestPip = {
                                            if (fullscreen) onFullscreenChanged(false)
                                            inAppMiniPlayer = true
                                        },
                                        onOpenDrawer = viewModel::openDrawer,
                                        onUndoFallback = viewModel::undoFallback,
                                        onDiagnoseAndRetry = viewModel::diagnoseAndRetry,
                                        onSearchOtherSources = {
                                            if (fullscreen) onFullscreenChanged(false)
                                            inAppMiniPlayer = false
                                            viewModel.searchOtherSources(detail.item.title)
                                        },
                                    )
                                }
                            }
                        }
                    } else if (showFullPlayer) {
                        val detail = activePlayerDetail!!
                        LaunchedEffect(state.playerOpen) {
                            while (isActive) {
                                viewModel.playback.refreshPosition()
                                delay(350L)
                            }
                        }
                        val activeRoute = detail.routes.firstOrNull { it.routeId == state.selectedRouteId }
                            ?: detail.routes.firstOrNull()
                        val isFav = detail.item.id in state.favoriteIds
                        DualTrackPlayerScreen(
                            detail = detail,
                            snapshot = snapshot,
                            player = viewModel.playback.player,
                            playerState = state.playerState,
                            statusText = state.playerStatusText,
                            fatalErrorCode = state.fatalErrorCode,
                            episode = state.playerEpisode,
                            activeRoute = activeRoute,
                            playInfo = state.playInfo,
                            hasSubtitles = state.subtitleTracks.isNotEmpty(),
                            isFavorite = isFav,
                            aspectMode = state.aspectMode,
                            fullscreen = fullscreen,
                            pipMode = pipMode,
                            fallbackNotice = state.fallbackNotice,
                            onClose = {
                                if (fullscreen) onFullscreenChanged(false)
                                inAppMiniPlayer = false
                                viewModel.closePlayer()
                            },
                            onTogglePlayback = viewModel.playback::togglePlayback,
                            onSeekTo = viewModel.playback::seekTo,
                            onSeekBy = viewModel.playback::seekBy,
                            onSetSpeed = viewModel.playback::setPlaybackSpeed,
                            onSetVolume = viewModel.playback::setVolume,
                            onNextEpisode = { viewModel.switchEpisode(state.playerEpisode + 1) },
                            onToggleFavorite = { viewModel.toggleFavorite(detail.item) },
                            onCycleAspect = viewModel::cycleAspectMode,
                            onToggleFullscreen = { onFullscreenChanged(!fullscreen) },
                            onRequestPip = {
                                if (fullscreen) onFullscreenChanged(false)
                                inAppMiniPlayer = true
                            },
                            onOpenDrawer = viewModel::openDrawer,
                            onUndoFallback = viewModel::undoFallback,
                            onDiagnoseAndRetry = viewModel::diagnoseAndRetry,
                            onSearchOtherSources = {
                                if (fullscreen) onFullscreenChanged(false)
                                inAppMiniPlayer = false
                                viewModel.searchOtherSources(detail.item.title)
                            },
                        )
                    }
                }

                // Context Drawer (Routes / Episodes / Audio Tracks / Settings)
                ContextDrawerSheet(
                    mode = state.drawerMode,
                    routes = state.detail?.routes.orEmpty(),
                    selectedRouteId = state.selectedRouteId,
                    currentEpisode = state.playerEpisode,
                    audioTracks = state.audioTracks,
                    subtitleTracks = state.subtitleTracks,
                    aspectMode = state.aspectMode,
                    currentSpeed = snapshot.playbackSpeed,
                    onDismiss = { viewModel.openDrawer(null) },
                    onSelectRoute = viewModel::selectRoute,
                    onSelectEpisode = viewModel::switchEpisode,
                    onSelectAudioTrack = viewModel::selectAudioTrack,
                    onSelectSubtitleTrack = viewModel::selectSubtitleTrack,
                    onDisableSubtitles = viewModel::disableSubtitles,
                    onOpenSubDrawer = viewModel::openDrawer,
                    onCycleAspect = viewModel::cycleAspectMode,
                    onSetSpeed = viewModel.playback::setPlaybackSpeed,
                )

                // Source Editor / Import Modal
                SourceEditorDialog(
                    open = state.sourceModalOpen,
                    editingSource = state.editingSource,
                    saving = state.savingSource,
                    preflighting = state.preflighting,
                    preflightResult = state.preflightResult,
                    onDismiss = viewModel::closeSourceModal,
                    onPreflight = viewModel::preflightSource,
                    onSave = viewModel::saveSource,
                    onImportJson = viewModel::importSourcesJson,
                    onExportSource = viewModel::exportSourceJson,
                    onToast = viewModel::showToast,
                )

                // Confirm Dialogs
                if (pendingClearHistory) {
                    ConfirmActionDialog(
                        title = "清空观看历史",
                        message = "确定删除全部本地观看与续播进度记录吗？",
                        confirmLabel = "清空",
                        onConfirm = {
                            pendingClearHistory = false
                            viewModel.clearAllHistory()
                        },
                        onDismiss = { pendingClearHistory = false },
                    )
                }
                pendingDeleteSource?.let { target ->
                    ConfirmActionDialog(
                        title = "删除片源",
                        message = "确定删除「${target.name}」吗？相关聚合线路将立即移除。",
                        confirmLabel = "删除",
                        onConfirm = {
                            pendingDeleteSource = null
                            viewModel.deleteSource(target.id)
                        },
                        onDismiss = { pendingDeleteSource = null },
                    )
                }
                pendingDeleteSubscription?.let { target ->
                    AlertDialog(
                        onDismissRequest = { pendingDeleteSubscription = null },
                        modifier = Modifier.skinDialogEnterMotion(),
                        containerColor = colors.bgCard,
                        title = {
                            Text(
                                text = "移除订阅链接",
                                color = colors.textPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = target.name.ifBlank { target.url },
                                    color = colors.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "选择仅取消订阅追踪（已导入的 ${target.siteCount} 个片源保留为手动源），或连同该订阅下的片源一并移除。",
                                    color = colors.textSecondary,
                                    fontSize = 12.sp,
                                )
                            }
                        },
                        confirmButton = {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(
                                    onClick = {
                                        pendingDeleteSubscription = null
                                        viewModel.removeSubscription(target.url, removeSites = false)
                                    },
                                ) {
                                    Text("仅删订阅", color = colors.accent, fontSize = 12.sp)
                                }
                                Button(
                                    onClick = {
                                        pendingDeleteSubscription = null
                                        viewModel.removeSubscription(target.url, removeSites = true)
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = colors.danger),
                                ) {
                                    Text("连同片源删除", fontSize = 12.sp)
                                }
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { pendingDeleteSubscription = null }) {
                                Text("取消", color = colors.textSecondary, fontSize = 12.sp)
                            }
                        },
                    )
                }

                if (backupDialogOpen) {
                    FullBackupDialog(
                        exportedJson = backupExportJson,
                        onDismiss = { backupDialogOpen = false },
                        onToast = viewModel::showToast,
                        onImport = { raw ->
                            viewModel.importFullBackupJson(raw) {
                                backupDialogOpen = false
                            }
                        },
                    )
                }

                RuntimeLogsDialog(
                    open = runtimeLogsDialogOpen,
                    rawLogText = runtimeLogsText,
                    onRefresh = { runtimeLogsText = viewModel.readRuntimeLogs() },
                    onClear = {
                        viewModel.clearRuntimeLogs()
                        runtimeLogsText = ""
                    },
                    onToast = viewModel::showToast,
                    onDismiss = { runtimeLogsDialogOpen = false },
                )

                // Native In-App Update Dialog (migrated directly onto DualTrackTheme & LocalMotionSkin)
                AppUpdateDialog(
                    state = state.appUpdate,
                    onDismiss = viewModel::dismissAppUpdate,
                    onCheck = viewModel::checkForAppUpdate,
                    onDownload = onDownloadAppUpdate,
                    onInstall = onInstallAppUpdate,
                    useDualTrackTheme = true,
                )

                // Bottom Toast Pill
                if (motionSkin.enabled) {
                    var cachedToast by remember { mutableStateOf("") }
                    if (!state.toastMessage.isNullOrBlank()) {
                        cachedToast = state.toastMessage.orEmpty()
                    }
                    AnimatedVisibility(
                        visible = !state.toastMessage.isNullOrBlank(),
                        enter = slideInVertically(
                            animationSpec = tween(motionSkin.expandDurationMs, easing = FastOutSlowInEasing),
                        ) { it / 2 } + fadeIn(tween(180)),
                        exit = slideOutVertically(
                            animationSpec = tween(motionSkin.collapseDurationMs, easing = FastOutSlowInEasing),
                        ) { it / 3 } + fadeOut(tween(120)),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 76.dp, start = 20.dp, end = 20.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(colors.bgCard.copy(alpha = 0.95f))
                                .border(1.dp, colors.borderSubtle, RoundedCornerShape(999.dp))
                                .padding(horizontal = 16.dp, vertical = 9.dp),
                        ) {
                            Text(
                                text = cachedToast,
                                color = colors.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                } else {
                    state.toastMessage?.let { msg ->
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(bottom = 76.dp, start = 20.dp, end = 20.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(colors.bgCard.copy(alpha = 0.95f))
                                .border(1.dp, colors.borderSubtle, RoundedCornerShape(999.dp))
                                .padding(horizontal = 16.dp, vertical = 9.dp),
                        ) {
                            Text(
                                text = msg,
                                color = colors.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }

                // Cold-Start Brand Motion Splash (3.5s, tap anywhere to skip)
                if (showBrandSplash) {
                    BrandSplashOverlay(
                        onFinished = { showBrandSplash = false },
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun ConfirmActionDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.skinDialogEnterMotion(),
        containerColor = colors.bgCard,
        title = { Text(title, color = colors.textPrimary, fontWeight = FontWeight.SemiBold) },
        text = { Text(message, color = colors.textSecondary, fontSize = 13.sp) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.danger,
                    contentColor = colors.textOnAccent,
                ),
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = colors.textSecondary)
            }
        },
    )
}
