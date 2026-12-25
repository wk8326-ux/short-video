package you.deepfuck.shortvideo.data

import org.json.JSONArray
import org.json.JSONObject

enum class V1ThemeMode(val apiValue: String) {
    DARK("dark"),
    LIGHT("light");

    companion object {
        fun fromValue(raw: String?): V1ThemeMode =
            if (raw.equals("light", ignoreCase = true)) LIGHT else DARK
    }
}

enum class V1MainTab(val label: String) {
    CATALOG("影视"),
    FAVORITES("收藏"),
    SEARCH("搜索"),
    SETTINGS("设置"),
}

enum class V1SortMode(val apiValue: String, val label: String) {
    HOT("hot", "最新入库"),
    RATING("rating", "按评分"),
    YEAR("year", "按日期"),
    TITLE("title", "按名称");

    fun next(): V1SortMode = when (this) {
        HOT -> RATING
        RATING -> YEAR
        YEAR -> TITLE
        TITLE -> HOT
    }
}

enum class V1QualityFilter(val apiValue: String, val label: String) {
    ALL("全部", "全部画质"),
    UHD_4K("4K", "4K"),
    ;

    fun toggle(): V1QualityFilter = if (this == ALL) UHD_4K else ALL
}

enum class V1SourceFilter(val apiValue: String, val label: String) {
    ALL("all", "全部"),
    ALIST("alist", "网盘"),
    EMBY("emby", "Emby"),
    TVBOX("tvbox", "TVBox"),
}

enum class V1AspectMode(val label: String) {
    FIT("适应"),
    FILL("填充"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3");

    fun next(): V1AspectMode = when (this) {
        FIT -> FILL
        FILL -> RATIO_16_9
        RATIO_16_9 -> RATIO_4_3
        RATIO_4_3 -> FIT
    }

    companion object {
        fun fromValue(raw: String?): V1AspectMode =
            entries.firstOrNull { it.name == raw || it.label == raw } ?: FIT
    }
}

enum class V1PlayerMachineState {
    PREPARING,
    BUFFERING,
    PLAYING,
    PAUSED,
    SOURCE_SWITCHING,
    FALLBACK,
    FATAL_ERROR,
}

enum class V1DrawerMode {
    ROUTES,
    EPISODES,
    AUDIO_TRACKS,
    SUBTITLES,
    SETTINGS,
}

data class V1SourceBadge(
    val provider: String,
    val label: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("provider", provider)
        .put("label", label)

    companion object {
        fun fromJson(obj: JSONObject): V1SourceBadge = V1SourceBadge(
            provider = obj.optString("provider", "alist"),
            label = obj.optString("label", "AList"),
        )
    }
}

data class V1MediaItem(
    val id: String,
    val title: String,
    val en: String = "",
    val category: String = "电影",
    val year: Int = 2024,
    val rating: Double = 8.0,
    val hot: Int = 80,
    val region: String = "综合",
    val qualityTag: String = "1080P",
    val episodesCount: Int = 1,
    val duration: Int = 5400,
    val tags: List<String> = emptyList(),
    val posterUrl: String = "",
    val backdropUrl: String = "",
    val logoUrl: String = "",
    val palette: List<String> = DEFAULT_PALETTE,
    val sourceBadges: List<V1SourceBadge> = emptyList(),
    val routesCount: Int = 1,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("en", en)
        .put("category", category)
        .put("year", year)
        .put("rating", rating)
        .put("hot", hot)
        .put("region", region)
        .put("quality_tag", qualityTag)
        .put("episodes_count", episodesCount)
        .put("duration", duration)
        .put("tags", JSONArray(tags))
        .put("poster_url", posterUrl)
        .put("backdrop_url", backdropUrl)
        .put("logo_url", logoUrl)
        .put("palette", JSONArray(palette))
        .put("source_badges", JSONArray().apply { sourceBadges.forEach { put(it.toJson()) } })
        .put("routes_count", routesCount)

    companion object {
        val DEFAULT_PALETTE = listOf("#0E1726", "#1E3250", "#3B82F6")

        fun fromJson(obj: JSONObject): V1MediaItem {
            val rawPalette = obj.optJSONArray("palette").toStringList()
            return V1MediaItem(
                id = obj.optString("id"),
                title = obj.optString("title", "未命名"),
                en = obj.optString("en", ""),
                category = obj.optString("category", "电影").ifBlank { "电影" },
                year = obj.optInt("year", 2024).let { if (it <= 0) 2024 else it },
                rating = obj.optDouble("rating", 8.0).let { if (it.isNaN() || it <= 0.0) 8.0 else it },
                hot = obj.optInt("hot", 80),
                region = obj.optString("region", "综合").ifBlank { "综合" },
                qualityTag = obj.optString("quality_tag", obj.optString("qualityTag", "1080P")).ifBlank { "1080P" },
                episodesCount = obj.optInt("episodes_count", obj.optInt("episodesCount", 1)).coerceAtLeast(1),
                duration = obj.optInt("duration", 5400).coerceAtLeast(1),
                tags = obj.optJSONArray("tags").toStringList(),
                posterUrl = obj.optString("poster_url", obj.optString("posterUrl", "")),
                backdropUrl = obj.optString("backdrop_url", obj.optString("backdropUrl", "")),
                logoUrl = obj.optString("logo_url", obj.optString("logoUrl", "")),
                palette = if (rawPalette.size >= 3) rawPalette.take(3) else DEFAULT_PALETTE,
                sourceBadges = obj.optJSONArray("source_badges").toObjectList(V1SourceBadge::fromJson),
                routesCount = obj.optInt("routes_count", obj.optInt("routesCount", 1)).coerceAtLeast(1),
            )
        }
    }
}

data class V1EpisodeItem(
    val episodeId: String,
    val num: Int,
    val name: String,
    val title: String,
    val duration: Int,
    val overview: String = "",
    val thumbUrl: String = "",
    val resumePositionSec: Double = 0.0,
) {
    companion object {
        fun fromJson(obj: JSONObject): V1EpisodeItem = V1EpisodeItem(
            episodeId = obj.optString("episode_id", obj.optString("episodeId", "")),
            num = obj.optInt("num", 1).coerceAtLeast(1),
            name = obj.optString("name", "第 ${obj.optInt("num", 1)} 集"),
            title = obj.optString("title", obj.optString("name", "正片")),
            duration = obj.optInt("duration", 2700).coerceAtLeast(1),
        )
    }
}

data class V1MediaRoute(
    val routeId: String,
    val sourceId: String,
    val provider: String,
    val name: String,
    val shortName: String,
    val protocol: String,
    val quality: String,
    val latencyMs: Int,
    val circuit: String,
    val health: String,
    val isDefault: Boolean,
    val episodes: List<V1EpisodeItem>,
) {
    val isOpenCircuit: Boolean
        get() = circuit.equals("OPEN", ignoreCase = true)

    val isAlistTrack: Boolean
        get() = provider.equals("alist", ignoreCase = true) || provider.equals("openlist", ignoreCase = true)

    val isEmbyTrack: Boolean
        get() = provider.equals("emby", ignoreCase = true)

    companion object {
        fun fromJson(obj: JSONObject): V1MediaRoute = V1MediaRoute(
            routeId = obj.optString("route_id", obj.optString("routeId", "")),
            sourceId = obj.optString("source_id", obj.optString("sourceId", "")),
            provider = obj.optString("provider", "alist"),
            name = obj.optString("name", "默认线路"),
            shortName = obj.optString("short_name", obj.optString("shortName", obj.optString("name", "线路"))),
            protocol = obj.optString("protocol", "AList · 302 直链"),
            quality = obj.optString("quality", "1080P"),
            latencyMs = obj.optInt("latency", obj.optInt("latency_ms", 40)),
            circuit = obj.optString("circuit", obj.optString("circuit_state", "CLOSED")),
            health = obj.optString("health", "good"),
            isDefault = obj.optBoolean("is_default", false),
            episodes = obj.optJSONArray("episodes").toObjectList(V1EpisodeItem::fromJson),
        )
    }
}

data class V1PersonItem(
    val id: String,
    val name: String,
    val role: String = "",
    val type: String = "Actor",
    val avatarUrl: String = "",
)

data class V1StudioItem(
    val id: String = "",
    val name: String,
)

data class V1ExternalSubtitle(
    val url: String,
    val label: String,
    val language: String = "",
    val mimeType: String = "application/x-subrip",
)

data class V1MediaDetail(
    val item: V1MediaItem,
    val director: String = "",
    val cast: String = "",
    val synopsis: String = "暂无剧情简介。",
    val routes: List<V1MediaRoute> = emptyList(),
    val people: List<V1PersonItem> = emptyList(),
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val studios: List<V1StudioItem> = emptyList(),
    val logoUrl: String = "",
    val similarItems: List<V1MediaItem> = emptyList(),
    val mediaSpecs: List<String> = emptyList(),
    val officialRating: String = "",
    val embyResumeEpisode: Int? = null,
    val embyResumePositionSec: Double = 0.0,
    val embyResumeRouteId: String? = null,
) {
    companion object {
        fun fromJson(obj: JSONObject): V1MediaDetail = V1MediaDetail(
            item = V1MediaItem.fromJson(obj),
            director = obj.optString("director", ""),
            cast = obj.optString("cast", ""),
            synopsis = obj.optString("synopsis", "暂无剧情简介。").ifBlank { "暂无剧情简介。" },
            routes = obj.optJSONArray("routes").toObjectList(V1MediaRoute::fromJson),
        )
    }
}

data class V1FallbackRouteRef(
    val routeId: String,
    val name: String,
    val provider: String,
) {
    companion object {
        fun fromJson(obj: JSONObject): V1FallbackRouteRef = V1FallbackRouteRef(
            routeId = obj.optString("route_id", obj.optString("routeId", "")),
            name = obj.optString("name", ""),
            provider = obj.optString("provider", "alist"),
        )
    }
}

data class V1PlayInfo(
    val itemId: String,
    val routeId: String,
    val sourceId: String,
    val episode: Int,
    val playMode: String,
    val mediaUrl: String,
    val format: String,
    val playbackHeaders: Map<String, String>,
    val audioTracks: List<String>,
    val fallbackChain: List<V1FallbackRouteRef>,
    val externalSubtitles: List<V1ExternalSubtitle> = emptyList(),
) {
    val isHls: Boolean
        get() = format.equals("hls", ignoreCase = true) ||
            format.equals("m3u8", ignoreCase = true) ||
            mediaUrl.contains(".m3u8", ignoreCase = true) ||
            playMode.equals("proxy", ignoreCase = true) && format.isBlank()

    companion object {
        fun fromJson(obj: JSONObject): V1PlayInfo {
            val headersObj = obj.optJSONObject("playback_headers")
            val headers = buildMap {
                if (headersObj != null) {
                    val keys = headersObj.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val value = headersObj.optString(key)
                        if (value.isNotBlank()) put(key, value)
                    }
                }
            }
            return V1PlayInfo(
                itemId = obj.optString("item_id", ""),
                routeId = obj.optString("route_id", ""),
                sourceId = obj.optString("source_id", ""),
                episode = obj.optInt("episode", 1).coerceAtLeast(1),
                playMode = obj.optString("play_mode", "direct"),
                mediaUrl = obj.optString("media_url", ""),
                format = obj.optString("format", "mp4"),
                playbackHeaders = headers,
                audioTracks = obj.optJSONArray("audio_tracks").toStringList(),
                fallbackChain = obj.optJSONArray("fallback_chain").toObjectList(V1FallbackRouteRef::fromJson),
            )
        }
    }
}

data class V1FavoriteRecord(
    val itemId: String,
    val title: String,
    val posterUrl: String,
    val category: String,
    val year: Int,
    val rating: Double,
    val qualityTag: String,
    val meta: V1MediaItem?,
    val createdAt: Long,
) {
    fun toMediaItem(): V1MediaItem = meta ?: V1MediaItem(
        id = itemId,
        title = title,
        category = category,
        year = year,
        rating = rating,
        qualityTag = qualityTag,
        posterUrl = posterUrl,
        backdropUrl = posterUrl,
    )

    companion object {
        fun fromJson(obj: JSONObject): V1FavoriteRecord {
            val metaObj = obj.optJSONObject("meta")
            return V1FavoriteRecord(
                itemId = obj.optString("item_id", ""),
                title = obj.optString("title", "未命名"),
                posterUrl = obj.optString("poster_url", ""),
                category = obj.optString("category", "电影").ifBlank { "电影" },
                year = obj.optInt("year", 2024).let { if (it <= 0) 2024 else it },
                rating = obj.optDouble("rating", 8.0).let { if (it.isNaN() || it <= 0.0) 8.0 else it },
                qualityTag = obj.optString("quality_tag", "1080P").ifBlank { "1080P" },
                meta = metaObj?.let { V1MediaItem.fromJson(it) },
                createdAt = obj.optLong("created_at", 0L),
            )
        }
    }
}

data class V1WatchHistoryRecord(
    val itemId: String,
    val title: String,
    val posterUrl: String,
    val category: String,
    val episode: Int,
    val episodesCount: Int,
    val positionSec: Double,
    val durationSec: Double,
    val routeId: String?,
    val meta: V1MediaItem?,
    val updatedAt: Long,
) {
    fun toMediaItem(): V1MediaItem = meta ?: V1MediaItem(
        id = itemId,
        title = title,
        category = category,
        episodesCount = episodesCount,
        duration = durationSec.toInt().coerceAtLeast(1),
        posterUrl = posterUrl,
        backdropUrl = posterUrl,
    )

    companion object {
        fun fromJson(obj: JSONObject): V1WatchHistoryRecord {
            val metaObj = obj.optJSONObject("meta")
            val rawRoute = obj.optString("route_id", "").takeIf { it.isNotBlank() && it != "null" }
            return V1WatchHistoryRecord(
                itemId = obj.optString("item_id", ""),
                title = obj.optString("title", "未命名"),
                posterUrl = obj.optString("poster_url", ""),
                category = obj.optString("category", "电影").ifBlank { "电影" },
                episode = obj.optInt("episode", 1).coerceAtLeast(1),
                episodesCount = obj.optInt("episodes_count", 1).coerceAtLeast(1),
                positionSec = obj.optDouble("position_sec", 0.0).coerceAtLeast(0.0),
                durationSec = obj.optDouble("duration_sec", 3600.0).coerceAtLeast(1.0),
                routeId = rawRoute,
                meta = metaObj?.let { V1MediaItem.fromJson(it) },
                updatedAt = obj.optLong("updated_at", 0L),
            )
        }
    }
}

data class V1MediaSource(
    val id: String,
    val name: String,
    val provider: String,
    val protocol: String,
    val baseUrl: String,
    val rootPath: String,
    val rootPaths: List<String>,
    val section: String,
    val anonymous: Boolean,
    val usernameConfigured: Boolean,
    val tokenConfigured: Boolean,
    val quality: String,
    val latencyMs: Int?,
    val circuitState: String,
    val failCount: Int,
    val cooldownUntil: Long?,
    val health: String,
    val enabled: Boolean,
    val videos: Int,
    val bytes: Long,
    val scheme: String = "http",
    val host: String = "",
    val port: Int? = null,
    val username: String = "",
    val layout: String = "grid",
) {
    fun toRedactedExportJson(): String = JSONObject()
        .put("version", "v1-tvbox-export")
        .put(
            "source",
            JSONObject()
                .put("id", id)
                .put("name", name)
                .put("provider", provider)
                .put("baseUrl", baseUrl)
                .put("scheme", scheme)
                .put("host", host)
                .put("port", port ?: JSONObject.NULL)
                .put("username", username)
                .put("rootPath", rootPath)
                .put("quality", quality)
                .put("enabled", enabled)
                .put("anonymous", anonymous)
                .put("token", ""),
        )
        .toString(2)

    companion object {
        fun fromJson(obj: JSONObject): V1MediaSource {
            val latency = if (obj.isNull("latencyMs") || !obj.has("latencyMs")) null else obj.optInt("latencyMs")
            val cooldown = if (obj.isNull("cooldownUntil") || !obj.has("cooldownUntil")) null else obj.optLong("cooldownUntil")
            val portVal = if (obj.isNull("port") || !obj.has("port")) null else obj.optInt("port").takeIf { it in 1..65535 }
            return V1MediaSource(
                id = obj.optString("id", ""),
                name = obj.optString("name", "未命名源"),
                provider = obj.optString("provider", "alist"),
                protocol = obj.optString("protocol", "AList · 302 直链"),
                baseUrl = obj.optString("baseUrl", ""),
                rootPath = obj.optString("rootPath", "/").ifBlank { "/" },
                rootPaths = obj.optJSONArray("rootPaths").toStringList(),
                section = obj.optString("section", "movie").ifBlank { "movie" },
                anonymous = obj.optBoolean("anonymous", true),
                usernameConfigured = obj.optBoolean("usernameConfigured", false),
                tokenConfigured = obj.optBoolean("tokenConfigured", false),
                quality = obj.optString("quality", "自动").ifBlank { "自动" },
                latencyMs = latency,
                circuitState = obj.optString("circuitState", "CLOSED"),
                failCount = obj.optInt("failCount", 0),
                cooldownUntil = cooldown,
                health = obj.optString("health", "good"),
                enabled = obj.optBoolean("enabled", true),
                videos = obj.optInt("videos", 0),
                bytes = obj.optLong("bytes", 0L),
                scheme = obj.optString("scheme", "http").ifBlank { "http" },
                host = obj.optString("host", ""),
                port = portVal,
                username = obj.optString("username", ""),
                layout = when (obj.optString("layout", "grid").trim().lowercase()) {
                    "feed" -> "feed"
                    "live" -> "live"
                    else -> "grid"
                },
            )
        }
    }
}

data class V1PreflightResult(
    val ok: Boolean,
    val statusCode: Int,
    val latencyMs: Int,
    val protocol: String,
    val detail: String,
) {
    companion object {
        fun fromJson(obj: JSONObject): V1PreflightResult = V1PreflightResult(
            ok = obj.optBoolean("ok", false),
            statusCode = obj.optInt("status_code", obj.optInt("statusCode", 0)),
            latencyMs = obj.optInt("latency_ms", obj.optInt("latencyMs", 0)),
            protocol = obj.optString("protocol", ""),
            detail = obj.optString("detail", obj.optString("message", "")),
        )
    }
}

data class V1CatalogCategory(
    val id: String,
    val name: String,
)

data class V1AlistFolderTile(
    val path: String,
    val name: String,
    val thumb: String = "",
)

data class V1ExploreResponse(
    val categories: List<String>,
    val hero: List<V1MediaItem>,
    val items: List<V1MediaItem>,
    val total: Int,
    val categoryItems: List<V1CatalogCategory> = categories.map {
        V1CatalogCategory(id = if (it == "全部") "" else it, name = it)
    },
    val folders: List<V1AlistFolderTile> = emptyList(),
    val currentFolderPath: String? = null,
    val page: Int = 1,
    val hasMore: Boolean = false,
) {
    companion object {
        fun fromJson(obj: JSONObject): V1ExploreResponse {
            val cats = obj.optJSONArray("categories").toStringList().ifEmpty {
                listOf("全部")
            }
            return V1ExploreResponse(
                categories = cats,
                hero = obj.optJSONArray("hero").toObjectList(V1MediaItem::fromJson),
                items = obj.optJSONArray("items").toObjectList(V1MediaItem::fromJson),
                total = obj.optInt("total", 0),
                page = obj.optInt("page", 1).coerceAtLeast(1),
                hasMore = obj.optBoolean("has_more", false),
            )
        }
    }
}

data class V1SearchResponse(
    val query: String,
    val items: List<V1MediaItem>,
    val sourcesQueried: Int,
    val sourcesCompleted: Int,
    val sourcesFailed: Int,
) {
    companion object {
        fun fromJson(obj: JSONObject): V1SearchResponse = V1SearchResponse(
            query = obj.optString("query", ""),
            items = obj.optJSONArray("items").toObjectList(V1MediaItem::fromJson),
            sourcesQueried = obj.optInt("sources_queried", 0),
            sourcesCompleted = obj.optInt("sources_completed", 0),
            sourcesFailed = obj.optInt("sources_failed", 0),
        )
    }
}

data class V1AudioTrack(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val language: String,
    val selected: Boolean,
)

data class V1SubtitleTrack(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val language: String,
    val selected: Boolean,
)

private fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    return buildList {
        for (i in 0 until length()) {
            val v = optString(i).trim()
            if (v.isNotEmpty() && v != "null") add(v)
        }
    }
}

private fun <T> JSONArray?.toObjectList(parse: (JSONObject) -> T): List<T> {
    if (this == null) return emptyList()
    return buildList {
        for (i in 0 until length()) {
            optJSONObject(i)?.let { add(parse(it)) }
        }
    }
}
