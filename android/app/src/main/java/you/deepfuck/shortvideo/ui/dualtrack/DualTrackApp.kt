package you.deepfuck.shortvideo.ui.dualtrack

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import you.deepfuck.shortvideo.DualTrackViewModel
import you.deepfuck.shortvideo.data.TvBoxSubscription
import you.deepfuck.shortvideo.data.V1MainTab
import you.deepfuck.shortvideo.data.V1MediaSource
import you.deepfuck.shortvideo.ui.AppUpdateDialog
import you.deepfuck.shortvideo.ui.ShortVideoTheme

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
    LaunchedEffect(state.playInfo?.mediaUrl, state.playerEpisode) {
        if (state.playerOpen && !pipMode) {
            inAppMiniPlayer = false
        }
    }

    DualTrackTheme(mode = state.theme) {
        val colors = LocalDualTrackColors.current
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = colors.bgBase,
            contentColor = colors.textPrimary,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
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

                // Base 4-Tab Shell (Direct Entry, Pure Local Dual-Track)
                // Both Movie Wall and Short-Video Waterfall Browser share this shell and bottom 4-Tab bar.
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding(),
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        when (state.activeTab) {
                            V1MainTab.CATALOG -> {
                                if (activeCatalogSource?.layout == "feed") {
                                    DualTrackFeedBrowserScreen(
                                        sources = state.sources,
                                        selectedSource = activeCatalogSource,
                                        feed = state.feed,
                                        imageLoader = viewModel.imageLoader,
                                        resolveImageUrl = viewModel::resolveImageUrl,
                                        onSelectSource = viewModel::selectCatalogSource,
                                        onSelectCategory = viewModel::selectFeedCategory,
                                        onSearch = viewModel::searchFeed,
                                        onReloadFeed = {
                                            viewModel.loadFeed(
                                                sourceId = activeCatalogSource.id,
                                                categoryId = state.feed.selectedCategoryId,
                                                categoryName = state.feed.selectedCategoryName,
                                                query = state.feed.searchQuery,
                                            )
                                        },
                                        onLoadMore = viewModel::loadMoreFeed,
                                        onOpenItem = viewModel::openFeedPlayerAt,
                                        onPlayRandom = viewModel::playRandomFromCurrentFeed,
                                    )
                                } else if (activeCatalogSource?.layout == "live") {
                                    DualTrackLiveBrowserScreen(
                                        sources = state.sources,
                                        selectedSource = activeCatalogSource,
                                        live = state.live,
                                        imageLoader = viewModel.imageLoader,
                                        resolveImageUrl = viewModel::resolveImageUrl,
                                        onSelectSource = viewModel::selectCatalogSource,
                                        onSelectCategory = viewModel::selectLiveCategory,
                                        onSearch = viewModel::searchLiveRooms,
                                        onReload = {
                                            viewModel.loadLiveRooms(
                                                sourceId = activeCatalogSource.id,
                                                categoryId = state.live.selectedCategoryId,
                                                categoryName = state.live.selectedCategoryName,
                                                query = state.live.searchQuery,
                                            )
                                        },
                                        onLoadMore = viewModel::loadMoreLiveRooms,
                                        onOpenRoom = viewModel::openLivePlayerAt,
                                        onPlayRandom = viewModel::playRandomFromCurrentLive,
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
                                    )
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
                            )
                        }
                    }

                    HorizontalDivider(color = colors.borderSubtle)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.bgGlass)
                            .navigationBarsPadding()
                            .height(58.dp),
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
                                    .clickable { viewModel.selectTab(tab) },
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

                // History Fullscreen Subview
                if (state.historyOpen) {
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

                // Detail Fullscreen Subview (smooth right-push spring slide + fade)
                AnimatedVisibility(
                    visible = state.detailOpen,
                    enter = slideInHorizontally(animationSpec = tween(220)) { it / 5 } + fadeIn(tween(180)),
                    exit = slideOutHorizontally(animationSpec = tween(180)) { it / 5 } + fadeOut(tween(150)),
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
                    enter = slideInHorizontally(animationSpec = tween(220)) { it / 5 } + fadeIn(tween(180)),
                    exit = slideOutHorizontally(animationSpec = tween(180)) { it / 5 } + fadeOut(tween(150)),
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
                                androidx.compose.material3.IconButton(onClick = viewModel::closeFacet) {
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
                if (state.playerOpen && state.detail != null) {
                    LaunchedEffect(state.playerOpen) {
                        while (isActive) {
                            viewModel.playback.refreshPosition()
                            delay(350L)
                        }
                    }
                    val detail = state.detail!!
                    val activeRoute = detail.routes.firstOrNull { it.routeId == state.selectedRouteId }
                        ?: detail.routes.firstOrNull()
                    val isFav = detail.item.id in state.favoriteIds
                    if (inAppMiniPlayer && !pipMode) {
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

                // Native In-App Update Dialog (wrapped in ShortVideoTheme for consistent legacy dialog tokens)
                ShortVideoTheme(skin = if (state.theme.apiValue == "light") "graphite-cyan" else "obsidian-coral") {
                    AppUpdateDialog(
                        state = state.appUpdate,
                        onDismiss = viewModel::dismissAppUpdate,
                        onCheck = viewModel::checkForAppUpdate,
                        onDownload = onDownloadAppUpdate,
                        onInstall = onInstallAppUpdate,
                    )
                }

                // Bottom Toast Pill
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
