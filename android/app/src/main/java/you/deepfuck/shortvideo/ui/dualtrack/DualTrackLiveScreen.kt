package you.deepfuck.shortvideo.ui.dualtrack

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.json.JSONObject
import you.deepfuck.shortvideo.TvBoxLiveUiState
import you.deepfuck.shortvideo.data.TvBoxCategory
import you.deepfuck.shortvideo.data.TvBoxLiveRoom
import you.deepfuck.shortvideo.data.V1MediaSource

/**
 * Pure Live browser landing screen (horizontal room cards inside the shared top+bottom 4-Tab shell).
 * Tapping any room opens [DualTrackLivePlayerScreen]; Back returns right here preserving scroll position.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DualTrackLiveBrowserScreen(
    sources: List<V1MediaSource>,
    selectedSource: V1MediaSource,
    live: TvBoxLiveUiState,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onSelectSource: (String?) -> Unit,
    onSelectCategory: (TvBoxCategory?) -> Unit,
    onSearch: (String) -> Unit,
    onReload: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenRoom: (Int) -> Unit,
    onPlayRandom: () -> Unit,
    onOpenMotionSourcePanel: (() -> Unit)? = null,
    onOpenMotionCategoryPanel: (() -> Unit)? = null,
) {
    val colors = LocalDualTrackColors.current
    var searchBarOpen by remember { mutableStateOf(false) }
    var searchDraft by remember(live.searchQuery) { mutableStateOf(live.searchQuery) }
    val listState = rememberLazyListState()

    BackHandler(enabled = searchBarOpen || live.searchQuery.isNotBlank()) {
        if (searchBarOpen) {
            searchBarOpen = false
        } else {
            onSearch("")
        }
    }

    LaunchedEffect(selectedSource.id, live.selectedCategoryId, live.searchQuery) {
        listState.scrollToItem(0)
    }
    LaunchedEffect(listState, live.hasMore, live.loading, live.loadingMore, live.rooms.size) {
        snapshotFlow {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.maxOfOrNull { it.index } ?: -1
            lastVisible to info.totalItemsCount
        }
            .distinctUntilChanged()
            .collect { (lastVisible, totalCount) ->
                if (live.hasMore && !live.loading && !live.loadingMore && totalCount > 0 && lastVisible >= totalCount - 4) {
                    onLoadMore()
                }
            }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Unified Top Header matching Movie Wall & Short-Video Feed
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
                listLoading = live.loading,
                onClick = onPlayRandom,
                modifier = Modifier.align(Alignment.Center),
            )

            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onReload),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = "刷新直播间",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        // Category Pills + Search Row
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
                                text = "搜索主播或房间标题...",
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
                                    if (live.searchQuery.isNotBlank()) onSearch("")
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
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val cats = live.categories.ifEmpty {
                        listOf(
                            TvBoxCategory("desc:s_score", "热度"),
                            TvBoxCategory("desc:user_recommendation", "推荐"),
                        )
                    }
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(cats, key = { it.id }) { cat ->
                            val selected = (live.selectedCategoryId.isBlank() && cat == cats.first()) ||
                                live.selectedCategoryId == cat.id
                            Box(
                                modifier = Modifier
                                    .height(32.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) colors.accentSoft else colors.bgPanel)
                                    .border(
                                        width = 1.dp,
                                        color = if (selected) colors.accentBorder else colors.borderSubtle,
                                        shape = RoundedCornerShape(8.dp),
                                    )
                                    .clickable { onSelectCategory(cat) }
                                    .padding(horizontal = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = cat.name,
                                    color = if (selected) colors.accent else colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .height(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (live.searchQuery.isNotBlank()) colors.accentSoft else colors.bgPanel)
                            .border(
                                width = 1.dp,
                                color = if (live.searchQuery.isNotBlank()) colors.accentBorder else colors.borderSubtle,
                                shape = RoundedCornerShape(8.dp),
                            )
                            .clickable { searchBarOpen = true }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Search,
                                contentDescription = "搜索直播间",
                                tint = if (live.searchQuery.isNotBlank()) colors.accent else colors.textSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = live.searchQuery.ifBlank { "搜索" },
                                color = if (live.searchQuery.isNotBlank()) colors.accent else colors.textSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        // Room count sub-header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(colors.ok),
                )
                Text(
                    text = if (live.loading) "正在获取免费在线直播间..." else "免费在线 ${live.rooms.size} 间",
                    color = colors.textTertiary,
                    fontSize = 11.sp,
                )
            }
            Text(
                text = "无广告 · 纯净直连",
                color = colors.textTertiary,
                fontSize = 11.sp,
            )
        }

        // Room Card List
        PullToRefreshBox(
            isRefreshing = live.loading && live.rooms.isNotEmpty(),
            onRefresh = onReload,
            modifier = Modifier.weight(1f),
        ) {
            when {
                live.loading && live.rooms.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(
                                color = colors.accent,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(28.dp),
                            )
                            Text("正在加载免费直播间...", color = colors.textSecondary, fontSize = 13.sp)
                        }
                    }
                }
                live.error != null && live.rooms.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(24.dp),
                        ) {
                            Text(live.error, color = colors.textSecondary, fontSize = 13.sp)
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.accent)
                                    .clickable(onClick = onReload)
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Text("重试", color = colors.textOnAccent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                live.rooms.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = if (live.searchQuery.isNotBlank()) "未找到匹配的免费直播间" else "暂无免费在线直播间",
                                color = colors.textSecondary,
                                fontSize = 13.sp,
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.bgPanel)
                                    .border(1.dp, colors.borderSubtle, RoundedCornerShape(8.dp))
                                    .clickable(onClick = onReload)
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                            ) {
                                Text("刷新列表", color = colors.textPrimary, fontSize = 12.sp)
                            }
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(live.rooms, key = { _, room -> room.id }) { index, room ->
                            LiveRoomListCard(
                                room = room,
                                imageLoader = imageLoader,
                                resolveImageUrl = resolveImageUrl,
                                onClick = { onOpenRoom(index) },
                            )
                        }
                        if (live.loadingMore) {
                            item(key = "__loading_more__") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(
                                        color = colors.accent,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(20.dp),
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

@Composable
private fun LiveRoomListCard(
    room: TvBoxLiveRoom,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onClick: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    val context = LocalContext.current
    val avatar = remember(room.avatarUrl) { resolveImageUrl(room.avatarUrl, 240) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.bgCard)
            .border(1.dp, colors.borderSubtle, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(62.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.bgPanel),
        ) {
            if (avatar.isNotBlank()) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(avatar)
                        .crossfade(true)
                        .build(),
                    imageLoader = imageLoader,
                    contentDescription = room.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(colors.ok),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = room.name,
                    color = colors.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.okSoft)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = "免费",
                        color = colors.ok,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            Text(
                text = room.title.ifBlank { room.username.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "纯净直播中" },
                color = colors.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = room.remarks.ifBlank {
                        if (room.viewers > 0) "${room.viewers}人观看" else "在线直播"
                    },
                    color = colors.textTertiary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (room.provider.isNotBlank()) {
                    Text("·", color = colors.textTertiary, fontSize = 11.sp)
                    Text(
                        text = room.provider,
                        color = colors.textTertiary,
                        fontSize = 11.sp,
                    )
                }
            }
        }

        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.textTertiary,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * Fullscreen pure-live player overlay.
 * Uses a SINGLE persistent frameless WebView engine (no WebView recreation when swiping rooms),
 * paired with a VerticalPager for smooth swipe room-switching and a BottomSheet room picker.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun DualTrackLivePlayerScreen(
    live: TvBoxLiveUiState,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onPageChanged: (Int) -> Unit,
    onRoomUnavailable: (String, String) -> Unit,
    onClose: () -> Unit,
) {
    val rooms = live.rooms
    if (rooms.isEmpty()) {
        LaunchedEffect(Unit) { onClose() }
        return
    }
    val scope = rememberCoroutineScope()
    val colors = LocalDualTrackColors.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var showPickerSheet by remember { mutableStateOf(false) }
    var showHud by remember { mutableStateOf(true) }
    var muted by remember { mutableStateOf(false) }
    var engineReady by remember { mutableStateOf(false) }
    var firstFrameReady by remember { mutableStateOf(false) }
    var statusState by remember { mutableStateOf("connecting") }
    var statusText by remember { mutableStateOf("正在初始化直播内核...") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val safeActiveIndex = live.activeIndex.coerceIn(0, rooms.lastIndex)
    val pagerState = rememberPagerState(initialPage = safeActiveIndex, pageCount = { rooms.size })

    val currentRoom = rooms[pagerState.currentPage.coerceIn(0, rooms.lastIndex)]
    val latestRoomId by rememberUpdatedState(currentRoom.id)
    val latestOnUnavailable by rememberUpdatedState(onRoomUnavailable)

    // Keep pager aligned if activeIndex changes externally (e.g. room removed or picker clicked)
    LaunchedEffect(safeActiveIndex, rooms.size) {
        if (pagerState.currentPage != safeActiveIndex && safeActiveIndex in rooms.indices) {
            pagerState.scrollToPage(safeActiveIndex)
        }
    }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { settled ->
                if (settled in rooms.indices) {
                    onPageChanged(settled)
                }
            }
    }

    // Auto-hide HUD after 3.5s once playing cleanly
    LaunchedEffect(showHud, firstFrameReady, showPickerSheet) {
        if (showHud && firstFrameReady && !showPickerSheet) {
            delay(3500L)
            showHud = false
        }
    }

    // 250ms debounce before joining room on single persistent WebView
    LaunchedEffect(engineReady, currentRoom.id, webViewRef) {
        firstFrameReady = false
        if (!engineReady || webViewRef == null) return@LaunchedEffect
        statusState = "connecting"
        statusText = "正在连接 ${currentRoom.name}..."
        delay(250L)
        val escaped = JSONObject.quote(currentRoom.id)
        webViewRef?.evaluateJavascript("window.LiveBridge && window.LiveBridge.joinRoom($escaped);", null)
    }

    // Sync mute toggle into single WebView engine
    LaunchedEffect(muted, engineReady, webViewRef) {
        if (engineReady) {
            webViewRef?.evaluateJavascript("window.LiveBridge && window.LiveBridge.setMuted($muted);", null)
        }
    }

    // Strict lifecycle disconnect on background / reconnect on foreground
    DisposableEffect(lifecycleOwner, webViewRef) {
        val observer = LifecycleEventObserver { _, event ->
            val wv = webViewRef ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    wv.evaluateJavascript("window.LiveBridge && window.LiveBridge.leave();", null)
                    wv.onPause()
                }
                Lifecycle.Event.ON_RESUME -> {
                    wv.onResume()
                    if (engineReady && latestRoomId.isNotBlank()) {
                        firstFrameReady = false
                        val escaped = JSONObject.quote(latestRoomId)
                        wv.evaluateJavascript("window.LiveBridge && window.LiveBridge.joinRoom($escaped);", null)
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Cleanly release WebView when closing player overlay back to room list
    DisposableEffect(Unit) {
        onDispose {
            val wv = webViewRef
            webViewRef = null
            if (wv != null) {
                runCatching {
                    wv.evaluateJavascript("window.LiveBridge && window.LiveBridge.leave();", null)
                    wv.removeJavascriptInterface("AndroidLiveBridge")
                    wv.stopLoading()
                    wv.loadUrl("about:blank")
                    wv.onPause()
                    wv.destroy()
                }
            }
        }
    }

    BackHandler(enabled = true) {
        if (showPickerSheet) {
            showPickerSheet = false
        } else {
            onClose()
        }
    }

    val embedUrl = remember(currentRoom.embedUrl) { currentRoom.embedUrl }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // Layer 1: Single persistent frameless WebView engine
        if (embedUrl.isNotBlank()) {
            AndroidView(
                factory = { ctx ->
                    @SuppressLint("SetJavaScriptEnabled")
                    val wv = WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        setBackgroundColor(AndroidColor.BLACK)
                        isVerticalScrollBarEnabled = false
                        isHorizontalScrollBarEnabled = false
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            mediaPlaybackRequiresUserGesture = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                            cacheMode = WebSettings.LOAD_DEFAULT
                            useWideViewPort = true
                            loadWithOverviewMode = true
                        }
                        webChromeClient = WebChromeClient()
                        webViewClient = WebViewClient()
                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun onReady() {
                                    mainHandler.post { engineReady = true }
                                }

                                @JavascriptInterface
                                fun onState(state: String?, message: String?) {
                                    mainHandler.post {
                                        statusState = state.orEmpty()
                                        if (!message.isNullOrBlank()) statusText = message
                                    }
                                }

                                @JavascriptInterface
                                fun onFirstFrame() {
                                    mainHandler.post {
                                        firstFrameReady = true
                                        statusState = "playing"
                                        statusText = "纯净直播中"
                                    }
                                }

                                @JavascriptInterface
                                fun onRoomUnavailable(code: Int, reason: String?) {
                                    mainHandler.post {
                                        val rid = latestRoomId
                                        if (rid.isNotBlank()) {
                                            latestOnUnavailable(rid, reason.orEmpty())
                                        }
                                    }
                                }
                            },
                            "AndroidLiveBridge",
                        )
                        loadUrl(embedUrl)
                    }
                    webViewRef = wv
                    wv
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Layer 2: VerticalPager gesture & smooth avatar transition veil
        VerticalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { showHud = !showHud },
                    )
                },
        ) { pageIdx ->
            val room = rooms[pageIdx]
            val isSettledHere = pageIdx == pagerState.currentPage && !pagerState.isScrollInProgress
            val showVeil = !isSettledHere || !firstFrameReady
            Box(modifier = Modifier.fillMaxSize()) {
                AnimatedVisibility(
                    visible = showVeil,
                    enter = fadeIn(tween(120)),
                    exit = fadeOut(tween(240)),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black),
                    ) {
                        val pic = remember(room.avatarUrl) { resolveImageUrl(room.avatarUrl, 540) }
                        if (pic.isNotBlank()) {
                            AsyncImage(
                                model = ImageRequest.Builder(context)
                                    .data(pic)
                                    .crossfade(true)
                                    .build(),
                                imageLoader = imageLoader,
                                contentDescription = room.name,
                                contentScale = ContentScale.Crop,
                                alpha = 0.35f,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color(0x88000000), Color(0x66000000), Color(0xCC000000)),
                                    ),
                                ),
                        )
                        if (isSettledHere) {
                            Column(
                                modifier = Modifier.align(Alignment.Center),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(
                                    color = colors.accent,
                                    strokeWidth = 2.5.dp,
                                    modifier = Modifier.size(30.dp),
                                )
                                Text(
                                    text = statusText,
                                    color = Color.White.copy(alpha = 0.9f),
                                    fontSize = 13.sp,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Layer 3: Always-subtle bottom-left room identity (clean, no danmaku / no seekbar)
        AnimatedVisibility(
            visible = showHud || !firstFrameReady,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(220)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top bar: Back to Room List + Live Status
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xAA000000), Color.Transparent),
                            ),
                        )
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color(0x66000000))
                            .clickable(onClick = onClose),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "返回列表",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0x66000000))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    when (statusState) {
                                        "playing" -> colors.ok
                                        "error" -> colors.danger
                                        else -> colors.warn
                                    },
                                ),
                        )
                        Text(
                            text = "${pagerState.currentPage + 1}/${rooms.size} · $statusText",
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Bottom bar: Room Info + Unified Action Buttons (Mute / Reload / Picker)
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color(0xCC000000)),
                            ),
                        )
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = currentRoom.name,
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val subLine = buildString {
                            if (currentRoom.title.isNotBlank()) append(currentRoom.title)
                            if (currentRoom.remarks.isNotBlank()) {
                                if (isNotEmpty()) append(" · ")
                                append(currentRoom.remarks)
                            }
                        }
                        if (subLine.isNotBlank()) {
                            Text(
                                text = subLine,
                                color = Color.White.copy(alpha = 0.78f),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = "上下滑切换直播间 · 单击清屏",
                            color = Color.White.copy(alpha = 0.52f),
                            fontSize = 11.sp,
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LiveOverlayIconButton(
                            icon = if (muted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                            label = if (muted) "静音" else "声音",
                            active = muted,
                            onClick = { muted = !muted },
                        )
                        LiveOverlayIconButton(
                            icon = Icons.Outlined.Refresh,
                            label = "刷新",
                            active = false,
                            onClick = {
                                firstFrameReady = false
                                statusState = "connecting"
                                statusText = "正在重连直播流..."
                                webViewRef?.evaluateJavascript("window.LiveBridge && window.LiveBridge.reload();", null)
                            },
                        )
                        LiveOverlayIconButton(
                            icon = Icons.Outlined.GridView,
                            label = "选台",
                            active = showPickerSheet,
                            onClick = { showPickerSheet = true },
                        )
                    }
                }
            }
        }

        // Half-screen Room Picker Sheet
        if (showPickerSheet) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
            var pickerFilter by remember { mutableStateOf("") }
            val filtered = remember(rooms, pickerFilter) {
                val q = pickerFilter.trim().lowercase()
                if (q.isEmpty()) rooms.mapIndexed { idx, r -> idx to r }
                else rooms.mapIndexedNotNull { idx, r ->
                    if ("${r.name} ${r.username} ${r.title}".lowercase().contains(q)) idx to r else null
                }
            }
            ModalBottomSheet(
                onDismissRequest = { showPickerSheet = false },
                sheetState = sheetState,
                containerColor = colors.bgCard,
                contentColor = colors.textPrimary,
                scrimColor = skinSheetScrimColor(),
                shape = skinModalSheetShape(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(0.62f)
                        .padding(horizontal = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "快速选台（${filtered.size} 间免费在线）",
                            color = colors.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "关闭",
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.clickable { showPickerSheet = false },
                        )
                    }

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
                            if (pickerFilter.isEmpty()) {
                                Text("快速筛选当前列表主播...", color = colors.textTertiary, fontSize = 12.sp)
                            }
                            BasicTextField(
                                value = pickerFilter,
                                onValueChange = { pickerFilter = it },
                                singleLine = true,
                                textStyle = TextStyle(color = colors.textPrimary, fontSize = 13.sp),
                                cursorBrush = SolidColor(colors.accent),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (pickerFilter.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "清空",
                                tint = colors.textSecondary,
                                modifier = Modifier
                                    .size(16.dp)
                                    .clickable { pickerFilter = "" },
                            )
                        }
                    }

                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        itemsIndexed(filtered, key = { _, pair -> pair.second.id }) { _, (origIdx, room) ->
                            val isCurrent = room.id == currentRoom.id
                            val pic = remember(room.avatarUrl) { resolveImageUrl(room.avatarUrl, 360) }
                            Column(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isCurrent) colors.accentSoft else colors.bgPanel)
                                    .border(
                                        width = if (isCurrent) 1.5.dp else 1.dp,
                                        color = if (isCurrent) colors.accent else colors.borderSubtle,
                                        shape = RoundedCornerShape(10.dp),
                                    )
                                    .clickable {
                                        showPickerSheet = false
                                        if (origIdx != pagerState.currentPage) {
                                            scope.launch { pagerState.scrollToPage(origIdx) }
                                        }
                                    },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1.35f)
                                        .background(Color.Black),
                                ) {
                                    if (pic.isNotBlank()) {
                                        AsyncImage(
                                            model = ImageRequest.Builder(context)
                                                .data(pic)
                                                .crossfade(true)
                                                .build(),
                                            imageLoader = imageLoader,
                                            contentDescription = room.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                    if (isCurrent) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(6.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(colors.accent)
                                                .padding(horizontal = 5.dp, vertical = 1.dp),
                                        ) {
                                            Text("当前", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                                Column(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = room.name,
                                        color = if (isCurrent) colors.accent else colors.textPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = room.title.ifBlank { room.remarks.ifBlank { "免费直播" } },
                                        color = colors.textSecondary,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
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

@Composable
private fun LiveOverlayIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) colors.accent.copy(alpha = 0.85f) else Color(0x66000000))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = Color.White,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.92f),
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
