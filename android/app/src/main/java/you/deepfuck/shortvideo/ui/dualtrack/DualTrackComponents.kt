package you.deepfuck.shortvideo.ui.dualtrack

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.ImageLoader
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import java.util.Locale
import you.deepfuck.shortvideo.data.V1MediaItem
import you.deepfuck.shortvideo.data.V1SourceBadge

internal fun parseHexColor(hex: String?, fallback: Color): Color {
    if (hex.isNullOrBlank()) return fallback
    val clean = hex.trim().removePrefix("#")
    return runCatching {
        val value = clean.toLong(16)
        when (clean.length) {
            6 -> Color(0xFF000000L or value)
            8 -> Color(value)
            else -> fallback
        }
    }.getOrDefault(fallback)
}

internal fun formatDurationShort(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    val hours = safe / 3600
    val minutes = (safe % 3600) / 60
    val seconds = safe % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

internal fun formatRelativeTime(epochSeconds: Long): String {
    if (epochSeconds <= 0L) return "刚刚"
    val nowSec = System.currentTimeMillis() / 1000L
    val diff = (nowSec - epochSeconds).coerceAtLeast(0L)
    return when {
        diff < 60L -> "刚刚"
        diff < 3600L -> "${diff / 60L} 分钟前"
        diff < 86_400L -> "${diff / 3600L} 小时前"
        diff < 604_800L -> "${diff / 86_400L} 天前"
        else -> "${diff / 604_800L} 周前"
    }
}

@Composable
internal fun PosterArtwork(
    item: V1MediaItem,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    widescreen: Boolean = false,
    widthHint: Int = 540,
    modifier: Modifier = Modifier,
) {
    val colors = LocalDualTrackColors.current
    val rawUrl = if (widescreen) item.backdropUrl.ifBlank { item.posterUrl } else item.posterUrl.ifBlank { item.backdropUrl }
    val resolvedUrl = remember(rawUrl, widthHint) { resolveImageUrl(rawUrl, widthHint) }

    val startColor = remember(item.palette) { parseHexColor(item.palette.getOrNull(0), colors.bgPanel) }
    val endColor = remember(item.palette) { parseHexColor(item.palette.getOrNull(1), colors.bgCard) }
    val accentDot = remember(item.palette) { parseHexColor(item.palette.getOrNull(2), colors.accent) }

    val fallbackContent: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.linearGradient(listOf(startColor, endColor))),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(accentDot.copy(alpha = 0.24f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = item.title.take(1).ifBlank { "影" },
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }

    if (resolvedUrl.isBlank()) {
        Box(modifier = modifier) { fallbackContent() }
    } else {
        val context = LocalContext.current
        SubcomposeAsyncImage(
            model = ImageRequest.Builder(context)
                .data(resolvedUrl)
                .crossfade(true)
                .build(),
            imageLoader = imageLoader,
            contentDescription = item.title,
            contentScale = ContentScale.Crop,
            modifier = modifier,
            loading = { fallbackContent() },
            error = { fallbackContent() },
        )
    }
}

@Composable
internal fun PosterCard(
    item: V1MediaItem,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalDualTrackColors.current
    val motionSkin = LocalMotionSkin.current
    val coordinator = LocalMotionTransitionCoordinator.current
    var cardBounds by remember { mutableStateOf<Rect?>(null) }
    val handleClick = {
        if (motionSkin.enabled && cardBounds != null) {
            coordinator.detailOriginBounds = cardBounds
        }
        onClick()
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords -> cardBounds = coords.boundsInRoot() }
            .clip(RoundedCornerShape(8.dp))
            .then(
                if (motionSkin.enabled) {
                    Modifier.skinBounceClickable(isCard = true, onClick = handleClick)
                } else {
                    Modifier.bounceClickable(pressedScale = 0.96f, onClick = handleClick)
                },
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(8.dp))
                .background(colors.bgPanel)
                .border(1.dp, colors.borderSubtle, RoundedCornerShape(8.dp)),
        ) {
            PosterArtwork(
                item = item,
                imageLoader = imageLoader,
                resolveImageUrl = resolveImageUrl,
                widescreen = false,
                widthHint = 420,
                modifier = Modifier.fillMaxSize(),
            )
            // Bottom readability gradient
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                        ),
                    ),
            )
            if (item.qualityTag.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = item.qualityTag.trim().take(10),
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (item.rating > 0.1) {
                    Text(
                        text = String.format(Locale.US, "%.1f", item.rating),
                        color = Color(0xFFFBBF24),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                } else {
                    Spacer(Modifier.width(1.dp))
                }
                if (item.episodesCount > 1) {
                    Text(
                        text = "${item.episodesCount}集",
                        color = Color.White.copy(alpha = 0.88f),
                        fontSize = 10.sp,
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = item.title,
            color = colors.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (item.year > 0) {
                Text(
                    text = "${item.year}",
                    color = colors.textTertiary,
                    fontSize = 11.sp,
                )
            }
            item.sourceBadges.take(2).forEach { badge ->
                SourceBadgePill(badge = badge)
            }
        }
    }
}

@Composable
internal fun SourceBadgePill(badge: V1SourceBadge) {
    val colors = LocalDualTrackColors.current
    val isAlist = badge.provider.equals("alist", ignoreCase = true) ||
        badge.provider.equals("openlist", ignoreCase = true)
    val isEmby = badge.provider.equals("emby", ignoreCase = true)
    val bg = when {
        isAlist -> colors.accentSoft
        isEmby -> colors.warnSoft
        else -> colors.okSoft
    }
    val fg = when {
        isAlist -> colors.accent
        isEmby -> colors.warn
        else -> colors.ok
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(bg)
            .padding(horizontal = 4.dp, vertical = 1.dp),
    ) {
        Text(
            text = badge.label,
            color = fg,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
internal fun HealthDot(health: String) {
    val colors = LocalDualTrackColors.current
    val dotColor = when (health.lowercase()) {
        "excellent", "good" -> colors.ok
        "warn" -> colors.warn
        else -> colors.danger
    }
    Box(
        modifier = Modifier
            .size(7.dp)
            .clip(CircleShape)
            .background(dotColor),
    )
}

@Composable
internal fun EmptyStateView(
    icon: ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = LocalDualTrackColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.textTertiary,
            modifier = Modifier.size(34.dp),
        )
        Text(
            text = title,
            color = colors.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = subtitle,
            color = colors.textSecondary,
            fontSize = 13.sp,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = onAction,
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.bgPanel,
                    contentColor = colors.textPrimary,
                ),
            ) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
internal fun AuthGateScreen(
    loading: Boolean,
    errorMessage: String?,
    onLogin: (String) -> Unit,
) {
    val colors = LocalDualTrackColors.current
    var password by rememberSaveable { mutableStateOf("") }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgBase)
            .imePadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(colors.bgCard)
                .border(1.dp, colors.borderSubtle, RoundedCornerShape(16.dp))
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Movie,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column {
                    Text(
                        text = "双轨聚合影视",
                        color = colors.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "AList 直链 + TVBox 多源聚合",
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                    )
                }
            }

            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                singleLine = true,
                enabled = !loading,
                label = { Text("访问密码") },
                leadingIcon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                trailingIcon = {
                    IconButton(onClick = { passwordVisible = !passwordVisible }) {
                        Icon(
                            imageVector = if (passwordVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = "切换密码可见性",
                        )
                    }
                },
                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onLogin(password) }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.borderSubtle,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    color = colors.danger,
                    fontSize = 12.sp,
                )
            }

            Button(
                onClick = { onLogin(password) },
                enabled = !loading && password.isNotBlank(),
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.textOnAccent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = colors.textOnAccent,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (loading) "正在登录..." else "进入片库", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
