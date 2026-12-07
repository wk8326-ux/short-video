package you.deepfuck.shortvideo.data

import android.content.Context
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Dual-track v1 HTTP client backed by FastAPI (v1 + auth + app update endpoints).
 * All session cookies are scoped strictly to the backend origin.
 */
class DualTrackApi(
    private val preferences: PlaybackPreferences,
    baseUrlString: String = MediaApi.BASE_URL,
) {
    private val baseUrl = baseUrlString.toHttpUrl()
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val original = chain.request()
            val request = if (original.url.host == baseUrl.host && original.url.port == baseUrl.port) {
                original.newBuilder().apply {
                    preferences.sessionCookie?.let { header("Cookie", it) }
                }.build()
            } else {
                original
            }
            val response = chain.proceed(request)
            if (request.url.host == baseUrl.host && request.url.port == baseUrl.port) {
                response.headers("Set-Cookie")
                    .firstOrNull { it.startsWith("short_session=") }
                    ?.substringBefore(';')
                    ?.let { cookie ->
                        preferences.sessionCookie = cookie.takeUnless { it == "short_session=" }
                    }
            }
            response
        }
        .build()

    fun hasSession(): Boolean = !preferences.sessionCookie.isNullOrBlank()

    fun authStatus(): Boolean =
        executeJson(Request.Builder().url(url("/api/auth/status")).get().build())
            .optBoolean("authenticated")

    fun login(password: String) {
        val body = JSONObject().put("password", password).toString().toRequestBody(JSON_MEDIA_TYPE)
        executeJson(
            Request.Builder()
                .url(url("/api/auth/login"))
                .post(body)
                .build(),
        )
    }

    fun logout() {
        runCatching {
            executeJson(
                Request.Builder()
                    .url(url("/api/auth/logout"))
                    .post(ByteArray(0).toRequestBody(null))
                    .build(),
            )
        }
        preferences.clearSession()
    }

    fun explore(
        category: String = "全部",
        sort: V1SortMode = V1SortMode.HOT,
        quality: V1QualityFilter = V1QualityFilter.ALL,
        limit: Int = 90,
    ): V1ExploreResponse {
        val target = url("/api/v1/media/explore").newBuilder()
            .addQueryParameter("category", category)
            .addQueryParameter("sort", sort.apiValue)
            .addQueryParameter("quality", quality.apiValue)
            .addQueryParameter("limit", limit.toString())
            .build()
        return V1ExploreResponse.fromJson(executeJson(Request.Builder().url(target).get().build()))
    }

    fun search(
        query: String,
        sourceFilter: V1SourceFilter = V1SourceFilter.ALL,
    ): V1SearchResponse {
        val target = url("/api/v1/media/search").newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("source_filter", sourceFilter.apiValue)
            .build()
        return V1SearchResponse.fromJson(executeJson(Request.Builder().url(target).get().build()))
    }

    fun detail(itemId: String): V1MediaDetail {
        val target = url("/api/v1/media/detail").newBuilder()
            .addQueryParameter("id", itemId)
            .build()
        return V1MediaDetail.fromJson(executeJson(Request.Builder().url(target).get().build()))
    }

    fun playInfo(
        itemId: String,
        routeId: String? = null,
        episode: Int = 1,
    ): V1PlayInfo {
        val target = url("/api/v1/media/play-info").newBuilder()
            .addQueryParameter("item_id", itemId)
            .addQueryParameter("episode", episode.coerceAtLeast(1).toString())
            .apply {
                if (!routeId.isNullOrBlank()) addQueryParameter("route_id", routeId)
            }
            .build()
        return V1PlayInfo.fromJson(executeJson(Request.Builder().url(target).get().build()))
    }

    fun favorites(): List<V1FavoriteRecord> {
        val payload = executeJson(Request.Builder().url(url("/api/v1/favorites")).get().build())
        val array = payload.optJSONArray("items") ?: return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { add(V1FavoriteRecord.fromJson(it)) }
            }
        }
    }

    fun putFavorite(item: V1MediaItem): V1FavoriteRecord {
        val target = baseUrl.newBuilder()
            .addPathSegments("api/v1/favorites")
            .addPathSegment(item.id)
            .build()
        val body = JSONObject()
            .put("title", item.title)
            .put("poster_url", item.posterUrl)
            .put("category", item.category)
            .put("year", item.year)
            .put("rating", item.rating)
            .put("quality_tag", item.qualityTag)
            .put("meta", item.toJson())
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        return V1FavoriteRecord.fromJson(executeJson(Request.Builder().url(target).put(body).build()))
    }

    fun deleteFavorite(itemId: String) {
        val target = baseUrl.newBuilder()
            .addPathSegments("api/v1/favorites")
            .addPathSegment(itemId)
            .build()
        executeJson(Request.Builder().url(target).delete().build())
    }

    fun history(limit: Int = 100): List<V1WatchHistoryRecord> {
        val target = url("/api/v1/history").newBuilder()
            .addQueryParameter("limit", limit.toString())
            .build()
        val payload = executeJson(Request.Builder().url(target).get().build())
        val array = payload.optJSONArray("items") ?: return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { add(V1WatchHistoryRecord.fromJson(it)) }
            }
        }
    }

    fun saveHistory(
        item: V1MediaItem,
        episode: Int,
        episodesCount: Int,
        positionSec: Double,
        durationSec: Double,
        routeId: String?,
    ): V1WatchHistoryRecord {
        val target = baseUrl.newBuilder()
            .addPathSegments("api/v1/history")
            .addPathSegment(item.id)
            .build()
        val body = JSONObject()
            .put("title", item.title)
            .put("poster_url", item.posterUrl)
            .put("category", item.category)
            .put("episode", episode.coerceAtLeast(1))
            .put("episodes_count", episodesCount.coerceAtLeast(1))
            .put("position_sec", positionSec.coerceAtLeast(0.0))
            .put("duration_sec", durationSec.coerceAtLeast(1.0))
            .put("route_id", routeId ?: JSONObject.NULL)
            .put("meta", item.toJson())
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        return V1WatchHistoryRecord.fromJson(executeJson(Request.Builder().url(target).put(body).build()))
    }

    fun deleteHistoryItem(itemId: String) {
        val target = baseUrl.newBuilder()
            .addPathSegments("api/v1/history")
            .addPathSegment(itemId)
            .build()
        executeJson(Request.Builder().url(target).delete().build())
    }

    fun clearAllHistory() {
        executeJson(Request.Builder().url(url("/api/v1/history")).delete().build())
    }

    fun sources(): List<V1MediaSource> {
        val payload = executeJson(Request.Builder().url(url("/api/v1/sources")).get().build())
        return parseSourcesArray(payload.optJSONArray("items"))
    }

    fun createSource(payload: JSONObject): V1MediaSource =
        V1MediaSource.fromJson(
            executeJson(
                Request.Builder()
                    .url(url("/api/v1/sources"))
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build(),
            ),
        )

    fun updateSource(sourceId: String, payload: JSONObject): V1MediaSource {
        val target = baseUrl.newBuilder()
            .addPathSegments("api/v1/sources")
            .addPathSegment(sourceId)
            .build()
        return V1MediaSource.fromJson(
            executeJson(
                Request.Builder()
                    .url(target)
                    .put(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build(),
            ),
        )
    }

    fun setSourceEnabled(source: V1MediaSource, enabled: Boolean): V1MediaSource {
        val patchTarget = baseUrl.newBuilder()
            .addPathSegments("api/v1/sources")
            .addPathSegment(source.id)
            .addPathSegment("enabled")
            .build()
        val patchBody = JSONObject()
            .put("enabled", enabled)
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        return try {
            V1MediaSource.fromJson(
                executeJson(
                    Request.Builder()
                        .url(patchTarget)
                        .patch(patchBody)
                        .build(),
                ),
            )
        } catch (error: ApiException) {
            if (error.statusCode != 404 && error.statusCode != 405) {
                throw error
            }
            val cleanRoot = source.rootPath.trim().ifBlank { "/" }
            val roots = source.rootPaths.ifEmpty { listOf(cleanRoot) }
            val fallbackPayload = JSONObject()
                .put("name", source.name)
                .put("provider", source.provider)
                .put("baseUrl", source.baseUrl)
                .put("rootPath", cleanRoot)
                .put("rootPaths", JSONArray(roots))
                .put("section", source.section)
                .put("anonymous", source.anonymous)
                .put("token", "")
                .put("quality", source.quality.ifBlank { "自动" })
                .put("enabled", enabled)
            updateSource(source.id, fallbackPayload)
        }
    }

    fun deleteSource(sourceId: String) {
        val target = baseUrl.newBuilder()
            .addPathSegments("api/v1/sources")
            .addPathSegment(sourceId)
            .build()
        executeJson(Request.Builder().url(target).delete().build())
    }

    fun pingAllSources(): List<V1MediaSource> {
        val payload = executeJson(
            Request.Builder()
                .url(url("/api/v1/sources/ping"))
                .post(ByteArray(0).toRequestBody(null))
                .build(),
        )
        return parseSourcesArray(payload.optJSONArray("items"))
    }

    fun preflightSource(payload: JSONObject): V1PreflightResult =
        V1PreflightResult.fromJson(
            executeJson(
                Request.Builder()
                    .url(url("/api/v1/sources/preflight"))
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build(),
            ),
        )

    fun importSourcesJson(payload: JSONObject): Pair<Int, List<V1MediaSource>> {
        val res = executeJson(
            Request.Builder()
                .url(url("/api/v1/sources/import"))
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build(),
        )
        return res.optInt("imported", 0) to parseSourcesArray(res.optJSONArray("items"))
    }

    fun reportSourceFailure(sourceId: String) {
        val target = baseUrl.newBuilder()
            .addPathSegments("api/v1/sources")
            .addPathSegment(sourceId)
            .addPathSegment("report-failure")
            .build()
        executeJson(
            Request.Builder()
                .url(target)
                .post(ByteArray(0).toRequestBody(null))
                .build(),
        )
    }

    fun appUpdate(): AppUpdateInfo =
        AppUpdateInfo.fromJson(executeJson(Request.Builder().url(url("/api/app/update")).get().build()))

    fun resolvePlaybackUrl(rawUrl: String): String =
        if (rawUrl.startsWith("https://", ignoreCase = true) || rawUrl.startsWith("http://", ignoreCase = true)) {
            rawUrl
        } else {
            url(rawUrl).toString()
        }

    fun resolveImageUrl(rawUrl: String?, widthHint: Int = 540): String {
        val value = rawUrl?.trim().orEmpty()
        if (value.isEmpty()) return ""
        if (value.startsWith("/api/v1/media/image-proxy")) {
            val resolved = url(value)
            return if (resolved.queryParameter("w") != null || widthHint <= 0) {
                resolved.toString()
            } else {
                resolved.newBuilder().addQueryParameter("w", widthHint.toString()).build().toString()
            }
        }
        if (value.startsWith("/")) {
            return url(value).toString()
        }
        return baseUrl.newBuilder()
            .addPathSegments("api/v1/media/image-proxy")
            .addQueryParameter("url", value)
            .apply { if (widthHint > 0) addQueryParameter("w", widthHint.toString()) }
            .build()
            .toString()
    }

    fun createImageLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
        .okHttpClient {
            client.newBuilder()
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }
        .memoryCache {
            MemoryCache.Builder(context)
                .maxSizePercent(0.25)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(context.cacheDir.resolve("movie-posters"))
                .maxSizeBytes(256L * 1024 * 1024)
                .build()
        }
        .crossfade(180)
        .build()

    private fun parseSourcesArray(array: JSONArray?): List<V1MediaSource> {
        if (array == null) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { add(V1MediaSource.fromJson(it)) }
            }
        }
    }

    private fun executeJson(request: Request): JSONObject = try {
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = runCatching { JSONObject(body).optString("detail") }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                throw ApiException(response.code, detail ?: "HTTP ${response.code}")
            }
            if (body.isBlank()) JSONObject() else JSONObject(body)
        }
    } catch (error: IOException) {
        if (error is ApiException) throw error
        throw IOException(error.message ?: "网络请求失败", error)
    }

    private fun url(path: String) = baseUrl.resolve(path)
        ?: throw IllegalArgumentException("Invalid API path: $path")

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
