package you.deepfuck.shortvideo.ui.dualtrack

import android.os.Build
import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
data class MotionSkinConfig(
    val enabled: Boolean,
    val buttonPressScale: Float = 0.96f,
    val cardPressScale: Float = 0.97f,
    val pressDurationMs: Int = 80,
    val bounceDampingRatio: Float = 0.78f,
    val bounceStiffness: Float = Spring.StiffnessMedium,
    val expandDurationMs: Int = 210,
    val collapseDurationMs: Int = 140,
    val tabSwitchDurationMs: Int = 200,
    val playerCurtainDurationMs: Int = 200,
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

internal object DualTrackMotion {
    /** Deliberate, graceful turn curve so the user catches the motion when focus returns to top-left */
    val LogoPowerEasing = CubicBezierEasing(0.22f, 0.92f, 0.28f, 1f)
    const val LOGO_TURN_DURATION_MS = 1400
    const val LOGO_TURN_DELAY_MS = 140L

    val MicroBounceSpring = spring<Float>(
        dampingRatio = 0.64f,
        stiffness = 680f,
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

internal fun Modifier.bounceClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.95f,
    haptic: Boolean = false,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val haptics = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = DualTrackMotion.MicroBounceSpring,
        label = "bounce_press_scale",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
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
 * Unified Motion Skin wrapper #1: Micro-press bounce clickable.
 * In Default skin, degrades directly to plain clickable() with zero extra animation state or layer overhead.
 * In Motion skin, applies restrained graphicsLayer scale (0.96f buttons / 0.97f cards) with spring rebound.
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
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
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
 * Unified Motion Skin wrapper #3: Sheet & Dialog visual/motion tokens.
 */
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
