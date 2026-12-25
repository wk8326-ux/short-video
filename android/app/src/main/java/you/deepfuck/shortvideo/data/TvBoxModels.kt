package you.deepfuck.shortvideo.data

import java.io.IOException
import org.json.JSONObject

data class TvBoxSite(
    val id: String,
    val key: String,
    val name: String,
    val api: String,
    val searchable: Boolean = true,
    val enabled: Boolean = true,
    val type: Int = 1,
    val spider: String? = null,
    val ext: String = "",
    val origin: String? = null,
    val layout: String = "grid",
)

data class TvBoxSubscription(
    val url: String,
    val name: String = "",
    val lastSyncedAtMs: Long = 0L,
    val siteCount: Int = 0,
)

data class TvBoxSubscriptionSyncSummary(
    val subscriptionCount: Int = 0,
    val added: Int = 0,
    val updated: Int = 0,
    val removed: Int = 0,
    val failedUrls: List<String> = emptyList(),
)

data class TvBoxConfig(
    val sites: List<TvBoxSite>,
    val origin: String? = null,
    val unsupportedSites: List<String> = emptyList(),
    val origins: List<String> = listOfNotNull(origin),
    val removedSites: List<String> = emptyList(),
    val subscriptions: List<TvBoxSubscription> = emptyList(),
)

/** Identity and metadata retained by a displayed movie independently of the evictable catalog cache. */
data class TvBoxMovieRef(
    val sourceId: String,
    val remoteId: String,
    internal val payloadJson: String,
) {
    internal fun toJson(): JSONObject = JSONObject()
        .put("sourceId", sourceId).put("remoteId", remoteId).put("payload", payloadJson)

    companion object {
        internal fun fromJson(value: JSONObject): TvBoxMovieRef = TvBoxMovieRef(
            value.getString("sourceId"), value.getString("remoteId"), value.getString("payload"),
        )
    }
}

/** [id] is the CMS's original category identifier, not its position in the list. */
data class TvBoxCategory(val id: String, val name: String)

data class TvBoxPage(
    val sourceId: String,
    val categoryId: String?,
    val page: Int,
    val items: List<MovieItem>,
    val total: Int,
    val pageCount: Int,
    val nextPage: Int?,
    val fromCache: Boolean = false,
)

data class TvBoxCatalog(
    val source: MovieSource,
    val categories: List<TvBoxCategory>,
    val page: TvBoxPage,
)

data class TvBoxEpisode(val id: Long, val name: String, val url: String, val index: Int)

data class TvBoxPlayLine(val id: String, val name: String, val episodes: List<TvBoxEpisode>)

data class TvBoxDetail(
    val sourceId: String,
    val remoteId: String,
    val movie: MovieItem,
    val playLines: List<TvBoxPlayLine>,
    val fromCache: Boolean = false,
)

data class TvBoxProgress(
    val sourceId: String,
    val movieId: Long,
    val lineId: String,
    val episodeId: Long,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAtMs: Long,
)

data class TvBoxSettings(
    val selectedSourceId: String? = null,
    val wallView: MovieWallView = MovieWallView.SHELVES,
    val muted: Boolean = false,
    val skin: String = "obsidian-coral",
)

class TvBoxConfigException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

class TvBoxProtocolException(message: String, cause: Throwable? = null) : IOException(message, cause)

class TvBoxHttpException(val statusCode: Int, message: String) : IOException(message)

class TvBoxPlaybackException(message: String) : IllegalArgumentException(message)

data class TvBoxFeedItem(
    val id: String,
    val title: String,
    val posterUrl: String,
    val remarks: String,
    val content: String,
    val playUrl: String,
    val playRoutes: List<Pair<String, String>> = emptyList(),
)

data class TvBoxFeedPage(
    val sourceId: String,
    val page: Int,
    val pageCount: Int,
    val shuffle: String,
    val categories: List<TvBoxCategory>,
    val items: List<TvBoxFeedItem>,
    val fromCache: Boolean = false,
)

data class TvBoxLiveRoom(
    val id: String,
    val name: String,
    val avatarUrl: String,
    val title: String,
    val remarks: String,
    val engine: String = "web",
    val embedUrl: String = "",
    val playUrl: String = "",
    val viewers: Int = 0,
    val username: String = "",
    val provider: String = "",
)

data class TvBoxLivePage(
    val sourceId: String,
    val page: Int,
    val pageCount: Int,
    val categories: List<TvBoxCategory>,
    val rooms: List<TvBoxLiveRoom>,
)
