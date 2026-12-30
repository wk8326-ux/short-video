@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class],
)

package you.deepfuck.shortvideo.ui.dualtrack

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color as AndroidColor
import android.view.Window
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import you.deepfuck.shortvideo.DualTrackFallbackNotice
import you.deepfuck.shortvideo.data.V1AspectMode
import you.deepfuck.shortvideo.data.V1AudioTrack
import you.deepfuck.shortvideo.data.V1SubtitleTrack
import you.deepfuck.shortvideo.data.V1DrawerMode
import you.deepfuck.shortvideo.data.V1MediaDetail
import you.deepfuck.shortvideo.data.V1MediaRoute
import you.deepfuck.shortvideo.data.V1PlayInfo
import you.deepfuck.shortvideo.data.V1PlayerMachineState
import you.deepfuck.shortvideo.media.PlayerSnapshot
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.outlined.Close
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.gestures.detectTransformGestures

private val SPEEDS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

@Composable
internal fun DualTrackPlayerScreen(
    detail: V1MediaDetail,
    snapshot: PlayerSnapshot,
    player: ExoPlayer,
    playerState: V1PlayerMachineState,
    statusText: String,
    fatalErrorCode: String,
    episode: Int,
    activeRoute: V1MediaRoute?,
    playInfo: V1PlayInfo?,
    hasSubtitles: Boolean = false,
    isFavorite: Boolean,
    aspectMode: V1AspectMode,
    fullscreen: Boolean,
    pipMode: Boolean,
    fallbackNotice: DualTrackFallbackNotice?,
    onClose: () -> Unit,
    onTogglePlayback: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekBy: (Long) -> Unit,
    onSetSpeed: (Float) -> Unit,
    onSetVolume: (Float) -> Unit,
    onNextEpisode: () -> Unit,
    onToggleFavorite: () -> Unit,
    onCycleAspect: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onRequestPip: (() -> Unit)?,
    onOpenDrawer: (V1DrawerMode) -> Unit,
    onUndoFallback: () -> Unit,
    onDiagnoseAndRetry: () -> Unit,
    onSearchOtherSources: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val window = remember(context) { findActivityWindow(context) }

    var osdVisible by remember { mutableStateOf(true) }
    var osdInteractionSeq by remember { mutableIntStateOf(0) }
    var locked by remember { mutableStateOf(false) }
    var lockFeedbackHold by remember { mutableStateOf(false) }

    LaunchedEffect(lockFeedbackHold) {
        if (lockFeedbackHold) {
            delay(1200L)
            lockFeedbackHold = false
        }
    }
    var stageSize by remember { mutableStateOf(IntSize.Zero) }
    var brightness by remember(window) { mutableFloatStateOf(currentWindowBrightness(window)) }
    var longPressSpeedActive by remember { mutableStateOf(false) }
    var longPressBoostSpeed by remember { mutableFloatStateOf(2.0f) }
    var restoreSpeed by remember { mutableFloatStateOf(1.0f) }

    DisposableEffect(window) {
        onDispose {
            window?.attributes = window?.attributes?.apply {
                screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        }
    }

    var scrubbing by remember { mutableStateOf(false) }
    var scrubTargetMs by remember { mutableLongStateOf(0L) }
    var sideHud by remember { mutableStateOf<Pair<SideHudKind, Float>?>(null) }

    val isLandscape = fullscreen || stageSize.width > stageSize.height
    val currentSnapshot by rememberUpdatedState(snapshot)
    val currentBrightness by rememberUpdatedState(brightness)
    val currentLocked by rememberUpdatedState(locked)
    val currentLandscape by rememberUpdatedState(isLandscape)

    fun bumpOsd() {
        osdVisible = true
        osdInteractionSeq += 1
    }

    LaunchedEffect(osdVisible, osdInteractionSeq, snapshot.isPlaying, locked) {
        if (osdVisible && snapshot.isPlaying && !locked && !scrubbing) {
            delay(3200L)
            osdVisible = false
        }
    }

    LaunchedEffect(sideHud) {
        if (sideHud != null) {
            delay(900L)
            sideHud = null
        }
    }

    val totalDurationMs = snapshot.durationMs.takeIf { it > 0L }
        ?: (detail.item.duration.toLong() * 1000L).coerceAtLeast(1000L)
    val activePosMs = if (scrubbing) scrubTargetMs else snapshot.positionMs
    val edgeGuardPx = with(density) { 16.dp.toPx() }
    val dragThresholdPx = with(density) { 14.dp.toPx() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { stageSize = it },
    ) {
        // Real Media3 Hardware-Accelerated PlayerView
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    keepScreenOn = true
                    setShutterBackgroundColor(AndroidColor.BLACK)
                    this.player = player
                    resizeMode = aspectResizeMode(aspectMode)
                }
            },
            update = { view ->
                if (view.player !== player) view.player = player
                view.resizeMode = aspectResizeMode(aspectMode)
            },
            onRelease = { it.player = null },
        )

        val showLoadingOverlay = playerState in setOf(
            V1PlayerMachineState.PREPARING,
            V1PlayerMachineState.BUFFERING,
            V1PlayerMachineState.SOURCE_SWITCHING,
        )
        val loadingPillLabel = if (showLoadingOverlay) {
            val speedText = formatTransferSpeed(snapshot.downloadBytesPerSec)
            val readyPct = snapshot.bufferReadyPercent
            when {
                playerState == V1PlayerMachineState.SOURCE_SWITCHING || statusText.contains("切换") ->
                    if (speedText.isNotEmpty()) "切源中 · $speedText" else "切源中"
                readyPct >= 0 -> {
                    val pct = readyPct.coerceIn(0, 99)
                    if (speedText.isNotEmpty()) "缓冲 $pct% · $speedText" else "缓冲 $pct%"
                }
                else -> if (speedText.isNotEmpty()) "解析中 · $speedText" else "解析中"
            }
        } else {
            ""
        }

        if (!pipMode) {
            // Gesture Layer: single tap OSD, double tap seek/play, long press 2.0x, drag brightness/volume/seek
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(locked) {
                        detectTapGestures(
                            onTap = {
                                if (currentLocked) {
                                    osdVisible = !osdVisible
                                } else if (currentLandscape) {
                                    // Landscape: tapping blank area only toggles OSD menu/seekbar
                                    osdVisible = !osdVisible
                                    if (osdVisible) osdInteractionSeq += 1
                                } else {
                                    // Portrait: playing -> pause & show OSD; paused -> resume & hide OSD
                                    if (currentSnapshot.playWhenReady) {
                                        onTogglePlayback()
                                        bumpOsd()
                                    } else {
                                        onTogglePlayback()
                                        osdVisible = false
                                    }
                                }
                            },
                            onDoubleTap = { offset ->
                                if (currentLocked || stageSize.width <= 0) return@detectTapGestures
                                val relX = offset.x / stageSize.width.toFloat()
                                when {
                                    relX < 0.33f -> {
                                        onSeekBy(-10_000L)
                                        bumpOsd()
                                    }
                                    relX > 0.67f -> {
                                        onSeekBy(10_000L)
                                        bumpOsd()
                                    }
                                    else -> Unit
                                }
                            },
                            onLongPress = {
                                if (currentLocked) return@detectTapGestures
                                val baseSpeed = currentSnapshot.playbackSpeed.coerceIn(0.5f, 3.0f)
                                restoreSpeed = baseSpeed
                                val targetBoost = if (baseSpeed >= 1.95f) 3.0f else 2.0f
                                longPressBoostSpeed = targetBoost
                                longPressSpeedActive = true
                                onSetSpeed(targetBoost)
                            },
                            onPress = {
                                tryAwaitRelease()
                                if (longPressSpeedActive) {
                                    longPressSpeedActive = false
                                    onSetSpeed(restoreSpeed)
                                }
                            },
                        )
                    }
                    .pointerInput(locked, stageSize) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (currentLocked || stageSize.width <= 0 || stageSize.height <= 0) return@awaitEachGesture
                            val startX = down.position.x
                            // Guard left/right 16dp edge for system gesture navigation
                            if (startX < edgeGuardPx || startX > stageSize.width - edgeGuardPx) {
                                return@awaitEachGesture
                            }

                            var mode: GestureMode? = null
                            var totalDx = 0f
                            var totalDy = 0f
                            val startBrightness = currentBrightness
                            val startVolume = currentSnapshot.volume
                            val startPosMs = currentSnapshot.positionMs

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    if (mode == GestureMode.SEEK) {
                                        onSeekTo(scrubTargetMs)
                                        scrubbing = false
                                    }
                                    break
                                }
                                val delta = change.positionChange()
                                totalDx += delta.x
                                totalDy += delta.y

                                if (mode == null) {
                                    if (abs(totalDx) > dragThresholdPx || abs(totalDy) > dragThresholdPx) {
                                        mode = if (abs(totalDx) > abs(totalDy)) {
                                            GestureMode.SEEK
                                        } else if (startX < stageSize.width * 0.42f) {
                                            GestureMode.BRIGHTNESS
                                        } else {
                                            GestureMode.VOLUME
                                        }
                                    }
                                }

                                when (mode) {
                                    GestureMode.BRIGHTNESS -> {
                                        change.consume()
                                        val nextB = (startBrightness - (totalDy / (stageSize.height * 0.65f)))
                                            .coerceIn(0.05f, 1.0f)
                                        brightness = nextB
                                        window?.attributes = window?.attributes?.apply { screenBrightness = nextB }
                                        sideHud = SideHudKind.BRIGHTNESS to nextB
                                    }
                                    GestureMode.VOLUME -> {
                                        change.consume()
                                        val nextV = (startVolume - (totalDy / (stageSize.height * 0.65f)))
                                            .coerceIn(0f, 1.0f)
                                        onSetVolume(nextV)
                                        sideHud = SideHudKind.VOLUME to nextV
                                    }
                                    GestureMode.SEEK -> {
                                        change.consume()
                                        scrubbing = true
                                        val deltaMs = ((totalDx / stageSize.width.toFloat()) * 120_000f).toLong()
                                        val target = (startPosMs + deltaMs).coerceIn(0L, totalDurationMs)
                                        scrubTargetMs = target
                                        bumpOsd()
                                    }
                                    null -> Unit
                                }
                            }
                        }
                    },
            )

            // Long-press 2.0x pill
            if (longPressSpeedActive) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 18.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "${longPressBoostSpeed}x 快进播放中",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // Slim vertical Brightness (left) & Volume (right) side sliders
            AnimatedVisibility(
                visible = sideHud?.first == SideHudKind.BRIGHTNESS,
                enter = fadeIn(tween(110)),
                exit = fadeOut(tween(220)),
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 22.dp),
            ) {
                SleekSideSliderHud(
                    kind = SideHudKind.BRIGHTNESS,
                    value = sideHud?.second ?: brightness,
                )
            }
            AnimatedVisibility(
                visible = sideHud?.first == SideHudKind.VOLUME,
                enter = fadeIn(tween(110)),
                exit = fadeOut(tween(220)),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 22.dp),
            ) {
                SleekSideSliderHud(
                    kind = SideHudKind.VOLUME,
                    value = sideHud?.second ?: snapshot.volume,
                )
            }

            // Compact single-line status pill during Preparing / Buffering / Source switching
            if (showLoadingOverlay) {
                Row(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.Black.copy(alpha = 0.54f))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        color = Color.White,
                        strokeWidth = 1.8.dp,
                    )
                    Text(
                        text = loadingPillLabel,
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }

            // Sleek geometric Center Play/Pause button (pure vector, no circle background)
            val showCenterPlayPause = !locked &&
                !showLoadingOverlay &&
                playerState != V1PlayerMachineState.FATAL_ERROR &&
                (osdVisible || !snapshot.playWhenReady)
            AnimatedVisibility(
                visible = showCenterPlayPause,
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(180)),
                modifier = Modifier.align(Alignment.Center),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .bounceClickable(pressedScale = 0.86f, haptic = true) {
                            val wasPlaying = snapshot.playWhenReady
                            onTogglePlayback()
                            if (wasPlaying) {
                                bumpOsd()
                            } else {
                                osdVisible = false
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    SleekCenterPlayPauseIcon(
                        isPlaying = snapshot.playWhenReady,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }

            // Auto Fallback Undo Bar
            fallbackNotice?.let { notice ->
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 86.dp, start = 16.dp, end = 16.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xE616161A))
                        .border(1.dp, Color(0x6B3B82F6), RoundedCornerShape(10.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "${notice.fromRouteName} 异常，已切至 ${notice.toRouteName}",
                        color = Color.White,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "撤销",
                        color = Color(0xFF60A5FA),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable(onClick = onUndoFallback),
                    )
                }
            }

            // Fatal Error Card
            if (playerState == V1PlayerMachineState.FATAL_ERROR) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xF016161A))
                        .border(1.dp, Color(0x55EF4444), RoundedCornerShape(14.dp))
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        tint = Color(0xFFEF4444),
                        modifier = Modifier.size(30.dp),
                    )
                    Text(
                        text = "当前所有可用线路均播放失败",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (fatalErrorCode.isNotBlank()) {
                        Text(
                            text = "错误详情：$fatalErrorCode",
                            color = Color(0xFF9CA3AF),
                            fontSize = 11.sp,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = onDiagnoseAndRetry,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF3B82F6),
                                contentColor = Color.White,
                            ),
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("测速诊断并重试", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = onSearchOtherSources,
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.White)
                            Spacer(Modifier.width(4.dp))
                            Text("搜其他源", color = Color.White, fontSize = 12.sp)
                        }
                    }
                }
            }

            // Minimalist OSD Overlay
            AnimatedVisibility(
                visible = osdVisible && !locked,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    // Top OSD Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent),
                                ),
                            )
                            .statusBarsPadding()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onClose) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = "退出播放",
                                tint = Color.White,
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            val epLabel = if (detail.item.episodesCount > 1) " · 第${episode}集" else ""
                            Text(
                                text = "${detail.item.title}$epLabel",
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = activeRoute?.shortName ?: "默认线路",
                                    color = Color(0xFF93C5FD),
                                    fontSize = 11.sp,
                                )
                            }
                        }

                        IconButton(onClick = onToggleFavorite) {
                            Icon(
                                imageVector = if (isFavorite) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder,
                                contentDescription = "收藏",
                                tint = if (isFavorite) Color(0xFF60A5FA) else Color.White,
                            )
                        }
                        onRequestPip?.let { pip ->
                            IconButton(onClick = pip) {
                                Icon(
                                    imageVector = Icons.Outlined.PictureInPictureAlt,
                                    contentDescription = "画中画",
                                    tint = Color.White,
                                )
                            }
                        }
                        IconButton(onClick = { onOpenDrawer(V1DrawerMode.SETTINGS) }) {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = "播放设置",
                                tint = Color.White,
                            )
                        }
                    }

                    // Left-Center Screen Lock Button (pure icon only, no background circle)
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 16.dp)
                            .size(44.dp)
                            .bounceClickable(pressedScale = 0.86f, haptic = true) {
                                locked = true
                                osdVisible = false
                                lockFeedbackHold = true
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = Color.Black.copy(alpha = 0.48f),
                            modifier = Modifier
                                .size(22.dp)
                                .offset(y = 1.dp),
                        )
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = "锁定屏幕",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    // Bottom OSD Bar
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                                ),
                            )
                            .navigationBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = formatDurationShort((activePosMs / 1000L).toInt()),
                                color = Color.White.copy(alpha = 0.88f),
                                fontSize = 10.sp,
                            )
                            CompactSeekBar(
                                positionMs = activePosMs,
                                bufferedMs = snapshot.bufferedMs,
                                durationMs = totalDurationMs,
                                scrubbing = scrubbing,
                                onScrub = { next ->
                                    scrubbing = true
                                    scrubTargetMs = next
                                    bumpOsd()
                                },
                                onScrubFinished = { target ->
                                    onSeekTo(target)
                                    scrubbing = false
                                    bumpOsd()
                                },
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = formatDurationShort((totalDurationMs / 1000L).toInt()),
                                color = Color.White.copy(alpha = 0.68f),
                                fontSize = 10.sp,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { onTogglePlayback(); bumpOsd() }) {
                                    Icon(
                                        imageVector = if (snapshot.playWhenReady) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                        contentDescription = if (snapshot.playWhenReady) "暂停" else "播放",
                                        tint = Color.White,
                                    )
                                }
                                if ((activeRoute?.episodes?.size ?: detail.item.episodesCount) > 1) {
                                    IconButton(onClick = { onNextEpisode(); bumpOsd() }) {
                                        Icon(
                                            imageVector = Icons.Outlined.SkipNext,
                                            contentDescription = "下一集",
                                            tint = Color.White,
                                        )
                                    }
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                val nextSpeed = SPEEDS[(SPEEDS.indexOfFirst { abs(it - snapshot.playbackSpeed) < 0.05f } + 1) % SPEEDS.size]
                                Text(
                                    text = "${snapshot.playbackSpeed}x",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { onSetSpeed(nextSpeed); bumpOsd() }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                )
                                if (hasSubtitles) {
                                    Text(
                                        text = "字幕",
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { onOpenDrawer(V1DrawerMode.SUBTITLES); bumpOsd() }
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                    )
                                }
                                Text(
                                    text = "线路",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { onOpenDrawer(V1DrawerMode.ROUTES); bumpOsd() }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                )
                                if ((activeRoute?.episodes?.size ?: 0) > 1) {
                                    Text(
                                        text = "选集",
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { onOpenDrawer(V1DrawerMode.EPISODES); bumpOsd() }
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                    )
                                }
                                IconButton(onClick = { onToggleFullscreen(); bumpOsd() }) {
                                    Icon(
                                        imageVector = if (fullscreen) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen,
                                        contentDescription = "切换全屏",
                                        tint = Color.White,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Screen Lock Unlock Button (pure icon only, holds briefly on lock for confirmation)
            AnimatedVisibility(
                visible = locked && (osdVisible || lockFeedbackHold),
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(260)),
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 16.dp),
            ) {
                val lockPopScale by animateFloatAsState(
                    targetValue = if (lockFeedbackHold) 1.12f else 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium,
                    ),
                    label = "lock_pop",
                )
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .graphicsLayer {
                            scaleX = lockPopScale
                            scaleY = lockPopScale
                        }
                        .bounceClickable(pressedScale = 0.86f, haptic = true) {
                            locked = false
                            lockFeedbackHold = false
                            bumpOsd()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.LockOpen,
                        contentDescription = null,
                        tint = Color.Black.copy(alpha = 0.48f),
                        modifier = Modifier
                            .size(22.dp)
                            .offset(y = 1.dp),
                    )
                    Icon(
                        imageVector = Icons.Outlined.LockOpen,
                        contentDescription = "解锁屏幕",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        } else if (showLoadingOverlay) {
            // PiP mode: anchor compact buffering pill at TopStart to stay clear of
            // system PiP center/bottom play-pause controls and top-right close button.
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 8.dp, top = 6.dp, end = 48.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(9.dp),
                    color = Color.White,
                    strokeWidth = 1.4.dp,
                )
                Text(
                    text = loadingPillLabel,
                    color = Color.White,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ContextDrawerSheet(
    mode: V1DrawerMode?,
    routes: List<V1MediaRoute>,
    selectedRouteId: String?,
    currentEpisode: Int,
    audioTracks: List<V1AudioTrack>,
    subtitleTracks: List<V1SubtitleTrack> = emptyList(),
    aspectMode: V1AspectMode,
    currentSpeed: Float,
    onDismiss: () -> Unit,
    onSelectRoute: (String) -> Unit,
    onSelectEpisode: (Int) -> Unit,
    onSelectAudioTrack: (Int, Int) -> Unit,
    onSelectSubtitleTrack: (Int, Int) -> Unit = { _, _ -> },
    onDisableSubtitles: () -> Unit = {},
    onOpenSubDrawer: (V1DrawerMode) -> Unit = {},
    onCycleAspect: () -> Unit,
    onSetSpeed: (Float) -> Unit,
) {
    if (mode == null) return
    val colors = LocalDualTrackColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.bgCard,
        scrimColor = skinSheetScrimColor(),
        shape = skinModalSheetShape(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = when (mode) {
                    V1DrawerMode.ROUTES -> "切换播放线路"
                    V1DrawerMode.EPISODES -> "选择剧集"
                    V1DrawerMode.AUDIO_TRACKS -> "音轨选择"
                    V1DrawerMode.SUBTITLES -> "字幕选择"
                    V1DrawerMode.SETTINGS -> "播放设置"
                },
                color = colors.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )

            when (mode) {
                V1DrawerMode.ROUTES -> {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        items(routes.distinctBy { it.routeId }, key = { it.routeId }) { route ->
                            val selected = route.routeId == selectedRouteId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) colors.accentSoft else colors.bgPanel)
                                    .border(
                                        1.dp,
                                        if (selected) colors.accentBorder else colors.borderSubtle,
                                        RoundedCornerShape(10.dp),
                                    )
                                    .clickable { onSelectRoute(route.routeId) }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    HealthDot(route.health)
                                    Column {
                                        Text(
                                            text = route.name,
                                            color = if (selected) colors.accent else colors.textPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Text(
                                            text = "${route.protocol} · ${route.latencyMs}ms · ${if (route.isOpenCircuit) "熔断中" else "健康"}",
                                            color = colors.textSecondary,
                                            fontSize = 11.sp,
                                        )
                                    }
                                }
                                if (selected) {
                                    Text("当前", color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
                V1DrawerMode.EPISODES -> {
                    val activeEpisodes = routes.firstOrNull { it.routeId == selectedRouteId }?.episodes.orEmpty()
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        activeEpisodes.forEach { ep ->
                            val active = ep.num == currentEpisode
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (active) colors.accentSoft else colors.bgPanel)
                                    .border(
                                        1.dp,
                                        if (active) colors.accentBorder else colors.borderSubtle,
                                        RoundedCornerShape(8.dp),
                                    )
                                    .clickable { onSelectEpisode(ep.num) }
                                    .padding(horizontal = 14.dp, vertical = 9.dp),
                            ) {
                                Text(
                                    text = ep.name.ifBlank { "${ep.num}" },
                                    color = if (active) colors.accent else colors.textPrimary,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
                V1DrawerMode.AUDIO_TRACKS -> {
                    if (audioTracks.isEmpty()) {
                        Text("当前媒体仅有默认音轨", color = colors.textSecondary, fontSize = 13.sp)
                    } else {
                        audioTracks.forEach { track ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (track.selected) colors.accentSoft else colors.bgPanel)
                                    .clickable { onSelectAudioTrack(track.groupIndex, track.trackIndex) }
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(track.label, color = colors.textPrimary, fontSize = 13.sp)
                                if (track.selected) {
                                    Text("当前", color = colors.accent, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
                V1DrawerMode.SUBTITLES -> {
                    val noneSelected = subtitleTracks.none { it.selected }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (noneSelected) colors.accentSoft else colors.bgPanel)
                            .clickable(onClick = onDisableSubtitles)
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "关闭字幕",
                            color = if (noneSelected) colors.accent else colors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        if (noneSelected) {
                            Text("当前", color = colors.accent, fontSize = 11.sp)
                        }
                    }
                    if (subtitleTracks.isEmpty()) {
                        Text("当前媒体未检测到内封字幕轨", color = colors.textSecondary, fontSize = 12.sp)
                    } else {
                        subtitleTracks.forEach { track ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (track.selected) colors.accentSoft else colors.bgPanel)
                                    .clickable { onSelectSubtitleTrack(track.groupIndex, track.trackIndex) }
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = track.label,
                                    color = if (track.selected) colors.accent else colors.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (track.selected) {
                                    Text("当前", color = colors.accent, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
                V1DrawerMode.SETTINGS -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.bgPanel)
                            .clickable { onOpenSubDrawer(V1DrawerMode.SUBTITLES) }
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Subtitles, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                            Text("字幕轨道", color = colors.textPrimary, fontSize = 13.sp)
                        }
                        val activeSubLabel = subtitleTracks.firstOrNull { it.selected }?.label
                            ?: if (subtitleTracks.isEmpty()) "无字幕" else "已关闭"
                        Text(activeSubLabel, color = colors.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.bgPanel)
                            .clickable { onOpenSubDrawer(V1DrawerMode.AUDIO_TRACKS) }
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Audiotrack, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                            Text("音轨选择", color = colors.textPrimary, fontSize = 13.sp)
                        }
                        val activeAudioLabel = audioTracks.firstOrNull { it.selected }?.label ?: "默认音轨"
                        Text(activeAudioLabel, color = colors.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.bgPanel)
                            .clickable(onClick = onCycleAspect)
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.AspectRatio, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                            Text("画面比例", color = colors.textPrimary, fontSize = 13.sp)
                        }
                        Text(aspectMode.label, color = colors.accent, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.bgPanel)
                            .clickable { onDismiss() }
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Audiotrack, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(18.dp))
                            Text("播放内核", color = colors.textPrimary, fontSize = 13.sp)
                        }
                        Text("Android Media3 (ExoPlayer)", color = colors.textSecondary, fontSize = 12.sp)
                    }

                    Text("播放倍速", color = colors.textSecondary, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SPEEDS.forEach { sp ->
                            val active = abs(sp - currentSpeed) < 0.05f
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (active) colors.accentSoft else colors.bgPanel)
                                    .border(
                                        1.dp,
                                        if (active) colors.accentBorder else colors.borderSubtle,
                                        RoundedCornerShape(8.dp),
                                    )
                                    .clickable { onSetSpeed(sp) }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "${sp}x",
                                    color = if (active) colors.accent else colors.textPrimary,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

private enum class GestureMode { BRIGHTNESS, VOLUME, SEEK }

private fun aspectResizeMode(mode: V1AspectMode): Int = when (mode) {
    V1AspectMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    V1AspectMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    V1AspectMode.RATIO_16_9 -> AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH
    V1AspectMode.RATIO_4_3 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
}

private tailrec fun findActivityWindow(context: Context): Window? = when (context) {
    is Activity -> context.window
    is ContextWrapper -> findActivityWindow(context.baseContext)
    else -> null
}

private fun currentWindowBrightness(window: Window?): Float {
    val raw = window?.attributes?.screenBrightness ?: -1f
    return if (raw in 0.05f..1.0f) raw else 0.7f
}

private fun formatTransferSpeed(bytesPerSec: Long): String = when {
    bytesPerSec >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB/s", bytesPerSec / (1024.0 * 1024.0))
    bytesPerSec >= 1024L -> "${bytesPerSec / 1024L} KB/s"
    else -> ""
}

@Composable
private fun CompactSeekBar(
    positionMs: Long,
    bufferedMs: Long,
    durationMs: Long,
    scrubbing: Boolean,
    onScrub: (Long) -> Unit,
    onScrubFinished: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeDur = durationMs.coerceAtLeast(1L).toFloat()
    val playFraction = (positionMs.coerceIn(0L, durationMs).toFloat() / safeDur).coerceIn(0f, 1f)
    val bufFraction = (bufferedMs.coerceIn(0L, durationMs).toFloat() / safeDur).coerceIn(playFraction, 1f)
    var dragMs by remember { mutableLongStateOf(positionMs) }

    Box(
        modifier = modifier
            .height(40.dp)
            .pointerInput(durationMs) {
                detectTapGestures { offset ->
                    if (size.width > 0) {
                        val frac = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        val target = (frac * durationMs.toFloat()).toLong().coerceIn(0L, durationMs)
                        onScrubFinished(target)
                    }
                }
            }
            .pointerInput(durationMs) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        if (size.width > 0) {
                            val frac = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            dragMs = (frac * durationMs.toFloat()).toLong().coerceIn(0L, durationMs)
                            onScrub(dragMs)
                        }
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        if (size.width > 0) {
                            val frac = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                            dragMs = (frac * durationMs.toFloat()).toLong().coerceIn(0L, durationMs)
                            onScrub(dragMs)
                        }
                    },
                    onDragEnd = { onScrubFinished(dragMs) },
                    onDragCancel = { onScrubFinished(dragMs) },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (scrubbing) 10.dp else 8.dp),
        ) {
            val trackH = if (scrubbing) 3.5.dp.toPx() else 2.2.dp.toPx()
            val y = size.height / 2f
            val thumbR = if (scrubbing) 5.5.dp.toPx() else 3.8.dp.toPx()
            drawLine(
                color = Color.White.copy(alpha = 0.22f),
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = trackH,
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
            if (bufFraction > 0f) {
                drawLine(
                    color = Color.White.copy(alpha = 0.36f),
                    start = Offset(0f, y),
                    end = Offset(size.width * bufFraction, y),
                    strokeWidth = trackH,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }
            val playX = size.width * playFraction
            if (playFraction > 0f) {
                drawLine(
                    color = Color(0xFF93C5FD),
                    start = Offset(0f, y),
                    end = Offset(playX, y),
                    strokeWidth = trackH,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }
            drawCircle(
                color = Color.White.copy(alpha = if (scrubbing) 1f else 0.9f),
                radius = thumbR,
                center = Offset(playX, y),
            )
        }
    }
}


private enum class SideHudKind { BRIGHTNESS, VOLUME }

@Composable
private fun SleekSideSliderHud(
    kind: SideHudKind,
    value: Float,
) {
    val clamped = value.coerceIn(0f, 1f)
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color.Black.copy(alpha = 0.44f))
            .padding(horizontal = 7.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        androidx.compose.foundation.Canvas(modifier = Modifier.size(14.dp)) {
            val c = Offset(size.width / 2f, size.height / 2f)
            if (kind == SideHudKind.BRIGHTNESS) {
                val coreR = size.minDimension * 0.22f
                drawCircle(color = Color.White, radius = coreR, center = c)
                val inner = size.minDimension * 0.34f
                val outer = size.minDimension * 0.48f
                for (i in 0 until 8) {
                    val rad = Math.toRadians(i * 45.0)
                    val dx = kotlin.math.cos(rad).toFloat()
                    val dy = kotlin.math.sin(rad).toFloat()
                    drawLine(
                        color = Color.White,
                        start = Offset(c.x + dx * inner, c.y + dy * inner),
                        end = Offset(c.x + dx * outer, c.y + dy * outer),
                        strokeWidth = 1.4.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            } else {
                val w = size.width
                val h = size.height
                val body = Path().apply {
                    moveTo(w * 0.14f, h * 0.36f)
                    lineTo(w * 0.36f, h * 0.36f)
                    lineTo(w * 0.62f, h * 0.16f)
                    lineTo(w * 0.62f, h * 0.84f)
                    lineTo(w * 0.36f, h * 0.64f)
                    lineTo(w * 0.14f, h * 0.64f)
                    close()
                }
                drawPath(path = body, color = Color.White)
                if (clamped > 0.01f) {
                    drawArc(
                        color = Color.White,
                        startAngle = -45f,
                        sweepAngle = 90f,
                        useCenter = false,
                        topLeft = Offset(w * 0.56f, h * 0.28f),
                        size = Size(w * 0.34f, h * 0.44f),
                        style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .width(4.dp)
                .height(104.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color.White.copy(alpha = 0.24f)),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(clamped)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.White),
            )
        }
        Text(
            text = "${(clamped * 100).roundToInt()}%",
            color = Color.White.copy(alpha = 0.92f),
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
internal fun SleekCenterPlayPauseIcon(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    androidx.compose.foundation.Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val shadowOffsetY = 1.8.dp.toPx()
        val shadowColor = Color.Black.copy(alpha = 0.36f)
        if (isPlaying) {
            val barW = w * 0.22f
            val barH = h * 0.64f
            val gap = w * 0.16f
            val top = (h - barH) / 2f
            val left1 = (w - barW * 2f - gap) / 2f
            val left2 = left1 + barW + gap
            val r = CornerRadius(barW * 0.48f, barW * 0.48f)
            drawRoundRect(
                color = shadowColor,
                topLeft = Offset(left1, top + shadowOffsetY),
                size = Size(barW, barH),
                cornerRadius = r,
            )
            drawRoundRect(
                color = shadowColor,
                topLeft = Offset(left2, top + shadowOffsetY),
                size = Size(barW, barH),
                cornerRadius = r,
            )
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(left1, top),
                size = Size(barW, barH),
                cornerRadius = r,
            )
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(left2, top),
                size = Size(barW, barH),
                cornerRadius = r,
            )
        } else {
            val strokeW = w * 0.10f
            val left = w * 0.28f
            val right = w * 0.80f
            val top = h * 0.20f
            val bottom = h * 0.80f
            val midY = h * 0.50f
            val shadowPath = Path().apply {
                moveTo(left, top + shadowOffsetY)
                lineTo(right, midY + shadowOffsetY)
                lineTo(left, bottom + shadowOffsetY)
                close()
            }
            val triPath = Path().apply {
                moveTo(left, top)
                lineTo(right, midY)
                lineTo(left, bottom)
                close()
            }
            drawPath(path = shadowPath, color = shadowColor)
            drawPath(
                path = shadowPath,
                color = shadowColor,
                style = Stroke(width = strokeW, join = StrokeJoin.Round, cap = StrokeCap.Round),
            )
            drawPath(path = triPath, color = Color.White)
            drawPath(
                path = triPath,
                color = Color.White,
                style = Stroke(width = strokeW, join = StrokeJoin.Round, cap = StrokeCap.Round),
            )
        }
    }
}

@Composable
internal fun InAppFloatingMiniPlayer(
    player: ExoPlayer,
    snapshot: PlayerSnapshot,
    playerState: V1PlayerMachineState,
    aspectMode: V1AspectMode,
    onExpand: () -> Unit,
    onTogglePlayback: () -> Unit,
    onClose: () -> Unit,
) {
    val density = LocalDensity.current
    var controlsVisible by remember { mutableStateOf(true) }
    var controlsSeq by remember { mutableIntStateOf(0) }
    var appeared by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        appeared = true
    }

    LaunchedEffect(controlsVisible, controlsSeq, snapshot.playWhenReady) {
        if (controlsVisible && snapshot.playWhenReady) {
            delay(2600L)
            controlsVisible = false
        }
    }

    val enterScale by animateFloatAsState(
        targetValue = if (appeared) 1f else 0.78f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "mini_enter_scale",
    )
    val enterAlpha by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "mini_enter_alpha",
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val marginPx = with(density) { 12.dp.toPx() }
        val topSafePx = with(density) { 48.dp.toPx() }
        val bottomSafePx = with(density) { 84.dp.toPx() }
        val maxAllowedWidthDp = (maxWidth.value - 24f).coerceIn(220f, 340f)
        val minAllowedWidthDp = 152f

        var targetWidthDp by remember { mutableFloatStateOf(212f.coerceAtMost(maxAllowedWidthDp)) }
        val animatedWidthDp by animateDpAsState(
            targetValue = targetWidthDp.coerceIn(minAllowedWidthDp, maxAllowedWidthDp).dp,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
            label = "mini_width",
        )
        val animatedHeightDp = animatedWidthDp * (9f / 16f)

        val miniWPx = with(density) { animatedWidthDp.toPx() }
        val miniHPx = with(density) { animatedHeightDp.toPx() }
        val maxX = (constraints.maxWidth - miniWPx - marginPx).coerceAtLeast(marginPx)
        val maxY = (constraints.maxHeight - miniHPx - bottomSafePx).coerceAtLeast(topSafePx)

        var offsetX by remember(constraints.maxWidth) { mutableFloatStateOf(maxX) }
        var offsetY by remember(constraints.maxHeight) { mutableFloatStateOf(maxY) }
        val clampedX = offsetX.coerceIn(marginPx, maxX)
        val clampedY = offsetY.coerceIn(topSafePx, maxY)

        Box(
            modifier = Modifier
                .offset { IntOffset(clampedX.roundToInt(), clampedY.roundToInt()) }
                .width(animatedWidthDp)
                .height(animatedHeightDp)
                .graphicsLayer {
                    scaleX = enterScale
                    scaleY = enterScale
                    alpha = enterAlpha
                }
                .shadow(14.dp, RoundedCornerShape(12.dp))
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black)
                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(12.dp))
                .pointerInput(maxX, maxY, maxAllowedWidthDp) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        if (zoom != 1f) {
                            targetWidthDp = (targetWidthDp * zoom).coerceIn(minAllowedWidthDp, maxAllowedWidthDp)
                        }
                        offsetX = (offsetX + pan.x).coerceIn(marginPx, maxX)
                        offsetY = (offsetY + pan.y).coerceIn(topSafePx, maxY)
                    }
                }
                .pointerInput(maxAllowedWidthDp) {
                    detectTapGestures(
                        onTap = {
                            controlsVisible = !controlsVisible
                            if (controlsVisible) controlsSeq += 1
                        },
                        onDoubleTap = {
                            val compact = 208f.coerceAtMost(maxAllowedWidthDp)
                            val expanded = 304f.coerceAtMost(maxAllowedWidthDp)
                            targetWidthDp = if (targetWidthDp < (compact + expanded) / 2f) expanded else compact
                        },
                    )
                },
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        keepScreenOn = true
                        setShutterBackgroundColor(AndroidColor.BLACK)
                        this.player = player
                        resizeMode = aspectResizeMode(aspectMode)
                    }
                },
                update = { view ->
                    if (view.player !== player) view.player = player
                    view.resizeMode = aspectResizeMode(aspectMode)
                },
                onRelease = { it.player = null },
            )

            val isBuffering = playerState in setOf(
                V1PlayerMachineState.PREPARING,
                V1PlayerMachineState.BUFFERING,
                V1PlayerMachineState.SOURCE_SWITCHING,
            )
            if (isBuffering) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(22.dp),
                    color = Color.White,
                    strokeWidth = 2.dp,
                )
            }

            AnimatedVisibility(
                visible = controlsVisible,
                enter = fadeIn(tween(120)),
                exit = fadeOut(tween(180)),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.28f)),
                ) {
                    // Top-left Close
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(4.dp)
                            .size(28.dp)
                            .bounceClickable(pressedScale = 0.86f, haptic = true) { onClose() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "关闭浮窗",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                    }

                    // Top-right Expand back to full player
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                            .size(28.dp)
                            .bounceClickable(pressedScale = 0.86f, haptic = true) { onExpand() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Fullscreen,
                            contentDescription = "还原全屏",
                            tint = Color.White,
                            modifier = Modifier.size(17.dp),
                        )
                    }

                    // Center Play/Pause
                    if (!isBuffering) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(38.dp)
                                .bounceClickable(pressedScale = 0.86f, haptic = true) {
                                    onTogglePlayback()
                                    controlsSeq += 1
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            SleekCenterPlayPauseIcon(
                                isPlaying = snapshot.playWhenReady,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }
            }

            // Ultra-thin bottom playback progress bar
            val progressFraction = if (snapshot.durationMs > 0L) {
                (snapshot.positionMs.toFloat() / snapshot.durationMs.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(Color.White.copy(alpha = 0.22f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progressFraction)
                        .fillMaxHeight()
                        .background(Color(0xFF93C5FD)),
                )
            }
        }
    }
}
