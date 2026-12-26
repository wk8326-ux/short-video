package you.deepfuck.shortvideo.ui.dualtrack

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Process-scoped guard so the cold-start brand splash plays once per process launch
 * and never replays on hot-start resumes or configuration changes.
 */
internal object BrandSplashSession {
    var hasPlayedThisProcess: Boolean = false
}

private object DeepBrandSpec {
    val ACCENT = Color(0xFFE11D48)
    val INK = Color(0xFFF4F4F5)
    val BG = Color(0xFF090A0B)

    const val SW = 16.5f
    const val E_SCALE = 0.96f
    const val OUTER_D = 100f * E_SCALE          // 96.0
    const val OUTER_R = OUTER_D / 2f            // 48.0
    const val R = OUTER_R - SW / 2f             // 39.75
    const val INNER_R = R - SW / 2f             // 31.5
    const val STEM_LEN = 44f
    const val LETTER_GAP = 16f
    const val E_GAP_DEG = 87f
    const val E_GAP_CENTER_DEG = 37f
    const val E_DOT_RADIUS = 8f
    const val PLAY_SCALE = 0.35f

    // Finalized subtle top-of-stem mushroom cap parameters (最终定稿.txt)
    const val CAP_FLARE = 1.5f
    const val CAP_HEIGHT = 5.0f
    const val TOP_SLIT_W = 1.8f
    const val TOP_SLIT_D = 4.5f

    // Rounded play triangle inside p
    const val TRI_CORNER_R = 6.0f

    // Motion parameters (最终定稿.txt)
    const val CAM_FOLLOW = 0.45f
    const val DURATION_MS = 3500

    const val TOTAL_ROW_W = OUTER_D * 4f + LETTER_GAP * 3f // 432.0
    const val CX_D = -TOTAL_ROW_W / 2f + OUTER_R
    const val CX_E1 = CX_D + OUTER_D + LETTER_GAP
    const val CX_E2 = CX_E1 + OUTER_D + LETTER_GAP
    const val CX_P = CX_E2 + OUTER_D + LETTER_GAP
    const val CY = 0f

    val MOSAIC_COLORS = listOf(
        Color(0xFF4C0519),
        Color(0xFF881337),
        Color(0xFFBE123C),
        Color(0xFFE11D48),
        Color(0xFFFB7185),
        Color(0xFF27272A),
        Color(0xFF9F1239),
        Color(0xFFF43F5E),
    )
}

private fun clamp01(v: Float): Float = v.coerceIn(0f, 1f)
private fun seg(t: Float, a: Float, b: Float): Float = clamp01((t - a) / (b - a))
private fun lerpF(a: Float, b: Float, t: Float): Float = a + (b - a) * t
private fun easeOutCubic(t: Float): Float = 1f - (1f - t).pow(3)
private fun easeInOutCubic(t: Float): Float =
    if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).pow(3) / 2f

private fun easeOutBack(t: Float, s: Float = 1.70158f): Float {
    val c3 = s + 1f
    return 1f + c3 * (t - 1f).pow(3) + s * (t - 1f).pow(2)
}

private fun springOut(t: Float, freq: Float = 2.1f, decay: Float = 5.2f): Float {
    if (t <= 0f) return 0f
    if (t >= 1f) return 1f
    return (1.0 - exp((-decay * t).toDouble()) * cos(t * PI * 2.0 * freq)).toFloat()
}

private fun polarOffset(cx: Float, cy: Float, r: Float, deg: Float): Offset {
    val rad = deg * (PI / 180.0)
    return Offset(cx + (r * cos(rad)).toFloat(), cy + (r * sin(rad)).toFloat())
}

/**
 * Cold-start full-screen Compose Canvas splash faithful to deep_v2_motion.html & 最终定稿.txt (3.5s).
 * Tap anywhere to skip immediately with a smooth fade-out.
 */
@Composable
internal fun BrandSplashOverlay(
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = remember { Animatable(0f) }
    val alpha = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    var exiting by remember { mutableStateOf(false) }

    fun finishWithFade(fadeMs: Int) {
        if (exiting) return
        exiting = true
        BrandSplashSession.hasPlayedThisProcess = true
        scope.launch {
            alpha.animateTo(0f, animationSpec = tween(durationMillis = fadeMs))
            onFinished()
        }
    }

    LaunchedEffect(Unit) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = DeepBrandSpec.DURATION_MS,
                easing = LinearEasing,
            ),
        )
        delay(280L)
        finishWithFade(fadeMs = 300)
    }

    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha.value }
            .background(DeepBrandSpec.BG)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
            ) {
                finishWithFade(fadeMs = 180)
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawDeepMotionFrame(t = progress.value)
        }
    }
}

private fun DrawScope.drawDeepMotionFrame(t: Float) {
    val r = DeepBrandSpec.R
    val sw = DeepBrandSpec.SW
    val sweepE = 360f - DeepBrandSpec.E_GAP_DEG // 273°
    val e1DrawStart = 0f
    // Vertical-axis mirror symmetry with right e (gap centered at 217° -> left e gap at -37°; net CCW rotation = -80.5°)
    val e1TargetDelta = -DeepBrandSpec.E_GAP_CENTER_DEG - (DeepBrandSpec.E_GAP_DEG / 2f)

    // Phase 5: Left e bottom-left gravity droop then CCW swing to -80.5°
    val tE1Swing = seg(t, 0.74f, 0.96f)
    var e1Rot = 0f
    var e1DropX = 0f
    var e1DropY = 0f
    if (tE1Swing > 0f) {
        if (tE1Swing < 0.18f) {
            val pA = easeInOutCubic(tE1Swing / 0.18f)
            e1Rot = 10f * pA
            e1DropX = -1.5f * pA
            e1DropY = 4.5f * pA
        } else {
            val u = (tE1Swing - 0.18f) / 0.82f
            e1Rot = lerpF(10f, e1TargetDelta, springOut(u, 1.35f, 5.2f))
            val droopEnv = sin(clamp01(u * 1.1f) * PI).toFloat() * (1f - u)
            e1DropY = lerpF(4.5f, 0f, easeOutCubic(u)) + droopEnv * 4.0f
            e1DropX = lerpF(-1.5f, 0f, easeOutCubic(u))
        }
    }

    // Camera tracking (point -> line -> arc tip follow -> zoom out)
    val tLine = seg(t, 0.06f, 0.15f)
    val tArc1 = seg(t, 0.15f, 0.30f)
    val tZoomOut = easeInOutCubic(seg(t, 0.30f, 0.48f))

    val followAmt = DeepBrandSpec.CAM_FOLLOW
    val tipOffsetX: Float
    val tipOffsetY: Float
    if (t < 0.15f) {
        tipOffsetX = easeOutCubic(tLine) * r * 0.55f * followAmt
        tipOffsetY = 0f
    } else if (t < 0.30f) {
        val curDeg = e1DrawStart - easeInOutCubic(tArc1) * sweepE
        val pTip = polarOffset(0f, 0f, r, curDeg)
        tipOffsetX = pTip.x * 0.42f * followAmt
        tipOffsetY = pTip.y * 0.42f * followAmt
    } else {
        val pEnd = polarOffset(0f, 0f, r, e1DrawStart - sweepE)
        tipOffsetX = lerpF(pEnd.x * 0.42f * followAmt, 0f, tZoomOut)
        tipOffsetY = lerpF(pEnd.y * 0.42f * followAmt, 0f, tZoomOut)
    }

    val camX = lerpF(DeepBrandSpec.CX_E1 + tipOffsetX, 0f, tZoomOut)
    val camY = lerpF(DeepBrandSpec.CY + tipOffsetY, 0f, tZoomOut)
    val camZoom = lerpF(2.15f, 1.0f, tZoomOut)
    val unitScale = min(size.width / 540f, size.height / 540f)
    val worldScale = unitScale * camZoom

    withTransform({
        translate(left = size.width / 2f, top = size.height / 2f)
        scale(scaleX = worldScale, scaleY = worldScale, pivot = Offset.Zero)
        translate(left = -camX, top = -camY)
    }) {
        // ===== Phase 2 & 4: Letter d =====
        val tDrawOthers = easeInOutCubic(seg(t, 0.32f, 0.53f))
        val impactX = DeepBrandSpec.CX_D + r
        val impactY = DeepBrandSpec.CY
        val tDye = seg(t, 0.63f, 0.78f)
        val dDyeR = if (tDye > 0f) easeOutCubic(tDye) * 195f else 0f
        val tCapMorph = seg(t, 0.68f, 0.82f)
        val capMorph = if (tCapMorph > 0f) springOut(tCapMorph, 1.15f, 5.8f) else 0f

        if (t >= 0.32f && t < 0.63f) {
            drawDrawingD(DeepBrandSpec.CX_D, DeepBrandSpec.CY, tDrawOthers)
        } else if (t >= 0.63f) {
            drawStemTopMushroomD(DeepBrandSpec.CX_D, DeepBrandSpec.CY, capMorph, DeepBrandSpec.INK)
            if (dDyeR > 0.5f) {
                val dyeClip = Path().apply {
                    addOval(Rect(center = Offset(impactX, impactY), radius = dDyeR))
                }
                clipPath(dyeClip) {
                    drawStemTopMushroomD(DeepBrandSpec.CX_D, DeepBrandSpec.CY, capMorph, DeepBrandSpec.ACCENT)
                }
            }
            val rippleT = seg(t, 0.63f, 0.72f)
            if (rippleT > 0f && rippleT < 1f) {
                val ripR = lerpF(6f, 26f, easeOutCubic(rippleT))
                val ripAlpha = (1f - rippleT) * 0.45f
                drawCircle(
                    color = DeepBrandSpec.ACCENT.copy(alpha = ripAlpha),
                    radius = ripR,
                    center = Offset(impactX, impactY),
                    style = Stroke(width = 2f),
                )
            }
        }

        // ===== Phase 1 & 5: Left e =====
        val tDotIn = easeOutBack(seg(t, 0f, 0.06f), 1.8f)
        val lineProg = easeOutCubic(tLine)
        val arc1Prog = easeInOutCubic(tArc1)
        val lineRetract = easeInOutCubic(seg(t, 0.15f, 0.22f))
        val dotReturn = easeOutBack(seg(t, 0.24f, 0.31f), 1.4f)

        withTransform({
            translate(left = DeepBrandSpec.CX_E1 + e1DropX, top = DeepBrandSpec.CY + e1DropY)
            rotate(degrees = e1Rot, pivot = Offset.Zero)
            translate(left = -DeepBrandSpec.CX_E1, top = -DeepBrandSpec.CY)
        }) {
            if (t >= 0.06f && lineRetract < 0.99f) {
                val x1 = DeepBrandSpec.CX_E1 + r * lineRetract
                val x2 = DeepBrandSpec.CX_E1 + r * lineProg
                if (x2 > x1 + 0.5f) {
                    drawLine(
                        color = DeepBrandSpec.INK,
                        start = Offset(x1, DeepBrandSpec.CY),
                        end = Offset(x2, DeepBrandSpec.CY),
                        strokeWidth = sw,
                        cap = StrokeCap.Round,
                    )
                }
            }
            if (arc1Prog > 0.005f) {
                drawCCWArc(
                    cx = DeepBrandSpec.CX_E1,
                    cy = DeepBrandSpec.CY,
                    r = r,
                    startDeg = e1DrawStart,
                    sweepDeg = sweepE * arc1Prog,
                    color = DeepBrandSpec.INK,
                    strokeWidth = sw,
                )
            }
        }

        val e1DotX = when {
            t >= 0.06f && t < 0.24f -> DeepBrandSpec.CX_E1 + r * lineProg * (1f - seg(t, 0.16f, 0.24f))
            t >= 0.24f -> lerpF(DeepBrandSpec.CX_E1 + r * 0.08f, DeepBrandSpec.CX_E1, dotReturn)
            else -> DeepBrandSpec.CX_E1
        }
        val e1DotR = DeepBrandSpec.E_DOT_RADIUS * max(0f, tDotIn)
        if (e1DotR > 0.1f) {
            drawCircle(
                color = DeepBrandSpec.ACCENT,
                radius = e1DotR,
                center = Offset(e1DotX, DeepBrandSpec.CY),
            )
        }

        // ===== Phase 2: Right e =====
        val e2Start = (DeepBrandSpec.E_GAP_CENTER_DEG + 180f) - DeepBrandSpec.E_GAP_DEG / 2f // 173.5°
        if (t >= 0.32f) {
            val e2Sweep = sweepE * tDrawOthers
            if (e2Sweep > 0.2f) {
                drawCCWArc(
                    cx = DeepBrandSpec.CX_E2,
                    cy = DeepBrandSpec.CY,
                    r = r,
                    startDeg = e2Start,
                    sweepDeg = e2Sweep,
                    color = DeepBrandSpec.INK,
                    strokeWidth = sw,
                )
            }
            val e2DotScale = easeOutBack(seg(t, 0.44f, 0.53f), 1.4f)
            if (e2DotScale > 0.01f) {
                drawCircle(
                    color = DeepBrandSpec.ACCENT,
                    radius = DeepBrandSpec.E_DOT_RADIUS * e2DotScale,
                    center = Offset(DeepBrandSpec.CX_E2, DeepBrandSpec.CY),
                )
            }
        }

        // ===== Phase 2: Right p =====
        if (t >= 0.32f) {
            drawDrawingP(DeepBrandSpec.CX_P, DeepBrandSpec.CY, tDrawOthers)
        }

        // ===== Phase 3 & 4: Gentle dot splits =====
        val tLeftClone = seg(t, 0.54f, 0.645f)
        if (tLeftClone > 0f && tLeftClone < 1f) {
            val uL = easeInOutCubic(tLeftClone)
            val lx = lerpF(DeepBrandSpec.CX_E1, DeepBrandSpec.CX_D + r + 2f, uL)
            val lr = DeepBrandSpec.E_DOT_RADIUS * when {
                tLeftClone < 0.18f -> lerpF(0.55f, 0.92f, tLeftClone / 0.18f)
                tLeftClone > 0.80f -> lerpF(0.92f, 0.15f, (tLeftClone - 0.80f) / 0.20f)
                else -> 0.92f
            }
            val lStretch = sin(tLeftClone * PI).toFloat() * 0.12f
            val rxE = lr * (1f + lStretch)
            val ryE = lr * (1f - lStretch * 0.45f)
            drawOval(
                color = DeepBrandSpec.ACCENT,
                topLeft = Offset(lx - rxE, DeepBrandSpec.CY - ryE),
                size = Size(rxE * 2f, ryE * 2f),
            )
        }

        val tRightFly = seg(t, 0.54f, 0.65f)
        val tPlayMorph = seg(t, 0.65f, 0.78f)
        if (tRightFly > 0f) {
            val rx = lerpF(DeepBrandSpec.CX_E2, DeepBrandSpec.CX_P, easeInOutCubic(tRightFly))
            if (tPlayMorph <= 0f) {
                val rScale = if (tRightFly < 0.18f) lerpF(0.55f, 0.95f, tRightFly / 0.18f) else 0.95f
                val rStretch = sin(tRightFly * PI).toFloat() * 0.12f
                val rxE = DeepBrandSpec.E_DOT_RADIUS * rScale * (1f + rStretch)
                val ryE = DeepBrandSpec.E_DOT_RADIUS * rScale * (1f - rStretch * 0.45f)
                drawOval(
                    color = DeepBrandSpec.ACCENT,
                    topLeft = Offset(rx - rxE, DeepBrandSpec.CY - ryE),
                    size = Size(rxE * 2f, ryE * 2f),
                )
            } else {
                val pm = clamp01(easeOutBack(tPlayMorph, 1.2f))
                val rotP = lerpF(-120f, 0f, easeOutCubic(tPlayMorph))
                drawRoundedPlayTriangle(DeepBrandSpec.CX_P, DeepBrandSpec.CY, pm, rotP)
            }
        }
    }
}

private fun DrawScope.drawCCWArc(
    cx: Float,
    cy: Float,
    r: Float,
    startDeg: Float,
    sweepDeg: Float,
    color: Color,
    strokeWidth: Float,
) {
    if (sweepDeg <= 0.1f) return
    drawArc(
        color = color,
        startAngle = startDeg,
        sweepAngle = -sweepDeg.coerceAtMost(360f),
        useCenter = false,
        topLeft = Offset(cx - r, cy - r),
        size = Size(r * 2f, r * 2f),
        style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
    )
}

private fun DrawScope.drawDrawingD(cx: Float, cy: Float, drawT: Float) {
    val r = DeepBrandSpec.R
    val circleLen = (2.0 * PI * r).toFloat()
    val stemLen = DeepBrandSpec.STEM_LEN
    val curLen = (circleLen + stemLen) * drawT
    if (curLen > 0.2f) {
        val sweepDeg = min(360f, (curLen / circleLen) * 360f)
        drawCCWArc(cx, cy, r, 0f, sweepDeg, DeepBrandSpec.INK, DeepBrandSpec.SW)
    }
    if (curLen > circleLen) {
        val sProg = min(1f, (curLen - circleLen) / stemLen)
        val yActual = cy - (r + stemLen) * sProg
        drawLine(
            color = DeepBrandSpec.INK,
            start = Offset(cx + r, cy),
            end = Offset(cx + r, yActual),
            strokeWidth = DeepBrandSpec.SW,
            cap = StrokeCap.Round,
        )
    }
}

private fun DrawScope.drawDrawingP(cx: Float, cy: Float, drawT: Float) {
    val r = DeepBrandSpec.R
    val circleLen = (2.0 * PI * r).toFloat()
    val stemLen = DeepBrandSpec.STEM_LEN
    val curLen = (circleLen + stemLen) * drawT
    if (curLen > 0.2f) {
        val sweepDeg = min(360f, (curLen / circleLen) * 360f)
        drawCCWArc(cx, cy, r, 180f, sweepDeg, DeepBrandSpec.INK, DeepBrandSpec.SW)
    }
    if (curLen > circleLen) {
        val sProg = min(1f, (curLen - circleLen) / stemLen)
        val yActual = cy + (r + stemLen) * sProg
        drawLine(
            color = DeepBrandSpec.INK,
            start = Offset(cx - r, cy),
            end = Offset(cx - r, yActual),
            strokeWidth = DeepBrandSpec.SW,
            cap = StrokeCap.Round,
        )
    }
}

private fun DrawScope.drawStemTopMushroomD(cx: Float, cy: Float, m: Float, color: Color) {
    val r = DeepBrandSpec.R
    val sw = DeepBrandSpec.SW
    val rightX = cx + r
    val topY = cy - r - DeepBrandSpec.STEM_LEN
    val hw = sw / 2f
    val mClamped = max(0f, m)

    drawCircle(
        color = color,
        radius = r,
        center = Offset(cx, cy),
        style = Stroke(width = sw, cap = StrokeCap.Round),
    )
    drawLine(
        color = color,
        start = Offset(rightX, cy),
        end = Offset(rightX, topY),
        strokeWidth = sw,
        cap = StrokeCap.Round,
    )

    if (mClamped > 0.01f) {
        val flare = DeepBrandSpec.CAP_FLARE * mClamped
        val capHalfW = hw + flare
        val capH = hw + DeepBrandSpec.CAP_HEIGHT * mClamped
        val baseY = topY + 2.0f * mClamped
        val apexY = topY - capH
        val brimY = baseY - 2.2f * mClamped

        val capPath = Path().apply {
            moveTo(rightX - hw, baseY + 2.5f * mClamped)
            quadraticTo(
                rightX - capHalfW * 1.04f,
                baseY + 1.5f * mClamped,
                rightX - capHalfW,
                brimY,
            )
            cubicTo(
                rightX - capHalfW * 1.02f,
                apexY + capH * 0.22f,
                rightX - capHalfW * 0.48f,
                apexY,
                rightX,
                apexY,
            )
            cubicTo(
                rightX + capHalfW * 0.48f,
                apexY,
                rightX + capHalfW * 1.02f,
                apexY + capH * 0.22f,
                rightX + capHalfW,
                brimY,
            )
            quadraticTo(
                rightX + capHalfW * 1.04f,
                baseY + 1.5f * mClamped,
                rightX + hw,
                baseY + 2.5f * mClamped,
            )
            close()
        }
        drawPath(path = capPath, color = color)

        val slitW = DeepBrandSpec.TOP_SLIT_W * min(1f, mClamped)
        val slitD = DeepBrandSpec.TOP_SLIT_D * min(1f, mClamped)
        if (slitW > 0.2f && slitD > 0.4f) {
            drawRoundRect(
                color = DeepBrandSpec.BG,
                topLeft = Offset(rightX - slitW / 2f, apexY - 1.5f),
                size = Size(slitW, slitD + 1.5f),
                cornerRadius = CornerRadius(slitW / 2f, slitW / 2f),
            )
        }
    }
}

private fun DrawScope.drawRoundedPlayTriangle(cx: Float, cy: Float, morphT: Float, rotDeg: Float) {
    val triR = DeepBrandSpec.INNER_R * DeepBrandSpec.PLAY_SCALE
    val rStart = DeepBrandSpec.E_DOT_RADIUS
    if (morphT <= 0.02f) {
        drawCircle(
            color = DeepBrandSpec.ACCENT,
            radius = rStart,
            center = Offset(cx, cy),
        )
        return
    }
    val ox = cx + triR * 0.14f * morphT
    val pts = arrayOf(
        Offset(ox + triR * 1.05f, cy),
        Offset(ox - triR * 0.72f, cy + triR * 0.96f),
        Offset(ox - triR * 0.72f, cy - triR * 0.96f),
    )
    val cornerR = lerpF(triR * 0.85f, min(DeepBrandSpec.TRI_CORNER_R, triR * 0.55f), morphT)
    val path = Path()
    for (i in 0 until 3) {
        val prev = pts[(i + 2) % 3]
        val curr = pts[i]
        val next = pts[(i + 1) % 3]
        val v1x = prev.x - curr.x
        val v1y = prev.y - curr.y
        val l1 = hypot(v1x, v1y)
        val v2x = next.x - curr.x
        val v2y = next.y - curr.y
        val l2 = hypot(v2x, v2y)
        val cr = min(cornerR, min(l1 * 0.45f, l2 * 0.45f))
        val pAx = curr.x + (v1x / l1) * cr
        val pAy = curr.y + (v1y / l1) * cr
        val pBx = curr.x + (v2x / l2) * cr
        val pBy = curr.y + (v2y / l2) * cr
        if (i == 0) path.moveTo(pAx, pAy) else path.lineTo(pAx, pAy)
        path.quadraticTo(curr.x, curr.y, pBx, pBy)
    }
    path.close()

    val scalePop = lerpF(rStart / (triR * 0.78f), 1f, morphT)
    withTransform({
        translate(left = cx, top = cy)
        rotate(degrees = rotDeg, pivot = Offset.Zero)
        scale(scaleX = scalePop, scaleY = scalePop, pivot = Offset.Zero)
        translate(left = -cx, top = -cy)
    }) {
        drawPath(path = path, color = DeepBrandSpec.ACCENT)
    }
}

/**
 * Minimalist geometric `e·` brand icon (deep-v2-icon-e-dot.svg) rendered crisply in Compose Canvas.
 * Adapts outer arc to theme ink color while keeping the signature burgundy center dot.
 */
@Composable
internal fun BrandEDotLogo(
    modifier: Modifier = Modifier,
    inkColor: Color = LocalDualTrackColors.current.textPrimary,
    accentColor: Color = DeepBrandSpec.ACCENT,
) {
    Canvas(modifier = modifier) {
        val scaleFactor = min(size.width, size.height) / (DeepBrandSpec.OUTER_D * 1.12f)
        val r = DeepBrandSpec.R * scaleFactor
        val sw = DeepBrandSpec.SW * scaleFactor
        val dotR = DeepBrandSpec.E_DOT_RADIUS * scaleFactor
        val cx = size.width / 2f
        val cy = size.height / 2f

        // Gap centered at +37° (span 87°): start = -6.5°, sweep CCW 273°
        val startDeg = DeepBrandSpec.E_GAP_CENTER_DEG - DeepBrandSpec.E_GAP_DEG / 2f
        drawArc(
            color = inkColor,
            startAngle = startDeg,
            sweepAngle = -(360f - DeepBrandSpec.E_GAP_DEG),
            useCenter = false,
            topLeft = Offset(cx - r, cy - r),
            size = Size(r * 2f, r * 2f),
            style = Stroke(width = sw, cap = StrokeCap.Round),
        )
        drawCircle(
            color = accentColor,
            radius = dotR,
            center = Offset(cx, cy),
        )
    }
}

/**
 * Top-center `F░░K` random quick-play badge.
 * - Idle: subtle low-frequency shimmer across 1–2 mosaic blocks.
 * - Loading / List-switching (`loading || listLoading`): rapid slot-machine shuffle across all 8 blocks
 *   until the list finishes loading or the random video resolves.
 */
@Composable
internal fun BrandFuckQuickPlayBadge(
    loading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    listLoading: Boolean = false,
) {
    val colors = LocalDualTrackColors.current
    val basePalette = DeepBrandSpec.MOSAIC_COLORS
    val isShuffling = loading || listLoading
    var shimmerIndices by remember { mutableStateOf(emptySet<Int>()) }
    var shimmerShift by remember { mutableIntStateOf(0) }
    var scrambleTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(isShuffling) {
        if (isShuffling) {
            shimmerIndices = emptySet()
            while (isActive) {
                scrambleTick++
                delay(85L)
            }
        } else {
            scrambleTick = 0
            while (isActive) {
                delay(Random.nextLong(1700L, 2800L))
                val count = if (Random.nextFloat() < 0.65f) 1 else 2
                val picked = buildSet {
                    repeat(count) { add(Random.nextInt(8)) }
                }
                shimmerShift = Random.nextInt(1, 5)
                shimmerIndices = picked
                delay(420L)
                shimmerIndices = emptySet()
            }
        }
    }

    Box(
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .semantics {
                contentDescription = if (listLoading) "正在加载列表" else "随机播放当前栏目影片"
                role = Role.Button
            }
            .bounceClickable(
                enabled = !loading,
                pressedScale = 0.92f,
                haptic = true,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .width(64.dp)
                .height(19.dp),
        ) {
            // Reference coordinate space matching deep_v2_motion.html buildBottomRow
            val refH = 96f
            val sw = 16.5f
            val fW = refH * 0.68f          // 65.28
            val kW = refH * 0.76f          // 72.96
            val mPad = 14f                 // 10 + kerning(4)
            val mW = 152f
            val refTotalW = fW + mPad + mW + mPad + kW // 318.24

            val s = min(size.width / refTotalW, size.height / refH)
            val offsetX = (size.width - refTotalW * s) / 2f
            val offsetY = (size.height - refH * s) / 2f
            val ink = colors.textPrimary

            withTransform({
                translate(left = offsetX, top = offsetY)
                scale(scaleX = s, scaleY = s, pivot = Offset.Zero)
            }) {
                // Letter F
                val rxLetter = CornerRadius(2.5f, 2.5f)
                drawRoundRect(ink, Offset(0f, 0f), Size(sw, refH), rxLetter)
                drawRoundRect(ink, Offset(0f, 0f), Size(fW, sw), rxLetter)
                drawRoundRect(ink, Offset(0f, refH / 2f - sw / 2f), Size(fW * 0.82f, sw), rxLetter)

                // 4x2 Mosaic Blocks
                val mX = fW + mPad
                val gap = 4.5f
                val cellW = (mW - gap * 3f) / 4f
                val cellH = (refH - gap) / 2f
                val cellRadius = CornerRadius(5f, 5f)
                for (row in 0 until 2) {
                    for (col in 0 until 4) {
                        val idx = row * 4 + col
                        val blockColor = when {
                            isShuffling -> basePalette[(idx + scrambleTick * 3 + row * 2) % basePalette.size]
                            idx in shimmerIndices -> basePalette[(idx + shimmerShift) % basePalette.size]
                            else -> basePalette[idx]
                        }
                        val cx = mX + col * (cellW + gap)
                        val cy = row * (cellH + gap)
                        drawRoundRect(
                            color = blockColor,
                            topLeft = Offset(cx, cy),
                            size = Size(cellW, cellH),
                            cornerRadius = cellRadius,
                        )
                    }
                }

                // Letter K
                val kX = mX + mW + mPad
                val diagW = sw * 1.16f
                drawRoundRect(ink, Offset(kX, 0f), Size(sw, refH), rxLetter)
                val upperArm = Path().apply {
                    moveTo(kX + sw - 1f, refH * 0.47f)
                    lineTo(kX + kW - 2f - diagW, 0f)
                    lineTo(kX + kW - 2f, 0f)
                    lineTo(kX + sw - 1f, refH * 0.47f + diagW * 0.95f)
                    close()
                }
                val lowerLeg = Path().apply {
                    moveTo(kX + sw + 10f, refH * 0.42f)
                    lineTo(kX + kW, refH)
                    lineTo(kX + kW - diagW, refH)
                    lineTo(kX + sw + 1f, refH * 0.53f)
                    close()
                }
                drawPath(upperArm, color = ink)
                drawPath(lowerLeg, color = ink)
            }
        }
    }
}
