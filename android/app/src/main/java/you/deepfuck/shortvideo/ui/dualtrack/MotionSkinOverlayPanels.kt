package you.deepfuck.shortvideo.ui.dualtrack

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import you.deepfuck.shortvideo.data.V1MediaSource

@Immutable
internal data class MotionOverlayCategoryItem(
    val id: String,
    val name: String,
    val selected: Boolean,
)

/**
 * Signed progress state for the symmetric floating frosted-glass overlay panels:
 * - `-1f` = Right Category Panel fully open
 * - `0f`  = Closed
 * - `+1f` = Left Source Panel fully open
 */
@Stable
internal class MotionOverlayState(
    private val scope: CoroutineScope,
    private val skin: MotionSkinConfig,
) {
    val progressAnim = Animatable(0f)

    val signedProgress: Float
        get() = progressAnim.value

    val leftProgress: Float
        get() = signedProgress.coerceIn(0f, 1f)

    val rightProgress: Float
        get() = (-signedProgress).coerceIn(0f, 1f)

    val absProgress: Float
        get() = abs(signedProgress).coerceIn(0f, 1f)

    val isOpen: Boolean
        get() = absProgress > 0.01f

    fun openLeft() {
        scope.launch {
            progressAnim.animateTo(
                targetValue = 1f,
                animationSpec = DualTrackMotion.DrawerSnapSpring,
            )
        }
    }

    fun openRight() {
        scope.launch {
            progressAnim.animateTo(
                targetValue = -1f,
                animationSpec = DualTrackMotion.DrawerSnapSpring,
            )
        }
    }

    fun close() {
        scope.launch {
            progressAnim.animateTo(
                targetValue = 0f,
                animationSpec = DualTrackMotion.DrawerSnapSpring,
            )
        }
    }

    fun snapByDelta(deltaFraction: Float, allowLeft: Boolean, allowRight: Boolean) {
        val raw = progressAnim.value + deltaFraction
        val target = when {
            allowLeft && raw > 1f -> {
                val excess = (raw - 1f).coerceAtMost(0.45f)
                1f + kotlin.math.sqrt(excess) * 0.14f
            }
            allowRight && raw < -1f -> {
                val excess = (-1f - raw).coerceAtMost(0.45f)
                -1f - kotlin.math.sqrt(excess) * 0.14f
            }
            else -> {
                val minVal = if (allowRight) -1f else 0f
                val maxVal = if (allowLeft) 1f else 0f
                raw.coerceIn(minVal, maxVal)
            }
        }
        scope.launch {
            progressAnim.snapTo(target)
        }
    }

    fun settle(velocityPxPerSec: Float) {
        val current = progressAnim.value
        val projected = current + (velocityPxPerSec / 1800f) * 0.35f
        val target = when {
            current > 0f -> {
                if (current >= 1f || velocityPxPerSec > 520f || (velocityPxPerSec > -420f && projected >= 0.32f)) 1f else 0f
            }
            current < 0f -> {
                if (current <= -1f || velocityPxPerSec < -520f || (velocityPxPerSec < 420f && projected <= -0.32f)) -1f else 0f
            }
            else -> 0f
        }
        scope.launch {
            progressAnim.animateTo(
                targetValue = target,
                animationSpec = DualTrackMotion.DrawerSnapSpring,
            )
        }
    }
}

@Composable
internal fun rememberMotionOverlayState(): MotionOverlayState {
    val scope = rememberCoroutineScope()
    val skin = LocalMotionSkin.current
    return remember(scope, skin) { MotionOverlayState(scope = scope, skin = skin) }
}

/**
 * In-place blur for the base home container when an overlay panel is open.
 * - Home screen NEVER translates, scales, or rounds corners.
 * - API 31+ applies GPU-accelerated Modifier.blur(0 -> 16.dp).
 * - API 30 and below gracefully skips blur and relies solely on the smooth dark scrim.
 */
internal fun Modifier.skinHomeOverlayBlur(
    progress: Float,
    skin: MotionSkinConfig,
): Modifier {
    if (!skin.enabled || !skin.supportsLiveBlur || progress <= 0.002f) return this
    val radius = skin.overlayBlurRadiusDp * progress.coerceIn(0f, 1f)
    return if (radius > 0.2.dp) {
        this.blur(radius = radius, edgeTreatment = BlurredEdgeTreatment.Unbounded)
    } else {
        this
    }
}

/**
 * Symmetric horizontal swipe detector for opening/closing left (sources) & right (categories) panels.
 * - Preserves 30dp left/right edge guard zones so Android full-screen back gestures are never stolen.
 * - Strict direction lock (|dx| > |dy| * 1.35f) prevents accidental triggers during vertical scroll.
 * - Respects child horizontal scrollers (HorizontalPager / LazyRow) by checking !change.isConsumed.
 */
internal fun Modifier.skinOverlaySwipeGesture(
    state: MotionOverlayState,
    enabled: Boolean,
    allowRightPanel: Boolean,
): Modifier = if (!enabled) {
    this
} else {
    this.pointerInput(state, allowRightPanel) {
        val edgeGuardPx = 30.dp.toPx()
        val touchSlop = viewConfiguration.touchSlop
        val dragRangePx = (size.width * 0.65f).coerceAtLeast(200f)

        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val startX = down.position.x
            // Protect system edge-back gesture zones (28-32dp) when panel is closed
            if (!state.isOpen && (startX < edgeGuardPx || startX > size.width - edgeGuardPx)) {
                return@awaitEachGesture
            }

            val velocityTracker = VelocityTracker()
            velocityTracker.addPosition(down.uptimeMillis, down.position)

            var totalDx = 0f
            var totalDy = 0f
            var draggingOverlay = false
            var aborted = false
            var dragDirectionSign = 0 // +1 = left panel, -1 = right panel

            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    if (draggingOverlay) {
                        val velX = velocityTracker.calculateVelocity().x
                        state.settle(velX)
                    }
                    break
                }

                // If a child HorizontalPager / LazyRow already consumed the drag, yield immediately
                if (!draggingOverlay && change.isConsumed) {
                    aborted = true
                    break
                }

                val delta = change.positionChange()
                totalDx += delta.x
                totalDy += delta.y
                velocityTracker.addPosition(change.uptimeMillis, change.position)

                if (!draggingOverlay) {
                    val absDx = abs(totalDx)
                    val absDy = abs(totalDy)
                    if (absDy > touchSlop && absDy >= absDx) {
                        aborted = true
                        break
                    }
                    if (absDx > touchSlop && absDx > absDy * 1.35f) {
                        val current = state.signedProgress
                        val wantsLeft = (current > 0f) || (current == 0f && totalDx > 0f)
                        val wantsRight = (current < 0f) || (current == 0f && totalDx < 0f && allowRightPanel)
                        if (wantsLeft || wantsRight) {
                            draggingOverlay = true
                            dragDirectionSign = if (wantsLeft) 1 else -1
                            change.consume()
                        } else {
                            aborted = true
                            break
                        }
                    }
                }

                if (draggingOverlay) {
                    change.consume()
                    val allowLeft = dragDirectionSign > 0
                    val allowRight = dragDirectionSign < 0 && allowRightPanel
                    state.snapByDelta(
                        deltaFraction = delta.x / dragRangePx,
                        allowLeft = allowLeft,
                        allowRight = allowRight,
                    )
                }
            }

            if (aborted && state.isOpen && state.absProgress < 0.99f) {
                state.settle(0f)
            }
        }
    }
}

/**
 * Overlay container holding:
 * 1) Smooth dim scrim (with tap-to-close)
 * 2) Left floating frosted-glass Source Panel (72% width, compact 2-column grouped tiles)
 * 3) Right floating frosted-glass Category Panel (58% width, vertical channel list)
 */
@Composable
internal fun MotionSkinOverlayPanelsHost(
    state: MotionOverlayState,
    sources: List<V1MediaSource>,
    selectedSourceId: String?,
    sourceTitle: String,
    categories: List<MotionOverlayCategoryItem>,
    onSelectSource: (String?) -> Unit,
    onSelectCategory: (MotionOverlayCategoryItem) -> Unit,
) {
    val skin = LocalMotionSkin.current
    val colors = LocalDualTrackColors.current
    val absProgress = state.absProgress
    if (!skin.enabled || absProgress <= 0.002f) return

    val density = LocalDensity.current
    val scrimAlpha = if (skin.supportsLiveBlur) {
        skin.scrimMaxAlpha * absProgress
    } else {
        (skin.scrimMaxAlpha + 0.14f).coerceAtMost(0.74f) * absProgress
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val screenWidthPx = with(density) { maxWidth.toPx() }

        // Dim Scrim Backdrop (tapping blank area collapses panel immediately)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = scrimAlpha))
                .pointerInput(state) {
                    detectTapGestures { state.close() }
                },
        )

        val panelShape = RoundedCornerShape(20.dp)
        val glassBg = if (colors.isDark) {
            colors.bgGlass.copy(alpha = 0.86f)
        } else {
            colors.bgGlass.copy(alpha = 0.92f)
        }
        val glassBorder = if (colors.isDark) {
            Color.White.copy(alpha = 0.12f)
        } else {
            colors.borderSubtle.copy(alpha = 0.95f)
        }

        // Left Floating Panel: Subscription Sources (72% width)
        val leftProgress = state.leftProgress
        if (leftProgress > 0.002f) {
            val leftWidthPx = screenWidthPx * skin.leftPanelWidthFraction + with(density) { (skin.panelMargin * 2).toPx() }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxWidth(skin.leftPanelWidthFraction)
                    .fillMaxHeight()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(skin.panelMargin)
                    .graphicsLayer {
                        translationX = -leftWidthPx * (1f - leftProgress)
                        alpha = (leftProgress * 1.15f).coerceIn(0f, 1f)
                    }
                    .shadow(skin.panelElevation, panelShape, clip = false)
                    .clip(panelShape)
                    .background(glassBg)
                    .border(1.dp, glassBorder, panelShape),
            ) {
                SourcesOverlayPanelContent(
                    sources = sources,
                    selectedSourceId = selectedSourceId,
                    onSelectSource = { sourceId ->
                        state.close()
                        onSelectSource(sourceId)
                    },
                    onClose = { state.close() },
                )
            }
        }

        // Right Floating Panel: Sub-Categories / Channels (58% width)
        val rightProgress = state.rightProgress
        if (rightProgress > 0.002f) {
            val rightWidthPx = screenWidthPx * skin.rightPanelWidthFraction + with(density) { (skin.panelMargin * 2).toPx() }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxWidth(skin.rightPanelWidthFraction)
                    .fillMaxHeight()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(skin.panelMargin)
                    .graphicsLayer {
                        translationX = rightWidthPx * (1f - rightProgress)
                        alpha = (rightProgress * 1.15f).coerceIn(0f, 1f)
                    }
                    .shadow(skin.panelElevation, panelShape, clip = false)
                    .clip(panelShape)
                    .background(glassBg)
                    .border(1.dp, glassBorder, panelShape),
            ) {
                CategoriesOverlayPanelContent(
                    sourceTitle = sourceTitle,
                    categories = categories,
                    onSelectCategory = { cat ->
                        state.close()
                        onSelectCategory(cat)
                    },
                    onClose = { state.close() },
                )
            }
        }
    }
}

@Composable
private fun SourcesOverlayPanelContent(
    sources: List<V1MediaSource>,
    selectedSourceId: String?,
    onSelectSource: (String?) -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    val enabledSources = remember(sources) { sources.filter { it.enabled } }
    val wallSources = remember(enabledSources) { enabledSources.filter { it.layout != "feed" && it.layout != "live" } }
    val feedSources = remember(enabledSources) { enabledSources.filter { it.layout == "feed" } }
    val liveSources = remember(enabledSources) { enabledSources.filter { it.layout == "live" } }

    Column(modifier = Modifier.fillMaxSize()) {
        // Panel Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BrandEDotLogo(modifier = Modifier.size(20.dp))
                Text(
                    text = "订阅源",
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "${enabledSources.size}",
                    color = colors.textTertiary,
                    fontSize = 12.sp,
                )
            }
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .skinBounceClickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "关闭片源面板",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.7f))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Group 1: 影视墙 (includes 全部聚合 as first tile)
            item(key = "group_wall_header") {
                OverlayGroupHeader(title = "影视墙", count = wallSources.size + 1)
            }
            val wallTiles: List<V1MediaSource?> = listOf(null) + wallSources
            items(
                items = wallTiles.chunked(2),
                key = { row -> "wall_${row.joinToString("_") { it?.id ?: "all" }}" },
            ) { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    pair.forEach { src ->
                        val selected = if (src == null) selectedSourceId == null else selectedSourceId == src.id
                        val dotColor = when {
                            src == null -> colors.accent
                            src.provider == "alist" || src.provider == "openlist" -> colors.accent
                            src.provider == "emby" -> colors.warn
                            else -> colors.ok
                        }
                        SourceCompactTile(
                            name = src?.name ?: "全部聚合",
                            dotColor = dotColor,
                            selected = selected,
                            onClick = { onSelectSource(src?.id) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (pair.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }

            // Group 2: 短视频流
            if (feedSources.isNotEmpty()) {
                item(key = "group_feed_header") {
                    Spacer(Modifier.height(2.dp))
                    OverlayGroupHeader(title = "短视频流", count = feedSources.size)
                }
                items(
                    items = feedSources.chunked(2),
                    key = { row -> "feed_${row.joinToString("_") { it.id }}" },
                ) { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        pair.forEach { src ->
                            val selected = selectedSourceId == src.id
                            SourceCompactTile(
                                name = src.name,
                                dotColor = colors.accent,
                                selected = selected,
                                onClick = { onSelectSource(src.id) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (pair.size == 1) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }

            // Group 3: 纯净直播
            if (liveSources.isNotEmpty()) {
                item(key = "group_live_header") {
                    Spacer(Modifier.height(2.dp))
                    OverlayGroupHeader(title = "纯净直播", count = liveSources.size)
                }
                items(
                    items = liveSources.chunked(2),
                    key = { row -> "live_${row.joinToString("_") { it.id }}" },
                ) { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        pair.forEach { src ->
                            val selected = selectedSourceId == src.id
                            SourceCompactTile(
                                name = src.name,
                                dotColor = colors.ok,
                                selected = selected,
                                onClick = { onSelectSource(src.id) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (pair.size == 1) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayGroupHeader(
    title: String,
    count: Int,
) {
    val colors = LocalDualTrackColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            color = colors.textTertiary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = "$count",
            color = colors.textTertiary.copy(alpha = 0.7f),
            fontSize = 10.sp,
        )
    }
}

@Composable
private fun SourceCompactTile(
    name: String,
    dotColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalDualTrackColors.current
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .height(38.dp)
            .clip(shape)
            .background(if (selected) colors.accentSoft else colors.bgPanel.copy(alpha = 0.72f))
            .border(
                width = if (selected) 1.dp else 0.7.dp,
                color = if (selected) colors.accentBorder else colors.borderSubtle.copy(alpha = 0.75f),
                shape = shape,
            )
            .skinBounceClickable(haptic = true, onClick = onClick)
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(if (selected) colors.accent else dotColor.copy(alpha = 0.85f)),
        )
        Text(
            text = name,
            color = if (selected) colors.accent else colors.textPrimary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun CategoriesOverlayPanelContent(
    sourceTitle: String,
    categories: List<MotionOverlayCategoryItem>,
    onSelectCategory: (MotionOverlayCategoryItem) -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalDualTrackColors.current
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "栏目分类",
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (sourceTitle.isNotBlank()) {
                    Text(
                        text = sourceTitle,
                        color = colors.textTertiary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .skinBounceClickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "关闭栏目面板",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.7f))

        if (categories.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "当前片源暂无子栏目",
                    color = colors.textTertiary,
                    fontSize = 12.sp,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(
                    items = categories,
                    key = { "${it.id}:${it.name}" },
                ) { cat ->
                    val shape = RoundedCornerShape(10.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp)
                            .clip(shape)
                            .background(if (cat.selected) colors.accentSoft else Color.Transparent)
                            .border(
                                width = if (cat.selected) 1.dp else 0.dp,
                                color = if (cat.selected) colors.accentBorder else Color.Transparent,
                                shape = shape,
                            )
                            .skinBounceClickable(haptic = true) { onSelectCategory(cat) }
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(16.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (cat.selected) colors.accent else Color.Transparent),
                        )
                        Text(
                            text = cat.name,
                            color = if (cat.selected) colors.accent else colors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = if (cat.selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (cat.selected) {
                            Icon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
