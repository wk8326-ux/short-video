package you.deepfuck.shortvideo.data

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

internal fun normalizeMovieReleaseDate(value: String?): String? {
    val text = value?.trim().orEmpty()
    if (text.isEmpty()) return null
    val datePart = text.take(10)
    return runCatching { LocalDate.parse(datePart).toString() }.getOrElse { text }
}

enum class MediaSurface(val apiValue: String, val label: String) {
    SHORT("short", "短视频"),
    LONG("long", "长视频"),
    ASMR("asmr", "ASMR"),
    MOVIE("movie", "电影"),
    DRAMA("drama", "短剧"),
    ;

    val isFeed: Boolean get() = this == SHORT || this == LONG
}

enum class FeedMode(val apiValue: String, val label: String) {
    SHUFFLE("shuffle", "随机播放"),
    NEWEST("newest", "最新优先"),
    OLDEST("oldest", "最早优先"),
}

enum class AsmrFilter(val apiValue: String, val label: String) {
    ALL("all", "全部"),
    VIDEO("video", "视频"),
    AUDIO("audio", "音频"),
}

/**
 * How the movie wall lays its libraries out.
 *
 * [SHELVES] is the original wall: six tiles of every library with a "load more"
 * row underneath. [LIBRARIES] spends one tile on a library, drawn from the
 * covers it holds, so a wall of twenty libraries still fits on a screen.
 * [ROWS] gives every library one sideways-scrolling row, the way an Emby
 * library page reads.
 */
enum class MovieWallView(val apiValue: String, val label: String) {
    SHELVES("shelves", "分栏"),
    LIBRARIES("libraries", "媒体库"),
    ROWS("rows", "单行滑动"),
    ;

    companion object {
        fun fromValue(value: String?): MovieWallView =
            entries.firstOrNull { it.apiValue == value } ?: SHELVES
    }
}

enum class LibrarySection(val apiValue: String, val label: String) {
    FEED("feed", "短视频 / 长视频"),
    ASMR("asmr", "ASMR"),
    MOVIE("movie", "电影"),
    DRAMA("drama", "短剧"),
    ;

    val usesTreeScan: Boolean get() = this != ASMR
}

data class MediaEntry(
    val id: Long,
    val title: String,
    val size: Long,
    val modified: String?,
    val durationSeconds: Double?,
    val playUrl: String,
    val posterUrl: String?,
    val author: String? = null,
    val format: String? = null,
    val kind: String = "video",
    val requestHeaders: Map<String, String> = emptyMap(),
    val externalSubtitles: List<V1ExternalSubtitle> = emptyList(),
) {
    val isHls: Boolean get() = format.equals("m3u8", ignoreCase = true)
    val isAudio: Boolean get() = kind == "audio" && !isHls

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("size", size)
        .put("modified", modified)
        .put("duration", durationSeconds)
        .put("playUrl", playUrl)
        .put("posterUrl", posterUrl)
        .put("author", author)
        .put("format", format)
        .put("kind", kind)
        .put("requestHeaders", JSONObject(requestHeaders))

    companion object {
        fun fromJson(value: JSONObject): MediaEntry = MediaEntry(
            id = value.getLong("id"),
            title = value.optString("title"),
            size = value.optLong("size"),
            modified = value.optNullableString("modified"),
            durationSeconds = value.optDouble("duration").takeIf { it.isFinite() },
            playUrl = value.optString("playUrl"),
            posterUrl = value.optNullableString("posterUrl"),
            author = value.optNullableString("author"),
            format = value.optNullableString("format"),
            kind = value.optString("kind", "video"),
            requestHeaders = value.optJSONObject("requestHeaders")?.let { headers ->
                headers.keys().asSequence().associateWith { headers.getString(it) }
            }.orEmpty(),
        )
    }
}

data class FeedPage(
    val items: List<MediaEntry>,
    val nextCursor: String?,
    val total: Int,
    val scanRunning: Boolean,
)

data class AsmrAuthor(
    val name: String,
    val itemCount: Int,
    val videoCount: Int,
    val audioCount: Int,
    val modified: String?,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("itemCount", itemCount)
        .put("videoCount", videoCount)
        .put("audioCount", audioCount)
        .put("modified", modified)

    companion object {
        fun fromJson(value: JSONObject): AsmrAuthor = AsmrAuthor(
            name = value.optString("name"),
            itemCount = value.optInt("itemCount"),
            videoCount = value.optInt("videoCount"),
            audioCount = value.optInt("audioCount"),
            modified = value.optNullableString("modified"),
        )
    }
}

data class AsmrPage<T>(
    val items: List<T>,
    val total: Int,
    val nextOffset: Int?,
    val scanRunning: Boolean = false,
)

data class MovieItem(
    val id: Long,
    val videoId: Long,
    val title: String,
    val originalTitle: String?,
    val code: String? = null,
    val year: Int?,
    val overview: String,
    val posterUrl: String?,
    val backdropUrl: String?,
    val wallUrl: String? = null,
    val rating: Double?,
    val runtimeMinutes: Int?,
    val matchStatus: String,
    val matchConfidence: Double?,
    val playUrl: String,
    val modified: String?,
    val durationSeconds: Double?,
    val source: String? = null,
    val path: String? = null,
    val size: Long = 0L,
    val format: String? = null,
    val metadataProvider: String? = null,
    val releaseDate: String? = null,
    val yearEntity: MovieMetadataEntity? = null,
    val studioEntity: MovieMetadataEntity? = null,
    val genreEntities: List<MovieMetadataEntity> = emptyList(),
    val performerEntities: List<MovieMetadataEntity> = emptyList(),
    val resumePositionMs: Long = 0L,
    /** Whether this title sits in the account's favourites list. */
    val favorite: Boolean = false,
    val recommendationScore: Double? = null,
    val recommendationKeywordMatches: Int = 0,
    val recommendationPerformerMatches: Int = 0,
    val recommendationStudioMatches: Int = 0,
    /** TVBox identity and metadata survive catalog eviction while this movie is displayed. */
    val tvBoxRef: TvBoxMovieRef? = null,
) {
    val resumeFraction: Float
        get() {
            val durationMs = (
                durationSeconds?.times(1_000)?.toLong()
                    ?: runtimeMinutes?.times(60_000L)
                )?.takeIf { it > 0L } ?: return 0f
            return (resumePositionMs.toFloat() / durationMs).coerceIn(0f, 1f)
        }

    fun asMediaEntry(): MediaEntry = MediaEntry(
        id = videoId,
        title = title,
        size = size,
        modified = modified,
        durationSeconds = durationSeconds,
        playUrl = playUrl,
        posterUrl = posterUrl,
        format = format,
    )

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("videoId", videoId)
        .put("title", title)
        .put("originalTitle", originalTitle)
        .put("code", code)
        .put("year", year)
        .put("overview", overview)
        .put("posterUrl", posterUrl)
        .put("backdropUrl", backdropUrl)
        .put("wallUrl", wallUrl)
        .put("rating", rating)
        .put("runtimeMinutes", runtimeMinutes)
        .put("matchStatus", matchStatus)
        .put("matchConfidence", matchConfidence)
        .put("playUrl", playUrl)
        .put("modified", modified)
        .put("duration", durationSeconds)
        .put("source", source)
        .put("path", path)
        .put("size", size)
        .put("format", format)
        .put("metadataProvider", metadataProvider)
        .put("releaseDate", releaseDate)
        .put("yearEntity", yearEntity?.toJson() ?: JSONObject.NULL)
        .put("studioEntity", studioEntity?.toJson() ?: JSONObject.NULL)
        .put("genreEntities", metadataEntitiesToJson(genreEntities))
        .put("performerEntities", metadataEntitiesToJson(performerEntities))
        .put("resumePositionMs", resumePositionMs)
        .put("favorite", favorite)
        .put("tvBoxRef", tvBoxRef?.toJson())


    companion object {
        fun fromJson(value: JSONObject): MovieItem = MovieItem(
            id = value.getLong("id"),
            videoId = value.getLong("videoId"),
            title = value.optString("title"),
            originalTitle = value.optNullableString("originalTitle"),
            code = value.optNullableString("code"),
            year = value.optNullableInt("year"),
            overview = value.optString("overview"),
            posterUrl = value.optNullableString("posterUrl"),
            backdropUrl = value.optNullableString("backdropUrl"),
            wallUrl = value.optNullableString("wallUrl"),
            rating = value.optNullableDouble("rating"),
            runtimeMinutes = value.optNullableInt("runtimeMinutes"),
            matchStatus = value.optString("matchStatus", "pending"),
            matchConfidence = value.optNullableDouble("matchConfidence"),
            playUrl = value.optString("playUrl"),
            modified = value.optNullableString("modified"),
            durationSeconds = value.optNullableDouble("duration"),
            source = value.optNullableString("source"),
            path = value.optNullableString("path"),
            size = value.optLong("size"),
            format = value.optNullableString("format"),
            metadataProvider = value.optNullableString("metadataProvider"),
            releaseDate = normalizeMovieReleaseDate(value.optNullableString("releaseDate")),
            yearEntity = value.optJSONObject("yearEntity")?.let(MovieMetadataEntity::fromJson),
            studioEntity = value.optJSONObject("studioEntity")?.let(MovieMetadataEntity::fromJson),
            genreEntities = value.optObjectList("genreEntities", MovieMetadataEntity::fromJson),
            performerEntities = value.optObjectList("performerEntities", MovieMetadataEntity::fromJson),
            // "Continue watching" is answered by the server, so the resume
            // point has to survive the trip; the local store is merged on top.
            resumePositionMs = value.optLong("resumePositionMs"),
            // Only the detail response carries this; every other list leaves it
            // false, which is exactly what the wall needs to draw no heart.
            favorite = value.optBoolean("favorite"),
            recommendationScore = value.optDouble("recommendationScore").takeIf { it.isFinite() },
            recommendationKeywordMatches = value.optJSONObject("recommendationMatches")?.optInt("keywords") ?: 0,
            recommendationPerformerMatches = value.optJSONObject("recommendationMatches")?.optInt("performers") ?: 0,
            recommendationStudioMatches = value.optJSONObject("recommendationMatches")?.optInt("studios") ?: 0,
            tvBoxRef = value.optJSONObject("tvBoxRef")?.let(TvBoxMovieRef::fromJson),
        )
    }
}

data class MovieMetadataEntity(
    val id: Long,
    val type: String,
    val name: String,
    val movieCount: Int,
) {
    companion object {
        fun fromJson(value: JSONObject): MovieMetadataEntity = MovieMetadataEntity(
            id = value.getLong("id"),
            type = value.optString("type"),
            name = value.optString("name"),
            movieCount = value.optInt("movieCount"),
        )
    }
}

private fun MovieMetadataEntity.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("type", type)
    .put("name", name)
    .put("movieCount", movieCount)

private fun metadataEntitiesToJson(items: List<MovieMetadataEntity>): JSONArray = JSONArray().apply {
    items.forEach { put(it.toJson()) }
}

data class MovieMetadataPage(
    val entity: MovieMetadataEntity,
    val items: List<MovieItem>,
    val total: Int,
    val nextOffset: Int?,
) {
    companion object {
        fun fromJson(value: JSONObject): MovieMetadataPage = MovieMetadataPage(
            entity = MovieMetadataEntity.fromJson(value.getJSONObject("entity")),
            items = value.optObjectList("items", MovieItem::fromJson),
            total = value.optInt("total"),
            nextOffset = if (value.has("nextOffset") && !value.isNull("nextOffset")) {
                value.optInt("nextOffset")
            } else {
                null
            },
        )
    }
}

/**
 * One page of the favourites grid.
 *
 * Deliberately not a [MovieGroup]: a library is something the user added in
 * the admin screen and can reorder, while this is one flat list ordered by when
 * each heart was tapped.
 */
data class MovieFavoritesPage(
    val items: List<MovieItem>,
    val total: Int,
    val nextOffset: Int?,
)

data class LibraryResult(
    val id: String,
    val type: String,
    val section: String,
    val title: String,
    val subtitle: String,
    val posterUrl: String?,
    val author: String?,
    val media: MediaEntry?,
    val movie: MovieItem?,
    val drama: DramaItem?,
    val entity: MovieMetadataEntity?,
    val favorite: Boolean,
    private val rawJson: String = "",
) {
    val favoriteTargetId: String?
        get() = when {
            movie != null -> movie.id.toString()
            drama != null -> drama.id
            media != null -> media.id.toString()
            else -> null
        }

    fun toJson(): JSONObject = if (rawJson.isNotBlank()) {
        JSONObject(rawJson).put("favorite", favorite).apply {
            optJSONObject("movie")?.put("favorite", favorite)
        }
    } else {
        JSONObject()
            .put("id", id)
            .put("type", type)
            .put("section", section)
            .put("title", title)
            .put("subtitle", subtitle)
            .put("posterUrl", posterUrl)
            .put("author", author)
            .put("favorite", favorite)
            .apply { media?.let { put("media", it.toJson()) } }
    }

    companion object {
        fun fromJson(value: JSONObject): LibraryResult = LibraryResult(
            id = value.optString("id"),
            type = value.optString("type"),
            section = value.optString("section"),
            title = value.optString("title"),
            subtitle = value.optString("subtitle"),
            posterUrl = value.optNullableString("posterUrl"),
            author = value.optNullableString("author"),
            media = value.optJSONObject("media")?.let(MediaEntry::fromJson),
            movie = value.optJSONObject("movie")?.let(MovieItem::fromJson),
            drama = value.optJSONObject("drama")?.let(DramaItem::fromJson),
            entity = value.optJSONObject("entity")?.let(MovieMetadataEntity::fromJson),
            favorite = value.optBoolean("favorite"),
            rawJson = value.toString(),
        )
    }
}

data class LibraryResultsPage(
    val items: List<LibraryResult>,
    val total: Int,
    val nextOffset: Int?,
)

data class CatalogSyncPage(
    val serverRevision: Long,
    val nextCursor: Long,
    val nextOffset: Int?,
    val hasMore: Boolean,
    val sources: List<JSONObject>,
    val upserts: List<CatalogSyncItem>,
    val deletes: List<CatalogSyncDelete>,
) {
    companion object {
        fun fromJson(value: JSONObject): CatalogSyncPage = CatalogSyncPage(
            serverRevision = value.optLong("serverRevision"),
            nextCursor = value.optLong("nextCursor", value.optLong("serverRevision")),
            nextOffset = value.optNullableInt("nextOffset"),
            hasMore = value.optBoolean(
                "hasMore",
                value.optLong("nextCursor", value.optLong("serverRevision")) <
                    value.optLong("serverRevision"),
            ),
            sources = value.optObjectList("sources") { it },
            upserts = value.optObjectList("upserts", CatalogSyncItem::fromJson),
            deletes = value.optObjectList("deletes", CatalogSyncDelete::fromJson),
        )
    }
}

data class CatalogSyncItem(
    val entityType: String,
    val entityId: String,
    val section: String,
    val item: JSONObject,
) {
    companion object {
        fun fromJson(value: JSONObject): CatalogSyncItem = CatalogSyncItem(
            entityType = value.optString("entityType"),
            entityId = value.optString("entityId"),
            section = value.optString("section"),
            item = value.optJSONObject("item") ?: JSONObject(),
        )
    }
}

data class CatalogSyncDelete(
    val entityType: String,
    val entityId: String,
    val section: String,
    val sourceId: String?,
) {
    companion object {
        fun fromJson(value: JSONObject): CatalogSyncDelete = CatalogSyncDelete(
            entityType = value.optString("entityType"),
            entityId = value.optString("entityId"),
            section = value.optString("section"),
            sourceId = value.optNullableString("sourceId"),
        )
    }
}

data class AppSettings(val skin: String = "obsidian-coral")

data class MoviePage(
    val items: List<MovieItem>,
    val total: Int,
    val nextOffset: Int?,
    val scanRunning: Boolean,
)

/**
 * One section of the movie wall: exactly one media source the user added.
 *
 * [nextOffset] is the cursor of this section alone, so "load more" can never
 * pull titles from another library into it.
 */
data class MovieGroup(
    val sourceId: String,
    val name: String,
    val total: Int,
    val items: List<MovieItem>,
    val nextOffset: Int?,
) {
    val hasMore: Boolean get() = nextOffset != null

    fun replaceItems(
        items: List<MovieItem>,
        nextOffset: Int?,
        total: Int = this.total,
    ): MovieGroup = copy(items = items, nextOffset = nextOffset, total = total)

    /** Swaps one loaded title in place, e.g. after its detail resolves. */
    fun withItem(movie: MovieItem): MovieGroup =
        if (items.none { it.id == movie.id }) this else copy(
            items = items.map { if (it.id == movie.id) movie else it },
        )

    companion object {
        fun fromJson(value: JSONObject): MovieGroup = MovieGroup(
            sourceId = value.optString("sourceId"),
            name = value.optString("name"),
            total = value.optInt("total"),
            items = value.optObjectList("items", MovieItem::fromJson),
            nextOffset = value.optNullableInt("nextOffset"),
        )
    }
}

/** A user-facing source that owns one or more physical movie libraries. */
data class MovieSource(
    val id: String,
    val name: String,
    val provider: String,
    val libraryIds: List<String>,
    val libraryCount: Int,
    val total: Int,
) {
    companion object {
        fun fromJson(value: JSONObject): MovieSource = MovieSource(
            id = value.optString("id"),
            name = value.optString("name"),
            provider = value.optString("provider"),
            libraryIds = value.optStringList("libraryIds"),
            libraryCount = value.optInt("libraryCount"),
            total = value.optInt("total"),
        )
    }
}

data class MovieGroupPage(
    val groups: List<MovieGroup>,
    val total: Int,
    val scanRunning: Boolean,
    val sources: List<MovieSource> = emptyList(),
    val selectedSourceId: String? = null,
)

data class MovieGroupItems(
    val sourceId: String,
    val items: List<MovieItem>,
    val total: Int,
    val nextOffset: Int?,
)

data class DramaItem(
    val id: String,
    val title: String,
    val category: String?,
    val code: String?,
    val overview: String,
    val tags: List<String>,
    val episodeCount: Int,
    val posterUrl: String?,
    val matchStatus: String,
    val source: String?,
    val path: String?,
    /** Where the newest watch of this series stopped, for the resume strip. */
    val resumePositionMs: Long = 0L,
    /** Episode that position belongs to, straight from the server. */
    val resumeEpisodeId: Long? = null,
) {
    /** Categories arrive as raw folder names from the downloader. */
    val categoryLabel: String
        get() = category?.trim()?.takeIf { it.isNotEmpty() } ?: "短剧"

    val hasPoster: Boolean get() = posterUrl?.isNotBlank() == true

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("category", category)
        .put("code", code)
        .put("overview", overview)
        .put("tags", JSONArray(tags))
        .put("episodeCount", episodeCount)
        .put("posterUrl", posterUrl)
        .put("matchStatus", matchStatus)
        .put("source", source)
        .put("path", path)
        .put("resumePositionMs", resumePositionMs)
        .put("episodeId", resumeEpisodeId)

    companion object {
        fun fromJson(value: JSONObject): DramaItem = DramaItem(
            id = value.optString("id"),
            title = value.optString("title"),
            category = value.optNullableString("category"),
            code = value.optNullableString("code"),
            overview = value.optString("overview"),
            tags = value.optStringList("tags"),
            episodeCount = value.optInt("episodeCount"),
            posterUrl = value.optNullableString("posterUrl"),
            matchStatus = value.optString("matchStatus", "pending"),
            source = value.optNullableString("source"),
            path = value.optNullableString("path"),
           resumePositionMs = value.optLong("resumePositionMs"),
           resumeEpisodeId = value.optNullableLong("episodeId"),
       )
    }
}

/** Keep matched recent-watch items connected to the server poster proxy. */
internal fun DramaItem.normalizedPosterPath(): String? {
    val supplied = posterUrl?.trim()?.takeIf { it.isNotEmpty() }
    if (id.isBlank()) return supplied
    if (matchStatus.equals("matched", ignoreCase = true)) {
        // Metadata artwork must go through the server proxy. A legacy payload
        // may contain the upstream CDN URL, which is not reachable from the
        // phone and may still be encrypted. Keep the episode thumbnail only
        // when it is the explicit no-metadata fallback route.
        if (supplied == null || !supplied.startsWith("/api/videos/")) {
            return "/api/dramas/$id/poster"
        }
    }
    return supplied
}

/**
 * One section of the drama wall: exactly one category folder of the source
 * ("短剧", "漫剧", …), the way [MovieGroup] is one media source.
 *
 * [nextOffset] is the cursor of this section alone, so "load more" can never
 * pull series from another category into it.
 */
data class DramaGroup(
    val groupId: String,
    val sourceId: String = "",
    val category: String = "",
    val name: String,
    val total: Int,
    val items: List<DramaItem>,
    val nextOffset: Int?,
) {
    val hasMore: Boolean get() = nextOffset != null

    companion object {
        fun fromJson(value: JSONObject): DramaGroup = DramaGroup(
            groupId = value.optString("groupId"),
            sourceId = value.optString("sourceId"),
            category = value.optString("category", value.optString("name")),
            name = value.optString("name"),
            total = value.optInt("total"),
            items = value.optObjectList("items", DramaItem::fromJson),
            nextOffset = value.optNullableInt("nextOffset"),
        )
    }
}

data class DramaGroupPage(
    val groups: List<DramaGroup>,
    val total: Int,
    val scanRunning: Boolean,
    val sources: List<DramaSource> = emptyList(),
    val selectedSourceId: String? = null,
)

/** A user-facing drama source owning one or more category libraries. */
data class DramaSource(
    val id: String,
    val name: String,
    val provider: String,
    val libraryIds: List<String>,
    val libraryCount: Int,
    val total: Int,
) {
    companion object {
        fun fromJson(value: JSONObject): DramaSource = DramaSource(
            id = value.optString("id"),
            name = value.optString("name"),
            provider = value.optString("provider"),
            libraryIds = value.optStringList("libraryIds"),
            libraryCount = value.optInt("libraryCount"),
            total = value.optInt("total"),
        )
    }
}

data class DramaEpisode(
    val videoId: Long,
    val position: Int,
    val title: String,
    val durationSeconds: Double?,
    val modified: String?,
    val playUrl: String,
) {
    fun asMediaEntry(drama: DramaItem): MediaEntry = MediaEntry(
        id = videoId,
        title = "${drama.title} · 第${position}集",
        size = 0L,
        modified = modified,
        durationSeconds = durationSeconds,
        playUrl = playUrl,
        posterUrl = drama.posterUrl,
    )

    companion object {
        fun fromJson(value: JSONObject): DramaEpisode = DramaEpisode(
            videoId = value.getLong("videoId"),
            position = value.optInt("position"),
            title = value.optString("title"),
            durationSeconds = value.optNullableDouble("duration"),
            modified = value.optNullableString("modified"),
            playUrl = value.optString("playUrl"),
        )
    }
}

data class DramaDetail(
    val item: DramaItem,
    val episodes: List<DramaEpisode>,
) {
    companion object {
        fun fromJson(value: JSONObject): DramaDetail = DramaDetail(
            item = DramaItem.fromJson(value),
            episodes = value.optJSONArray("episodes")?.let { array ->
                buildList {
                    for (index in 0 until array.length()) {
                        array.optJSONObject(index)?.let { add(DramaEpisode.fromJson(it)) }
                    }
                }
            }.orEmpty(),
        )
    }
}

data class DramaPage(
    val items: List<DramaItem>,
    val total: Int,
    val nextOffset: Int?,
    val scanRunning: Boolean,
)

data class AdminStatus(
    val totalItems: Int,
    val totalBytes: Long,
    val guangyaItems: Int,
    val asmrItems: Int,
    val movieItems: Int,
    val dramaItems: Int,
    val scanRunning: Boolean,
    val scanLastSuccess: Long?,
    val scanLastError: String?,
    val sources: List<MediaLibrarySource>,
    val movieMetadata: MovieMetadataStatus,
    val dramaMetadata: MovieMetadataStatus,
    val fastStartRunning: Boolean,
    val fastStartOptimized: Int,
    val fastStartIssues: Int,
    val fastStartPending: Int,
)

data class MovieMetadataStatus(
    val running: Boolean,
    val sourceId: String?,
    val checked: Int,
    val total: Int,
    val matched: Int,
    val lastSuccess: Long?,
    val lastError: String?,
) {
    companion object {
        fun fromJson(value: JSONObject?): MovieMetadataStatus = MovieMetadataStatus(
            running = value?.optBoolean("running") == true,
            sourceId = value?.optNullableString("source"),
            checked = value?.optInt("checked") ?: 0,
            total = value?.optInt("total") ?: 0,
            matched = value?.optInt("matched") ?: 0,
            lastSuccess = value?.optLong("lastSuccess")?.takeIf { it > 0L },
            lastError = value?.optNullableString("lastError"),
        )
    }
}

data class MovieMetadataSummary(
    val total: Int,
    val pending: Int,
    val matched: Int,
    val ambiguous: Int,
    val unmatched: Int,
    val lastSuccess: Long?,
) {
    val needsReview: Int get() = ambiguous + unmatched

    companion object {
        fun fromJson(value: JSONObject?): MovieMetadataSummary? = value?.let {
            MovieMetadataSummary(
                total = it.optInt("total"),
                pending = it.optInt("pending"),
                matched = it.optInt("matched"),
                ambiguous = it.optInt("ambiguous"),
                unmatched = it.optInt("unmatched"),
                lastSuccess = it.optLong("lastSuccess").takeIf { value -> value > 0L },
            )
        }
    }
}

data class LibraryScanStatus(
    val running: Boolean,
    val lastSuccess: Long?,
    val lastError: String?,
    val directories: Int,
) {
    companion object {
        fun fromJson(value: JSONObject?): LibraryScanStatus = LibraryScanStatus(
            running = value?.optBoolean("running") == true,
            lastSuccess = value?.optLong("lastSuccess")?.takeIf { it > 0L },
            lastError = value?.optNullableString("lastError"),
            directories = value?.optInt("directories") ?: 0,
        )
    }
}

data class MediaLibrarySource(
    val id: String,
    val name: String,
    val provider: String,
    val baseUrl: String,
    val rootPath: String,
    /** Every folder this source scans; [rootPath] mirrors the first entry. */
    val rootPaths: List<String>,
    val excludedPaths: List<String>,
    val section: LibrarySection,
    val scanMode: String,
    val anonymous: Boolean,
    val usernameConfigured: Boolean,
    val tokenConfigured: Boolean,
    val enabled: Boolean,
    val videos: Int,
    val bytes: Long,
    val scan: LibraryScanStatus,
    val movieMetadata: MovieMetadataSummary?,
    val dramaMetadata: MovieMetadataSummary?,
    val parentSourceId: String?,
    val virtualCategoryId: String?,
    val virtualCategoryName: String?,
    val virtualCategoryType: String?,
    val sourceGroupId: String?,
    val sourceGroupName: String?,
) {
    /** Folders to show in the manager, tolerating payloads that predate [rootPaths]. */
    val effectiveRootPaths: List<String>
        get() = rootPaths.ifEmpty { listOf(rootPath.ifBlank { "/" }) }

    companion object {
        fun fromJson(value: JSONObject): MediaLibrarySource {
            val roots = value.optStringList("rootPaths")
            val legacyRoot = value.optString("rootPath", "/").ifBlank { "/" }
            return MediaLibrarySource(
            id = value.optString("id"),
            name = value.optString("name"),
            provider = value.optString("provider", "alist"),
            baseUrl = value.optString("baseUrl"),
            rootPath = roots.firstOrNull() ?: legacyRoot,
            rootPaths = roots.ifEmpty { listOf(legacyRoot) },
            excludedPaths = value.optStringList("excludedPaths"),
            section = LibrarySection.entries.firstOrNull {
                it.apiValue == value.optString("section")
            } ?: LibrarySection.FEED,
            scanMode = value.optString("scanMode", "tree"),
            anonymous = value.optBoolean("anonymous", true),
            usernameConfigured = value.optBoolean("usernameConfigured"),
            tokenConfigured = value.optBoolean("tokenConfigured"),
            enabled = value.optBoolean("enabled", true),
            videos = value.optInt("videos"),
            bytes = value.optLong("bytes"),
            scan = LibraryScanStatus.fromJson(value.optJSONObject("scan")),
            movieMetadata = MovieMetadataSummary.fromJson(value.optJSONObject("movieMetadata")),
            dramaMetadata = MovieMetadataSummary.fromJson(value.optJSONObject("dramaMetadata")),
            parentSourceId = value.optNullableString("parentSourceId"),
            virtualCategoryId = value.optNullableString("virtualCategoryId"),
            virtualCategoryName = value.optNullableString("virtualCategoryName"),
            virtualCategoryType = value.optNullableString("virtualCategoryType"),
            sourceGroupId = value.optNullableString("sourceGroupId"),
            sourceGroupName = value.optNullableString("sourceGroupName"),
            )
        }
    }
}

data class MediaSourceDraft(
    val name: String,
    val provider: String,
    val baseUrl: String,
    /** One entry per folder; the server keeps them all under the same source. */
    val rootPaths: List<String>,
    val excludedPaths: List<String> = emptyList(),
    val section: LibrarySection,
    val scanMode: String,
    val anonymous: Boolean,
    val token: String = "",
    val username: String = "",
    val password: String = "",
    val enabled: Boolean = true,
)

internal fun JSONObject.optNullableString(name: String): String? =
    if (isNull(name)) null else optString(name).takeIf { it.isNotBlank() }

private fun JSONObject.optStringList(name: String): List<String> =
    optJSONArray(name)?.let { array ->
        buildList {
            for (index in 0 until array.length()) {
                array.optString(index).trim().takeIf { it.isNotBlank() }?.let(::add)
            }
        }
    }.orEmpty()

private fun <T> JSONObject.optObjectList(name: String, parse: (JSONObject) -> T): List<T> =
    optJSONArray(name)?.let { array ->
        buildList {
            for (index in 0 until array.length()) {
                array.optJSONObject(index)?.let { add(parse(it)) }
            }
        }
    }.orEmpty()

private fun JSONObject.optNullableInt(name: String): Int? =
    if (!has(name) || isNull(name)) null else optInt(name)

private fun JSONObject.optNullableLong(name: String): Long? =
    if (!has(name) || isNull(name)) null else optLong(name)

private fun JSONObject.optNullableDouble(name: String): Double? =
    if (!has(name) || isNull(name)) null else optDouble(name).takeIf { it.isFinite() }
