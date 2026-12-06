package you.deepfuck.shortvideo

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import java.io.File
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import you.deepfuck.shortvideo.data.ApiException
import you.deepfuck.shortvideo.data.AppUpdateInfo
import you.deepfuck.shortvideo.data.AppUpdatePhase
import you.deepfuck.shortvideo.data.AppUpdateUiState
import you.deepfuck.shortvideo.data.DualTrackApi
import you.deepfuck.shortvideo.data.PlaybackPreferences
import you.deepfuck.shortvideo.data.V1AspectMode
import you.deepfuck.shortvideo.data.V1AudioTrack
import you.deepfuck.shortvideo.data.V1DrawerMode
import you.deepfuck.shortvideo.data.V1FavoriteRecord
import you.deepfuck.shortvideo.data.V1MainTab
import you.deepfuck.shortvideo.data.V1MediaDetail
import you.deepfuck.shortvideo.data.V1MediaItem
import you.deepfuck.shortvideo.data.V1MediaRoute
import you.deepfuck.shortvideo.data.V1PlayInfo
import you.deepfuck.shortvideo.data.V1PlayerMachineState
import you.deepfuck.shortvideo.data.V1PreflightResult
import you.deepfuck.shortvideo.data.V1QualityFilter
import you.deepfuck.shortvideo.data.V1SortMode
import you.deepfuck.shortvideo.data.V1SourceFilter
import you.deepfuck.shortvideo.data.V1MediaSource
import you.deepfuck.shortvideo.data.V1ThemeMode
import you.deepfuck.shortvideo.data.V1WatchHistoryRecord
import you.deepfuck.shortvideo.logging.AppLogStore
import you.deepfuck.shortvideo.media.PlaybackEngine
import you.deepfuck.shortvideo.media.PlaybackEngineProvider
import you.deepfuck.shortvideo.update.AppUpdateWork
import you.deepfuck.shortvideo.update.isUpdateAvailable
import you.deepfuck.shortvideo.update.sha256Matches

data class DualTrackFallbackNotice(
    val fromRouteId: String,
    val fromRouteName: String,
    val toRouteName: String,
)

data class DualTrackUiState(
    val authState: AuthenticationState = AuthenticationState.CHECKING,
    val authError: String? = null,
    val loggingIn: Boolean = false,
    val theme: V1ThemeMode = V1ThemeMode.DARK,
    val activeTab: V1MainTab = V1MainTab.CATALOG,
    val categories: List<String> = listOf("全部", "剧集", "电影", "动漫", "纪录片", "综艺"),
    val selectedCategory: String = "全部",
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
    val playerOpen: Boolean = false,
    val playerState: V1PlayerMachineState = V1PlayerMachineState.PREPARING,
    val playerStatusText: String = "正在解析站点线路...",
    val playerEpisode: Int = 1,
    val playInfo: V1PlayInfo? = null,
    val fatalErrorCode: String = "",
    val aspectMode: V1AspectMode = V1AspectMode.FIT,
    val drawerMode: V1DrawerMode? = null,
    val fallbackNotice: DualTrackFallbackNotice? = null,
    val audioTracks: List<V1AudioTrack> = emptyList(),
    val appUpdate: AppUpdateUiState = AppUpdateUiState(),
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
): String? {
    if (routes.isEmpty()) return null
    if (!savedRouteId.isNullOrBlank()) {
        val saved = routes.firstOrNull { it.routeId == savedRouteId }
        if (saved != null && !saved.isOpenCircuit) return saved.routeId
    }
    return (routes.firstOrNull { !it.isOpenCircuit } ?: routes.first()).routeId
}

class DualTrackViewModel(
    application: Application,
    private val injectedApi: DualTrackApi? = null,
) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val preferences = PlaybackPreferences(appContext)
    val api: DualTrackApi = injectedApi ?: DualTrackApi(preferences)
    val playback: PlaybackEngine = PlaybackEngineProvider.get(appContext)
    val imageLoader: ImageLoader = api.createImageLoader(appContext)
    private val workManager = WorkManager.getInstance(appContext)
    private val logs = AppLogStore.get(appContext)

    private val mutableState = MutableStateFlow(
        DualTrackUiState(
            theme = V1ThemeMode.fromValue(preferences.dualTrackTheme),
            aspectMode = V1AspectMode.fromValue(preferences.dualTrackAspect),
            recentSearches = preferences.dualTrackRecentSearches(),
        ),
    )
    val state: StateFlow<DualTrackUiState> = mutableState.asStateFlow()

    private var exploreJob: Job? = null
    private var searchJob: Job? = null
    private var detailJob: Job? = null
    private var playJob: Job? = null
    private var fallbackUndoJob: Job? = null
    private var toastJob: Job? = null
    private var appUpdateJob: Job? = null
    private var appUpdateObserverJob: Job? = null

    private var playSessionToken = 0L
    private var activeAttemptedRoutes = linkedSetOf<String>()
    private var lastHandledPlaybackError: String? = null
    private var lastHistorySyncMs = 0L
    private var pendingResumePositionMs = 0L

    init {
        observePlaybackSnapshot()
        playback.setOnPlaybackEndedListener {
            viewModelScope.launch { handlePlaybackEnded() }
        }
        checkAuthAndBootstrap()
    }

    override fun onCleared() {
        playback.setOnPlaybackEndedListener(null)
        super.onCleared()
    }

    fun resolveImageUrl(rawUrl: String?, widthHint: Int = 540): String =
        api.resolveImageUrl(rawUrl, widthHint)

    private fun observePlaybackSnapshot() {
        viewModelScope.launch {
            playback.snapshot.collect { snap ->
                val current = mutableState.value
                if (!current.playerOpen) return@collect

                val tracks = playback.audioTracks()
                if (tracks != current.audioTracks) {
                    mutableState.update { it.copy(audioTracks = tracks) }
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

    fun checkAuthAndBootstrap() {
        viewModelScope.launch {
            mutableState.update { it.copy(authState = AuthenticationState.CHECKING, authError = null) }
            try {
                val authenticated = withContext(Dispatchers.IO) { api.authStatus() }
                if (authenticated) {
                    mutableState.update { it.copy(authState = AuthenticationState.SIGNED_IN, authError = null) }
                    bootstrapSignedInData()
                } else {
                    mutableState.update { it.copy(authState = AuthenticationState.SIGNED_OUT) }
                }
            } catch (error: Throwable) {
                val statusCode = (error as? ApiException)?.statusCode
                if (statusCode == 401) {
                    mutableState.update { it.copy(authState = AuthenticationState.SIGNED_OUT) }
                } else {
                    mutableState.update {
                        it.copy(
                            authState = AuthenticationState.SIGNED_OUT,
                            authError = error.message ?: "无法连接服务器",
                        )
                    }
                }
            }
        }
    }

    fun login(password: String) {
        if (password.isBlank()) {
            mutableState.update { it.copy(authError = "请输入访问密码") }
            return
        }
        viewModelScope.launch {
            mutableState.update { it.copy(loggingIn = true, authError = null) }
            try {
                withContext(Dispatchers.IO) { api.login(password) }
                mutableState.update {
                    it.copy(
                        loggingIn = false,
                        authState = AuthenticationState.SIGNED_IN,
                        authError = null,
                    )
                }
                bootstrapSignedInData()
            } catch (error: Throwable) {
                mutableState.update {
                    it.copy(
                        loggingIn = false,
                        authError = error.message ?: "密码错误或无法登录",
                    )
                }
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            playback.stop()
            withContext(Dispatchers.IO) { api.logout() }
            mutableState.update {
                DualTrackUiState(
                    authState = AuthenticationState.SIGNED_OUT,
                    theme = it.theme,
                    aspectMode = it.aspectMode,
                )
            }
        }
    }

    private fun bootstrapSignedInData() {
        loadExplore()
        refreshFavorites()
        refreshHistory()
        refreshSources()
    }

    fun selectTab(tab: V1MainTab) {
        mutableState.update { it.copy(activeTab = tab) }
        when (tab) {
            V1MainTab.CATALOG -> if (mutableState.value.catalogItems.isEmpty()) loadExplore()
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

    fun selectCategory(category: String) {
        if (mutableState.value.selectedCategory == category) return
        mutableState.update { it.copy(selectedCategory = category) }
        loadExplore()
    }

    fun cycleSortMode() {
        val next = mutableState.value.sortMode.next()
        mutableState.update { it.copy(sortMode = next) }
        showToast("排序：${next.label}")
        loadExplore()
    }

    fun toggleQualityFilter() {
        val next = mutableState.value.qualityFilter.toggle()
        mutableState.update { it.copy(qualityFilter = next) }
        showToast("筛选：${next.label}")
        loadExplore()
    }

    fun loadExplore() {
        exploreJob?.cancel()
        val s = mutableState.value
        exploreJob = viewModelScope.launch {
            mutableState.update { it.copy(catalogLoading = true, catalogError = null) }
            try {
                val res = withContext(Dispatchers.IO) {
                    api.explore(
                        category = s.selectedCategory,
                        sort = s.sortMode,
                        quality = s.qualityFilter,
                    )
                }
                mutableState.update {
                    it.copy(
                        categories = res.categories,
                        heroItems = res.hero,
                        catalogItems = res.items,
                        catalogLoading = false,
                        catalogError = null,
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (!handleUnauthorized(error)) {
                    mutableState.update {
                        it.copy(
                            catalogLoading = false,
                            catalogError = error.message ?: "片库加载失败",
                        )
                    }
                }
            }
        }
    }

    fun refreshFavorites() {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { api.favorites() } }
                .onSuccess { items ->
                    mutableState.update {
                        it.copy(
                            favorites = items,
                            favoriteIds = items.mapTo(mutableSetOf()) { fav -> fav.itemId },
                        )
                    }
                }
                .onFailure { handleUnauthorized(it) }
        }
    }

    fun toggleFavorite(item: V1MediaItem) {
        val currentlyFav = item.id in mutableState.value.favoriteIds
        viewModelScope.launch {
            try {
                if (currentlyFav) {
                    withContext(Dispatchers.IO) { api.deleteFavorite(item.id) }
                    mutableState.update { state ->
                        state.copy(
                            favorites = state.favorites.filterNot { it.itemId == item.id },
                            favoriteIds = state.favoriteIds - item.id,
                        )
                    }
                    showToast("已取消收藏")
                } else {
                    val saved = withContext(Dispatchers.IO) { api.putFavorite(item) }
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
                if (!handleUnauthorized(error)) {
                    showToast(error.message ?: "收藏操作失败")
                }
            }
        }
    }

    fun refreshHistory() {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { api.history() } }
                .onSuccess { items -> mutableState.update { it.copy(history = items) } }
                .onFailure { handleUnauthorized(it) }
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
            runCatching { withContext(Dispatchers.IO) { api.deleteHistoryItem(itemId) } }
                .onSuccess {
                    mutableState.update { s -> s.copy(history = s.history.filterNot { it.itemId == itemId }) }
                }
                .onFailure { handleUnauthorized(it) }
        }
    }

    fun clearAllHistory() {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { api.clearAllHistory() } }
                .onSuccess {
                    mutableState.update { it.copy(history = emptyList()) }
                    showToast("已清空观看历史")
                }
                .onFailure { handleUnauthorized(it) }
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
            val res = withContext(Dispatchers.IO) { api.search(query, filter) }
            val recent = preferences.rememberDualTrackSearch(query)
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
            if (!handleUnauthorized(error)) {
                mutableState.update {
                    it.copy(
                        searchLoading = false,
                        searchError = error.message ?: "搜索失败",
                    )
                }
            }
        }
    }

    fun openDetail(item: V1MediaItem, autoPlayRecord: V1WatchHistoryRecord? = null) {
        detailJob?.cancel()
        mutableState.update {
            it.copy(
                detailOpen = true,
                detailLoading = true,
                detailError = null,
                detail = V1MediaDetail(item = item),
                selectedRouteId = autoPlayRecord?.routeId ?: preferences.dualTrackSelectedRoute(item.id),
            )
        }
        detailJob = viewModelScope.launch {
            try {
                val detail = withContext(Dispatchers.IO) { api.detail(item.id) }
                val historyRec = mutableState.value.history.firstOrNull { it.itemId == item.id }
                val routeId = resolvePreferredRouteId(
                    routes = detail.routes,
                    savedRouteId = autoPlayRecord?.routeId
                        ?: historyRec?.routeId
                        ?: preferences.dualTrackSelectedRoute(item.id),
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
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (!handleUnauthorized(error)) {
                    mutableState.update {
                        it.copy(
                            detailLoading = false,
                            detailError = error.message ?: "详情加载失败",
                        )
                    }
                }
            }
        }
    }

    fun retryDetail() {
        val currentItem = mutableState.value.detail?.item ?: return
        openDetail(currentItem)
    }

    fun closeDetail() {
        detailJob?.cancel()
        mutableState.update { it.copy(detailOpen = false, drawerMode = null) }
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
            val routeName = detail.routes.firstOrNull { it.routeId == routeId }?.shortName ?: "新线路"
            showToast("已切换至 $routeName")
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
        preferences.saveDualTrackSelectedRoute(detail.item.id, targetRouteId)
        if (!isManualSwitch) {
            activeAttemptedRoutes.clear()
        }
        activeAttemptedRoutes.add(targetRouteId)
        lastHandledPlaybackError = null
        pendingResumePositionMs = startPositionMs.coerceAtLeast(0L)

        mutableState.update {
            it.copy(
                playerOpen = true,
                selectedRouteId = targetRouteId,
                playerEpisode = episode.coerceAtLeast(1),
                playerState = if (isManualSwitch) V1PlayerMachineState.SOURCE_SWITCHING else V1PlayerMachineState.PREPARING,
                playerStatusText = if (isManualSwitch) "正在切换至新线路并保留进度..." else "正在解析播放地址...",
                fatalErrorCode = "",
                drawerMode = null,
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
        playJob = viewModelScope.launch {
            try {
                val info = withContext(Dispatchers.IO) {
                    api.playInfo(itemId = detail.item.id, routeId = routeId, episode = episode)
                }
                if (token != playSessionToken || !mutableState.value.playerOpen) return@launch

                val resolvedUrl = api.resolvePlaybackUrl(info.mediaUrl)
                val mediaKey = "${detail.item.id}:$routeId:$episode".hashCode().toLong()
                    .let { if (it == 0L) 1L else kotlin.math.abs(it) }
                val epLabel = if (detail.item.episodesCount > 1) " 第${episode}集" else ""
                val started = playback.playStream(
                    mediaKey = mediaKey,
                    title = "${detail.item.title}$epLabel",
                    url = resolvedUrl,
                    isHls = info.isHls,
                    resumePositionMs = resumePositionMs,
                    headers = info.playbackHeaders,
                    autoPlay = true,
                )
                if (!started) {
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
                if (token != playSessionToken || !mutableState.value.playerOpen) return@launch
                if (!handleUnauthorized(error)) {
                    triggerAutomaticFallback(
                        errorReason = error.message ?: "PLAY_INFO_FAILED",
                        failedRouteId = routeId,
                    )
                }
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
                runCatching { api.reportSourceFailure(failedRoute.sourceId) }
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
        viewModelScope.launch {
            mutableState.update {
                it.copy(
                    playerState = V1PlayerMachineState.PREPARING,
                    playerStatusText = "正在重新测速并诊断线路...",
                    fatalErrorCode = "",
                )
            }
            runCatching { withContext(Dispatchers.IO) { api.pingAllSources() } }
            val refreshed = runCatching { withContext(Dispatchers.IO) { api.detail(detail.item.id) } }
                .getOrDefault(detail)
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
        val tracks = if (mode == V1DrawerMode.AUDIO_TRACKS) playback.audioTracks() else mutableState.value.audioTracks
        mutableState.update { it.copy(drawerMode = mode, audioTracks = tracks) }
    }

    fun selectAudioTrack(groupIndex: Int, trackIndex: Int) {
        playback.selectAudioTrack(groupIndex, trackIndex)
        mutableState.update { it.copy(audioTracks = playback.audioTracks(), drawerMode = null) }
        showToast("音轨已切换")
    }

    fun closePlayer() {
        playJob?.cancel()
        fallbackUndoJob?.cancel()
        syncCurrentPlaybackHistory(force = true)
        playback.stop()
        mutableState.update {
            it.copy(
                playerOpen = false,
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
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                api.saveHistory(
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
        }
    }

    // ===== Sources management =====

    fun refreshSources() {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { api.sources() } }
                .onSuccess { list -> mutableState.update { it.copy(sources = list) } }
                .onFailure { handleUnauthorized(it) }
        }
    }

    fun pingAllSources() {
        viewModelScope.launch {
            mutableState.update { it.copy(pingingAllSources = true) }
            try {
                val updated = withContext(Dispatchers.IO) { api.pingAllSources() }
                mutableState.update { it.copy(sources = updated, pingingAllSources = false) }
                showToast("全源测速完成")
            } catch (error: Throwable) {
                mutableState.update { it.copy(pingingAllSources = false) }
                if (!handleUnauthorized(error)) {
                    showToast(error.message ?: "测速失败")
                }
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
        anonymous: Boolean,
    ) {
        viewModelScope.launch {
            mutableState.update { it.copy(preflighting = true, preflightResult = null) }
            try {
                val body = JSONObject()
                    .put("provider", provider)
                    .put("baseUrl", baseUrl.trim())
                    .put("rootPath", rootPath.trim().ifBlank { "/" })
                    .put("token", token.trim())
                    .put("anonymous", anonymous)
                val res = withContext(Dispatchers.IO) { api.preflightSource(body) }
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
        anonymous: Boolean,
        enabled: Boolean,
    ) {
        viewModelScope.launch {
            mutableState.update { it.copy(savingSource = true) }
            try {
                val cleanRoot = rootPath.trim().ifBlank { "/" }
                val payload = JSONObject()
                    .put("name", name.trim())
                    .put("provider", provider)
                    .put("baseUrl", baseUrl.trim())
                    .put("rootPath", cleanRoot)
                    .put("rootPaths", listOf(cleanRoot))
                    .put("section", if (provider == "html") "drama" else "movie")
                    .put("anonymous", anonymous)
                    .put("token", token.trim())
                    .put("quality", quality.trim().ifBlank { "自动" })
                    .put("enabled", enabled)
                withContext(Dispatchers.IO) {
                    if (sourceId == null) api.createSource(payload) else api.updateSource(sourceId, payload)
                }
                val list = withContext(Dispatchers.IO) { api.sources() }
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
                if (!handleUnauthorized(error)) {
                    showToast(error.message ?: "保存片源失败")
                }
            }
        }
    }

    fun toggleSourceEnabled(source: V1MediaSource, enabled: Boolean) {
        saveSource(
            sourceId = source.id,
            name = source.name,
            provider = source.provider,
            baseUrl = source.baseUrl,
            rootPath = source.rootPath,
            quality = source.quality,
            token = "",
            anonymous = source.anonymous,
            enabled = enabled,
        )
    }

    fun deleteSource(sourceId: String) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { api.deleteSource(sourceId) }
                val list = withContext(Dispatchers.IO) { api.sources() }
                mutableState.update { it.copy(sources = list) }
                showToast("片源已删除")
                loadExplore()
            } catch (error: Throwable) {
                if (!handleUnauthorized(error)) {
                    showToast(error.message ?: "删除失败")
                }
            }
        }
    }

    fun importSourcesJson(rawJson: String) {
        viewModelScope.launch {
            mutableState.update { it.copy(savingSource = true) }
            try {
                val parsed = JSONObject(rawJson.trim())
                val (count, _) = withContext(Dispatchers.IO) { api.importSourcesJson(parsed) }
                val list = withContext(Dispatchers.IO) { api.sources() }
                mutableState.update {
                    it.copy(
                        sources = list,
                        savingSource = false,
                        sourceModalOpen = false,
                    )
                }
                showToast("成功导入 $count 个片源")
                loadExplore()
            } catch (error: Throwable) {
                mutableState.update { it.copy(savingSource = false) }
                if (!handleUnauthorized(error)) {
                    showToast(error.message ?: "导入失败，请检查 JSON 格式")
                }
            }
        }
    }

    @OptIn(ExperimentalCoilApi::class)
    fun clearLocalCaches() {
        viewModelScope.launch(Dispatchers.IO) {
            playback.clearDiskCache()
            runCatching { imageLoader.memoryCache?.clear() }
            runCatching { imageLoader.diskCache?.clear() }
        }
        showToast("已清除本地视频与封面缓存")
    }

    // ===== In-app updater (shared with MainViewModel / WorkManager) =====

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
                val info = withContext(Dispatchers.IO) { api.appUpdate() }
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
                if (!handleUnauthorized(error)) {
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
                if (!handleUnauthorized(error)) {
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
        404 -> "服务器尚未发布可安装版本"
        409 -> "服务器版本已变化，请重新检查"
        422 -> "安装包完整性校验失败，请重新下载"
        else -> error.message ?: "无法检查或下载应用更新"
    }

    private fun handleUnauthorized(error: Throwable): Boolean {
        val code = (error as? ApiException)?.statusCode
        if (code == 401) {
            playback.stop()
            mutableState.update {
                it.copy(
                    authState = AuthenticationState.SIGNED_OUT,
                    authError = "登录已过期，请重新登录",
                    playerOpen = false,
                )
            }
            return true
        }
        return false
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
