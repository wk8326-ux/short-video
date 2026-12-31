package you.deepfuck.shortvideo.ui.dualtrack

import android.os.Build
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Immutable
data class MotionSkinConfig(
    val enabled: Boolean,
    val buttonPressScale: Float = 0.96f,
    val cardPressScale: Float = 0.96f,
    val pressDurationMs: Int = 90,
    val bounceDampingRatio: Float = 0.52f,
    val bounceStiffness: Float = 620f,
    val expandDurationMs: Int = 240,
    val collapseDurationMs: Int = 170,
    val tabSwitchDurationMs: Int = 200,
    val playerCurtainDurationMs: Int = 420,
    val overlayBlurRadiusDp: Dp = 16.dp,
    val scrimMaxAlpha: Float = 0.54f,
    val panelElevation: Dp = 14.dp,
    val panelMargin: Dp = 10.dp,
    val leftPanelWidthFraction: Float = 0.72f,
    val rightPanelWidthFraction: Float = 0.58f,
    val edgeGuardWidthDp: Dp = 30.dp,
    val supportsLiveBlur: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
) {
    companion object {
        val Default = MotionSkinConfig(enabled = false)
        val Motion = MotionSkinConfig(enabled = true)
    }
}

val LocalMotionSkin = staticCompositionLocalOf { MotionSkinConfig.Default }

/**
 * Coordinates shared-element source bounds across Catalog/Detail/Player screens
 * without coupling view models to Compose layout coordinates.
 */
@Stable
internal class MotionTransitionCoordinator {
    var detailOriginBounds by mutableStateOf<Rect?>(null)
    var playCapsuleBounds by mutableStateOf<Rect?>(null)
}

internal val LocalMotionTransitionCoordinator = staticCompositionLocalOf { MotionTransitionCoordinator() }

internal object DualTrackMotion {
    /** Deliberate, graceful turn curve so the user catches the motion when focus returns to top-left */
    val LogoPowerEasing = CubicBezierEasing(0.22f, 0.92f, 0.28f, 1f)
    const val LOGO_TURN_DURATION_MS = 1400
    const val LOGO_TURN_DELAY_MS = 140L

    /** High-damping fluid curve for capsule morph & shared-element container expansion */
    val FluidMorphEasing = CubicBezierEasing(0.18f, 0.94f, 0.24f, 1f)

    /** Subtle physical overshoot rebound on button release (0.96 -> ~1.03 -> 1.0) */
    val TactileReboundSpring = spring<Float>(
        dampingRatio = 0.52f,
        stiffness = 620f,
    )

    /** Elastic upward slide spring for staggered waterfall cards */
    val WaterfallSpring = spring<Float>(
        dampingRatio = 0.68f,
        stiffness = 380f,
    )

    /** Damped spring for rubber-band & velocity-snap drawers */
    val DrawerSnapSpring = spring<Float>(
        dampingRatio = 0.78f,
        stiffness = 420f,
    )

    val MicroBounceSpring = spring<Float>(
        dampingRatio = 0.56f,
        stiffness = 640f,
    )

    val SpatialSpring = spring<Float>(
        dampingRatio = 0.85f,
        stiffness = 460f,
    )

    fun skinBounceSpring(skin: MotionSkinConfig) = spring<Float>(
        dampingRatio = skin.bounceDampingRatio,
        stiffness = skin.bounceStiffness,
    )
}

/**
 * Draws a subtle deep inset shadow along the top & inner edges while a button is physically compressed.
 */
private fun Modifier.tactileInsetShadow(
    pressFraction: Float,
    isDark: Boolean,
): Modifier = if (pressFraction <= 0.01f) {
    this
} else {
    this.drawWithContent {
        drawContent()
        val topAlpha = (if (isDark) 0.44f else 0.22f) * pressFraction
        val edgeAlpha = (if (isDark) 0.24f else 0.12f) * pressFraction
        val depthPx = (7.dp.toPx()).coerceAtMost(size.height * 0.35f)
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Black.copy(alpha = topAlpha), Color.Transparent),
                startY = 0f,
                endY = depthPx,
            ),
        )
        drawRect(
            color = Color.Black.copy(alpha = edgeAlpha * 0.5f),
        )
    }
}

internal fun Modifier.bounceClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.96f,
    haptic: Boolean = false,
    onClick: () -> Unit,
): Modifier = composed {
    val colors = LocalDualTrackColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val haptics = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = if (pressed) {
            tween(durationMillis = 85, easing = FastOutSlowInEasing)
        } else {
            DualTrackMotion.TactileReboundSpring
        },
        label = "bounce_press_scale",
    )
    val pressFraction by animateFloatAsState(
        targetValue = if (pressed && enabled) 1f else 0f,
        animationSpec = tween(durationMillis = 90),
        label = "bounce_press_shadow",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .tactileInsetShadow(pressFraction = pressFraction, isDark = colors.isDark)
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = {
                if (haptic) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                onClick()
            },
        )
}

/**
 * Unified Motion Skin wrapper #1: Elastic 0.96 tactile compression + deep inset shadow + subtle overshoot rebound.
 * In Default skin, degrades directly to plain clickable() with zero extra animation state or layer overhead.
 */
internal fun Modifier.skinBounceClickable(
    enabled: Boolean = true,
    isCard: Boolean = false,
    haptic: Boolean = false,
    onClick: () -> Unit,
): Modifier = composed {
    val skin = LocalMotionSkin.current
    if (!skin.enabled) {
        return@composed this.clickable(enabled = enabled, onClick = onClick)
    }
    val colors = LocalDualTrackColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val haptics = LocalHapticFeedback.current
    val targetScale = if (pressed && enabled) {
        if (isCard) skin.cardPressScale else skin.buttonPressScale
    } else {
        1f
    }
    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = if (pressed) {
            tween(durationMillis = skin.pressDurationMs, easing = FastOutSlowInEasing)
        } else {
            DualTrackMotion.skinBounceSpring(skin)
        },
        label = "skin_bounce_press_scale",
    )
    val pressFraction by animateFloatAsState(
        targetValue = if (pressed && enabled) 1f else 0f,
        animationSpec = tween(durationMillis = skin.pressDurationMs),
        label = "skin_bounce_inset_shadow",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .tactileInsetShadow(pressFraction = pressFraction, isDark = colors.isDark)
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = {
                if (haptic) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                onClick()
            },
        )
}

/**
 * Unified Motion Skin wrapper #4: Physical Spring Staggered Waterfall entrance.
 * Each card slides upward with subtle elastic overshoot on entrance; zero overhead in Default skin.
 */
internal fun Modifier.skinWaterfallStagger(
    index: Int,
    resetKey: Any? = Unit,
): Modifier = composed {
    val skin = LocalMotionSkin.current
    if (!skin.enabled) return@composed this
    val density = LocalDensity.current
    val initialOffsetPx = with(density) { 26.dp.toPx() }
    val progress = remember(resetKey) { Animatable(0f) }
    val alphaAnim = remember(resetKey) { Animatable(0f) }
    LaunchedEffect(resetKey) {
        val staggerMs = (index.coerceIn(0, 11) * 36L)
        if (staggerMs > 0L) delay(staggerMs)
        launch {
            alphaAnim.animateTo(1f, animationSpec = tween(durationMillis = 210, easing = FastOutSlowInEasing))
        }
        progress.animateTo(1f, animationSpec = DualTrackMotion.WaterfallSpring)
    }
    this.graphicsLayer {
        val p = progress.value
        translationY = initialOffsetPx * (1f - p)
        val sc = 0.955f + 0.045f * p
        scaleX = sc
        scaleY = sc
        alpha = alphaAnim.value.coerceIn(0f, 1f)
    }
}

/**
 * Unified Motion Skin wrapper #2: Smooth content expansion (e.g. synopsis fold/unfold).
 * No-op in Default skin for zero extra layout measurement cost.
 */
internal fun Modifier.skinExpandContent(): Modifier = composed {
    val skin = LocalMotionSkin.current
    if (!skin.enabled) {
        this
    } else {
        this.animateContentSize(
            animationSpec = tween(
                durationMillis = skin.expandDurationMs,
                easing = FastOutSlowInEasing,
            ),
        )
    }
}

/**
 * Unified Motion Skin wrapper #3: Damped Rubber-Band Velocity-Snap Bottom Sheet.
 * - In Default skin: delegates directly to standard Material3 ModalBottomSheet.
 * - In Motion skin: supports real-time vertical drag, non-linear rubber-band resistance past the top edge,
 *   and velocity-projected snapping across Expanded / Half / Closed anchors.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SkinDampedBottomSheet(
    onDismissRequest: () -> Unit,
    allowHalfAnchor: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val skin = LocalMotionSkin.current
    val colors = LocalDualTrackColors.current
    if (!skin.enabled) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = !allowHalfAnchor)
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            sheetState = sheetState,
            containerColor = colors.bgCard,
            contentColor = colors.textPrimary,
            scrimColor = BottomSheetDefaults.ScrimColor,
            shape = BottomSheetDefaults.ExpandedShape,
            content = content,
        )
        return
    }

    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val sheetHeightPxState = remember { mutableFloatStateOf(with(density) { 360.dp.toPx() }) }
    val offsetY = remember { Animatable(with(density) { 420.dp.toPx() }) }
    var dismissed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        offsetY.animateTo(0f, animationSpec = DualTrackMotion.DrawerSnapSpring)
    }

    fun dismissAnimated() {
        if (dismissed) return
        dismissed = true
        scope.launch {
            val target = sheetHeightPxState.floatValue.coerceAtLeast(300f) + with(density) { 36.dp.toPx() }
            offsetY.animateTo(target, animationSpec = tween(durationMillis = 190, easing = FastOutSlowInEasing))
            onDismissRequest()
        }
    }

    Dialog(
        onDismissRequest = ::dismissAnimated,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val sheetH = sheetHeightPxState.floatValue.coerceAtLeast(200f)
            val openFraction = (1f - (offsetY.value.coerceAtLeast(0f) / sheetH)).coerceIn(0f, 1f)
            val scrimAlpha = skin.scrimMaxAlpha * openFraction

            // Dim scrim backdrop
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = scrimAlpha))
                    .pointerInput(Unit) {
                        detectTapGestures { dismissAnimated() }
                    },
            )

            val sheetShape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .onSizeChanged { size ->
                        if (size.height > 0) sheetHeightPxState.floatValue = size.height.toFloat()
                    }
                    .graphicsLayer {
                        translationY = offsetY.value
                    }
                    .shadow(skin.panelElevation, sheetShape, clip = false)
                    .clip(sheetShape)
                    .background(colors.bgCard)
                    .border(1.dp, colors.borderSubtle, sheetShape)
                    .pointerInput(allowHalfAnchor) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val tracker = VelocityTracker()
                            tracker.addPosition(down.uptimeMillis, down.position)
                            val startOffset = offsetY.value
                            var totalDy = 0f
                            var totalDx = 0f
                            var dragging = false
                            val touchSlop = viewConfiguration.touchSlop

                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    if (dragging) {
                                        val vy = tracker.calculateVelocity().y // px/sec (+ down, - up)
                                        val currentY = offsetY.value
                                        val h = sheetHeightPxState.floatValue.coerceAtLeast(200f)
                                        val projectedY = currentY + vy * 0.18f
                                        when {
                                            currentY < 0f -> {
                                                scope.launch {
                                                    offsetY.animateTo(0f, animationSpec = DualTrackMotion.DrawerSnapSpring)
                                                }
                                            }
                                            vy > 750f || projectedY > h * 0.65f -> {
                                                dismissAnimated()
                                            }
                                            !allowHalfAnchor || vy < -650f || projectedY < h * 0.24f -> {
                                                scope.launch {
                                                    offsetY.animateTo(0f, animationSpec = DualTrackMotion.DrawerSnapSpring)
                                                }
                                            }
                                            else -> {
                                                scope.launch {
                                                    offsetY.animateTo(h * 0.44f, animationSpec = DualTrackMotion.DrawerSnapSpring)
                                                }
                                            }
                                        }
                                    }
                                    break
                                }
                                if (!dragging && change.isConsumed) break
                                val delta = change.positionChange()
                                totalDx += delta.x
                                totalDy += delta.y
                                tracker.addPosition(change.uptimeMillis, change.position)

                                if (!dragging && abs(totalDy) > touchSlop && abs(totalDy) > abs(totalDx) * 1.15f) {
                                    dragging = true
                                }
                                if (dragging) {
                                    change.consume()
                                    val rawY = startOffset + totalDy
                                    val dampedY = if (rawY < 0f) {
                                        -sqrt(abs(rawY) * 24f)
                                    } else {
                                        rawY.coerceAtMost(sheetHeightPxState.floatValue + 40f)
                                    }
                                    scope.launch { offsetY.snapTo(dampedY) }
                                }
                            }
                        }
                    },
            ) {
                // Drag handle pill
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, bottom = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(38.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(colors.borderSubtle),
                    )
                }
                content()
                Spacer(Modifier.navigationBarsPadding().height(6.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun skinSheetScrimColor(): Color {
    val skin = LocalMotionSkin.current
    return if (skin.enabled) {
        Color.Black.copy(alpha = skin.scrimMaxAlpha)
    } else {
        BottomSheetDefaults.ScrimColor
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun skinModalSheetShape(): Shape {
    val skin = LocalMotionSkin.current
    return if (skin.enabled) {
        RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
    } else {
        BottomSheetDefaults.ExpandedShape
    }
}

/**
 * Applies a subtle 0.95 -> 1.0 scale + alpha entrance on dialog content when Motion Skin is active.
 * Zero-cost pass-through in Default skin.
 */
@Composable
internal fun Modifier.skinDialogEnterMotion(): Modifier {
    val skin = LocalMotionSkin.current
    if (!skin.enabled) return this
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val scale by animateFloatAsState(
        targetValue = if (entered) 1f else 0.95f,
        animationSpec = tween(durationMillis = skin.expandDurationMs, easing = FastOutSlowInEasing),
        label = "skin_dialog_scale",
    )
    val alpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "skin_dialog_alpha",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
        this.alpha = alpha
    }
}

@Composable
internal fun HomeSkeletonOverlay(
    modifier: Modifier = Modifier,
) {
    val colors = LocalDualTrackColors.current
    val pulseTransition = rememberInfiniteTransition(label = "home_skeleton_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.78f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 820),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "home_skeleton_alpha",
    )
    val skelColor = colors.bgPanel.copy(alpha = pulseAlpha)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 16:9 Hero Banner placeholder
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
                .background(skelColor),
        )

        // Category Tabs strip placeholder
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            listOf(42.dp, 54.dp, 68.dp, 58.dp).forEach { w ->
                Box(
                    modifier = Modifier
                        .width(w)
                        .height(18.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(skelColor),
                )
            }
        }

        // 2 rows x 3 columns Poster Grid placeholders
        repeat(2) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                repeat(3) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(2f / 3f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(skelColor),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.76f)
                                .height(11.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(skelColor),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.45f)
                                .height(9.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(skelColor),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}
