package you.deepfuck.shortvideo.logging

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import you.deepfuck.shortvideo.BuildConfig
import you.deepfuck.shortvideo.data.MediaApi
import you.deepfuck.shortvideo.data.TvBoxHttpException

/**
 * Contextual metadata identifying the exact source, media item, route/line, and episode
 * currently being resolved or played so backend error logs can pinpoint root causes.
 */
data class PlaybackTelemetryContext(
    val sourceId: String = "",
    val sourceName: String = "",
    val vodId: String = "",
    val vodTitle: String = "",
    val lineName: String = "",
    val episodeName: String = "",
)

/**
 * Lightweight, silent fire-and-forget playback error reporter to oracle2
 * (`POST /api/client/playback-error`). Never throws, never blocks playback,
 * caps HTTP timeout at 3 seconds, and deduplicates identical failures for 60 seconds.
 */
class PlaybackErrorReporter private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val endpointUrl = MediaApi.BASE_URL.trimEnd('/') + "/api/client/playback-error"
    private val client = OkHttpClient.Builder()
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val recentEvents = ConcurrentHashMap<String, Long>()

    fun reportPlayerError(
        stage: String,
        telemetry: PlaybackTelemetryContext?,
        fallbackTitle: String?,
        fallbackVodId: String?,
        playUrl: String?,
        format: String?,
        positionMs: Long,
        durationMs: Long,
        error: PlaybackException,
    ) {
        report(
            stage = stage,
            sourceId = telemetry?.sourceId.orEmpty(),
            sourceName = telemetry?.sourceName.orEmpty(),
            vodId = telemetry?.vodId?.takeIf { it.isNotBlank() } ?: fallbackVodId.orEmpty(),
            vodTitle = telemetry?.vodTitle?.takeIf { it.isNotBlank() } ?: fallbackTitle.orEmpty(),
            lineName = telemetry?.lineName.orEmpty(),
            episodeName = telemetry?.episodeName.orEmpty(),
            playUrl = playUrl,
            format = format,
            positionMs = positionMs,
            durationMs = durationMs,
            errorCode = error.errorCodeName,
            throwable = error,
        )
    }

    fun reportResolveFailure(
        stage: String,
        sourceId: String,
        sourceName: String,
        vodId: String,
        vodTitle: String,
        lineName: String,
        episodeName: String,
        playUrl: String?,
        errorCode: String,
        throwable: Throwable?,
    ) {
        report(
            stage = stage,
            sourceId = sourceId,
            sourceName = sourceName,
            vodId = vodId,
            vodTitle = vodTitle,
            lineName = lineName,
            episodeName = episodeName,
            playUrl = playUrl,
            format = "unknown",
            positionMs = 0L,
            durationMs = 0L,
            errorCode = errorCode,
            throwable = throwable,
        )
    }

    fun report(
        stage: String,
        sourceId: String,
        sourceName: String,
        vodId: String,
        vodTitle: String,
        lineName: String,
        episodeName: String,
        playUrl: String?,
        format: String?,
        positionMs: Long,
        durationMs: Long,
        errorCode: String,
        throwable: Throwable?,
    ) {
        runCatching {
            val cleanSourceId = sourceId.trim()
            val cleanVodId = vodId.trim()
            val cleanLineName = lineName.trim()
            val cleanErrorCode = errorCode.trim().ifBlank { "UNKNOWN_ERROR" }

            val nowElapsed = SystemClock.elapsedRealtime()
            val dedupKey = "$cleanSourceId|$cleanVodId|$cleanLineName|$cleanErrorCode"
            val prevElapsed = recentEvents[dedupKey]
            if (prevElapsed != null && nowElapsed - prevElapsed < DEDUP_WINDOW_MS) {
                return
            }
            recentEvents[dedupKey] = nowElapsed
            if (recentEvents.size > MAX_DEDUP_ENTRIES) {
                recentEvents.entries.removeIf { nowElapsed - it.value >= DEDUP_WINDOW_MS }
            }

            val sanitizedUrl = sanitizePlayUrl(playUrl)
            val usedProxy = isLocalProxyUrl(playUrl)
            val safeDuration = if (durationMs > 0L && durationMs != C.TIME_UNSET) durationMs else 0L
            val safePosition = positionMs.coerceAtLeast(0L)
            val httpStatus = extractHttpStatus(throwable)
            val causeSummary = extractRootCauseSummary(throwable)

            val payload = JSONObject()
                .put("stage", stage.trim())
                .put("sourceId", cleanSourceId)
                .put("sourceName", sourceName.trim())
                .put("vodId", cleanVodId)
                .put("vodTitle", vodTitle.trim())
                .put("lineName", cleanLineName)
                .put("episodeName", episodeName.trim())
                .put("playUrl", sanitizedUrl)
                .put("format", format?.trim()?.takeIf { it.isNotBlank() } ?: "unknown")
                .put("usedProxy", usedProxy)
                .put("positionMs", safePosition)
                .put("durationMs", safeDuration)
                .put("errorCode", cleanErrorCode)
                .put("httpStatus", httpStatus ?: JSONObject.NULL)
                .put("cause", causeSummary)
                .put("appVersion", BuildConfig.VERSION_NAME)
                .put("networkType", detectNetworkType(appContext))
                .put("timestamp", System.currentTimeMillis())

            val body = payload.toString().toRequestBody(JSON_MEDIA_TYPE)
            val request = Request.Builder()
                .url(endpointUrl)
                .post(body)
                .build()

            client.newCall(request).enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        // Fire-and-forget: never disrupt playback
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.close()
                    }
                },
            )
        }
    }

    companion object {
        private const val TIMEOUT_SECONDS = 3L
        private const val DEDUP_WINDOW_MS = 60_000L
        private const val MAX_DEDUP_ENTRIES = 256
        private const val MAX_URL_LENGTH = 1024
        private const val MAX_CAUSE_LENGTH = 200
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        @Volatile
        private var instance: PlaybackErrorReporter? = null

        fun get(context: Context): PlaybackErrorReporter =
            instance ?: synchronized(this) {
                instance ?: PlaybackErrorReporter(context.applicationContext).also { instance = it }
            }

        internal fun extractHttpStatus(error: Throwable?): Int? {
            var current: Throwable? = error
            var depth = 0
            while (current != null && depth < 12) {
                when (current) {
                    is HttpDataSource.InvalidResponseCodeException -> return current.responseCode
                    is TvBoxHttpException -> return current.statusCode
                }
                current = current.cause
                depth += 1
            }
            return null
        }

        internal fun extractRootCauseSummary(error: Throwable?): String {
            if (error == null) return ""
            var current: Throwable = error
            var depth = 0
            while (current.cause != null && current.cause !== current && depth < 12) {
                current = current.cause!!
                depth += 1
            }
            val className = current.javaClass.simpleName.ifBlank { current.javaClass.name }
            val msg = current.message
                ?.replace('\r', ' ')
                ?.replace('\n', ' ')
                ?.trim()
                .orEmpty()
            val combined = if (msg.isNotBlank()) "$className: $msg" else className
            return if (combined.length > MAX_CAUSE_LENGTH) {
                combined.take(MAX_CAUSE_LENGTH)
            } else {
                combined
            }
        }

        internal fun sanitizePlayUrl(rawUrl: String?): String {
            val trimmed = rawUrl?.trim().orEmpty()
            if (trimmed.isEmpty()) return ""
            val cleaned = runCatching {
                val parsed = trimmed.toHttpUrlOrNull() ?: return@runCatching trimmed
                if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
                    parsed.newBuilder().username("").password("").build().toString()
                } else {
                    trimmed
                }
            }.getOrDefault(trimmed)
            return if (cleaned.length > MAX_URL_LENGTH) cleaned.take(MAX_URL_LENGTH) else cleaned
        }

        internal fun isLocalProxyUrl(rawUrl: String?): Boolean {
            val host = rawUrl?.trim()?.toHttpUrlOrNull()?.host ?: return false
            return host == "127.0.0.1" || host.equals("localhost", ignoreCase = true) || host == "::1"
        }

        private fun detectNetworkType(context: Context): String = runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching "未知"
            val network = cm.activeNetwork ?: return@runCatching "无网络"
            val caps = cm.getNetworkCapabilities(network) ?: return@runCatching "未知"
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WiFi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动网络"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "以太网"
                else -> "其他"
            }
        }.getOrDefault("未知")
    }
}
