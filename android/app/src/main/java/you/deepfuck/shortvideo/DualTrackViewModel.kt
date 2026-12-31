package you.deepfuck.shortvideo

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import you.deepfuck.shortvideo.data.ApiException
import you.deepfuck.shortvideo.data.AppUpdateInfo
import you.deepfuck.shortvideo.data.AppUpdatePhase
import you.deepfuck.shortvideo.data.AppUpdateUiState
import you.deepfuck.shortvideo.data.LocalDualTrackEngine
import you.deepfuck.shortvideo.data.MediaApi
import you.deepfuck.shortvideo.data.PlaybackPreferences
import you.deepfuck.shortvideo.data.TvBoxSubscription
import you.deepfuck.shortvideo.data.TvBoxCategory
import you.deepfuck.shortvideo.data.TvBoxFeedItem
import you.deepfuck.shortvideo.data.TvBoxLiveRoom
import you.deepfuck.shortvideo.data.TvBoxSubscriptionSyncSummary
import you.deepfuck.shortvideo.data.V1AlistFolderTile
import you.deepfuck.shortvideo.data.V1AspectMode
import you.deepfuck.shortvideo.data.V1AudioTrack
import you.deepfuck.shortvideo.data.V1SubtitleTrack
import you.deepfuck.shortvideo.data.V1CatalogCategory
import you.deepfuck.shortvideo.data.V1DrawerMode
import you.deepfuck.shortvideo.data.V1FavoriteRecord
import you.deepfuck.shortvideo.data.V1MainTab
import you.deepfuck.shortvideo.data.V1MediaDetail
import you.deepfuck.shortvideo.data.V1PersonItem
import you.deepfuck.shortvideo.data.V1MediaItem
import you.deepfuck.shortvideo.data.V1MediaRoute
import you.deepfuck.shortvideo.data.V1MediaSource
import you.deepfuck.shortvideo.data.V1PlayInfo
import you.deepfuck.shortvideo.data.V1PlayerMachineState
import you.deepfuck.shortvideo.data.V1PreflightResult
import you.deepfuck.shortvideo.data.V1QualityFilter
import you.deepfuck.shortvideo.data.V1SortMode
import you.deepfuck.shortvideo.data.V1SourceFilter
import you.deepfuck.shortvideo.data.V1ThemeMode
import you.deepfuck.shortvideo.data.V1WatchHistoryRecord
import you.deepfuck.shortvideo.logging.AppLogStore
import you.deepfuck.shortvideo.logging.PlaybackTelemetryContext
import you.deepfuck.shortvideo.media.FeedPlaybackPool
import you.deepfuck.shortvideo.media.PlaybackEngine
import you.deepfuck.shortvideo.media.PlaybackEngineProvider
import you.deepfuck.shortvideo.update.AppUpdateWork
import you.deepfuck.shortvideo.update.isUpdateAvailable
import you.deepfuck.shortvideo.update.sha256Matches
import you.deepfuck.shortvideo.data.V1StudioItem

enum class V1PrewarmStage {
    IDLE,
    RESOLVING_INFO,
    RESOLVING_302,
    READY,
    FAILED,
}

data class DualTrackFallbackNotice(
    val fromRouteId: String,
    val fromRouteName: String,
    val toRouteName: String,
)

data class TvBoxFeedUiState(
    val sourceId: String = "",
    val items: List<TvBoxFeedItem> = emptyList(),
    val categories: List<TvBoxCategory> = emptyList(),
    val selectedCategoryId: String = "",
    val selectedCategoryName: String = "随机推荐",
    val searchQuery: String = "",
    val page: Int = 1,
    val pageCount: Int = 1,
    val shuffle: String = "",
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val activeItemId: String? = null,
    val activeMediaKey: Long? = null,
    val playerOpen: Boolean = false,
    val activeIndex: Int = 0,
    val speed: Float = 1.0f,
) {
    val hasMore: Boolean get() = page < pageCount && items.isNotEmpty()
}

data class TvBoxLiveUiState(
    val sourceId: String = "",
    val rooms: List<TvBoxLiveRoom> = emptyList(),
    val categories: List<TvBoxCategory> = emptyList(),
    val selectedCategoryId: String = "",
    val selectedCategoryName: String = "热度",
    val searchQuery: String = "",
    val page: Int = 1,
    val pageCount: Int = 1,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val playerOpen: Boolean = false,
    val activeIndex: Int = 0,
) {
    val hasMore: Boolean get() = page < pageCount && rooms.isNotEmpty()
}

data class DualTrackUiState(
    val theme: V1ThemeMode = V1ThemeMode.DARK,
    val activeTab: V1MainTab = V1MainTab.CATALOG,
    val selectedCatalogSourceId: String? = null,
    val categoryItems: List<V1CatalogCategory> = listOf(V1CatalogCategory("", "全部")),
    val categories: List<String> = listOf("全部"),
    val selectedCategory: String = "全部",
    val selectedCategoryId: String = "",
    val catalogFolders: List<V1AlistFolderTile> = emptyList(),
    val catalogFolderPath: String? = null,
    val catalogPage: Int = 1,
    val catalogHasMore: Boolean = false,
    val catalogLoadingMore: Boolean = false,
    val sortMode: V1SortMode = V1SortMode.HOT,
    val qualityFilter: V1QualityFilter = V1QualityFilter.ALL,
    val heroItems: List<V1MediaItem> = emptyList(),
    val catalogItems: List<V1MediaItem> = emptyList(),
    val catalogLoading: Boolean = false,
    val catalogError: String? = null,
    val favorites: List<V1FavoriteRecord> = emptyList(),
    val favoriteIds: Set<String> = emptySet(),
    val history: List<V1WatchHistoryRecord> = emptyList(),
    val historyOpen: Boolean = false,
    val searchQuery: String = "",
    val searchSourceFilter: V1SourceFilter = V1SourceFilter.ALL,
    val recentSearches: List<String> = emptyList(),
    val searchResults: List<V1MediaItem> = emptyList(),
    val searchLoading: Boolean = false,
    val searchError: String? = null,
    val searchFailedSources: Int = 0,
    val sources: List<V1MediaSource> = emptyList(),
    val subscriptions: List<TvBoxSubscription> = emptyList(),
    val syncingSubscriptions: Boolean = false,
    val syncingSubscriptionUrls: Set<String> = emptySet(),
    val busySourceIds: Set<String> = emptySet(),
    val pingingAllSources: Boolean = false,
    val preflighting: Boolean = false,
    val preflightResult: V1PreflightResult? = null,
    val sourceModalOpen: Boolean = false,
    val editingSource: V1MediaSource? = null,
    val savingSource: Boolean = false,
    val detailOpen: Boolean = false,
    val detailLoading: Boolean = false,
    val detailError: String? = null,
    val detail: V1MediaDetail? = null,
    val selectedRouteId: String? = null,
    val prewarmStage: V1PrewarmStage = V1PrewarmStage.IDLE,
    val facetOpen: Boolean = false,
    val facetTitle: String = "",
    val facetItems: List<V1MediaItem> = emptyList(),
    val facetLoading: Boolean = false,
    val facetError: String? = null,
    val playerOpen: Boolean = false,
    val playingDetail: V1MediaDetail? = null,
    val playerState: V1PlayerMachineState = V1PlayerMachineState.PREPARING,
    val playerStatusText: String = "正在解析站点线路...",
    val playerEpisode: Int = 1,
    val playInfo: V1PlayInfo? = null,
    val fatalErrorCode: String = "",
    val aspectMode: V1AspectMode = V1AspectMode.FIT,
    val drawerMode: V1DrawerMode? = null,
    val fallbackNotice: DualTrackFallbackNotice? = null,
    val audioTracks: List<V1AudioTrack> = emptyList(),
    val subtitleTracks: List<V1SubtitleTrack> = emptyList(),
    val cloudMultiRangeEnabled: Boolean = false,
    val motionSkinEnabled: Boolean = false,
    val appUpdate: AppUpdateUiState = AppUpdateUiState(),
    val randomPlayLoading: Boolean = false,
    val feed: TvBoxFeedUiState = TvBoxFeedUiState(),
    val live: TvBoxLiveUiState = TvBoxLiveUiState(),
    val toastMessage: String? = null,
)

internal fun chooseNextFallbackRoute(
    routes: List<V1MediaRoute>,
    attemptedRouteIds: Set<String>,
): V1MediaRoute? {
    val candidates = routes.filter { it.routeId !in attemptedRouteIds }
    return candidates.firstOrNull { !it.isOpenCircuit } ?: candidates.firstOrNull()
}

internal fun resolvePreferredRouteId(
    routes: List<V1MediaRoute>,
    savedRouteId: String?,
    permanentRouteName: String? = null,
): String? {
    if (routes.isEmpty()) return null
    if (!savedRouteId.isNullOrBlank()) {
        val saved = routes.firstOrNull { it.routeId == savedRouteId }
        if (saved != null && !saved.isOpenCircuit) return saved.routeId
    }
    if (!permanentRouteName.isNullOrBlank()) {
        val perm = routes.firstOrNull {
            !it.isEmbyTrack && !it.isOpenCircuit && it.shortName.equals(permanentRouteName.trim(), ignoreCase = true)
        }
        if (perm != null) return perm.routeId
    }
    return (routes.firstOrNull { !it.isOpenCircuit } ?: routes.first()).routeId
}

internal fun buildPlaybackMediaKey(itemId: String, routeId: String, episode: Int): Long =
    "$itemId:$routeId:$episode".hashCode().toLong()
        .let { if (it == 0L) 1L else kotlin.math.abs(it) }

internal fun shouldConsumePlaybackSnapshot(
    playerOpen: Boolean,
    expectedMediaKey: Long?,
    snapshotMediaId: Long?,
): Boolean = playerOpen && expectedMediaKey != null && snapshotMediaId == expectedMediaKey

internal fun isPlaybackSessionValid(
    expectedToken: Long,
    currentToken: Long,
    playerOpen: Boolean,
    expectedItemId: String,
    currentItemId: String?,
): Boolean = expectedToken == currentToken && playerOpen && currentItemId == expectedItemId

class DualTrackViewModel internal constructor(
    application: Application,
    injectedEngine: LocalDualTrackEngine?,
    private val injectedUpdateFetcher: (() -> AppUpdateInfo)?,
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, null, null)

    private val appContext = application.applicationContext
    private val preferences = PlaybackPreferences(appContext)
    val engine: LocalDualTrackEngine = injectedEngine ?: LocalDualTrackEngine(appContext)
    val playback: PlaybackEngine = PlaybackEngineProvider.get(appContext)
    val feedPool: FeedPlaybackPool by lazy {
        FeedPlaybackPool(
            context = appContext,
            preferredRouteNameProvider = { srcId -> engine.preferredRouteName("feed:$srcId") },
            onRouteSucceeded = { srcId, routeName ->
                viewModelScope.launch(Dispatchers.IO) {
                    runCatching { engine.savePreferredRouteName("feed:$srcId", routeName) }
                }
            },
            sourceNameProvider = { srcId -> engine.sourceDisplayName(srcId) },
        )
    }
    private var feedPoolInitialized = false
    private var lastSavedPermanentRouteKey: String? = null
    val imageLoader: ImageLoader = engine.createImageLoader(appContext)

    private val workManager: WorkManager by lazy {
        runCatching { WorkManager.getInstance(appContext) }.getOrElse {
            WorkManager.initialize(appContext, Configuration.Builder().build())
            WorkManager.getInstance(appContext)
        }
    }
    private val logs = AppLogStore.get(appContext)
    private val updateHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private val mutableState = MutableStateFlow(
        DualTrackUiState(
            theme = V1ThemeMode.fromValue(preferences.dualTrackTheme),
            selectedCatalogSourceId = preferences.dualTrackSelectedSourceId,
            aspectMode = V1AspectMode.fromValue(preferences.dualTrackAspect),
            recentSearches = preferences.dualTrackRecentSearches(),
            cloudMultiRangeEnabled = preferences.dualTrackCloudMultiRange,
            motionSkinEnabled = preferences.dualTrackMotionSkin,
        ),
    )
    val state: StateFlow<DualTrackUiState> = mutableState.asStateFlow()

    private var exploreJob: Job? = null
    private var loadMoreJob: Job? = null
    private var searchJob: Job? = null
    private var detailJob: Job? = null
    private var randomPlayJob: Job? = null
    private var facetJob: Job? = null
    private var prewarmKey: String? = null
    private var prewarmDeferred: Deferred<V1PlayInfo?>? = null
    private var prewarmStreamJob: Job? = null
    private var lastNextEpPrewarmKey: String? = null
    private var playJob: Job? = null
    private var diagnoseJob: Job? = null
    private var fallbackUndoJob: Job? = null
    private var toastJob: Job? = null
    private var appUpdateJob: Job? = null
    private var appUpdateObserverJob: Job? = null

    private var playSessionToken = 0L
    private var activePlaybackMediaKey: Long? = null
    private var activeAttemptedRoutes = linkedSetOf<String>()
    private var lastHandledPlaybackError: String? = null
    private var lastHistorySyncMs = 0L
    private var pendingResumePositionMs = 0L
    private data class PreloadedRandomPick(
        val contextKey: String,
        val item: V1MediaItem,
        val detail: V1MediaDetail,
        val routeId: String,
        val episode: Int,
        val startPositionMs: Long,
        val playInfo: V1PlayInfo,
    )

    private var lastRandomPickedId: String? = null
    private var randomPreloadJob: Job? = null
    private var randomPreloadDeferred: Deferred<PreloadedRandomPick?>? = null
    private var randomPreloadContextKey: String? = null
    private var lastRandomFeedItemId: String? = null
    private var preselectedRandomFeedIndex: Int = -1
    private var lastNonFeedSourceId: String? = null
    private var feedJob: Job? = null
    private var feedLoadMoreJob: Job? = null
    private var liveJob: Job? = null
    private var liveLoadMoreJob: Job? = null

    init {
        observePlaybackSnapshot()
        playback.setOnPlaybackEndedListener {
            viewModelScope.launch { handlePlaybackEnded() }
        }
        bootstrapLocalData()
    }

    override fun onCleared() {
        playJob?.cancel()
        diagnoseJob?.cancel()
        fallbackUndoJob?.cancel()
        feedJob?.cancel()
        feedLoadMoreJob?.cancel()
        liveJob?.cancel()
        liveLoadMoreJob?.cancel()
        randomPreloadJob?.cancel()
        randomPreloadDeferred?.cancel()
        prewarmDeferred?.cancel()
        prewarmStreamJob?.cancel()
        if (feedPoolInitialized) {
            feedPool.release()
        }
        playback.setRepeatOne(false)
        playback.setOnPlaybackEndedListener(null)
        super.onCleared()
    }

    private fun invalidateActivePlaybackSession(stopEngine: Boolean = false) {
        playSessionToken += 1L
        activePlaybackMediaKey = null
        playJob?.cancel()
        playJob = null
        diagnoseJob?.cancel()
        diagnoseJob = null
        fallbackUndoJob?.cancel()
        fallbackUndoJob = null
        lastHandledPlaybackError = null
        if (stopEngine) {
            playback.stop()
        }
    }

    private fun ensureFeedPool(): FeedPlaybackPool {
        feedPoolInitialized = true
        return feedPool
    }

    fun resolveImageUrl(rawUrl: String?, widthHint: Int = 540): String =
        engine.resolveImageUrl(rawUrl, widthHint)

    private fun observePlaybackSnapshot() {
        viewModelScope.launch {
            playback.snapshot.collect { snap ->
                val current = mutableState.value
                if (!shouldConsumePlaybackSnapshot(current.playerOpen, activePlaybackMediaKey, snap.mediaId)) {
                    return@collect
                }

                val tracks = playback.audioTracks()
                val subTracks = playback.subtitleTracks()
                if (tracks != current.audioTracks || subTracks != current.subtitleTracks) {
                    mutableState.update { it.copy(audioTracks = tracks, subtitleTracks = subTracks) }
                }

                // Silently prewarm next episode during the final 60s of an episode for instant transitions
                if (snap.isPlaying && snap.durationMs > 120_000L) {
                    val remainingMs = snap.durationMs - snap.positionMs
                    val detailNow = current.detail
                    val activeRoute = detailNow?.routes?.firstOrNull { it.routeId == current.selectedRouteId }
                    if (detailNow != null && activeRoute != null &&
                        (activeRoute.isEmbyTrack || activeRoute.isAlistTrack || activeRoute.provider == "tvbox") &&
                        remainingMs in 1L..60_000L &&
                        current.playerEpisode < activeRoute.episodes.size
                    ) {
                        val nextEp = current.playerEpisode + 1
                        val nextKey = "${detailNow.item.id}|${activeRoute.routeId}|$nextEp"
                        if (lastNextEpPrewarmKey != nextKey) {
                            lastNextEpPrewarmKey = nextKey
                            prewarmPlayback(detailNow, activeRoute.routeId, nextEp)
                        }
                    }
                }

                // Permanently remember last working TVBox route name per source (never touches Emby/AList)
                if (snap.isPlaying && snap.error == null) {
                    val detailNow = current.detail
                    val activeRoute = detailNow?.routes?.firstOrNull { it.routeId == current.selectedRouteId }
                    if (detailNow != null && activeRoute != null &&
                        !activeRoute.isEmbyTrack && !activeRoute.isAlistTrack &&
                        detailNow.routes.size > 1 &&
                        activeRoute.sourceId.isNotBlank() && activeRoute.shortName.isNotBlank()
                    ) {
                        val prefKey = "tvbox:${activeRoute.sourceId}"
                        val dedupeKey = "$prefKey=${activeRoute.shortName}"
                        if (lastSavedPermanentRouteKey != dedupeKey) {
                            lastSavedPermanentRouteKey = dedupeKey
                            viewModelScope.launch(Dispatchers.IO) {
                                runCatching { engine.savePreferredRouteName(prefKey, activeRoute.shortName) }
                            }
                        }
                    }
                }

                val err = snap.error
                if (err != null && err != lastHandledPlaybackError) {
                    lastHandledPlaybackError = err
                    triggerAutomaticFallback(errorReason = err, failedRouteId = current.selectedRouteId)
                    return@collect
                }

                if (err == null && current.playerState != V1PlayerMachineState.FATAL_ERROR) {
                    val nextMachine = when {
                        snap.isBuffering -> V1PlayerMachineState.BUFFERING
                        snap.isPlaying -> V1PlayerMachineState.PLAYING
                        snap.isReady -> V1PlayerMachineState.PAUSED
                        else -> current.playerState
                    }
                    if (nextMachine != current.playerState &&
                        current.playerState != V1PlayerMachineState.FALLBACK
                    ) {
                        mutableState.update { it.copy(playerState = nextMachine) }
                    }
                }

                val now = System.currentTimeMillis()
                if (snap.isPlaying && snap.positionMs > 1000L && now - lastHistorySyncMs >= 5000L) {
                    lastHistorySyncMs = now
                    syncCurrentPlaybackHistory(force = false)
                }
            }
        }
    }

    private fun bootstrapLocalData() {
        refreshSources()
        refreshFavorites()
        refreshHistory()
        loadExplore()
        silentRefreshStaleSubscriptions()
    }

    fun selectTab(tab: V1MainTab) {
        val prevTab = mutableState.value.activeTab
        if (prevTab == V1MainTab.CATALOG && tab != V1MainTab.CATALOG && isFeedSource(mutableState.value.selectedCatalogSourceId)) {
            pauseFeedPlayback()
        }
        if (prevTab == V1MainTab.CATALOG && tab != V1MainTab.CATALOG && mutableState.value.live.playerOpen) {
            closeLivePlayer()
        }
        mutableState.update { it.copy(activeTab = tab) }
        when (tab) {
            V1MainTab.CATALOG -> {
                val selectedId = mutableState.value.selectedCatalogSourceId
                if (isFeedSource(selectedId)) {
                    if (mutableState.value.feed.sourceId != selectedId || mutableState.value.feed.items.isEmpty()) {
                        loadFeed(selectedId!!)
                    }
                } else if (isLiveSource(selectedId)) {
                    if (mutableState.value.live.sourceId != selectedId || mutableState.value.live.rooms.isEmpty()) {
                        loadLiveRooms(selectedId!!)
                    }
                } else if (mutableState.value.catalogItems.isEmpty()) {
                    loadExplore()
                }
            }
            V1MainTab.FAVORITES -> refreshFavorites()
            V1MainTab.SETTINGS -> refreshSources()
            V1MainTab.SEARCH -> Unit
        }
    }

    fun toggleTheme() {
        val next = if (mutableState.value.theme == V1ThemeMode.DARK) V1ThemeMode.LIGHT else V1ThemeMode.DARK
        preferences.dualTrackTheme = next.apiValue
        mutableState.update { it.copy(theme = next) }
    }

    fun setCloudMultiRangeEnabled(enabled: Boolean) {
        preferences.dualTrackCloudMultiRange = enabled
        mutableState.update { it.copy(cloudMultiRangeEnabled = enabled) }
        showToast(if (enabled) "已开启网盘多线程分片（下次起播生效）" else "已切回原生 HTTP/2 单长流（下次起播生效）")
    }

    fun setMotionSkinEnabled(enabled: Boolean) {
        preferences.dualTrackMotionSkin = enabled
        mutableState.update { it.copy(motionSkinEnabled = enabled) }
        showToast(if (enabled) "已开启丝滑动效皮肤" else "已切回默认皮肤")
    }

    private fun isFeedSource(
        sourceId: String?,
        sources: List<V1MediaSource> = mutableState.value.sources,
    ): Boolean {
        if (sourceId.isNullOrBlank()) return false
        return sources.firstOrNull { it.id == sourceId }?.layout == "feed"
    }

    private fun isLiveSource(
        sourceId: String?,
        sources: List<V1MediaSource> = mutableState.value.sources,
    ): Boolean {
        if (sourceId.isNullOrBlank()) return false
        return sources.firstOrNull { it.id == sourceId }?.layout == "live"
    }

    fun selectCatalogSource(sourceId: String?) {
        val normalized = sourceId?.takeIf { it.isNotBlank() }
        val prevSourceId = mutableState.value.selectedCatalogSourceId
        if (prevSourceId == normalized) return
        if (!isFeedSource(prevSourceId) && !isLiveSource(prevSourceId)) {
            lastNonFeedSourceId = prevSourceId
        }
        val wasFeed = isFeedSource(prevSourceId)
        val willBeFeed = isFeedSource(normalized)
        val wasLive = isLiveSource(prevSourceId)
        val willBeLive = isLiveSource(normalized)
        preferences.dualTrackSelectedSourceId = normalized
        if (wasFeed) {
            exitFeedPlayback()
        }
        if (wasLive && !willBeLive) {
            exitLiveSource()
        }
        cancelRandomPreload()
        mutableState.update {
            it.copy(
                selectedCatalogSourceId = normalized,
                categoryItems = listOf(V1CatalogCategory("", "全部")),
                categories = listOf("全部"),
                selectedCategory = "全部",
                selectedCategoryId = "",
                heroItems = emptyList(),
                catalogItems = emptyList(),
                catalogFolderPath = null,
                catalogFolders = emptyList(),
                catalogPage = 1,
                catalogHasMore = false,
                catalogError = null,
            )
        }
        if (willBeFeed && normalized != null) {
            exploreJob?.cancel()
            loadMoreJob?.cancel()
            loadFeed(sourceId = normalized)
        } else if (willBeLive && normalized != null) {
            exploreJob?.cancel()
            loadMoreJob?.cancel()
            loadLiveRooms(sourceId = normalized)
        } else {
            loadExplore()
        }
    }

    fun exitFeedToPreviousSource() {
        val validFallback = lastNonFeedSourceId?.takeIf { id ->
            mutableState.value.sources.any { it.id == id && it.enabled && it.layout != "feed" && it.layout != "live" }
        }
        selectCatalogSource(validFallback)
    }

    fun selectCategory(category: V1CatalogCategory) {
        val current = mutableState.value
        if (current.selectedCategory == category.name &&
            current.selectedCategoryId == category.id &&
            current.catalogFolderPath == null
        ) {
            return
        }
        mutableState.update {
            it.copy(
                selectedCategory = category.name,
                selectedCategoryId = category.id,
                catalogFolderPath = null,
                catalogPage = 1,
                catalogHasMore = false,
            )
        }
        loadExplore()
    }

    fun selectCategory(category: String) {
        val matched = mutableState.value.categoryItems.firstOrNull { it.name == category }
            ?: V1CatalogCategory(id = if (category == "全部") "" else category, name = category)
        selectCategory(matched)
    }

    fun openAlistFolder(folderPath: String) {
        val clean = folderPath.trim()
        if (clean.isEmpty()) return
        mutableState.update {
            it.copy(
                catalogFolderPath = clean,
                catalogPage = 1,
                catalogHasMore = false,
            )
        }
        loadExplore()
    }

    fun navigateUpAlistFolder() {
        val s = mutableState.value
        val activeSource = s.sources.firstOrNull { it.id == s.selectedCatalogSourceId && it.provider == "alist" }
            ?: return
        val current = s.catalogFolderPath ?: return
        val catRoot = s.selectedCategoryId.takeIf { it.isNotBlank() } ?: activeSource.rootPath
        if (current == catRoot || current == activeSource.rootPath || current == "/") {
            mutableState.update { it.copy(catalogFolderPath = null, catalogPage = 1) }
            loadExplore()
            return
        }
        val parent = current.substringBeforeLast('/').ifBlank { "/" }
        val nextFolder = if (parent == activeSource.rootPath || !parent.startsWith(activeSource.rootPath)) {
            null
        } else {
            parent
        }
        mutableState.update {
            it.copy(
                catalogFolderPath = nextFolder,
                catalogPage = 1,
                catalogHasMore = false,
            )
        }
        loadExplore()
    }

    fun cycleSortMode() {
        val next = mutableState.value.sortMode.next()
        selectSortMode(next)
    }

    fun selectSortMode(mode: V1SortMode) {
        if (mutableState.value.sortMode == mode) return
        mutableState.update { it.copy(sortMode = mode) }
        showToast("排序：${mode.label}")
        loadExplore()
    }

    fun toggleQualityFilter() {
        val next = mutableState.value.qualityFilter.toggle()
        mutableState.update { it.copy(qualityFilter = next) }
        showToast("筛选：${next.label}")
        loadExplore()
    }

    fun loadExplore(forceRefresh: Boolean = false) {
        exploreJob?.cancel()
        loadMoreJob?.cancel()
        val s = mutableState.value
        val enabledIds = s.sources.filter { it.enabled }.map { it.id }.toSet()
        val effectiveSourceId = s.selectedCatalogSourceId?.takeIf { id ->
            s.sources.isEmpty() || id in enabledIds
        }
        if (effectiveSourceId != null && isFeedSource(effectiveSourceId, s.sources)) {
            if (forceRefresh || s.feed.sourceId != effectiveSourceId || s.feed.items.isEmpty()) {
                loadFeed(
                    sourceId = effectiveSourceId,
                    categoryId = if (s.feed.sourceId == effectiveSourceId) s.feed.selectedCategoryId else "",
                    categoryName = if (s.feed.sourceId == effectiveSourceId) s.feed.selectedCategoryName else "随机推荐",
                    query = if (s.feed.sourceId == effectiveSourceId) s.feed.searchQuery else "",
                )
            }
            return
        }
        if (effectiveSourceId != null && isLiveSource(effectiveSourceId, s.sources)) {
            if (forceRefresh || s.live.sourceId != effectiveSourceId || s.live.rooms.isEmpty()) {
                loadLiveRooms(
                    sourceId = effectiveSourceId,
                    categoryId = if (s.live.sourceId == effectiveSourceId) s.live.selectedCategoryId else "",
                    categoryName = if (s.live.sourceId == effectiveSourceId) s.live.selectedCategoryName else "热度",
                    query = if (s.live.sourceId == effectiveSourceId) s.live.searchQuery else "",
                )
            }
            return
        }
        if (s.selectedCatalogSourceId != null && effectiveSourceId == null) {
            preferences.dualTrackSelectedSourceId = null
        }
        val isRootOverview = s.selectedCategory == "全部" &&
            s.selectedCategoryId.isBlank() &&
            s.catalogFolderPath.isNullOrBlank()
        val isDefaultHomeView = isRootOverview &&
            s.sortMode == V1SortMode.HOT &&
            s.qualityFilter == V1QualityFilter.ALL
        val snapshotKey = effectiveSourceId ?: "__all__"
        val cachedHome = if (isDefaultHomeView && s.catalogItems.isEmpty()) {
            readHomeSnapshotPayload(snapshotKey)
        } else {
            null
        }
        exploreJob = viewModelScope.launch {
            mutableState.update {
                it.copy(
                    selectedCatalogSourceId = effectiveSourceId,
                    categoryItems = cachedHome?.categoryItems ?: it.categoryItems,
                    categories = cachedHome?.categories ?: it.categories,
                    heroItems = if (!isRootOverview) emptyList() else (cachedHome?.hero ?: it.heroItems),
                    catalogItems = cachedHome?.items ?: it.catalogItems,
                    catalogLoading = true,
                    catalogLoadingMore = false,
                    catalogError = null,
                    catalogPage = 1,
                )
            }
            try {
                val res = withContext(Dispatchers.IO) {
                    engine.explore(
                        category = s.selectedCategory,
                        sort = s.sortMode,
                        quality = s.qualityFilter,
                        sourceId = effectiveSourceId,
                        categoryId = s.selectedCategoryId.takeIf { it.isNotBlank() },
                        folderPath = s.catalogFolderPath,
                        page = 1,
                        forceRefresh = forceRefresh,
                    )
                }
                if (isDefaultHomeView && res.items.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        saveHomeSnapshotPayload(snapshotKey, res.categoryItems, res.hero, res.items)
                    }
                }
                mutableState.update {
                    it.copy(
                        categoryItems = res.categoryItems,
                        categories = res.categories,
                        heroItems = res.hero,
                        catalogFolders = res.folders,
                        catalogFolderPath = res.currentFolderPath ?: it.catalogFolderPath,
                        catalogItems = res.items,
                        catalogPage = 1,
                        catalogHasMore = res.hasMore,
                        catalogLoading = false,
                        catalogLoadingMore = false,
                        catalogError = null,
                    )
                }
                if (res.items.isNotEmpty() || res.hero.isNotEmpty()) {
                    scheduleRandomPreload(excludeId = lastRandomPickedId)
                } else {
                    cancelRandomPreload()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                mutableState.update {
                    it.copy(
                        catalogLoading = false,
                        catalogLoadingMore = false,
                        catalogError = error.message ?: "片库加载失败",
                    )
                }
            }
        }
    }

    private data class HomeSnapshotPayload(
        val categoryItems: List<V1CatalogCategory>,
        val categories: List<String>,
        val hero: List<V1MediaItem>,
        val items: List<V1MediaItem>,
    )

    private fun readHomeSnapshotPayload(sourceKey: String): HomeSnapshotPayload? = runCatching {
        val raw = preferences.readHomeSnapshot(sourceKey) ?: return null
        val obj = JSONObject(raw)
        val catsArr = obj.optJSONArray("categories") ?: JSONArray()
        val catItems = buildList {
            for (i in 0 until catsArr.length()) {
                catsArr.optJSONObject(i)?.let { c ->
                    val name = c.optString("name").trim()
                    if (name.isNotEmpty()) add(V1CatalogCategory(id = c.optString("id"), name = name))
                }
            }
        }
        val heroArr = obj.optJSONArray("hero") ?: JSONArray()
        val hero = buildList {
            for (i in 0 until heroArr.length()) {
                heroArr.optJSONObject(i)?.let { add(V1MediaItem.fromJson(it)) }
            }
        }
        val itemsArr = obj.optJSONArray("items") ?: JSONArray()
        val items = buildList {
            for (i in 0 until itemsArr.length()) {
                itemsArr.optJSONObject(i)?.let { add(V1MediaItem.fromJson(it)) }
            }
        }
        if (items.isEmpty()) null else HomeSnapshotPayload(catItems, catItems.map { it.name }, hero, items)
    }.getOrNull()

    private fun saveHomeSnapshotPayload(sourceKey: String, categoryItems: List<V1CatalogCategory>, hero: List<V1MediaItem>, items: List<V1MediaItem>) {
        runCatching {
            val payload = JSONObject()
                .put(
                    "categories",
                    JSONArray().apply {
                        categoryItems.take(24).forEach { c ->
                            put(JSONObject().put("id", c.id).put("name", c.name))
                        }
                    },
                )
                .put(
                    "hero",
                    JSONArray().apply { hero.take(5).forEach { put(it.toJson()) } },
                )
                .put(
                    "items",
                    JSONArray().apply { items.take(24).forEach { put(it.toJson()) } },
                )
            preferences.writeHomeSnapshot(sourceKey, payload.toString())
        }
    }

    fun loadMoreExplore() {
        val s = mutableState.value
        if (s.catalogLoading || s.catalogLoadingMore || !s.catalogHasMore) return
        val nextPage = s.catalogPage + 1
        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch {
            mutableState.update { it.copy(catalogLoadingMore = true) }
            try {
                val res = withContext(Dispatchers.IO) {
                    engine.explore(
                        category = s.selectedCategory,
                        sort = s.sortMode,
                        quality = s.qualityFilter,
                        sourceId = s.selectedCatalogSourceId,
                        categoryId = s.selectedCategoryId.takeIf { it.isNotBlank() },
                        folderPath = s.catalogFolderPath,
                        page = nextPage,
                    )
                }
                mutableState.update { cur ->
                    val mergedItems = (cur.catalogItems + res.items).distinctBy { it.id }
                    val mergedFolders = (cur.catalogFolders + res.folders).distinctBy { it.path }
                    cur.copy(
                        catalogItems = mergedItems,
                        catalogFolders = mergedFolders,
                        catalogPage = nextPage,
                        catalogHasMore = res.hasMore && res.items.isNotEmpty(),
                        catalogLoadingMore = false,
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                mutableState.update { it.copy(catalogLoadingMore = false) }
                showToast(error.message ?: "加载更多失败")
            }
        }
    }

    fun refreshFavorites() {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { engine.favorites() } }
                .onSuccess { items ->
                    mutableState.update {
                        it.copy(
                            favorites = items,
                            favoriteIds = items.mapTo(mutableSetOf()) { fav -> fav.itemId },
                        )
                    }
                }
        }
    }

    fun toggleFavorite(item: V1MediaItem) {
        val currentlyFav = item.id in mutableState.value.favoriteIds
        viewModelScope.launch {
            try {
                if (currentlyFav) {
                    withContext(Dispatchers.IO) { engine.deleteFavorite(item.id) }
                    mutableState.update { state ->
                        state.copy(
                            favorites = state.favorites.filterNot { it.itemId == item.id },
                            favoriteIds = state.favoriteIds - item.id,
                        )
                    }
                    showToast("已取消收藏")
                } else {
                    val saved = withContext(Dispatchers.IO) { engine.putFavorite(item) }
                    mutableState.update { state ->
                        val updated = listOf(saved) + state.favorites.filterNot { it.itemId == item.id }
                        state.copy(
                            favorites = updated,
                            favoriteIds = state.favoriteIds + item.id,
                        )
                    }
                    showToast("已加入收藏")
                }
            } catch (error: Throwable) {
                showToast(error.message ?: "收藏操作失败")
            }
        }
    }

    fun refreshHistory() {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { engine.history() } }
                .onSuccess { items -> mutableState.update { it.copy(history = items) } }
        }
    }

    fun openHistory() {
        mutableState.update { it.copy(historyOpen = true) }
        refreshHistory()
    }

    fun closeHistory() {
        mutableState.update { it.copy(historyOpen = false) }
    }

    fun deleteHistoryItem(itemId: String) {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { engine.deleteHistoryItem(itemId) } }
                .onSuccess {
                    mutableState.update { s -> s.copy(history = s.history.filterNot { it.itemId == itemId }) }
                }
        }
    }

    fun clearAllHistory() {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { engine.clearAllHistory() } }
                .onSuccess {
                    mutableState.update { it.copy(history = emptyList()) }
                    showToast("已清空观看历史")
                }
        }
    }

    fun updateSearchQuery(query: String, immediate: Boolean = false) {
        mutableState.update { it.copy(searchQuery = query) }
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            mutableState.update {
                it.copy(searchResults = emptyList(), searchLoading = false, searchError = null, searchFailedSources = 0)
            }
            return
        }
        searchJob = viewModelScope.launch {
            if (!immediate) delay(280)
            performSearch(trimmed, mutableState.value.searchSourceFilter)
        }
    }

    fun updateSearchSourceFilter(filter: V1SourceFilter) {
        mutableState.update { it.copy(searchSourceFilter = filter) }
        val trimmed = mutableState.value.searchQuery.trim()
        if (trimmed.isNotEmpty()) {
            searchJob?.cancel()
            searchJob = viewModelScope.launch { performSearch(trimmed, filter) }
        }
    }

    fun clearRecentSearches() {
        preferences.clearDualTrackSearches()
        mutableState.update { it.copy(recentSearches = emptyList()) }
    }

    fun searchOtherSources(title: String) {
        closePlayer()
        mutableState.update {
            it.copy(
                detailOpen = false,
                historyOpen = false,
                activeTab = V1MainTab.SEARCH,
                searchQuery = title,
            )
        }
        updateSearchQuery(title, immediate = true)
    }

    private suspend fun performSearch(query: String, filter: V1SourceFilter) {
        mutableState.update { it.copy(searchLoading = true, searchError = null) }
        try {
            val recent = preferences.rememberDualTrackSearch(query)
            val res = withContext(Dispatchers.IO) {
                engine.searchStreaming(query, filter) { partial ->
                    mutableState.update { state ->
                        if (state.searchQuery.trim() != query.trim()) state
                        else state.copy(
                            searchResults = partial.items,
                            recentSearches = recent,
                            searchLoading = partial.sourcesCompleted + partial.sourcesFailed < partial.sourcesQueried,
                            searchError = null,
                            searchFailedSources = partial.sourcesFailed,
                        )
                    }
                }
            }
            mutableState.update {
                it.copy(
                    searchResults = res.items,
                    recentSearches = recent,
                    searchLoading = false,
                    searchError = null,
                    searchFailedSources = res.sourcesFailed,
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            mutableState.update {
                it.copy(
                    searchLoading = false,
                    searchError = error.message ?: "搜索失败",
                )
            }
        }
    }

    private fun currentCatalogContextKey(stateNow: DualTrackUiState = mutableState.value): String =
        "${stateNow.selectedCatalogSourceId ?: "__all__"}|${stateNow.selectedCategoryId}|${stateNow.selectedCategory}|${stateNow.catalogFolderPath.orEmpty()}"

    private fun cancelRandomPreload() {
        randomPreloadJob?.cancel()
        randomPreloadJob = null
        randomPreloadDeferred?.cancel()
        randomPreloadDeferred = null
        randomPreloadContextKey = null
    }

    private fun scheduleRandomPreload(excludeId: String?) {
        val stateNow = mutableState.value
        val activeSource = stateNow.selectedCatalogSourceId?.let { id ->
            stateNow.sources.firstOrNull { it.id == id }
        }
        if (activeSource?.layout == "feed" || activeSource?.layout == "live") return
        val pool = (stateNow.catalogItems + stateNow.heroItems)
            .filter { it.id.isNotBlank() }
            .distinctBy { it.id }
        if (pool.isEmpty()) return

        val ctxKey = currentCatalogContextKey(stateNow)
        val candidates = if (pool.size > 1 && !excludeId.isNullOrBlank()) {
            pool.filter { it.id != excludeId }.ifEmpty { pool }
        } else {
            pool
        }
        val picked = candidates.random()
        val historyRec = stateNow.history.firstOrNull { it.itemId == picked.id }
        val savedRoute = historyRec?.routeId ?: preferences.dualTrackSelectedRoute(picked.id)
        val targetEpisode = historyRec?.episode ?: 1
        val resumeMs = ((historyRec?.positionSec ?: 0.0) * 1000.0).toLong()

        cancelRandomPreload()
        randomPreloadContextKey = ctxKey
        randomPreloadDeferred = viewModelScope.async(Dispatchers.IO) {
            runCatching {
                val detail = engine.detail(picked.id, fallbackItem = picked)
                val routeId = resolvePreferredRouteId(detail.routes, savedRoute) ?: return@runCatching null
                val info = engine.playInfo(itemId = detail.item.id, routeId = routeId, episode = targetEpisode)
                val route = detail.routes.firstOrNull { it.routeId == routeId }
                val isCloudTrack = route?.let { it.isEmbyTrack || it.isAlistTrack }
                    ?: (routeId.startsWith("emby:") || routeId.startsWith("alist:"))
                if (isCloudTrack && !info.isHls) {
                    runCatching {
                        playback.prewarmStreamUrl(
                            url = info.mediaUrl,
                            headers = info.playbackHeaders,
                            isHls = false,
                            prewarmHotHead = false,
                        )
                    }
                }
                PreloadedRandomPick(
                    contextKey = ctxKey,
                    item = picked,
                    detail = detail,
                    routeId = routeId,
                    episode = targetEpisode,
                    startPositionMs = resumeMs,
                    playInfo = info,
                )
            }.getOrNull()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun playRandomFromCurrentCatalog() {
        val stateNow = mutableState.value
        if (stateNow.randomPlayLoading) return
        val pool = (stateNow.catalogItems + stateNow.heroItems)
            .filter { it.id.isNotBlank() }
            .distinctBy { it.id }
        if (pool.isEmpty()) {
            showToast(if (stateNow.catalogLoading) "当前栏目正在加载，请稍候" else "当前栏目暂无可播影片")
            return
        }

        val ctxKey = currentCatalogContextKey(stateNow)
        val pendingPreload = if (randomPreloadContextKey == ctxKey) randomPreloadDeferred else null
        randomPreloadDeferred = null
        randomPreloadContextKey = null

        randomPlayJob?.cancel()
        detailJob?.cancel()

        // Fast-path: if preload is already completed and non-null, launch playback immediately without spinner
        if (pendingPreload != null && pendingPreload.isCompleted && !pendingPreload.isCancelled) {
            val ready = runCatching { pendingPreload.getCompleted() }.getOrNull()
            if (ready != null) {
                launchPreloadedRandom(ready)
                return
            }
        }

        mutableState.update { it.copy(randomPlayLoading = true) }
        randomPlayJob = viewModelScope.launch {
            try {
                val preloaded = pendingPreload?.let { runCatching { it.await() }.getOrNull() }
                if (preloaded != null) {
                    mutableState.update { it.copy(randomPlayLoading = false) }
                    launchPreloadedRandom(preloaded)
                    return@launch
                }

                val candidates = if (pool.size > 1 && lastRandomPickedId != null) {
                    pool.filter { it.id != lastRandomPickedId }.ifEmpty { pool }
                } else {
                    pool
                }
                val picked = candidates.random()
                lastRandomPickedId = picked.id
                val detail = withContext(Dispatchers.IO) {
                    engine.detail(picked.id, fallbackItem = picked)
                }
                val historyRec = mutableState.value.history.firstOrNull { it.itemId == picked.id }
                val routeId = resolvePreferredRouteId(
                    routes = detail.routes,
                    savedRouteId = historyRec?.routeId ?: preferences.dualTrackSelectedRoute(picked.id),
                )
                if (routeId == null) {
                    mutableState.update { it.copy(randomPlayLoading = false) }
                    showToast("随机影片暂无可用播放线路")
                    scheduleRandomPreload(excludeId = picked.id)
                    return@launch
                }
                mutableState.update {
                    it.copy(
                        detail = detail,
                        detailOpen = false,
                        detailLoading = false,
                        detailError = null,
                        selectedRouteId = routeId,
                        randomPlayLoading = false,
                    )
                }
                startPlayback(
                    episode = historyRec?.episode ?: 1,
                    startPositionMs = ((historyRec?.positionSec ?: 0.0) * 1000.0).toLong(),
                    routeId = routeId,
                )
                scheduleRandomPreload(excludeId = picked.id)
            } catch (error: CancellationException) {
                mutableState.update { it.copy(randomPlayLoading = false) }
                throw error
            } catch (error: Throwable) {
                mutableState.update { it.copy(randomPlayLoading = false) }
                showToast(error.message?.takeIf { it.isNotBlank() } ?: "随机开播失败，请重试")
            }
        }
    }

    private fun launchPreloadedRandom(pick: PreloadedRandomPick) {
        invalidateActivePlaybackSession(stopEngine = false)
        lastRandomPickedId = pick.item.id
        preferences.saveDualTrackSelectedRoute(pick.detail.item.id, pick.routeId)
        activeAttemptedRoutes.clear()
        activeAttemptedRoutes.add(pick.routeId)
        pendingResumePositionMs = pick.startPositionMs.coerceAtLeast(0L)

        val resolvedRouteId = pick.playInfo.routeId.ifBlank { pick.routeId }
        val selectedRoute = pick.detail.routes.firstOrNull { it.routeId == resolvedRouteId }
        val isCloudTrack = selectedRoute?.let { it.isEmbyTrack || it.isAlistTrack }
            ?: (resolvedRouteId.startsWith("emby:") || resolvedRouteId.startsWith("alist:"))
        val useRedirectCache = isCloudTrack && !pick.playInfo.isHls
        val useCloudAcceleration = useRedirectCache && preferences.dualTrackCloudMultiRange
        val mediaKey = buildPlaybackMediaKey(pick.detail.item.id, pick.routeId, pick.episode)
        val epLabel = if (pick.detail.item.episodesCount > 1) " 第${pick.episode}集" else ""

        mutableState.update {
            it.copy(
                detail = pick.detail,
                detailOpen = false,
                detailLoading = false,
                detailError = null,
                selectedRouteId = resolvedRouteId,
                playerOpen = true,
                playerEpisode = pick.episode,
                playerState = V1PlayerMachineState.PREPARING,
                playerStatusText = "随机直达播放中...",
                playInfo = pick.playInfo,
                fatalErrorCode = "",
                drawerMode = null,
                fallbackNotice = null,
                randomPlayLoading = false,
            )
        }
        val randomSourceId = selectedRoute?.sourceId ?: pick.playInfo.sourceId
        val randomEpName = selectedRoute?.episodes
            ?.firstOrNull { it.num == pick.episode }?.name
            ?: "第${pick.episode}集"
        activePlaybackMediaKey = mediaKey
        val started = playback.playStream(
            mediaKey = mediaKey,
            title = "${pick.detail.item.title}$epLabel",
            url = pick.playInfo.mediaUrl,
            isHls = pick.playInfo.isHls,
            resumePositionMs = pendingResumePositionMs,
            headers = pick.playInfo.playbackHeaders,
            autoPlay = true,
            format = pick.playInfo.format,
            bypassDiskCache = true,
            enableCloudAcceleration = useCloudAcceleration,
            useRedirectCache = useRedirectCache,
            externalSubtitles = pick.playInfo.externalSubtitles,
            normalizeLoudness = !isCloudTrack,
            telemetry = PlaybackTelemetryContext(
                sourceId = randomSourceId,
                sourceName = engine.sourceDisplayName(randomSourceId),
                vodId = pick.detail.item.id,
                vodTitle = pick.detail.item.title,
                lineName = selectedRoute?.shortName ?: resolvedRouteId,
                episodeName = randomEpName,
            ),
        )
        if (!started) {
            activePlaybackMediaKey = null
            triggerAutomaticFallback(errorReason = "RANDOM_PLAY_INIT_FAILED", failedRouteId = resolvedRouteId)
        }
        // Immediately preload the next random pick for zero-latency follow-up taps
        scheduleRandomPreload(excludeId = pick.item.id)
    }

    fun openDetail(item: V1MediaItem, autoPlayRecord: V1WatchHistoryRecord? = null) {
        randomPlayJob?.cancel()
        detailJob?.cancel()
        val prevState = mutableState.value
        val switchingItem = prevState.detail?.item?.id != item.id
        if (switchingItem) {
            cancelPrewarm()
            if (!prevState.playerOpen) {
                invalidateActivePlaybackSession(stopEngine = false)
            }
        }
        mutableState.update {
            it.copy(
                randomPlayLoading = false,
                detailOpen = true,
                detailLoading = true,
                detailError = null,
                detail = V1MediaDetail(item = item),
                selectedRouteId = autoPlayRecord?.routeId ?: preferences.dualTrackSelectedRoute(item.id),
            )
        }
        detailJob = viewModelScope.launch {
            try {
                val detail = withContext(Dispatchers.IO) {
                    engine.detail(item.id, fallbackItem = item)
                }
                val historyRec = mutableState.value.history.firstOrNull { it.itemId == item.id }
                val tvBoxSourceId = detail.routes.firstOrNull { !it.isEmbyTrack && !it.isAlistTrack }?.sourceId
                val permanentRouteName = if (!tvBoxSourceId.isNullOrBlank()) {
                    withContext(Dispatchers.IO) { engine.preferredRouteName("tvbox:$tvBoxSourceId") }
                } else {
                    null
                }
                val routeId = resolvePreferredRouteId(
                    routes = detail.routes,
                    savedRouteId = autoPlayRecord?.routeId
                        ?: historyRec?.routeId
                        ?: preferences.dualTrackSelectedRoute(item.id),
                    permanentRouteName = permanentRouteName,
                )
                mutableState.update {
                    it.copy(
                        detail = detail,
                        detailLoading = false,
                        detailError = null,
                        selectedRouteId = routeId,
                    )
                }
                if (autoPlayRecord != null && routeId != null) {
                    startPlayback(
                        episode = autoPlayRecord.episode,
                        startPositionMs = (autoPlayRecord.positionSec * 1000.0).toLong(),
                        routeId = routeId,
                    )
                } else if (!mutableState.value.playerOpen) {
                    prewarmPlayback(
                        detail = detail,
                        routeId = routeId,
                        episode = historyRec?.episode ?: 1,
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                mutableState.update {
                    it.copy(
                        detailLoading = false,
                        detailError = error.message ?: "详情加载失败",
                    )
                }
            }
        }
    }

    fun retryDetail() {
        val currentItem = mutableState.value.detail?.item ?: return
        openDetail(currentItem)
    }

    fun openFacetByTag(label: String, isGenre: Boolean) {
        val clean = label.trim()
        if (clean.isEmpty()) return
        val preferredEmbySourceId = mutableState.value.detail?.routes
            ?.firstOrNull { it.isEmbyTrack }
            ?.sourceId
        facetJob?.cancel()
        mutableState.update {
            it.copy(
                facetOpen = true,
                facetTitle = if (isGenre) "类型 · $clean" else "标签 · $clean",
                facetItems = emptyList(),
                facetLoading = true,
                facetError = null,
            )
        }
        facetJob = viewModelScope.launch {
            try {
                val items = withContext(Dispatchers.IO) {
                    engine.discoverByFacet(
                        genre = if (isGenre) clean else null,
                        tag = if (!isGenre) clean else null,
                        preferredSourceId = preferredEmbySourceId,
                    )
                }
                mutableState.update { it.copy(facetItems = items, facetLoading = false) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                mutableState.update {
                    it.copy(facetLoading = false, facetError = error.message ?: "加载关联影片失败")
                }
            }
        }
    }

    fun openFacetByPerson(person: V1PersonItem) {
        val cleanName = person.name.trim()
        if (cleanName.isEmpty()) return
        val preferredEmbySourceId = mutableState.value.detail?.routes
            ?.firstOrNull { it.isEmbyTrack }
            ?.sourceId
        facetJob?.cancel()
        mutableState.update {
            it.copy(
                facetOpen = true,
                facetTitle = "演职员 · $cleanName",
                facetItems = emptyList(),
                facetLoading = true,
                facetError = null,
            )
        }
        facetJob = viewModelScope.launch {
            try {
                val items = withContext(Dispatchers.IO) {
                    engine.discoverByFacet(
                        personId = person.id.takeIf { it.isNotBlank() },
                        personName = cleanName,
                        preferredSourceId = preferredEmbySourceId,
                    )
                }
                mutableState.update { it.copy(facetItems = items, facetLoading = false) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                mutableState.update {
                    it.copy(facetLoading = false, facetError = error.message ?: "加载演员作品失败")
                }
            }
        }
    }

    fun openFacetByStudio(studio: V1StudioItem) {
        val cleanName = studio.name.trim()
        if (cleanName.isEmpty()) return
        val preferredEmbySourceId = mutableState.value.detail?.routes
            ?.firstOrNull { it.isEmbyTrack }
            ?.sourceId
        facetJob?.cancel()
        mutableState.update {
            it.copy(
                facetOpen = true,
                facetTitle = "工作室 · $cleanName",
                facetItems = emptyList(),
                facetLoading = true,
                facetError = null,
            )
        }
        facetJob = viewModelScope.launch {
            try {
                val items = withContext(Dispatchers.IO) {
                    engine.discoverByFacet(
                        studioId = studio.id.takeIf { it.isNotBlank() },
                        studioName = cleanName,
                        preferredSourceId = preferredEmbySourceId,
                    )
                }
                mutableState.update { it.copy(facetItems = items, facetLoading = false) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                mutableState.update {
                    it.copy(facetLoading = false, facetError = error.message ?: "加载工作室作品失败")
                }
            }
        }
    }

    fun closeFacet() {
        facetJob?.cancel()
        mutableState.update { it.copy(facetOpen = false, facetLoading = false) }
    }

    fun closeDetail() {
        detailJob?.cancel()
        cancelPrewarm()
        mutableState.update { it.copy(detailOpen = false, drawerMode = null) }
    }

    private fun cancelPrewarm() {
        prewarmDeferred?.cancel()
        prewarmDeferred = null
        prewarmStreamJob?.cancel()
        prewarmStreamJob = null
        prewarmKey = null
        mutableState.update { it.copy(prewarmStage = V1PrewarmStage.IDLE) }
    }

    fun selectRoute(routeId: String) {
        val detail = mutableState.value.detail ?: return
        preferences.saveDualTrackSelectedRoute(detail.item.id, routeId)
        mutableState.update { it.copy(selectedRouteId = routeId, drawerMode = null) }
        if (mutableState.value.playerOpen) {
            val currentPosMs = playback.snapshot.value.positionMs
            startPlayback(
                episode = mutableState.value.playerEpisode,
                startPositionMs = currentPosMs,
                routeId = routeId,
                isManualSwitch = true,
            )
        } else {
            val historyRec = mutableState.value.history.firstOrNull { it.itemId == detail.item.id }
            prewarmPlayback(detail = detail, routeId = routeId, episode = historyRec?.episode ?: 1)
            val routeName = detail.routes.firstOrNull { it.routeId == routeId }?.shortName ?: "新线路"
            showToast("已切换至 $routeName")
        }
    }

    private fun prewarmPlayback(detail: V1MediaDetail, routeId: String?, episode: Int) {
        val targetRoute = routeId?.let { id -> detail.routes.firstOrNull { it.routeId == id } }
            ?: detail.routes.firstOrNull { !it.isOpenCircuit }
            ?: return
        val isCloudTrack = targetRoute.isEmbyTrack || targetRoute.isAlistTrack ||
            targetRoute.routeId.startsWith("emby:") || targetRoute.routeId.startsWith("alist:")
        val safeEp = episode.coerceIn(1, targetRoute.episodes.size.coerceAtLeast(1))
        val newKey = "${detail.item.id}|${targetRoute.routeId}|$safeEp"
        if (newKey == prewarmKey && prewarmDeferred?.isActive == true) return
        prewarmDeferred?.cancel()
        prewarmStreamJob?.cancel()
        prewarmKey = newKey
        mutableState.update { it.copy(prewarmStage = V1PrewarmStage.RESOLVING_INFO) }
        prewarmDeferred = viewModelScope.async(Dispatchers.IO) {
            runCatching {
                val info = engine.playInfo(
                    itemId = detail.item.id,
                    routeId = targetRoute.routeId,
                    episode = safeEp,
                )
                if (!isCloudTrack) {
                    // TVBox: resolve + pre-cache first HLS segment or MP4 head into SimpleCache for snappy start
                    if (prewarmKey == newKey) {
                        mutableState.update { it.copy(prewarmStage = V1PrewarmStage.RESOLVING_302) }
                    }
                    prewarmStreamJob = viewModelScope.launch(Dispatchers.IO) {
                        val ok = runCatching {
                            playback.prewarmStreamUrl(
                                url = info.mediaUrl,
                                headers = info.playbackHeaders,
                                isHls = info.isHls,
                                prewarmHotHead = false,
                                cacheFirstSegment = true,
                            )
                        }.isSuccess
                        if (prewarmKey == newKey) {
                            mutableState.update {
                                it.copy(prewarmStage = if (ok) V1PrewarmStage.READY else V1PrewarmStage.FAILED)
                            }
                        }
                    }
                } else if (info.isHls) {
                    if (prewarmKey == newKey) {
                        mutableState.update { it.copy(prewarmStage = V1PrewarmStage.READY) }
                    }
                } else {
                    if (prewarmKey == newKey) {
                        mutableState.update { it.copy(prewarmStage = V1PrewarmStage.RESOLVING_302) }
                    }
                    // Fire-and-forget 302 prewarm in background so Play click never blocks on it
                    prewarmStreamJob = viewModelScope.launch(Dispatchers.IO) {
                        val ok = runCatching {
                            playback.prewarmStreamUrl(
                                url = info.mediaUrl,
                                headers = info.playbackHeaders,
                                isHls = info.isHls,
                                prewarmHotHead = preferences.dualTrackCloudMultiRange,
                            )
                        }.isSuccess
                        if (prewarmKey == newKey) {
                            mutableState.update {
                                it.copy(prewarmStage = if (ok) V1PrewarmStage.READY else V1PrewarmStage.FAILED)
                            }
                        }
                    }
                }
                info
            }.onFailure {
                if (prewarmKey == newKey) {
                    mutableState.update { it.copy(prewarmStage = V1PrewarmStage.FAILED) }
                }
            }.getOrNull()
        }
    }

    fun startPlayback(
        episode: Int,
        startPositionMs: Long = 0L,
        routeId: String? = mutableState.value.selectedRouteId,
        isManualSwitch: Boolean = false,
    ) {
        val detail = mutableState.value.detail ?: return
        val targetRouteId = routeId ?: resolvePreferredRouteId(detail.routes, null)
        if (targetRouteId == null) {
            showToast("暂无可用播放线路")
            return
        }
        val targetEp = episode.coerceAtLeast(1)
        val requestedKey = "${detail.item.id}|$targetRouteId|$targetEp"
        if (prewarmKey != requestedKey) {
            cancelPrewarm()
        }
        preferences.saveDualTrackSelectedRoute(detail.item.id, targetRouteId)
        invalidateActivePlaybackSession(stopEngine = false)
        if (!isManualSwitch) {
            activeAttemptedRoutes.clear()
        }
        activeAttemptedRoutes.add(targetRouteId)
        pendingResumePositionMs = startPositionMs.coerceAtLeast(0L)

        mutableState.update {
            it.copy(
                playerOpen = true,
                playingDetail = detail,
                selectedRouteId = targetRouteId,
                playerEpisode = episode.coerceAtLeast(1),
                playerState = if (isManualSwitch) V1PlayerMachineState.SOURCE_SWITCHING else V1PlayerMachineState.PREPARING,
                playerStatusText = if (isManualSwitch) "正在切换至新线路并保留进度..." else "正在本地直连解析播放地址...",
                playInfo = null,
                fatalErrorCode = "",
                drawerMode = null,
                fallbackNotice = null,
            )
        }
        loadPlayStream(
            detail = detail,
            routeId = targetRouteId,
            episode = episode.coerceAtLeast(1),
            resumePositionMs = pendingResumePositionMs,
            token = ++playSessionToken,
        )
    }

    private fun loadPlayStream(
        detail: V1MediaDetail,
        routeId: String,
        episode: Int,
        resumePositionMs: Long,
        token: Long,
    ) {
        playJob?.cancel()
        activePlaybackMediaKey = null
        playJob = viewModelScope.launch {
            val startedMs = android.os.SystemClock.elapsedRealtime()
            val targetKey = "${detail.item.id}|$routeId|$episode"
            try {
                val prewarmed = if (prewarmKey == targetKey) prewarmDeferred else null
                val prewarmedInfo = if (prewarmed != null) {
                    try {
                        prewarmed.await()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }
                } else {
                    null
                }
                val info = prewarmedInfo
                    ?: withContext(Dispatchers.IO) {
                        engine.playInfo(itemId = detail.item.id, routeId = routeId, episode = episode)
                    }
                val resolvedRouteId = info.routeId.ifBlank { routeId }
                val selectedRoute = detail.routes.firstOrNull { it.routeId == resolvedRouteId }
                val isCloudTrack = selectedRoute?.let { it.isEmbyTrack || it.isAlistTrack }
                    ?: (resolvedRouteId.startsWith("emby:") || resolvedRouteId.startsWith("alist:"))
                val useRedirectCache = isCloudTrack && !info.isHls
                val useCloudAcceleration = useRedirectCache && preferences.dualTrackCloudMultiRange
                val resolveCostMs = android.os.SystemClock.elapsedRealtime() - startedMs
                logs.info(
                    "play_info_resolved",
                    "item=${detail.item.id} route=$resolvedRouteId costMs=$resolveCostMs prewarmed=${prewarmed != null} redirectCache=$useRedirectCache cloudAccel=$useCloudAcceleration hls=${info.isHls}",
                )
                val stateSnapshot = mutableState.value
                if (!isPlaybackSessionValid(token, playSessionToken, stateSnapshot.playerOpen, detail.item.id, stateSnapshot.detail?.item?.id)) {
                    return@launch
                }

                val mediaKey = buildPlaybackMediaKey(detail.item.id, routeId, episode)
                val epLabel = if (detail.item.episodesCount > 1) " 第${episode}集" else ""
                val activeSourceId = selectedRoute?.sourceId ?: info.sourceId
                val activeEpName = selectedRoute?.episodes
                    ?.firstOrNull { it.num == episode }?.name
                    ?: "第${episode}集"
                activePlaybackMediaKey = mediaKey
                val started = playback.playStream(
                    mediaKey = mediaKey,
                    title = "${detail.item.title}$epLabel",
                    url = info.mediaUrl,
                    isHls = info.isHls,
                    resumePositionMs = resumePositionMs,
                    headers = info.playbackHeaders,
                    autoPlay = true,
                    format = info.format,
                    // Emby/AList keep bypassDiskCache=true untouched; TVBox uses SimpleCache to hit prewarmed head
                    bypassDiskCache = isCloudTrack,
                    enableCloudAcceleration = useCloudAcceleration,
                    useRedirectCache = useRedirectCache,
                    externalSubtitles = info.externalSubtitles,
                    normalizeLoudness = !isCloudTrack,
                    telemetry = PlaybackTelemetryContext(
                        sourceId = activeSourceId,
                        sourceName = engine.sourceDisplayName(activeSourceId),
                        vodId = detail.item.id,
                        vodTitle = detail.item.title,
                        lineName = selectedRoute?.shortName ?: resolvedRouteId,
                        episodeName = activeEpName,
                    ),
                )
                if (!started) {
                    activePlaybackMediaKey = null
                    throw IllegalStateException("Media3 初始化播放失败")
                }
                mutableState.update {
                    it.copy(
                        playInfo = info,
                        selectedRouteId = info.routeId.ifBlank { routeId },
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                val stateSnapshot = mutableState.value
                if (!isPlaybackSessionValid(token, playSessionToken, stateSnapshot.playerOpen, detail.item.id, stateSnapshot.detail?.item?.id)) {
                    return@launch
                }
                activePlaybackMediaKey = null
                triggerAutomaticFallback(
                    errorReason = error.message ?: "PLAY_INFO_FAILED",
                    failedRouteId = routeId,
                )
            }
        }
    }

    internal fun triggerAutomaticFallback(errorReason: String, failedRouteId: String?) {
        val stateNow = mutableState.value
        if (!stateNow.playerOpen) return
        val detail = stateNow.detail ?: return
        val failedRoute = detail.routes.firstOrNull { it.routeId == failedRouteId }
        if (failedRoute != null) {
            activeAttemptedRoutes.add(failedRoute.routeId)
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { engine.reportSourceFailure(failedRoute.sourceId) }
            }
        }

        val nextRoute = chooseNextFallbackRoute(detail.routes, activeAttemptedRoutes)
        if (nextRoute == null) {
            playback.pause()
            mutableState.update {
                it.copy(
                    playerState = V1PlayerMachineState.FATAL_ERROR,
                    playerStatusText = "所有线路均无法播放",
                    fatalErrorCode = errorReason,
                    fallbackNotice = null,
                )
            }
            return
        }

        activeAttemptedRoutes.add(nextRoute.routeId)
        val resumeMs = playback.snapshot.value.positionMs.coerceAtLeast(pendingResumePositionMs)
        val fromName = failedRoute?.shortName ?: "当前线路"
        val notice = DualTrackFallbackNotice(
            fromRouteId = failedRoute?.routeId ?: "",
            fromRouteName = fromName,
            toRouteName = nextRoute.shortName,
        )
        mutableState.update {
            it.copy(
                selectedRouteId = nextRoute.routeId,
                playerState = V1PlayerMachineState.FALLBACK,
                playerStatusText = "$fromName 不可用，已自动切至 ${nextRoute.shortName}",
                fallbackNotice = notice,
            )
        }
        fallbackUndoJob?.cancel()
        fallbackUndoJob = viewModelScope.launch {
            delay(3600)
            mutableState.update { it.copy(fallbackNotice = null) }
        }
        lastHandledPlaybackError = null
        loadPlayStream(
            detail = detail,
            routeId = nextRoute.routeId,
            episode = stateNow.playerEpisode,
            resumePositionMs = resumeMs,
            token = ++playSessionToken,
        )
    }

    fun undoFallback() {
        val notice = mutableState.value.fallbackNotice ?: return
        fallbackUndoJob?.cancel()
        mutableState.update { it.copy(fallbackNotice = null) }
        if (notice.fromRouteId.isNotBlank()) {
            selectRoute(notice.fromRouteId)
        }
    }

    fun diagnoseAndRetry() {
        val stateNow = mutableState.value
        val detail = stateNow.detail ?: return
        val targetItemId = detail.item.id
        invalidateActivePlaybackSession(stopEngine = false)
        val token = playSessionToken
        diagnoseJob = viewModelScope.launch {
            mutableState.update {
                it.copy(
                    playerState = V1PlayerMachineState.PREPARING,
                    playerStatusText = "正在重新测速并诊断线路...",
                    fatalErrorCode = "",
                )
            }
            runCatching { withContext(Dispatchers.IO) { engine.pingAllSources() } }
            val currentAfterPing = mutableState.value
            if (!isPlaybackSessionValid(token, playSessionToken, currentAfterPing.playerOpen, targetItemId, currentAfterPing.detail?.item?.id)) {
                return@launch
            }
            val refreshed = runCatching {
                withContext(Dispatchers.IO) { engine.detail(targetItemId, fallbackItem = detail.item) }
            }.getOrDefault(detail)
            val currentAfterDetail = mutableState.value
            if (!isPlaybackSessionValid(token, playSessionToken, currentAfterDetail.playerOpen, targetItemId, currentAfterDetail.detail?.item?.id)) {
                return@launch
            }
            activeAttemptedRoutes.clear()
            val bestRouteId = resolvePreferredRouteId(refreshed.routes, stateNow.selectedRouteId)
            mutableState.update { it.copy(detail = refreshed, selectedRouteId = bestRouteId) }
            startPlayback(
                episode = stateNow.playerEpisode,
                startPositionMs = playback.snapshot.value.positionMs.coerceAtLeast(pendingResumePositionMs),
                routeId = bestRouteId,
            )
        }
    }

    private fun handlePlaybackEnded() {
        val stateNow = mutableState.value
        val detail = stateNow.detail ?: return
        val currentRoute = detail.routes.firstOrNull { it.routeId == stateNow.selectedRouteId }
        val maxEpisodes = currentRoute?.episodes?.size?.coerceAtLeast(detail.item.episodesCount) ?: detail.item.episodesCount
        if (stateNow.playerEpisode < maxEpisodes) {
            startPlayback(episode = stateNow.playerEpisode + 1, startPositionMs = 0L, routeId = stateNow.selectedRouteId)
        } else {
            syncCurrentPlaybackHistory(force = true)
            mutableState.update { it.copy(playerState = V1PlayerMachineState.PAUSED) }
        }
    }

    fun switchEpisode(episode: Int) {
        startPlayback(episode = episode, startPositionMs = 0L, routeId = mutableState.value.selectedRouteId)
    }

    fun cycleAspectMode() {
        val next = mutableState.value.aspectMode.next()
        preferences.dualTrackAspect = next.name
        mutableState.update { it.copy(aspectMode = next) }
        showToast("画面比例：${next.label}")
    }

    fun openDrawer(mode: V1DrawerMode?) {
        val tracks = if (mode == V1DrawerMode.AUDIO_TRACKS || mode == V1DrawerMode.SETTINGS) {
            playback.audioTracks()
        } else {
            mutableState.value.audioTracks
        }
        val subTracks = if (mode == V1DrawerMode.SUBTITLES || mode == V1DrawerMode.SETTINGS) {
            playback.subtitleTracks()
        } else {
            mutableState.value.subtitleTracks
        }
        mutableState.update { it.copy(drawerMode = mode, audioTracks = tracks, subtitleTracks = subTracks) }
    }

    fun selectAudioTrack(groupIndex: Int, trackIndex: Int) {
        playback.selectAudioTrack(groupIndex, trackIndex)
        mutableState.update { it.copy(audioTracks = playback.audioTracks(), drawerMode = null) }
        showToast("音轨已切换")
    }

    fun selectSubtitleTrack(groupIndex: Int, trackIndex: Int) {
        playback.selectSubtitleTrack(groupIndex, trackIndex)
        mutableState.update { it.copy(subtitleTracks = playback.subtitleTracks(), drawerMode = null) }
        showToast("字幕已切换")
    }

    fun disableSubtitles() {
        playback.disableSubtitles()
        mutableState.update { it.copy(subtitleTracks = playback.subtitleTracks(), drawerMode = null) }
        showToast("已关闭字幕")
    }

    fun closePlayer() {
        val closingState = mutableState.value
        val closingPosMs = playback.snapshot.value.positionMs.coerceAtLeast(0L)
        syncCurrentPlaybackHistory(force = true)
        if (closingState.playerOpen && !closingState.selectedRouteId.isNullOrBlank()) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    engine.reportEmbyPlayback(
                        routeId = closingState.selectedRouteId,
                        episode = closingState.playerEpisode,
                        positionMs = closingPosMs,
                        isPaused = true,
                        stopped = true,
                    )
                }
            }
        }
        invalidateActivePlaybackSession(stopEngine = true)
        activeAttemptedRoutes.clear()
        mutableState.update {
            it.copy(
                playerOpen = false,
                playingDetail = null,
                playInfo = null,
                drawerMode = null,
                fallbackNotice = null,
                fatalErrorCode = "",
            )
        }
    }

    fun onBackgrounded() {
        syncCurrentPlaybackHistory(force = true)
        if (mutableState.value.playerOpen) {
            playback.pause()
        }
        if (feedPoolInitialized && mutableState.value.feed.playerOpen) {
            feedPool.pause()
        }
    }

    fun syncCurrentPlaybackHistory(force: Boolean = false) {
        val stateNow = mutableState.value
        if (!stateNow.playerOpen && !force) return
        val detail = stateNow.detail ?: return
        val snap = playback.snapshot.value
        val posSec = (snap.positionMs / 1000.0).coerceAtLeast(0.0)
        val durSec = (snap.durationMs / 1000.0).let {
            if (it > 1.0) it else detail.item.duration.toDouble().coerceAtLeast(60.0)
        }
        if (!force && posSec < 1.0) return
        val epCount = detail.routes
            .firstOrNull { it.routeId == stateNow.selectedRouteId }
            ?.episodes?.size?.coerceAtLeast(detail.item.episodesCount)
            ?: detail.item.episodesCount
        val activeRoute = detail.routes.firstOrNull { it.routeId == stateNow.selectedRouteId }
        val isEmbyRoute = activeRoute?.isEmbyTrack == true
        val snapshotPaused = !snap.isPlaying
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                engine.saveHistory(
                    item = detail.item,
                    episode = stateNow.playerEpisode,
                    episodesCount = epCount,
                    positionSec = posSec,
                    durationSec = durSec,
                    routeId = stateNow.selectedRouteId,
                )
            }.onSuccess { record ->
                mutableState.update { s ->
                    val updated = (listOf(record) + s.history.filterNot { it.itemId == record.itemId }).take(100)
                    s.copy(history = updated)
                }
            }
            if (isEmbyRoute && stateNow.playerOpen) {
                runCatching {
                    engine.reportEmbyPlayback(
                        routeId = stateNow.selectedRouteId,
                        episode = stateNow.playerEpisode,
                        positionMs = snap.positionMs.coerceAtLeast(0L),
                        isPaused = snapshotPaused,
                        stopped = false,
                    )
                }
            }
        }
    }

    // ===== Sources management (Pure Local) =====

    fun refreshSources() {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    engine.sources() to engine.tvBoxSubscriptions()
                }
            }.onSuccess { (list, subs) ->
                mutableState.update { it.copy(sources = list, subscriptions = subs) }
            }
        }
    }

    private fun silentRefreshStaleSubscriptions() {
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val synced = engine.refreshStaleTvBoxSubscriptionsIfNeeded() ?: return@withContext null
                    Triple(synced.first, synced.second, engine.tvBoxSubscriptions())
                }
            }.getOrNull() ?: return@launch
            val (summary, list, subs) = result
            applySyncedSources(list, subs)
            if (summary.added > 0 || summary.removed > 0) {
                loadExplore()
            }
        }
    }

    fun refreshAllSubscriptions() {
        if (mutableState.value.syncingSubscriptions) return
        viewModelScope.launch {
            mutableState.update { it.copy(syncingSubscriptions = true) }
            try {
                val (summary, list, subs) = withContext(Dispatchers.IO) {
                    val (diff, refreshedSources) = engine.refreshAllTvBoxSubscriptions()
                    Triple(diff, refreshedSources, engine.tvBoxSubscriptions())
                }
                applySyncedSources(list, subs)
                mutableState.update { it.copy(syncingSubscriptions = false) }
                showToast(formatSyncSummaryToast(summary))
                loadExplore()
            } catch (error: Throwable) {
                mutableState.update { it.copy(syncingSubscriptions = false) }
                showToast(error.message ?: "订阅刷新失败，已保留原有片源")
            }
        }
    }

    fun refreshSubscription(url: String) {
        if (url in mutableState.value.syncingSubscriptionUrls || mutableState.value.syncingSubscriptions) return
        viewModelScope.launch {
            mutableState.update { it.copy(syncingSubscriptionUrls = it.syncingSubscriptionUrls + url) }
            try {
                val (summary, list, subs) = withContext(Dispatchers.IO) {
                    val (diff, refreshedSources) = engine.refreshTvBoxSubscription(url)
                    Triple(diff, refreshedSources, engine.tvBoxSubscriptions())
                }
                applySyncedSources(list, subs)
                mutableState.update { it.copy(syncingSubscriptionUrls = it.syncingSubscriptionUrls - url) }
                showToast(formatSyncSummaryToast(summary))
                loadExplore()
            } catch (error: Throwable) {
                mutableState.update { it.copy(syncingSubscriptionUrls = it.syncingSubscriptionUrls - url) }
                showToast(error.message ?: "订阅刷新失败，已保留原有片源")
            }
        }
    }

    fun removeSubscription(url: String, removeSites: Boolean) {
        viewModelScope.launch {
            try {
                val (list, subs) = withContext(Dispatchers.IO) {
                    val refreshedSources = engine.removeTvBoxSubscription(url, removeSites)
                    refreshedSources to engine.tvBoxSubscriptions()
                }
                applySyncedSources(list, subs)
                showToast(if (removeSites) "已删除订阅及关联片源" else "已移除订阅链接（片源已保留）")
                loadExplore()
            } catch (error: Throwable) {
                showToast(error.message ?: "删除订阅失败")
            }
        }
    }

    private fun applySyncedSources(list: List<V1MediaSource>, subs: List<TvBoxSubscription>) {
        mutableState.update { state ->
            val selectedId = state.selectedCatalogSourceId
            val stillValid = selectedId == null || list.any { it.id == selectedId && it.enabled }
            if (!stillValid) preferences.dualTrackSelectedSourceId = null
            state.copy(
                sources = list,
                subscriptions = subs,
                selectedCatalogSourceId = if (stillValid) selectedId else null,
                catalogFolderPath = if (stillValid) state.catalogFolderPath else null,
            )
        }
    }

    private fun formatSyncSummaryToast(summary: TvBoxSubscriptionSyncSummary): String {
        val base = "同步完成：新增 ${summary.added}、更新 ${summary.updated}、移除 ${summary.removed}"
        return if (summary.failedUrls.isEmpty()) base else "$base（${summary.failedUrls.size} 个订阅失败）"
    }

    fun pingAllSources() {
        viewModelScope.launch {
            mutableState.update { it.copy(pingingAllSources = true) }
            try {
                val updated = withContext(Dispatchers.IO) { engine.pingAllSources() }
                mutableState.update { it.copy(sources = updated, pingingAllSources = false) }
                showToast("全源测速完成")
            } catch (error: Throwable) {
                mutableState.update { it.copy(pingingAllSources = false) }
                showToast(error.message ?: "测速失败")
            }
        }
    }

    fun openAddSourceModal() {
        mutableState.update {
            it.copy(sourceModalOpen = true, editingSource = null, preflightResult = null)
        }
    }

    fun openEditSourceModal(source: V1MediaSource) {
        mutableState.update {
            it.copy(sourceModalOpen = true, editingSource = source, preflightResult = null)
        }
    }

    fun closeSourceModal() {
        mutableState.update {
            it.copy(sourceModalOpen = false, editingSource = null, preflightResult = null)
        }
    }

    fun preflightSource(
        provider: String,
        baseUrl: String,
        rootPath: String,
        token: String,
        username: String = "",
        password: String = "",
        anonymous: Boolean = true,
        scheme: String = "http",
        host: String = "",
        portText: String = "",
        sourceId: String? = null,
    ) {
        viewModelScope.launch {
            mutableState.update { it.copy(preflighting = true, preflightResult = null) }
            try {
                val res = withContext(Dispatchers.IO) {
                    engine.preflightSource(
                        provider = provider,
                        baseUrl = baseUrl,
                        rootPath = rootPath,
                        token = token,
                        username = username,
                        password = password,
                        anonymous = anonymous,
                        scheme = scheme,
                        host = host,
                        portText = portText,
                        sourceId = sourceId,
                    )
                }
                mutableState.update { it.copy(preflighting = false, preflightResult = res) }
            } catch (error: Throwable) {
                mutableState.update {
                    it.copy(
                        preflighting = false,
                        preflightResult = V1PreflightResult(false, 0, 0, provider, error.message ?: "预检失败"),
                    )
                }
            }
        }
    }

    fun saveSource(
        sourceId: String?,
        name: String,
        provider: String,
        baseUrl: String,
        rootPath: String,
        quality: String,
        token: String,
        username: String = "",
        password: String = "",
        anonymous: Boolean = true,
        enabled: Boolean = true,
        scheme: String = "http",
        host: String = "",
        portText: String = "",
        layout: String? = null,
    ) {
        viewModelScope.launch {
            mutableState.update { it.copy(savingSource = true) }
            try {
                val parsedPort = portText.trim().toIntOrNull()
                val list = withContext(Dispatchers.IO) {
                    engine.createOrUpdateSource(
                        sourceId = sourceId,
                        name = name,
                        provider = provider,
                        baseUrl = baseUrl,
                        rootPath = rootPath,
                        quality = quality,
                        token = token,
                        username = username,
                        password = password,
                        anonymous = anonymous,
                        enabled = enabled,
                        scheme = scheme,
                        host = host,
                        port = parsedPort,
                        layout = layout,
                    )
                    engine.sources()
                }
                mutableState.update {
                    it.copy(
                        sources = list,
                        savingSource = false,
                        sourceModalOpen = false,
                        editingSource = null,
                    )
                }
                showToast(if (sourceId == null) "片源已添加" else "片源已更新")
                loadExplore()
            } catch (error: Throwable) {
                mutableState.update { it.copy(savingSource = false) }
                showToast(error.message ?: "保存片源失败")
            }
        }
    }

    fun toggleSourceEnabled(source: V1MediaSource, enabled: Boolean) {
        if (source.id in mutableState.value.busySourceIds) return
        viewModelScope.launch {
            mutableState.update { it.copy(busySourceIds = it.busySourceIds + source.id) }
            try {
                val updated = withContext(Dispatchers.IO) {
                    engine.setSourceEnabled(source.id, enabled)
                }
                preferences.clearHomeSnapshots()
                mutableState.update { state ->
                    val resetSelected = !updated.enabled && state.selectedCatalogSourceId == source.id
                    if (resetSelected) preferences.dualTrackSelectedSourceId = null
                    state.copy(
                        sources = state.sources.map { item -> if (item.id == updated.id) updated else item },
                        busySourceIds = state.busySourceIds - source.id,
                        selectedCatalogSourceId = if (resetSelected) null else state.selectedCatalogSourceId,
                        heroItems = emptyList(),
                        catalogItems = emptyList(),
                        catalogFolders = emptyList(),
                        catalogFolderPath = if (resetSelected) null else state.catalogFolderPath,
                        catalogPage = 1,
                        catalogHasMore = false,
                    )
                }
                showToast(if (updated.enabled) "已启用「${source.name}」" else "已停用「${source.name}」")
                loadExplore(forceRefresh = true)
            } catch (error: Throwable) {
                mutableState.update { it.copy(busySourceIds = it.busySourceIds - source.id) }
                showToast(error.message ?: "更新片源状态失败")
            }
        }
    }

    fun deleteSource(sourceId: String) {
        if (sourceId in mutableState.value.busySourceIds) return
        viewModelScope.launch {
            mutableState.update { it.copy(busySourceIds = it.busySourceIds + sourceId) }
            try {
                val list = withContext(Dispatchers.IO) {
                    engine.deleteSource(sourceId)
                    engine.sources()
                }
                mutableState.update {
                    val resetSelected = it.selectedCatalogSourceId == sourceId
                    if (resetSelected) preferences.dualTrackSelectedSourceId = null
                    it.copy(
                        sources = list,
                        busySourceIds = it.busySourceIds - sourceId,
                        selectedCatalogSourceId = if (resetSelected) null else it.selectedCatalogSourceId,
                        catalogFolderPath = if (resetSelected) null else it.catalogFolderPath,
                    )
                }
                showToast("片源已删除")
                loadExplore()
            } catch (error: Throwable) {
                mutableState.update { it.copy(busySourceIds = it.busySourceIds - sourceId) }
                showToast(error.message ?: "删除失败")
            }
        }
    }

    fun importSourcesJson(rawInput: String) {
        viewModelScope.launch {
            mutableState.update { it.copy(savingSource = true) }
            try {
                val (count, list, subs) = withContext(Dispatchers.IO) {
                    val (imported, refreshedSources) = engine.importSources(rawInput)
                    Triple(imported, refreshedSources, engine.tvBoxSubscriptions())
                }
                mutableState.update {
                    it.copy(
                        sources = list,
                        subscriptions = subs,
                        savingSource = false,
                        sourceModalOpen = false,
                    )
                }
                showToast("成功导入 $count 个片源")
                loadExplore()
            } catch (error: Throwable) {
                mutableState.update { it.copy(savingSource = false) }
                showToast(error.message ?: "导入失败，请检查配置格式或链接")
            }
        }
    }

    fun restoreBundledSources() {
        viewModelScope.launch {
            try {
                val (list, subs) = withContext(Dispatchers.IO) {
                    engine.restoreBundledTvBoxSources() to engine.tvBoxSubscriptions()
                }
                applySyncedSources(list, subs)
                showToast("已恢复内置默认 TVBox 片源")
                loadExplore()
            } catch (error: Throwable) {
                showToast(error.message ?: "恢复默认源失败")
            }
        }
    }

    fun exportSourceJson(source: V1MediaSource): String = engine.exportSourceJson(source)

    @OptIn(ExperimentalCoilApi::class)
    fun clearLocalCaches() {
        preferences.clearHomeSnapshots()
        viewModelScope.launch(Dispatchers.IO) {
            engine.clearCaches()
            playback.clearDiskCache()
            runCatching { imageLoader.memoryCache?.clear() }
            runCatching { imageLoader.diskCache?.clear() }
        }
        showToast("已清除本地索引、视频与封面缓存")
    }

    // ===== Remote APK Updater (only retained server interaction) =====

    private fun fetchAppUpdateFromServer(): AppUpdateInfo {
        injectedUpdateFetcher?.let { return it() }
        val url = "${MediaApi.BASE_URL.trimEnd('/')}/api/app/update"
        val req = Request.Builder().url(url).get().build()
        updateHttpClient.newCall(req).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = runCatching { JSONObject(body).optString("detail") }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                throw ApiException(response.code, detail ?: "HTTP ${response.code}")
            }
            return AppUpdateInfo.fromJson(JSONObject(body))
        }
    }

    fun checkForAppUpdate() {
        appUpdateJob?.cancel()
        appUpdateObserverJob?.cancel()
        mutableState.update {
            it.copy(
                appUpdate = AppUpdateUiState(
                    phase = AppUpdatePhase.CHECKING,
                    currentVersionName = BuildConfig.VERSION_NAME,
                ),
            )
        }
        appUpdateJob = viewModelScope.launch {
            try {
                val info = withContext(Dispatchers.IO) { fetchAppUpdateFromServer() }
                if (!isUpdateAvailable(BuildConfig.VERSION_CODE, info.versionCode)) {
                    mutableState.update {
                        it.copy(
                            appUpdate = AppUpdateUiState(
                                phase = AppUpdatePhase.LATEST,
                                currentVersionName = BuildConfig.VERSION_NAME,
                                info = info,
                            ),
                        )
                    }
                    return@launch
                }
                val target = AppUpdateWork.targetFile(appContext, info)
                val targetReady = withContext(Dispatchers.IO) {
                    target.isFile && target.length() == info.size && sha256Matches(target, info.sha256)
                }
                val partialBytes = AppUpdateWork.partialFile(appContext, info).length().coerceAtMost(info.size)
                val activeWork = if (targetReady) null else withContext(Dispatchers.IO) { activeAppUpdateWork(info) }
                mutableState.update {
                    it.copy(
                        appUpdate = AppUpdateUiState(
                            phase = when {
                                targetReady -> AppUpdatePhase.READY
                                activeWork != null -> AppUpdatePhase.DOWNLOADING
                                else -> AppUpdatePhase.AVAILABLE
                            },
                            currentVersionName = BuildConfig.VERSION_NAME,
                            info = info,
                            progress = when {
                                targetReady -> 1f
                                activeWork != null -> workDownloadedBytes(activeWork, partialBytes).toFloat() / info.size
                                else -> partialBytes.toFloat() / info.size
                            }.coerceIn(0f, 1f),
                            downloadedBytes = if (targetReady) info.size else activeWork?.let { w ->
                                workDownloadedBytes(w, partialBytes)
                            } ?: partialBytes,
                            downloadedApkPath = target.absolutePath.takeIf { targetReady },
                        ),
                    )
                }
                activeWork?.let { observeAppUpdateWork(info, it.id) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                mutableState.update {
                    it.copy(
                        appUpdate = it.appUpdate.copy(
                            phase = AppUpdatePhase.ERROR,
                            message = appUpdateErrorMessage(error),
                        ),
                    )
                }
            }
        }
    }

    fun downloadAppUpdate() {
        val update = mutableState.value.appUpdate.info ?: return
        appUpdateJob?.cancel()
        appUpdateObserverJob?.cancel()
        val target = AppUpdateWork.targetFile(appContext, update)
        if (target.isFile && target.length() == update.size && sha256Matches(target, update.sha256)) {
            mutableState.update {
                it.copy(
                    appUpdate = it.appUpdate.copy(
                        phase = AppUpdatePhase.READY,
                        progress = 1f,
                        downloadedBytes = update.size,
                        downloadedApkPath = target.absolutePath,
                        message = null,
                    ),
                )
            }
            return
        }
        val retainedBytes = AppUpdateWork.partialFile(appContext, update).length().coerceAtMost(update.size)
        mutableState.update {
            it.copy(
                appUpdate = it.appUpdate.copy(
                    phase = AppUpdatePhase.DOWNLOADING,
                    progress = (retainedBytes.toFloat() / update.size).coerceIn(0f, 1f),
                    downloadedBytes = retainedBytes,
                    downloadedApkPath = null,
                    message = null,
                ),
            )
        }
        appUpdateJob = viewModelScope.launch {
            try {
                val workId = withContext(Dispatchers.IO) {
                    activeAppUpdateWork(update)?.id ?: run {
                        val request = AppUpdateWork.request(update)
                        workManager.enqueueUniqueWork(
                            AppUpdateWork.uniqueName(update.versionCode),
                            ExistingWorkPolicy.KEEP,
                            request,
                        ).result.get()
                        activeAppUpdateWork(update)?.id ?: request.id
                    }
                }
                logs.info("app_update_background_enqueued", "version=${update.versionCode} retained=$retainedBytes")
                observeAppUpdateWork(update, workId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                mutableState.update {
                    it.copy(
                        appUpdate = it.appUpdate.copy(
                            phase = AppUpdatePhase.ERROR,
                            message = appUpdateErrorMessage(error),
                        ),
                    )
                }
            }
        }
    }

    fun dismissAppUpdate() {
        appUpdateJob?.cancel()
        appUpdateJob = null
        appUpdateObserverJob?.cancel()
        appUpdateObserverJob = null
        mutableState.update { it.copy(appUpdate = AppUpdateUiState()) }
    }

    fun reportAppUpdateInstallError(message: String) {
        mutableState.update {
            it.copy(
                appUpdate = it.appUpdate.copy(
                    phase = AppUpdatePhase.ERROR,
                    message = message,
                ),
            )
        }
    }

    private fun activeAppUpdateWork(update: AppUpdateInfo): WorkInfo? =
        workManager.getWorkInfosForUniqueWork(AppUpdateWork.uniqueName(update.versionCode))
            .get()
            .firstOrNull { !it.state.isFinished }

    private fun workDownloadedBytes(workInfo: WorkInfo, fallbackBytes: Long): Long =
        workInfo.progress
            .getLong(AppUpdateWork.KEY_DOWNLOADED_BYTES, -1L)
            .takeIf { it >= 0L }
            ?.coerceAtLeast(fallbackBytes)
            ?: fallbackBytes

    private fun observeAppUpdateWork(update: AppUpdateInfo, workId: UUID) {
        appUpdateObserverJob?.cancel()
        appUpdateObserverJob = viewModelScope.launch {
            while (isActive) {
                val workInfo = withContext(Dispatchers.IO) { workManager.getWorkInfoById(workId).get() } ?: break
                val current = mutableState.value.appUpdate
                if (current.phase == AppUpdatePhase.IDLE || current.info?.versionCode != update.versionCode) break
                val partialBytes = AppUpdateWork.partialFile(appContext, update).length().coerceAtMost(update.size)
                val downloadedBytes = workDownloadedBytes(workInfo, partialBytes).coerceIn(0L, update.size)
                when (workInfo.state) {
                    WorkInfo.State.ENQUEUED,
                    WorkInfo.State.BLOCKED,
                    WorkInfo.State.RUNNING,
                    -> mutableState.update { s ->
                        s.copy(
                            appUpdate = s.appUpdate.copy(
                                phase = AppUpdatePhase.DOWNLOADING,
                                progress = (downloadedBytes.toFloat() / update.size).coerceIn(0f, 1f),
                                downloadedBytes = downloadedBytes,
                                downloadedApkPath = null,
                                message = null,
                            ),
                        )
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        val target = AppUpdateWork.targetFile(appContext, update)
                        val verified = withContext(Dispatchers.IO) {
                            target.isFile && target.length() == update.size && sha256Matches(target, update.sha256)
                        }
                        mutableState.update { s ->
                            s.copy(
                                appUpdate = s.appUpdate.copy(
                                    phase = if (verified) AppUpdatePhase.READY else AppUpdatePhase.ERROR,
                                    progress = if (verified) 1f else s.appUpdate.progress,
                                    downloadedBytes = if (verified) update.size else partialBytes,
                                    downloadedApkPath = target.absolutePath.takeIf { verified },
                                    message = if (verified) null else "安装包校验失败，请继续下载",
                                ),
                            )
                        }
                    }
                    WorkInfo.State.FAILED,
                    WorkInfo.State.CANCELLED,
                    -> mutableState.update { s ->
                        s.copy(
                            appUpdate = s.appUpdate.copy(
                                phase = AppUpdatePhase.ERROR,
                                progress = (partialBytes.toFloat() / update.size).coerceIn(0f, 1f),
                                downloadedBytes = partialBytes,
                                downloadedApkPath = null,
                                message = workInfo.outputData.getString(AppUpdateWork.KEY_ERROR)
                                    ?: "下载暂时中断，已保留进度，可继续下载",
                            ),
                        )
                    }
                }
                if (workInfo.state.isFinished) break
                delay(400)
            }
        }
    }

    private fun appUpdateErrorMessage(error: Throwable): String = when ((error as? ApiException)?.statusCode) {
        404 -> "更新服务器尚未发布可安装版本"
        409 -> "更新版本已变化，请重新检查"
        422 -> "安装包完整性校验失败，请重新下载"
        else -> (error as? IOException)?.message ?: error.message ?: "无法检查或下载应用更新"
    }

    fun exportFullBackupJson(): String = engine.exportFullBackup()

    fun importFullBackupJson(rawJson: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                val summary = withContext(Dispatchers.IO) { engine.importFullBackup(rawJson) }
                refreshSources()
                refreshFavorites()
                refreshHistory()
                loadExplore()
                showToast(summary)
                onDone()
            } catch (error: Throwable) {
                showToast(error.message ?: "导入备份失败")
            }
        }
    }

    fun readRuntimeLogs(): String = logs.readText()

    fun clearRuntimeLogs() {
        logs.clear()
        showToast("已清空运行日志")
    }


    // ===== Short-Video Feed Mode (layout == "feed") =====

    internal fun feedMediaKey(sourceId: String, vodId: String): Long =
        ("feed:$sourceId:$vodId".hashCode().toLong() and 0x7FFFFFFFL) + 9_000_000_000L

    fun loadFeed(
        sourceId: String = mutableState.value.feed.sourceId.ifBlank { mutableState.value.selectedCatalogSourceId.orEmpty() },
        categoryId: String = "",
        categoryName: String = "随机推荐",
        query: String = "",
    ) {
        if (sourceId.isBlank()) return
        feedJob?.cancel()
        feedLoadMoreJob?.cancel()
        if (feedPoolInitialized) feedPool.stopAndClear()
        val prevFeed = mutableState.value.feed
        val preservedCategories = if (prevFeed.sourceId == sourceId) prevFeed.categories else emptyList()
        preselectedRandomFeedIndex = -1
        mutableState.update {
            it.copy(
                feed = TvBoxFeedUiState(
                    sourceId = sourceId,
                    items = emptyList(),
                    categories = preservedCategories,
                    selectedCategoryId = categoryId,
                    selectedCategoryName = categoryName.ifBlank { "随机推荐" },
                    searchQuery = query.trim(),
                    page = 1,
                    pageCount = 1,
                    shuffle = "",
                    loading = true,
                    loadingMore = false,
                    error = null,
                    activeItemId = null,
                    activeMediaKey = null,
                    playerOpen = false,
                    activeIndex = 0,
                    speed = prevFeed.speed,
                ),
            )
        }
        feedJob = viewModelScope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    engine.loadTvBoxFeedPage(
                        sourceId = sourceId,
                        page = 1,
                        categoryId = categoryId,
                        query = query.trim(),
                        shuffle = "",
                    )
                }
                val uniqueItems = res.items.distinctBy { it.id }
                mutableState.update { state ->
                    if (state.feed.sourceId != sourceId) return@update state
                    state.copy(
                        feed = state.feed.copy(
                            items = uniqueItems,
                            categories = if (res.categories.isNotEmpty()) res.categories else state.feed.categories,
                            page = res.page,
                            pageCount = res.pageCount,
                            shuffle = res.shuffle,
                            loading = false,
                            loadingMore = false,
                            error = null,
                        ),
                    )
                }
                preselectAndPrewarmRandomFeedItem(uniqueItems, sourceId)
                // Aggressively prefetch page 2 in background so waterfall scrolling hits cache immediately
                if (res.page < res.pageCount && uniqueItems.isNotEmpty()) {
                    engine.prefetchTvBoxFeedPage(
                        sourceId = sourceId,
                        nextPage = res.page + 1,
                        categoryId = categoryId,
                        query = query.trim(),
                        shuffle = res.shuffle,
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                logs.error("feed_load_failed", "source=$sourceId cat=$categoryId q=$query", error)
                mutableState.update { state ->
                    if (state.feed.sourceId != sourceId) return@update state
                    state.copy(
                        feed = state.feed.copy(
                            loading = false,
                            loadingMore = false,
                            error = error.message ?: "短视频流加载失败",
                        ),
                    )
                }
            }
        }
    }

    private fun preselectAndPrewarmRandomFeedItem(items: List<TvBoxFeedItem>, sourceId: String = mutableState.value.feed.sourceId) {
        val playableIndices = items.indices.filter { items[it].playUrl.isNotBlank() }
        if (playableIndices.isEmpty()) {
            preselectedRandomFeedIndex = -1
            return
        }
        val filtered = if (playableIndices.size > 1 && lastRandomFeedItemId != null) {
            playableIndices.filter { items[it].id != lastRandomFeedItemId }.ifEmpty { playableIndices }
        } else {
            playableIndices
        }
        val chosenIndex = filtered.random()
        preselectedRandomFeedIndex = chosenIndex
        // Aggressively prewarm first 3 visible waterfall cards + the random pick concurrently
        val targets = (items.take(3) + items[chosenIndex]).distinctBy { it.id }
        ensureFeedPool().prewarmBatchForBrowser(targets, sourceId)
    }

    fun playRandomFromCurrentFeed() {
        val f = mutableState.value.feed
        if (f.items.isEmpty()) {
            showToast(if (f.loading) "短视频正在加载，请稍候" else "当前分类暂无可播短视频")
            return
        }
        val targetIndex = if (preselectedRandomFeedIndex in f.items.indices &&
            f.items[preselectedRandomFeedIndex].playUrl.isNotBlank()
        ) {
            preselectedRandomFeedIndex
        } else {
            val playable = f.items.indices.filter { f.items[it].playUrl.isNotBlank() }
            if (playable.isEmpty()) {
                showToast("当前列表暂无可播直链")
                return
            }
            playable.random()
        }
        lastRandomFeedItemId = f.items[targetIndex].id
        openFeedPlayerAt(targetIndex)
    }

    fun openFeedPlayerAt(index: Int) {
        val f = mutableState.value.feed
        if (index !in f.items.indices) return
        val item = f.items[index]
        // Stop long-form player and invalidate any pending long-form resolve/retry jobs
        invalidateActivePlaybackSession(stopEngine = true)
        activeAttemptedRoutes.clear()
        val mediaKey = feedMediaKey(f.sourceId, item.id)
        mutableState.update {
            it.copy(
                playerOpen = false,
                playInfo = null,
                fallbackNotice = null,
                fatalErrorCode = "",
                feed = it.feed.copy(
                    playerOpen = true,
                    activeIndex = index,
                    activeItemId = item.id,
                    activeMediaKey = mediaKey,
                ),
            )
        }
        ensureFeedPool().setSpeed(f.speed)
        ensureFeedPool().playAt(f.items, index, sourceId = f.sourceId)
        if (index >= f.items.size - 8 && f.hasMore && !f.loadingMore) {
            loadMoreFeed()
        }
    }

    fun onFeedPageChanged(index: Int) {
        val f = mutableState.value.feed
        if (!f.playerOpen || index !in f.items.indices) return
        val item = f.items[index]
        val mediaKey = feedMediaKey(f.sourceId, item.id)
        if (f.activeIndex != index || f.activeItemId != item.id) {
            mutableState.update {
                it.copy(
                    feed = it.feed.copy(
                        activeIndex = index,
                        activeItemId = item.id,
                        activeMediaKey = mediaKey,
                    ),
                )
            }
        }
        ensureFeedPool().playAt(f.items, index, sourceId = f.sourceId)
        if (index >= f.items.size - 8 && f.hasMore && !f.loadingMore) {
            loadMoreFeed()
        }
    }

    fun retryFeedItem(index: Int) {
        val f = mutableState.value.feed
        if (index !in f.items.indices) return
        ensureFeedPool().playAt(f.items, index, forceReload = true, sourceId = f.sourceId)
    }

    fun closeFeedPlayer() {
        val items = mutableState.value.feed.items
        if (feedPoolInitialized) {
            feedPool.stopAndClear()
        }
        mutableState.update {
            it.copy(
                feed = it.feed.copy(
                    playerOpen = false,
                ),
            )
        }
        if (items.isNotEmpty()) {
            preselectAndPrewarmRandomFeedItem(items)
        }
    }

    fun cycleFeedSpeed() {
        val next = ensureFeedPool().cycleSpeed()
        mutableState.update { it.copy(feed = it.feed.copy(speed = next)) }
    }

    fun seekFeedBy(deltaMs: Long) {
        if (feedPoolInitialized) feedPool.seekBy(deltaMs)
    }

    fun loadMoreFeed() {
        val current = mutableState.value.feed
        if (current.sourceId.isBlank() || current.loading || current.loadingMore || !current.hasMore) return
        val targetSourceId = current.sourceId
        val nextPage = current.page + 1
        val activeCategoryId = current.selectedCategoryId
        val activeQuery = current.searchQuery
        val activeShuffle = current.shuffle
        feedLoadMoreJob?.cancel()
        mutableState.update { it.copy(feed = it.feed.copy(loadingMore = true)) }
        feedLoadMoreJob = viewModelScope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    engine.loadTvBoxFeedPage(
                        sourceId = targetSourceId,
                        page = nextPage,
                        categoryId = activeCategoryId,
                        query = activeQuery,
                        shuffle = activeShuffle,
                    )
                }
                mutableState.update { state ->
                    val f = state.feed
                    if (f.sourceId != targetSourceId ||
                        f.selectedCategoryId != activeCategoryId ||
                        f.searchQuery != activeQuery
                    ) {
                        return@update state
                    }
                    val seen = f.items.mapTo(HashSet()) { it.id }
                    val appended = res.items.filter { seen.add(it.id) }
                    state.copy(
                        feed = f.copy(
                            items = f.items + appended,
                            page = res.page,
                            pageCount = res.pageCount,
                            shuffle = res.shuffle.ifBlank { f.shuffle },
                            loadingMore = false,
                        ),
                    )
                }
                if (res.page < res.pageCount && res.items.isNotEmpty()) {
                    engine.prefetchTvBoxFeedPage(
                        sourceId = targetSourceId,
                        nextPage = res.page + 1,
                        categoryId = activeCategoryId,
                        query = activeQuery,
                        shuffle = res.shuffle.ifBlank { activeShuffle },
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                logs.error("feed_load_more_failed", "source=$targetSourceId page=$nextPage", error)
                mutableState.update { it.copy(feed = it.feed.copy(loadingMore = false)) }
            }
        }
    }

    fun selectFeedCategory(category: TvBoxCategory?) {
        val sourceId = mutableState.value.feed.sourceId.ifBlank { mutableState.value.selectedCatalogSourceId.orEmpty() }
        if (sourceId.isBlank()) return
        val targetId = category?.id.orEmpty()
        val targetName = category?.name?.takeIf { it.isNotBlank() } ?: "随机推荐"
        loadFeed(
            sourceId = sourceId,
            categoryId = targetId,
            categoryName = targetName,
            query = "",
        )
    }

    fun searchFeed(query: String) {
        val sourceId = mutableState.value.feed.sourceId.ifBlank { mutableState.value.selectedCatalogSourceId.orEmpty() }
        if (sourceId.isBlank()) return
        val clean = query.trim()
        loadFeed(
            sourceId = sourceId,
            categoryId = "",
            categoryName = if (clean.isNotEmpty()) "搜索: $clean" else "随机推荐",
            query = clean,
        )
    }

    fun playFeedItem(item: TvBoxFeedItem, forceReload: Boolean = false) {
        val f = mutableState.value.feed
        val idx = f.items.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
        if (forceReload) {
            retryFeedItem(idx)
        } else {
            openFeedPlayerAt(idx)
        }
    }

    fun toggleFeedPlayback() {
        if (feedPoolInitialized) feedPool.togglePlayback()
    }

    fun pauseFeedPlayback() {
        if (feedPoolInitialized) feedPool.pause()
    }

    fun seekFeedTo(positionMs: Long) {
        if (feedPoolInitialized) feedPool.seekTo(positionMs)
    }

    fun exitFeedPlayback() {
        feedJob?.cancel()
        feedLoadMoreJob?.cancel()
        preselectedRandomFeedIndex = -1
        if (feedPoolInitialized) {
            feedPool.stopAndClear()
        }
        mutableState.update { it.copy(feed = TvBoxFeedUiState()) }
    }

    // ===== Pure Live Mode (layout == "live") =====

    fun loadLiveRooms(
        sourceId: String = mutableState.value.live.sourceId.ifBlank { mutableState.value.selectedCatalogSourceId.orEmpty() },
        categoryId: String = "",
        categoryName: String = "热度",
        query: String = "",
    ) {
        if (sourceId.isBlank()) return
        liveJob?.cancel()
        liveLoadMoreJob?.cancel()
        val prev = mutableState.value.live
        val preservedCategories = if (prev.sourceId == sourceId) prev.categories else emptyList()
        mutableState.update {
            it.copy(
                live = TvBoxLiveUiState(
                    sourceId = sourceId,
                    rooms = emptyList(),
                    categories = preservedCategories,
                    selectedCategoryId = categoryId,
                    selectedCategoryName = categoryName.ifBlank { "热度" },
                    searchQuery = query.trim(),
                    page = 1,
                    pageCount = 1,
                    loading = true,
                    loadingMore = false,
                    error = null,
                    playerOpen = false,
                    activeIndex = 0,
                ),
            )
        }
        liveJob = viewModelScope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    engine.loadTvBoxLivePage(
                        sourceId = sourceId,
                        page = 1,
                        categoryId = categoryId,
                        query = query.trim(),
                    )
                }
                val uniqueRooms = res.rooms.distinctBy { it.id }
                mutableState.update { state ->
                    if (state.live.sourceId != sourceId) return@update state
                    state.copy(
                        live = state.live.copy(
                            rooms = uniqueRooms,
                            categories = if (res.categories.isNotEmpty()) res.categories else state.live.categories,
                            page = res.page,
                            pageCount = res.pageCount,
                            loading = false,
                            loadingMore = false,
                            error = null,
                        ),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                logs.error("live_load_failed", "source=$sourceId cat=$categoryId q=$query", error)
                mutableState.update { state ->
                    if (state.live.sourceId != sourceId) return@update state
                    state.copy(
                        live = state.live.copy(
                            loading = false,
                            loadingMore = false,
                            error = error.message ?: "直播间列表加载失败",
                        ),
                    )
                }
            }
        }
    }

    fun loadMoreLiveRooms() {
        val current = mutableState.value.live
        if (current.sourceId.isBlank() || current.loading || current.loadingMore || !current.hasMore) return
        val targetSourceId = current.sourceId
        val nextPage = current.page + 1
        mutableState.update { it.copy(live = it.live.copy(loadingMore = true)) }
        liveLoadMoreJob?.cancel()
        liveLoadMoreJob = viewModelScope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    engine.loadTvBoxLivePage(
                        sourceId = targetSourceId,
                        page = nextPage,
                        categoryId = current.selectedCategoryId,
                        query = current.searchQuery,
                    )
                }
                mutableState.update { state ->
                    val lv = state.live
                    if (lv.sourceId != targetSourceId || lv.selectedCategoryId != current.selectedCategoryId || lv.searchQuery != current.searchQuery) {
                        return@update state
                    }
                    val seen = lv.rooms.mapTo(HashSet()) { it.id }
                    val appended = res.rooms.filter { seen.add(it.id) }
                    state.copy(
                        live = lv.copy(
                            rooms = lv.rooms + appended,
                            page = res.page,
                            pageCount = res.pageCount,
                            loadingMore = false,
                        ),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                logs.error("live_load_more_failed", "source=$targetSourceId page=$nextPage", error)
                mutableState.update { it.copy(live = it.live.copy(loadingMore = false)) }
            }
        }
    }

    fun selectLiveCategory(category: TvBoxCategory?) {
        val sourceId = mutableState.value.live.sourceId.ifBlank { mutableState.value.selectedCatalogSourceId.orEmpty() }
        if (sourceId.isBlank()) return
        val targetId = category?.id.orEmpty()
        val targetName = category?.name?.takeIf { it.isNotBlank() } ?: "热度"
        loadLiveRooms(
            sourceId = sourceId,
            categoryId = targetId,
            categoryName = targetName,
            query = "",
        )
    }

    fun searchLiveRooms(query: String) {
        val sourceId = mutableState.value.live.sourceId.ifBlank { mutableState.value.selectedCatalogSourceId.orEmpty() }
        if (sourceId.isBlank()) return
        val clean = query.trim()
        loadLiveRooms(
            sourceId = sourceId,
            categoryId = mutableState.value.live.selectedCategoryId,
            categoryName = if (clean.isNotEmpty()) "搜索: $clean" else mutableState.value.live.selectedCategoryName,
            query = clean,
        )
    }

    fun openLivePlayerAt(index: Int) {
        val rooms = mutableState.value.live.rooms
        if (rooms.isEmpty()) return
        val safeIdx = index.coerceIn(0, rooms.lastIndex)
        if (mutableState.value.playerOpen) {
            invalidateActivePlaybackSession(stopEngine = true)
            activeAttemptedRoutes.clear()
        }
        mutableState.update {
            it.copy(
                playerOpen = false,
                playInfo = null,
                fallbackNotice = null,
                fatalErrorCode = "",
                live = it.live.copy(
                    playerOpen = true,
                    activeIndex = safeIdx,
                ),
            )
        }
        if (safeIdx >= rooms.size - 3) {
            loadMoreLiveRooms()
        }
    }

    fun onLivePageChanged(index: Int) {
        val rooms = mutableState.value.live.rooms
        if (rooms.isEmpty()) return
        val safeIdx = index.coerceIn(0, rooms.lastIndex)
        mutableState.update { it.copy(live = it.live.copy(activeIndex = safeIdx)) }
        if (safeIdx >= rooms.size - 3) {
            loadMoreLiveRooms()
        }
    }

    fun playRandomFromCurrentLive() {
        val rooms = mutableState.value.live.rooms
        if (rooms.isEmpty()) {
            showToast(if (mutableState.value.live.loading) "直播间正在加载，请稍候" else "当前暂无免费直播间")
            return
        }
        openLivePlayerAt(rooms.indices.random())
    }

    fun closeLivePlayer() {
        mutableState.update { it.copy(live = it.live.copy(playerOpen = false)) }
    }

    fun removeUnavailableLiveRoom(roomId: String, reason: String = "") {
        var shouldClose = false
        mutableState.update { state ->
            val lv = state.live
            val idx = lv.rooms.indexOfFirst { it.id == roomId }
            if (idx < 0) return@update state
            val updated = lv.rooms.filterNot { it.id == roomId }
            if (updated.isEmpty()) {
                shouldClose = true
                state.copy(live = lv.copy(rooms = emptyList(), playerOpen = false, activeIndex = 0))
            } else {
                val nextIdx = lv.activeIndex.coerceIn(0, updated.lastIndex)
                state.copy(live = lv.copy(rooms = updated, activeIndex = nextIdx))
            }
        }
        val msg = reason.ifBlank { "该房间已下播或转为私密" }
        showToast(if (shouldClose) "$msg，已返回列表" else "$msg，已自动切换下一间")
    }

    fun exitLiveSource() {
        liveJob?.cancel()
        liveLoadMoreJob?.cancel()
        mutableState.update { it.copy(live = TvBoxLiveUiState()) }
    }

    fun showToast(message: String) {
        if (message.isBlank()) return
        toastJob?.cancel()
        mutableState.update { it.copy(toastMessage = message) }
        toastJob = viewModelScope.launch {
            delay(2400)
            mutableState.update { it.copy(toastMessage = null) }
        }
    }
}
