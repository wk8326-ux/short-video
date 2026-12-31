package you.deepfuck.shortvideo.ui.dualtrack

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import coil.ImageLoader
import coil.compose.AsyncImage
import java.util.Locale
import kotlinx.coroutines.delay
import you.deepfuck.shortvideo.V1PrewarmStage
import you.deepfuck.shortvideo.data.V1MediaDetail
import you.deepfuck.shortvideo.data.V1PersonItem
import you.deepfuck.shortvideo.data.V1MediaRoute
import you.deepfuck.shortvideo.data.V1WatchHistoryRecord
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.outlined.Movie
import you.deepfuck.shortvideo.data.V1MediaItem
import you.deepfuck.shortvideo.data.V1StudioItem

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetailScreen(
    detail: V1MediaDetail?,
    loading: Boolean,
    error: String?,
    activeRoute: V1MediaRoute?,
    isFavorite: Boolean,
    historyRecord: V1WatchHistoryRecord?,
    imageLoader: ImageLoader,
    resolveImageUrl: (String?, Int) -> String,
    onClose: () -> Unit,
    onPlay: (episode: Int, startPositionMs: Long) -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenRoutes: () -> Unit,
    onRetry: () -> Unit,
    prewarmStage: V1PrewarmStage = V1PrewarmStage.IDLE,
    onOpenTag: (label: String, isGenre: Boolean) -> Unit = { _, _ -> },
    onOpenPerson: (V1PersonItem) -> Unit = {},
    onOpenStudio: (V1StudioItem) -> Unit = {},
    onOpenSimilar: (V1MediaItem) -> Unit = {},
) {
    val colors = LocalDualTrackColors.current
    val motionSkin = LocalMotionSkin.current
    var reverseOrder by remember(detail?.item?.id) { mutableStateOf(false) }
    var epPage by remember(detail?.item?.id) { mutableIntStateOf(0) }
    var synopsisExpanded by remember(detail?.item?.id) { mutableStateOf(false) }

    LaunchedEffect(activeRoute?.routeId) {
        epPage = 0
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgBase),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "返回",
                    tint = colors.textPrimary,
                )
            }
            Text(
                text = detail?.item?.title ?: "影视详情",
                color = colors.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (!error.isNullOrBlank() && detail?.routes.isNullOrEmpty()) {
            EmptyStateView(
                icon = Icons.Outlined.PlayArrow,
                title = "详情加载失败",
                subtitle = error,
                actionLabel = "重试",
                onAction = onRetry,
            )
        } else if (detail == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp)
            }
        } else {
            val item = detail.item
            val episodes = activeRoute?.episodes.orEmpty()
            val orderedEpisodes = if (reverseOrder) episodes.asReversed() else episodes
            val pageSize = 50
            val pageCount = ((orderedEpisodes.size + pageSize - 1) / pageSize).coerceAtLeast(1)
            val safePage = epPage.coerceIn(0, pageCount - 1)
            val slice = orderedEpisodes.drop(safePage * pageSize).take(pageSize)
            val useEmbyResume = detail.embyResumeEpisode != null &&
                detail.embyResumePositionSec >= 10.0 &&
                (historyRecord == null || (historyRecord.episode == detail.embyResumeEpisode && detail.embyResumePositionSec > historyRecord.positionSec + 15.0))
            val targetEpisode = if (useEmbyResume) detail.embyResumeEpisode!! else (historyRecord?.episode ?: 1)
            val targetStartMs = if (useEmbyResume) {
                (detail.embyResumePositionSec * 1000.0).toLong()
            } else {
                ((historyRecord?.positionSec ?: 0.0) * 1000.0).toLong()
            }
            val hasResumePoint = useEmbyResume || (historyRecord != null && historyRecord.positionSec >= 5.0)

            LazyColumn(
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                item {
                    var heroEntered by remember(item.id) { mutableStateOf(!motionSkin.enabled) }
                    LaunchedEffect(item.id, motionSkin.enabled) {
                        if (motionSkin.enabled) heroEntered = true
                    }
                    val heroScale by animateFloatAsState(
                        targetValue = if (heroEntered) 1f else 0.95f,
                        animationSpec = tween(durationMillis = motionSkin.expandDurationMs),
                        label = "detail_hero_settle",
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .graphicsLayer {
                                if (motionSkin.enabled) {
                                    scaleX = heroScale
                                    scaleY = heroScale
                                }
                            }
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(12.dp)),
                    ) {
                        PosterArtwork(
                            item = item,
                            imageLoader = imageLoader,
                            resolveImageUrl = resolveImageUrl,
                            widescreen = true,
                            widthHint = 1080,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f)),
                                    ),
                                ),
                        )
                        val bannerLogoUrl = detail.logoUrl.ifBlank { item.logoUrl }
                        var detailLogoFailed by remember(item.id, bannerLogoUrl) { mutableStateOf(false) }
                        if (bannerLogoUrl.isNotBlank() && !detailLogoFailed) {
                            AsyncImage(
                                model = resolveImageUrl(bannerLogoUrl, 480),
                                imageLoader = imageLoader,
                                contentDescription = item.title,
                                contentScale = ContentScale.Fit,
                                alignment = Alignment.BottomStart,
                                onError = { detailLogoFailed = true },
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(12.dp)
                                    .heightIn(max = 52.dp)
                                    .widthIn(max = 220.dp),
                            )
                        }
                        if (loading) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(10.dp)
                                    .size(22.dp),
                                color = Color.White,
                                strokeWidth = 2.dp,
                            )
                        }
                    }
                }

                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = item.title,
                            color = colors.textPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (item.en.isNotBlank() && !item.en.equals(item.title, ignoreCase = true)) {
                            Text(
                                text = item.en,
                                color = colors.textTertiary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val metaSummary = listOfNotNull(
                            item.year.takeIf { it > 0 }?.toString(),
                            item.region.takeIf { it.isNotBlank() && !it.equals("Emby", ignoreCase = true) },
                            item.category.takeIf { it.isNotBlank() },
                            item.qualityTag.takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                        if (item.rating > 0.1 || metaSummary.isNotBlank() || detail.officialRating.isNotBlank()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (item.rating > 0.1) {
                                    Text(
                                        text = String.format(Locale.US, "%.1f 分", item.rating),
                                        color = Color(0xFFFBBF24),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                if (detail.officialRating.isNotBlank()) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .border(0.8.dp, colors.borderSubtle, RoundedCornerShape(4.dp))
                                            .padding(horizontal = 5.dp, vertical = 1.dp),
                                    ) {
                                        Text(
                                            text = detail.officialRating,
                                            color = colors.textSecondary,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                                if (metaSummary.isNotBlank()) {
                                    Text(
                                        text = metaSummary,
                                        color = colors.textSecondary,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (detail.mediaSpecs.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                detail.mediaSpecs.forEach { spec ->
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(colors.accentSoft)
                                            .border(0.5.dp, colors.accentBorder, RoundedCornerShape(4.dp))
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = spec,
                                            color = colors.accent,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                            }
                        }
                        if (item.tags.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                item.tags.distinct().take(6).forEach { tag ->
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(colors.bgPanel)
                                            .border(0.5.dp, colors.borderSubtle, RoundedCornerShape(4.dp))
                                            .padding(horizontal = 7.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = tag,
                                            color = colors.textSecondary,
                                            fontSize = 11.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Inline Action Bar: Play/Resume + Favorite + Route selector
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProgressivePlayButton(
                            key = "${item.id}:${activeRoute?.routeId.orEmpty()}",
                            label = if (hasResumePoint) {
                                if (item.episodesCount > 1) "续播 第${targetEpisode}集" else "继续播放"
                            } else {
                                "立即播放"
                            },
                            enabled = activeRoute != null,
                            prewarmStage = prewarmStage,
                            onClick = { onPlay(targetEpisode, targetStartMs) },
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                        )

                        if (detail.routes.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.bgCard)
                                    .border(1.dp, colors.borderSubtle, RoundedCornerShape(8.dp))
                                    .skinBounceClickable(haptic = true, onClick = onOpenRoutes),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.SwapHoriz,
                                    contentDescription = "切换线路",
                                    tint = colors.textPrimary,
                                    modifier = Modifier.size(20.dp),
                                )
                                activeRoute?.let { route ->
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(5.dp),
                                    ) {
                                        HealthDot(route.health)
                                    }
                                }
                            }
                        }

                        val favIconScale by animateFloatAsState(
                            targetValue = if (isFavorite) 1.12f else 1f,
                            animationSpec = DualTrackMotion.MicroBounceSpring,
                            label = "fav_icon_pop",
                        )
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isFavorite) colors.accentSoft else colors.bgCard)
                                .border(
                                    1.dp,
                                    if (isFavorite) colors.accentBorder else colors.borderSubtle,
                                    RoundedCornerShape(8.dp),
                                )
                                .bounceClickable(pressedScale = 0.90f, haptic = true, onClick = onToggleFavorite),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (isFavorite) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder,
                                contentDescription = if (isFavorite) "取消收藏" else "加入收藏",
                                tint = if (isFavorite) colors.accent else colors.textPrimary,
                                modifier = Modifier
                                    .size(20.dp)
                                    .graphicsLayer {
                                        scaleX = favIconScale
                                        scaleY = favIconScale
                                    },
                            )
                        }
                    }
                }

                // Synopsis
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.bgCard)
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(10.dp))
                            .skinExpandContent()
                            .skinBounceClickable(isCard = true) { synopsisExpanded = !synopsisExpanded }
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (detail.director.isNotBlank() || detail.cast.isNotBlank()) {
                            Text(
                                text = listOfNotNull(
                                    detail.director.takeIf { it.isNotBlank() }?.let { "导演：$it" },
                                    detail.cast.takeIf { it.isNotBlank() }?.let { "主演：$it" },
                                ).joinToString("  ·  "),
                                color = colors.textTertiary,
                                fontSize = 11.sp,
                                maxLines = if (synopsisExpanded) 4 else 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = detail.synopsis,
                            color = colors.textSecondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            maxLines = if (synopsisExpanded) Int.MAX_VALUE else 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Clickable Genre, Tag & Studio Pills (Emby Genres + Tags/TagItems + Studios)
                val genrePairs = detail.genres.map { it to true }
                val tagPairs = detail.tags.filterNot { t -> detail.genres.any { it.equals(t, ignoreCase = true) } }.map { it to false }
                val clickableChips = (genrePairs + tagPairs).distinctBy { it.first.lowercase(Locale.ROOT) }
                if (clickableChips.isNotEmpty() || detail.studios.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = if (detail.studios.isNotEmpty()) "类型、标签与工作室" else "类型与标签",
                                color = colors.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                detail.studios.forEach { studio ->
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(colors.accentSoft)
                                            .border(1.dp, colors.accentBorder, RoundedCornerShape(999.dp))
                                            .bounceClickable(pressedScale = 0.94f) { onOpenStudio(studio) }
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Movie,
                                            contentDescription = null,
                                            tint = colors.accent,
                                            modifier = Modifier.size(12.dp),
                                        )
                                        Text(
                                            text = studio.name,
                                            color = colors.accent,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                                clickableChips.forEach { (chipLabel, isGenre) ->
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(colors.bgCard)
                                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(999.dp))
                                            .bounceClickable(pressedScale = 0.94f) { onOpenTag(chipLabel, isGenre) }
                                            .padding(horizontal = 11.dp, vertical = 5.dp),
                                    ) {
                                        Text(
                                            text = if (isGenre) chipLabel else "# $chipLabel",
                                            color = colors.textPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Cast & Director Avatar Strip (Emby People)
                if (detail.people.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "演职员",
                                color = colors.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(detail.people, key = { "${it.id}:${it.name}:${it.role}" }) { person ->
                                    Column(
                                        modifier = Modifier
                                            .width(64.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { onOpenPerson(person) }
                                            .padding(vertical = 2.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(56.dp)
                                                .clip(CircleShape)
                                                .background(colors.bgCard),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (person.avatarUrl.isNotBlank()) {
                                                AsyncImage(
                                                    model = resolveImageUrl(person.avatarUrl, 240),
                                                    imageLoader = imageLoader,
                                                    contentDescription = person.name,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize(),
                                                )
                                            } else {
                                                Text(
                                                    text = person.name.take(1),
                                                    color = colors.textSecondary,
                                                    fontSize = 18.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                            }
                                        }
                                        Text(
                                            text = person.name,
                                            color = colors.textPrimary,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (person.role.isNotBlank()) {
                                            Text(
                                                text = person.role,
                                                color = colors.textTertiary,
                                                fontSize = 10.sp,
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

                // Episodes
                if (episodes.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "选集 (${episodes.size})",
                                    color = colors.textPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(colors.bgPanel)
                                        .clickable { reverseOrder = !reverseOrder }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.SwapHoriz,
                                        contentDescription = null,
                                        tint = colors.textSecondary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = if (reverseOrder) "倒序" else "正序",
                                        color = colors.textSecondary,
                                        fontSize = 11.sp,
                                    )
                                }
                            }

                            if (pageCount > 1) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items((0 until pageCount).toList()) { idx ->
                                        val start = idx * pageSize + 1
                                        val end = ((idx + 1) * pageSize).coerceAtMost(orderedEpisodes.size)
                                        val active = idx == safePage
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(999.dp))
                                                .background(if (active) colors.accentSoft else colors.bgPanel)
                                                .border(
                                                    1.dp,
                                                    if (active) colors.accentBorder else colors.borderSubtle,
                                                    RoundedCornerShape(999.dp),
                                                )
                                                .clickable { epPage = idx }
                                                .padding(horizontal = 10.dp, vertical = 4.dp),
                                        ) {
                                            Text(
                                                text = "$start-$end",
                                                color = if (active) colors.accent else colors.textSecondary,
                                                fontSize = 11.sp,
                                            )
                                        }
                                    }
                                }
                            }

                            val hasRichEpisodes = slice.any { it.thumbUrl.isNotBlank() || it.overview.isNotBlank() }
                            if (hasRichEpisodes) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    slice.forEach { ep ->
                                        val isCurrent = targetEpisode == ep.num && hasResumePoint
                                        val epResumeMs = when {
                                            isCurrent -> targetStartMs
                                            ep.resumePositionSec >= 10.0 -> (ep.resumePositionSec * 1000.0).toLong()
                                            else -> 0L
                                        }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (isCurrent) colors.accentSoft else colors.bgCard)
                                                .border(
                                                    1.dp,
                                                    if (isCurrent) colors.accent else colors.borderSubtle,
                                                    RoundedCornerShape(10.dp),
                                                )
                                                .clickable { onPlay(ep.num, epResumeMs) }
                                                .padding(8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            if (ep.thumbUrl.isNotBlank()) {
                                                Box(
                                                    modifier = Modifier
                                                        .width(116.dp)
                                                        .aspectRatio(16f / 9f)
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(colors.bgPanel),
                                                ) {
                                                    AsyncImage(
                                                        model = resolveImageUrl(ep.thumbUrl, 480),
                                                        imageLoader = imageLoader,
                                                        contentDescription = ep.title,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier.fillMaxSize(),
                                                    )
                                                    if (ep.duration >= 60) {
                                                        Box(
                                                            modifier = Modifier
                                                                .align(Alignment.BottomEnd)
                                                                .padding(4.dp)
                                                                .clip(RoundedCornerShape(4.dp))
                                                                .background(Color.Black.copy(alpha = 0.68f))
                                                                .padding(horizontal = 4.dp, vertical = 1.dp),
                                                        ) {
                                                            Text(
                                                                text = "${ep.duration / 60}m",
                                                                color = Color.White,
                                                                fontSize = 9.sp,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                Text(
                                                    text = ep.title.ifBlank { ep.name.ifBlank { "第${ep.num}集" } },
                                                    color = if (isCurrent) colors.accent else colors.textPrimary,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (ep.overview.isNotBlank()) {
                                                    Text(
                                                        text = ep.overview,
                                                        color = colors.textSecondary,
                                                        fontSize = 11.sp,
                                                        lineHeight = 15.sp,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    slice.forEach { ep ->
                                        val isCurrent = targetEpisode == ep.num && hasResumePoint
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (isCurrent) colors.accentSoft else colors.bgCard)
                                                .border(
                                                    1.dp,
                                                    if (isCurrent) colors.accent else colors.borderSubtle,
                                                    RoundedCornerShape(8.dp),
                                                )
                                                .clickable {
                                                    val resumeMs = if (isCurrent) targetStartMs else 0L
                                                    onPlay(ep.num, resumeMs)
                                                }
                                                .padding(horizontal = 14.dp, vertical = 9.dp),
                                        ) {
                                            Text(
                                                text = ep.name.ifBlank { "${ep.num}" },
                                                color = if (isCurrent) colors.accent else colors.textPrimary,
                                                fontSize = 12.sp,
                                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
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

                // Similar Media Horizontal Strip (Emby /Items/{id}/Similar)
                if (detail.similarItems.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "更多类似影片",
                                color = colors.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(detail.similarItems, key = { "sim_${it.id}" }) { simItem ->
                                    Box(modifier = Modifier.width(108.dp)) {
                                        PosterCard(
                                            item = simItem,
                                            imageLoader = imageLoader,
                                            resolveImageUrl = resolveImageUrl,
                                            onClick = { onOpenSimilar(simItem) },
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
}

@Composable
private fun ProgressivePlayButton(
    key: String,
    label: String,
    enabled: Boolean,
    prewarmStage: V1PrewarmStage,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalDualTrackColors.current
    var targetProgress by remember(key) {
        mutableFloatStateOf(
            if (prewarmStage == V1PrewarmStage.RESOLVING_INFO || prewarmStage == V1PrewarmStage.RESOLVING_302) 0.08f else 1f,
        )
    }

    LaunchedEffect(prewarmStage) {
        when (prewarmStage) {
            V1PrewarmStage.IDLE, V1PrewarmStage.FAILED -> targetProgress = 1f
            V1PrewarmStage.RESOLVING_INFO -> {
                targetProgress = 0.12f
                delay(180L)
                targetProgress = 0.28f
            }
            V1PrewarmStage.RESOLVING_302 -> {
                if (targetProgress < 0.28f || targetProgress >= 0.99f) {
                    targetProgress = 0.28f
                }
                while (targetProgress < 0.88f) {
                    delay(120L)
                    targetProgress = (targetProgress + (0.90f - targetProgress) * 0.065f)
                        .coerceAtMost(0.88f)
                }
            }
            V1PrewarmStage.READY -> targetProgress = 1f
        }
    }

    val animatedProgress by animateFloatAsState(
        targetValue = targetProgress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = if (prewarmStage == V1PrewarmStage.READY) 260 else 220),
        label = "detail_play_prewarm_progress",
    )

    val motionSkin = LocalMotionSkin.current
    val coordinator = LocalMotionTransitionCoordinator.current
    val baseBg = if (colors.isDark) Color(0xFF474E5D) else Color(0xFF94A3B8)
    val playShape = if (motionSkin.enabled) RoundedCornerShape(999.dp) else RoundedCornerShape(8.dp)

    Box(
        modifier = modifier
            .onGloballyPositioned { coords ->
                if (motionSkin.enabled) {
                    coordinator.playCapsuleBounds = coords.boundsInRoot()
                }
            }
            .clip(playShape)
            .background(if (enabled) baseBg else baseBg.copy(alpha = 0.5f))
            .skinBounceClickable(enabled = enabled, haptic = true, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (enabled && animatedProgress > 0.005f) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .fillMaxWidth(animatedProgress)
                    .background(colors.accent),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 14.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.PlayArrow,
                contentDescription = null,
                tint = colors.textOnAccent,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = label,
                color = colors.textOnAccent,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}
