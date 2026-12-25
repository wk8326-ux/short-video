package you.deepfuck.shortvideo.ui.dualtrack

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp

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
