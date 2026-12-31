@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class],
)

package you.deepfuck.shortvideo.media

import android.content.Context
import android.media.AudioManager
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import you.deepfuck.shortvideo.data.MediaApi
import you.deepfuck.shortvideo.data.MediaEntry
import you.deepfuck.shortvideo.data.MediaSurface
import you.deepfuck.shortvideo.data.PlaybackPreferences
import you.deepfuck.shortvideo.data.V1AudioTrack
import you.deepfuck.shortvideo.data.V1ExternalSubtitle
import you.deepfuck.shortvideo.data.V1SubtitleTrack
import you.deepfuck.shortvideo.logging.AppLogStore
import you.deepfuck.shortvideo.logging.PlaybackErrorReporter
import you.deepfuck.shortvideo.logging.PlaybackTelemetryContext

data class PlayerSnapshot(
    val mediaId: Long? = null,
    val title: String = "",
    val isAudio: Boolean = false,
    val isPlaying: Boolean = false,
    val playWhenReady: Boolean = false,
    val isBuffering: Boolean = false,
    val volume: Float = 0f,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedMs: Long = 0L,
    val error: String? = null,
    val playbackSpeed: Float = 1f,
    val bufferedPercentage: Int = 0,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val isReady: Boolean = false,
    val isEnded: Boolean = false,
    val downloadBytesPerSec: Long = 0L,
    val bufferReadyPercent: Int = -1,
    val renderedFirstFrameMediaId: Long? = null,
)

data class PlaybackEndedEvent(
    val mediaId: Long,
    val generation: Long,
)

internal fun volumeIndexForFraction(fraction: Float, maxVolume: Int): Int {
    if (maxVolume <= 0) return 0
    return (fraction.coerceIn(0f, 1f) * maxVolume).roundToInt().coerceIn(0, maxVolume)
}

internal fun volumeFractionForIndex(index: Int, maxVolume: Int): Float =
    if (maxVolume <= 0) 0f else index.coerceIn(0, maxVolume).toFloat() / maxVolume

internal class PlaybackIdentity {
    private var mediaId: Long? = null
    var generation: Long = 0L
        private set

    fun activate(mediaId: Long) {
        generation += 1L
        this.mediaId = mediaId
    }

    fun endedEvent(): PlaybackEndedEvent? = mediaId?.let {
        PlaybackEndedEvent(mediaId = it, generation = generation)
    }

    fun invalidateThen(playerMutation: () -> Unit) {
        generation += 1L
        mediaId = null
        playerMutation()
    }
}

internal class PlaybackErrorState {
    var error: String? = null
        private set

    fun record(error: String?) {
        if (error != null) this.error = error
    }

    fun clear() {
        error = null
    }
}

internal fun playbackUrl(entry: MediaEntry): String {
    val url = entry.playUrl
    return if (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) {
        url
    } else {
        requireNotNull(MediaApi.BASE_URL.toHttpUrl().resolve(url)).toString()
    }
}

internal fun playbackDataSpec(entry: MediaEntry): DataSpec = DataSpec.Builder()
    .setUri(playbackUrl(entry))
    .setHttpRequestHeaders(entry.requestHeaders)
    .build()

internal fun playbackQueueMatches(existing: List<MediaEntry>, requested: List<MediaEntry>): Boolean =
    existing.size == requested.size && existing.zip(requested).all { (previous, next) ->
        previous.id == next.id && previous.playUrl == next.playUrl && previous.requestHeaders == next.requestHeaders && mediaMimeType(previous) == mediaMimeType(next)
    }

internal class Ipv4PreferredDns(
    private val delegate: Dns = Dns.SYSTEM,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        if (addresses.size <= 1) return addresses
        return orderIpv4First(addresses)
    }

    companion object {
        internal fun orderIpv4First(addresses: List<InetAddress>): List<InetAddress> {
            val ipv4 = ArrayList<InetAddress>(addresses.size)
            val others = ArrayList<InetAddress>(addresses.size)
            for (addr in addresses) {
                if (addr is Inet4Address) ipv4.add(addr) else others.add(addr)
            }
            if (ipv4.isEmpty() || others.isEmpty()) return addresses
            return ipv4 + others
        }
    }
}

internal fun playbackHttpClient(
    sessionCookie: () -> String?,
    backendUrl: HttpUrl = MediaApi.BASE_URL.toHttpUrl(),
): OkHttpClient = OkHttpClient.Builder()
    .dns(Ipv4PreferredDns())
    .dispatcher(
        Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 12
        },
    )
    .connectTimeout(12, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .followRedirects(true)
    .followSslRedirects(true)
    .addNetworkInterceptor { chain ->
        // Network interceptors run again for every redirect and HLS resource request.
        val request = chain.request()
        val sameOrigin = request.url.scheme == backendUrl.scheme &&
            request.url.host == backendUrl.host && request.url.port == backendUrl.port
        chain.proceed(request.newBuilder().apply {
            removeHeader("Cookie")
            val original = chain.call().request().url
            val sameAsCallOrigin = request.url.scheme == original.scheme &&
                request.url.host == original.host &&
                request.url.port == original.port
            if (!sameAsCallOrigin) {
                removeHeader("X-Emby-Token")
                removeHeader("X-Emby-Authorization")
                removeHeader("Authorization")
            }
            if (sameOrigin) sessionCookie()?.takeUnless(String::isBlank)?.let { header("Cookie", it) }
            else {
                val fromBackend = original.scheme == backendUrl.scheme && original.host == backendUrl.host && original.port == backendUrl.port
                if (!fromBackend) request.header("Cookie")?.split(';')?.map(String::trim)
                    ?.filterNot { it.substringBefore('=').equals("short_session", true) }
                    ?.filter(String::isNotBlank)?.joinToString("; ")?.takeIf(String::isNotBlank)?.let { header("Cookie", it) }
            }
        }.build())
    }
    .build()

internal const val STREAM_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 MediaVault/2.2"

internal fun shouldUseCloudAcceleration(
    enableCloudAcceleration: Boolean,
    isHlsStream: Boolean,
): Boolean = enableCloudAcceleration && !isHlsStream

internal fun buildNativeDirectDataSourceFactory(
    httpClient: OkHttpClient,
    requestHeaders: Map<String, String>,
    transferListener: TransferListener,
): DataSource.Factory {
    val customUserAgent = requestHeaders.entries
        .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) && it.value.isNotBlank() }
        ?.value
    return OkHttpDataSource.Factory(httpClient)
        .setTransferListener(transferListener)
        .apply {
            setUserAgent(customUserAgent ?: STREAM_USER_AGENT)
            if (requestHeaders.isNotEmpty()) {
                setDefaultRequestProperties(requestHeaders)
            }
        }
}

internal class RealtimeBandwidthTracker(
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val windowMs: Long = 1500L,
    private val staleAfterMs: Long = 2200L,
) : TransferListener {
    private data class Sample(val timestampMs: Long, val bytes: Long)

    private val lock = Any()
    private val samples = ArrayDeque<Sample>()
    private var totalSinceReset: Long = 0L
    private var lastSampleAtMs: Long = 0L

    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

    override fun onBytesTransferred(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean,
        bytesTransferred: Int,
    ) {
        if (!isNetwork || bytesTransferred <= 0) return
        val now = clockMs()
        synchronized(lock) {
            totalSinceReset += bytesTransferred.toLong()
            lastSampleAtMs = now
            samples.addLast(Sample(now, bytesTransferred.toLong()))
            pruneLocked(now)
        }
    }

    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

    fun bytesPerSecond(): Long {
        val now = clockMs()
        synchronized(lock) {
            pruneLocked(now)
            if (samples.isEmpty() || now - lastSampleAtMs > staleAfterMs) return 0L
            val sumBytes = samples.sumOf { it.bytes }
            if (sumBytes <= 0L) return 0L
            val oldest = samples.first().timestampMs
            val spanMs = (now - oldest).coerceAtLeast(350L)
            return (sumBytes * 1000L) / spanMs
        }
    }

    fun transferredBytes(): Long = synchronized(lock) { totalSinceReset }

    fun reset() {
        synchronized(lock) {
            samples.clear()
            totalSinceReset = 0L
            lastSampleAtMs = 0L
        }
    }

    private fun pruneLocked(nowMs: Long) {
        while (samples.isNotEmpty() && nowMs - samples.first().timestampMs > windowMs) {
            samples.removeFirst()
        }
    }
}

internal class StreamRedirectResolver(
    client: OkHttpClient,
    private val cache: ResolvedPlayUrlCache,
    private val maxRedirects: Int = 5,
    private val nonRedirectHostTtlMs: Long = NON_REDIRECT_HOST_TTL_MS,
) {
    data class ResolveResult(
        val url: String,
        val cached: Boolean,
        val costMs: Long,
        val bypassed: Boolean = false,
    )

    private val inFlightRedirects = ConcurrentHashMap<String, CompletableFuture<String>>()
    private val nonRedirectHostUntilMs = ConcurrentHashMap<String, Long>()

    private val noRedirectClient: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    fun resolve(
        originalUrl: String,
        requestHeaders: Map<String, String> = emptyMap(),
        forceRefresh: Boolean = false,
    ): String = resolveWithMeta(originalUrl, requestHeaders, forceRefresh).url

    fun resolveWithMeta(
        originalUrl: String,
        requestHeaders: Map<String, String> = emptyMap(),
        forceRefresh: Boolean = false,
    ): ResolveResult {
        val startNs = System.nanoTime()
        if (isHlsUrl(originalUrl)) {
            return ResolveResult(originalUrl, cached = true, costMs = 0L)
        }
        val originUrl = originalUrl.toHttpUrlOrNull()
            ?: return ResolveResult(originalUrl, cached = true, costMs = 0L)
        if (originUrl.scheme !in setOf("http", "https")) {
            return ResolveResult(originalUrl, cached = true, costMs = 0L)
        }
        val originHostKey = hostKey(originUrl)
        if (forceRefresh) {
            cache.invalidate(originalUrl)
            nonRedirectHostUntilMs.remove(originHostKey)
        } else {
            cache.peek(originalUrl)?.let { hit ->
                return ResolveResult(url = hit, cached = true, costMs = 0L)
            }
            val bypassUntil = nonRedirectHostUntilMs[originHostKey]
            if (bypassUntil != null) {
                if (System.currentTimeMillis() < bypassUntil) {
                    return ResolveResult(url = originalUrl, cached = true, costMs = 0L, bypassed = true)
                }
                nonRedirectHostUntilMs.remove(originHostKey, bypassUntil)
            }
        }

        // Single-Flight: coalesce concurrent 302 resolves (e.g. detail prewarm + Play click)
        val created = CompletableFuture<String>()
        val existing = inFlightRedirects.putIfAbsent(originalUrl, created)
        if (existing != null) {
            val joined = runCatching { existing.get(15, TimeUnit.SECONDS) }.getOrDefault(originalUrl)
            val costMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            return ResolveResult(url = joined, cached = true, costMs = costMs)
        }

        var fetchedFromNetwork = false
        val resolvedUrl = try {
            runCatching {
                cache.resolve(originalUrl) {
                    fetchedFromNetwork = true
                    followRedirectsOnce(originUrl, requestHeaders)
                }
            }.getOrDefault(originalUrl).also { created.complete(it) }
        } catch (err: Throwable) {
            created.complete(originalUrl)
            originalUrl
        } finally {
            inFlightRedirects.remove(originalUrl, created)
        }
        val costMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
        return ResolveResult(url = resolvedUrl, cached = !fetchedFromNetwork, costMs = costMs)
    }

    fun invalidate(originalUrl: String) {
        cache.invalidate(originalUrl)
        originalUrl.toHttpUrlOrNull()?.let { nonRedirectHostUntilMs.remove(hostKey(it)) }
    }

    fun peekCached(originalUrl: String): String? =
        if (isHlsUrl(originalUrl)) originalUrl else cache.peek(originalUrl)

    private fun followRedirectsOnce(
        originUrl: HttpUrl,
        requestHeaders: Map<String, String>,
    ): String {
        var currentUrl = originUrl
        var sawRedirect = false
        val originHostKey = hostKey(originUrl)
        repeat(maxRedirects) {
            val filteredHeaders = filterHeadersForTarget(originUrl, currentUrl, requestHeaders)
            val reqBuilder = Request.Builder()
                .url(currentUrl)
                .get()
                .header("Range", "bytes=0-0")
            var hasUserAgent = false
            filteredHeaders.forEach { (key, value) ->
                if (key.equals("User-Agent", ignoreCase = true) && value.isNotBlank()) {
                    hasUserAgent = true
                }
                if (!key.equals("Range", ignoreCase = true) && value.isNotBlank()) {
                    reqBuilder.header(key, value)
                }
            }
            if (!hasUserAgent) {
                reqBuilder.header("User-Agent", STREAM_USER_AGENT)
            }
            noRedirectClient.newCall(reqBuilder.build()).execute().use { resp ->
                val code = resp.code
                val location = resp.header("Location")?.trim().orEmpty()
                if (code in setOf(301, 302, 303, 307, 308) && location.isNotEmpty()) {
                    sawRedirect = true
                    nonRedirectHostUntilMs.remove(originHostKey)
                    val nextUrl = currentUrl.resolve(location) ?: return currentUrl.toString()
                    if (isLikelyFinalMediaUrl(currentUrl, nextUrl)) {
                        return nextUrl.toString()
                    }
                    currentUrl = nextUrl
                } else {
                    if (!sawRedirect && code in setOf(200, 206) && nonRedirectHostTtlMs > 0L) {
                        nonRedirectHostUntilMs[originHostKey] = System.currentTimeMillis() + nonRedirectHostTtlMs
                    }
                    return currentUrl.toString()
                }
            }
        }
        return currentUrl.toString()
    }

    companion object {
        private const val NON_REDIRECT_HOST_TTL_MS = 10L * 60L * 1000L

        private fun hostKey(url: HttpUrl): String =
            "${url.scheme.lowercase(Locale.ROOT)}://${url.host.lowercase(Locale.ROOT)}:${url.port}"

        private val SENSITIVE_CROSS_ORIGIN_HEADERS = setOf(
            "x-emby-token",
            "x-emby-authorization",
            "authorization",
            "cookie",
        )

        fun sameOrigin(a: HttpUrl, b: HttpUrl): Boolean =
            a.scheme.equals(b.scheme, ignoreCase = true) &&
                a.host.equals(b.host, ignoreCase = true) &&
                a.port == b.port

        fun filterHeadersForTarget(
            originalUrl: HttpUrl,
            targetUrl: HttpUrl,
            headers: Map<String, String>,
        ): Map<String, String> {
            if (headers.isEmpty() || sameOrigin(originalUrl, targetUrl)) return headers
            return headers.filterKeys { key ->
                key.lowercase(Locale.ROOT) !in SENSITIVE_CROSS_ORIGIN_HEADERS
            }
        }

        private val INTERMEDIATE_REDIRECT_PREFIXES = listOf(
            "/d/",
            "/p/",
            "/videos/",
            "/emby/",
            "/jellyfin/",
            "/items/",
            "/redirect",
        )
        private val DIRECT_MEDIA_EXTENSIONS = listOf(
            ".mkv", ".mp4", ".mov", ".ts", ".avi", ".flv", ".webm", ".m4v",
        )
        private val SIGNED_QUERY_KEYS = setOf(
            "sign", "signature", "expires", "auth", "auth_key", "token",
            "ossaccesskeyid", "x-amz-signature", "k", "t", "st", "e", "md5",
        )

        internal fun isLikelyFinalMediaUrl(previousUrl: HttpUrl, nextUrl: HttpUrl): Boolean {
            if (sameOrigin(previousUrl, nextUrl)) return false
            val lowerPath = nextUrl.encodedPath.lowercase(Locale.ROOT)
            if (INTERMEDIATE_REDIRECT_PREFIXES.any { lowerPath.startsWith(it) }) return false
            val hasMediaExt = DIRECT_MEDIA_EXTENSIONS.any { lowerPath.endsWith(it) }
            val hasSignedQuery = nextUrl.queryParameterNames.any { it.lowercase(Locale.ROOT) in SIGNED_QUERY_KEYS }
            return hasMediaExt || hasSignedQuery
        }

        fun isHlsUrl(url: String): Boolean {
            val path = url.toHttpUrlOrNull()?.encodedPath?.lowercase(Locale.ROOT)
                ?: url.substringBefore('?').lowercase(Locale.ROOT)
            return path.endsWith(".m3u8") || path.endsWith(".m3u")
        }
    }
}

class PlaybackEngine(context: Context, private val api: MediaApi) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val logs = AppLogStore.get(context)
    private val errorReporter = PlaybackErrorReporter.get(context)
    private val cache = MediaCacheStore.get(context)
    private val cacheKeyFactory = StableCacheKeyFactory()
    private val resolvedPlayUrls = ResolvedPlayUrlCache(ttlMs = RESOLVED_URL_TTL_MS)
    private val streamRedirectCache = ResolvedPlayUrlCache(ttlMs = RESOLVED_URL_TTL_MS, maxEntries = 96)
    private val forceRefreshMediaIds = ConcurrentHashMap.newKeySet<Long>()
    private val forceRefreshStreamUrls = ConcurrentHashMap.newKeySet<String>()
    private var currentEntry: MediaEntry? = null
    private var currentTelemetry: PlaybackTelemetryContext? = null
    private var currentUseDiskCache: Boolean = true
    private var currentCloudAcceleration: Boolean = false
    private var currentUseRedirectCache: Boolean = false
    @Volatile
    private var pendingAutoPlay: Boolean = false
    private var hasRenderedFirstReady: Boolean = false
    private var renderedFirstFrameMediaId: Long? = null
    private var prepareStartedAtMs: Long = 0L
    private val startupMetricLock = Any()
    private var startup302Logged: Boolean = false
    private var startup302Ms: Long = -1L
    private var startup302Cached: Boolean = false
    private var startupHeadOpenLogged: Boolean = false
    private var startupHeadOpenMs: Long = -1L
    private var startupHeadHitMode: String = ""
    private var startupTailSeekLogged: Boolean = false
    private var startupTailSeekMs: Long = -1L
    private var startupTailSeekPos: Long = -1L
    private val queueEntries = linkedMapOf<Long, MediaEntry>()
    private var prefetchJob: Job? = null
    private val prefetchLock = Any()
    private var prefetchGeneration = 0L
    private var activeCacheWriter: CacheWriter? = null
    private var redirectRetryMediaId: Long? = null
    private val playbackIdentity = PlaybackIdentity()
    private val playbackError = PlaybackErrorState()
    private var onPlaybackEnded: ((PlaybackEndedEvent) -> Unit)? = null
    private var onMediaTransition: ((MediaEntry) -> Unit)? = null

    private val playbackPreferences = PlaybackPreferences(context.applicationContext)
    private val httpClient = playbackHttpClient({ playbackPreferences.sessionCookie })
    private val sharedParallelPool = ConnectionPool(24, 3, TimeUnit.MINUTES)
    private val cloudParallelHttpClient: OkHttpClient = httpClient.newBuilder()
        .connectionPool(sharedParallelPool)
        .protocols(listOf(Protocol.HTTP_1_1))
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 80
                maxRequestsPerHost = 32
            },
        )
        .build()
    private val bandwidthTracker = RealtimeBandwidthTracker()
    private val multiRangeChunkCache = MultiRangeChunkCache(maxChunks = 48)
    private val multiRangeThreadId = AtomicInteger(1)
    private val multiRangeExecutor: ExecutorService = Executors.newFixedThreadPool(
        MULTI_RANGE_POOL_THREADS,
        ThreadFactory { runnable ->
            Thread(runnable, "multi-range-${multiRangeThreadId.getAndIncrement()}").apply {
                isDaemon = true
            }
        },
    )
    private val multiRangeDataSourceFactory = MultiRangeDataSource.Factory(
        baseClient = cloudParallelHttpClient,
        userAgent = STREAM_USER_AGENT,
        transferListener = bandwidthTracker,
        chunkCache = multiRangeChunkCache,
        executor = multiRangeExecutor,
        onOpenMetric = ::recordMultiRangeOpenMetric,
        onFallback = { reason, code, pos ->
            logs.warning(
                "multi_range_fallback",
                "media=${currentEntry?.id} reason=$reason code=$code pos=$pos",
            )
        },
    )
    private val streamRedirectResolver = StreamRedirectResolver(httpClient, streamRedirectCache)
    private val upstreamFactory = ResolvingDataSource.Factory(
        OkHttpDataSource.Factory(httpClient)
            .setUserAgent(STREAM_USER_AGENT)
            .setTransferListener(bandwidthTracker),
    ) { dataSpec -> resolveDataSpec(dataSpec) }

    val cacheDataSourceFactory: CacheDataSource.Factory = CacheDataSource.Factory()
        .setCache(cache)
        .setCacheKeyFactory(cacheKeyFactory)
        .setUpstreamDataSourceFactory(upstreamFactory)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    private val loadControl: DefaultLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            35_000,               // minBufferMs: deeper cushion for cloud-drive jitter
            90_000,               // maxBufferMs: hold more decoded ahead buffer
            STARTUP_BUFFER_MS,    // bufferForPlaybackMs: crisp startup without instant underflow
            REBUFFER_PLAYBACK_MS, // bufferForPlaybackAfterRebufferMs: prevent post-seek stutter loops
        )
        .setTargetBufferBytes(128 * 1024 * 1024)
        .setPrioritizeTimeOverSizeThresholds(false)
        .setBackBuffer(15_000, true)
        .build()

    private val loudnessNormalizer = LoudnessNormalizerAudioProcessor(initialEnabled = false)

    val player: ExoPlayer = ExoPlayer.Builder(
        context,
        object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(loudnessNormalizer))
                .build()
        }.setEnableDecoderFallback(true),
    )
        .setLoadControl(loadControl)
        .setMediaSourceFactory(DefaultMediaSourceFactory(cacheDataSourceFactory))
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .setMaxSeekToPreviousPositionMs(Long.MAX_VALUE)
        .build()
        .apply {
            setSeekParameters(SeekParameters.CLOSEST_SYNC)
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
            setHandleAudioBecomingNoisy(true)
        }

    private val mutableSnapshot = MutableStateFlow(PlayerSnapshot())
    val snapshot: StateFlow<PlayerSnapshot> = mutableSnapshot.asStateFlow()

    init {
        player.addListener(
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) {
                        playbackError.clear()
                        val shouldEnsurePlay = pendingAutoPlay
                        pendingAutoPlay = false
                        if (shouldEnsurePlay && !player.playWhenReady && player.playerError == null) {
                            logs.info("player_autoplay_recover", "media=${currentEntry?.id}")
                            player.play()
                        }
                        if (!hasRenderedFirstReady && currentEntry != null) {
                            hasRenderedFirstReady = true
                            val firstFrameMs = (System.currentTimeMillis() - prepareStartedAtMs).coerceAtLeast(0L)
                            val kbps = bandwidthTracker.bytesPerSecond() / 1024L
                            val summary = synchronized(startupMetricLock) {
                                "media=${currentEntry?.id} totalMs=$firstFrameMs redirectMs=$startup302Ms(cached=$startup302Cached) headOpenMs=$startupHeadOpenMs($startupHeadHitMode) tailSeekMs=$startupTailSeekMs(pos=$startupTailSeekPos) kbps=$kbps"
                            }
                            logs.info("player_first_frame", summary)
                        }
                    }
                    publish()
                    if (playbackState == Player.STATE_ENDED && player.playbackState == Player.STATE_ENDED) {
                        playbackIdentity.endedEvent()?.let { onPlaybackEnded?.invoke(it) }
                    }
                }
                override fun onRenderedFirstFrame() {
                    renderedFirstFrameMediaId = currentEntry?.id
                    publish()
                }
                override fun onTracksChanged(tracks: Tracks) = publish()
                override fun onIsPlayingChanged(isPlaying: Boolean) = publish()

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    logs.info("player_pwr_changed", "media=${currentEntry?.id} pwr=$playWhenReady reason=$reason")
                    publish()
                }

                override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                    if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
                        logs.info("player_suppressed", "media=${currentEntry?.id} reason=$playbackSuppressionReason")
                    }
                    publish()
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    val entry = mediaItem
                        ?.mediaId
                        ?.toLongOrNull()
                        ?.let(queueEntries::get)
                        ?: return
                    if (currentEntry == entry) {
                        publish()
                        return
                    }
                    playbackIdentity.activate(entry.id)
                    redirectRetryMediaId = null
                    currentEntry = entry
                    publish()
                    logs.info("player_transition", "media=${entry.id} reason=$reason")
                    onMediaTransition?.invoke(entry)
                }

                override fun onPlayerError(error: PlaybackException) {
                    val entry = currentEntry
                    if (entry == null) {
                        logs.info("player_error_ignored_after_stop", "code=${error.errorCodeName}")
                        return
                    }
                    logs.error(
                        "player_error",
                        "media=${entry.id} code=${error.errorCodeName}",
                        error,
                    )
                    if (!retryWithFreshRedirect(error)) {
                        errorReporter.reportPlayerError(
                            stage = "player_error",
                            telemetry = currentTelemetry,
                            fallbackTitle = entry.title,
                            fallbackVodId = entry.id.toString(),
                            playUrl = entry.playUrl,
                            format = entry.format,
                            positionMs = player.currentPosition.coerceAtLeast(0L),
                            durationMs = player.duration,
                            error = error,
                        )
                        publish(error.errorCodeName)
                    }
                }
            },
        )
        publish()
    }

    fun play(
        entry: MediaEntry,
        resumePositionMs: Long,
        autoPlay: Boolean = true,
        queue: List<MediaEntry> = listOf(entry),
        useDiskCache: Boolean = true,
        enableCloudAcceleration: Boolean = false,
        useRedirectCache: Boolean = enableCloudAcceleration,
        normalizeLoudness: Boolean = false,
        telemetry: PlaybackTelemetryContext? = null,
    ): Boolean {
        currentTelemetry = telemetry
        loudnessNormalizer.enabled = normalizeLoudness
        playbackError.clear()
        val normalizedQueue = normalizeQueue(entry, queue)
        val queueIds = normalizedQueue.map(MediaEntry::id)
        if (currentUseDiskCache == useDiskCache &&
            currentCloudAcceleration == enableCloudAcceleration &&
            currentUseRedirectCache == useRedirectCache &&
            playbackQueueMatches(queueEntries.values.toList(), normalizedQueue) &&
            player.mediaItemCount == queueIds.size
        ) {
            return runCatching {
                normalizedQueue.forEach { queueEntries[it.id] = it }
                val targetIndex = normalizedQueue.indexOfFirst { it.id == entry.id }
                val changed = currentEntry?.id != entry.id || player.currentMediaItemIndex != targetIndex
                currentEntry = entry
                if (changed) {
                    playbackIdentity.activate(entry.id)
                    redirectRetryMediaId = null
                    player.seekTo(targetIndex, resumePositionMs.coerceAtLeast(0L))
                    onMediaTransition?.invoke(entry)
                }
                if (player.playerError != null) player.prepare()
                pendingAutoPlay = autoPlay
                if (autoPlay) player.play() else player.pause()
                publish()
            }.onFailure {
                logs.error("player_resume_failed", "media=${entry.id}", it)
            }.isSuccess
        }
        return runCatching {
            playbackIdentity.activate(entry.id)
            redirectRetryMediaId = null
            hasRenderedFirstReady = false
            prepareStartedAtMs = System.currentTimeMillis()
            synchronized(startupMetricLock) {
                startup302Logged = false
                startup302Ms = -1L
                startup302Cached = false
                startupHeadOpenLogged = false
                startupHeadOpenMs = -1L
                startupHeadHitMode = ""
                startupTailSeekLogged = false
                startupTailSeekMs = -1L
                startupTailSeekPos = -1L
            }
            bandwidthTracker.reset()
            if (!useDiskCache && enableCloudAcceleration) {
                val cachedResolved = streamRedirectResolver.peekCached(entry.playUrl)
                if (!cachedResolved.isNullOrBlank()) {
                    multiRangeChunkCache.ensureUrl(cachedResolved)
                } else {
                    multiRangeChunkCache.clear()
                }
            } else {
                multiRangeChunkCache.clear()
            }
            pendingAutoPlay = autoPlay
            currentUseDiskCache = useDiskCache
            currentCloudAcceleration = enableCloudAcceleration
            currentUseRedirectCache = useRedirectCache
            currentEntry = entry
            renderedFirstFrameMediaId = null
            mutableSnapshot.value = PlayerSnapshot(
                mediaId = entry.id,
                title = entry.title,
                isAudio = entry.isAudio,
                isPlaying = false,
                playWhenReady = autoPlay,
                isBuffering = true,
                volume = mutableSnapshot.value.volume,
                positionMs = resumePositionMs.coerceAtLeast(0L),
                playbackSpeed = player.playbackParameters.speed,
                isReady = false,
                isEnded = false,
                downloadBytesPerSec = 0L,
                bufferReadyPercent = -1,
            )
            queueEntries.clear()
            normalizedQueue.forEach { queueEntries[it.id] = it }
            val startIndex = normalizedQueue.indexOfFirst { it.id == entry.id }
            player.setMediaSources(
                normalizedQueue.map { queued ->
                    val factory: DataSource.Factory = if (useDiskCache) {
                        if (queued.requestHeaders.isEmpty()) cacheDataSourceFactory else CacheDataSource.Factory()
                            .setCache(cache).setCacheKeyFactory(cacheKeyFactory)
                            .setUpstreamDataSourceFactory(
                                ResolvingDataSource.Factory(
                                    OkHttpDataSource.Factory(httpClient)
                                        .setUserAgent(STREAM_USER_AGENT)
                                        .setTransferListener(bandwidthTracker)
                                        .setDefaultRequestProperties(queued.requestHeaders),
                                ) { spec -> resolveDataSpec(spec) },
                            )
                            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                    } else {
                        val isHlsStream = mediaMimeType(queued) == MimeTypes.APPLICATION_M3U8 ||
                            StreamRedirectResolver.isHlsUrl(queued.playUrl)
                        if (shouldUseCloudAcceleration(enableCloudAcceleration, isHlsStream)) {
                            ResolvingDataSource.Factory(
                                multiRangeDataSourceFactory,
                            ) { spec -> resolveDirectStreamDataSpec(spec, queued.requestHeaders) }
                        } else if (useRedirectCache && !isHlsStream) {
                            // Single persistent HTTP/2 long-lived stream with 302 Single-Flight caching
                            // and cross-origin header filtering (preserving identical UA as 302 probe).
                            ResolvingDataSource.Factory(
                                buildNativeDirectDataSourceFactory(
                                    httpClient = httpClient,
                                    requestHeaders = emptyMap(),
                                    transferListener = bandwidthTracker,
                                ),
                            ) { spec -> resolveDirectStreamDataSpec(spec, queued.requestHeaders) }
                        } else {
                            // TVBox (HLS / MP4 / spider) and all HLS streams bypass 302 per-segment probe
                            // and HTTP/1.1 multi-range, keeping HTTP/2 multiplexing and custom site headers.
                            buildNativeDirectDataSourceFactory(
                                httpClient = httpClient,
                                requestHeaders = queued.requestHeaders,
                                transferListener = bandwidthTracker,
                            )
                        }
                    }
                    DefaultMediaSourceFactory(factory).createMediaSource(mediaItem(queued))
                },
                startIndex,
                resumePositionMs.coerceAtLeast(0L),
            )
            player.playWhenReady = autoPlay
            player.prepare()
            if (autoPlay) player.play()
            publish()
            logs.info(
                "player_prepare",
                "media=${entry.id} kind=${if (entry.isAudio) "audio" else "video"} diskCache=$useDiskCache redirectCache=$useRedirectCache cloudAccel=$enableCloudAcceleration queue=${normalizedQueue.size} resumeMs=$resumePositionMs autoPlay=$autoPlay",
            )
        }.onFailure { error ->
            currentEntry = null
            queueEntries.clear()
            playbackIdentity.invalidateThen { runCatching { player.clearMediaItems() } }
            publish(error.javaClass.simpleName)
            logs.error("player_prepare_failed", "media=${entry.id}", error)
        }.isSuccess
    }

    fun playStream(
        mediaKey: Long,
        title: String,
        url: String,
        isHls: Boolean,
        resumePositionMs: Long,
        headers: Map<String, String> = emptyMap(),
        autoPlay: Boolean = true,
        format: String? = null,
        bypassDiskCache: Boolean = true,
        enableCloudAcceleration: Boolean = false,
        useRedirectCache: Boolean = enableCloudAcceleration,
        externalSubtitles: List<V1ExternalSubtitle> = emptyList(),
        normalizeLoudness: Boolean = false,
        telemetry: PlaybackTelemetryContext? = null,
    ): Boolean {
        val cleanFormat = if (isHls) {
            "m3u8"
        } else {
            format?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() && it != "unknown" }
        }
        val entry = MediaEntry(
            id = mediaKey,
            title = title,
            size = 0L,
            modified = null,
            durationSeconds = null,
            playUrl = url,
            posterUrl = null,
            format = cleanFormat,
            kind = "video",
            requestHeaders = headers,
            externalSubtitles = externalSubtitles,
        )
        return play(
            entry = entry,
            resumePositionMs = resumePositionMs,
            autoPlay = autoPlay,
            useDiskCache = !bypassDiskCache,
            enableCloudAcceleration = enableCloudAcceleration,
            useRedirectCache = useRedirectCache,
            normalizeLoudness = normalizeLoudness,
            telemetry = telemetry,
        )
    }

    fun prewarmStreamUrl(
        url: String,
        headers: Map<String, String> = emptyMap(),
        isHls: Boolean = false,
        prewarmHotHead: Boolean = false,
        cacheFirstSegment: Boolean = false,
    ) {
        if (url.isBlank()) return
        val originHttp = url.toHttpUrlOrNull() ?: return
        if (cacheFirstSegment) {
            prewarmToDiskCache(url, headers, isHls)
            return
        }
        if (isHls) return
        val resolved = streamRedirectResolver.resolve(url, headers, forceRefresh = false)
        if (!prewarmHotHead) return
        val targetHttp = resolved.toHttpUrlOrNull() ?: originHttp
        val filteredHeaders = StreamRedirectResolver.filterHeadersForTarget(
            originalUrl = originHttp,
            targetUrl = targetHttp,
            headers = headers,
        )
        multiRangeDataSourceFactory.prewarmHotHead(resolved, filteredHeaders)
    }

    private fun prewarmToDiskCache(
        url: String,
        headers: Map<String, String>,
        isHls: Boolean,
    ) {
        val targetUrl = if (isHls || StreamRedirectResolver.isHlsUrl(url)) {
            resolveFirstHlsMediaSegment(url, headers, depth = 0) ?: return
        } else {
            streamRedirectResolver.resolve(url, headers, forceRefresh = false)
        }
        val factory = if (headers.isEmpty()) {
            cacheDataSourceFactory
        } else {
            CacheDataSource.Factory()
                .setCache(cache)
                .setCacheKeyFactory(cacheKeyFactory)
                .setUpstreamDataSourceFactory(
                    OkHttpDataSource.Factory(httpClient)
                        .setUserAgent(STREAM_USER_AGENT)
                        .setDefaultRequestProperties(headers),
                )
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        }
        val dataSpec = DataSpec.Builder()
            .setUri(Uri.parse(targetUrl))
            .setPosition(0L)
            .setLength(TVBOX_PREWARM_HEAD_BYTES)
            .setHttpRequestHeaders(headers)
            .build()
        val writer = CacheWriter(factory.createDataSource(), dataSpec, null, null)
        activeCacheWriter?.cancel()
        activeCacheWriter = writer
        try {
            writer.cache()
        } catch (_: Throwable) {
        } finally {
            if (activeCacheWriter === writer) activeCacheWriter = null
        }
    }

    private fun resolveFirstHlsMediaSegment(
        playlistUrl: String,
        headers: Map<String, String>,
        depth: Int,
    ): String? {
        if (depth > 2) return null
        val baseHttp = playlistUrl.toHttpUrlOrNull() ?: return null
        val reqBuilder = Request.Builder()
            .url(baseHttp)
            .header("User-Agent", STREAM_USER_AGENT)
            .get()
        headers.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) reqBuilder.header(k, v)
        }
        val lines = runCatching {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body ?: return null
                body.charStream().buffered().use { reader ->
                    buildList {
                        var count = 0
                        while (count < 120) {
                            val line = reader.readLine() ?: break
                            add(line.trim())
                            count++
                        }
                    }
                }
            }
        }.getOrNull() ?: return null
        val firstRef = lines.firstOrNull { it.isNotEmpty() && !it.startsWith('#') } ?: return null
        val resolved = baseHttp.resolve(firstRef)?.toString() ?: return null
        return if (StreamRedirectResolver.isHlsUrl(resolved)) {
            resolveFirstHlsMediaSegment(resolved, headers, depth + 1)
        } else {
            resolved
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        val bounded = speed.coerceIn(0.5f, 3.0f)
        runCatching {
            player.setPlaybackSpeed(bounded)
            publish()
        }.onFailure { logs.error("player_speed_failed", "speed=$bounded", it) }
    }

    fun audioTracks(): List<V1AudioTrack> = buildList {
        val groups = player.currentTracks.groups
        for (groupIndex in groups.indices) {
            val group = groups[groupIndex]
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (trackIndex in 0 until group.length) {
                val format = group.getTrackFormat(trackIndex)
                val label = format.label?.takeIf { it.isNotBlank() }
                    ?: format.language?.takeIf { it.isNotBlank() && it != "und" }
                    ?: "音轨 ${size + 1}"
                add(
                    V1AudioTrack(
                        groupIndex = groupIndex,
                        trackIndex = trackIndex,
                        label = label,
                        language = format.language.orEmpty(),
                        selected = group.isTrackSelected(trackIndex),
                    ),
                )
            }
        }
    }

    fun selectAudioTrack(groupIndex: Int, trackIndex: Int) {
        val groups = player.currentTracks.groups
        val group = groups.getOrNull(groupIndex) ?: return
        if (group.type != C.TRACK_TYPE_AUDIO || trackIndex !in 0 until group.length) return
        runCatching {
            val builder = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .addOverride(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
            player.trackSelectionParameters = builder.build()
            publish()
        }.onFailure { logs.error("player_audio_track_failed", "group=$groupIndex track=$trackIndex", it) }
    }

    fun subtitleTracks(): List<V1SubtitleTrack> = buildList {
        val textDisabled = C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes
        val groups = player.currentTracks.groups
        for (groupIndex in groups.indices) {
            val group = groups[groupIndex]
            if (group.type != C.TRACK_TYPE_TEXT) continue
            for (trackIndex in 0 until group.length) {
                val format = group.getTrackFormat(trackIndex)
                val label = format.label?.takeIf { it.isNotBlank() }
                    ?: format.language?.takeIf { it.isNotBlank() && it != "und" }
                    ?: "字幕 ${size + 1}"
                add(
                    V1SubtitleTrack(
                        groupIndex = groupIndex,
                        trackIndex = trackIndex,
                        label = label,
                        language = format.language.orEmpty(),
                        selected = !textDisabled && group.isTrackSelected(trackIndex),
                    ),
                )
            }
        }
    }

    fun selectSubtitleTrack(groupIndex: Int, trackIndex: Int) {
        val groups = player.currentTracks.groups
        val group = groups.getOrNull(groupIndex) ?: return
        if (group.type != C.TRACK_TYPE_TEXT || trackIndex !in 0 until group.length) return
        runCatching {
            val builder = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .addOverride(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
            player.trackSelectionParameters = builder.build()
            publish()
        }.onFailure { logs.error("player_subtitle_track_failed", "group=$groupIndex track=$trackIndex", it) }
    }

    fun disableSubtitles() {
        runCatching {
            val builder = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            player.trackSelectionParameters = builder.build()
            publish()
        }.onFailure { logs.error("player_subtitle_disable_failed", "disable", it) }
    }

    fun clearDiskCache() {
        runCatching {
            cache.keys.toList().forEach { key -> runCatching { cache.removeResource(key) } }
        }
    }

    fun togglePlayback() {
        runCatching {
            if (player.playerError != null) {
                playbackError.clear()
                pendingAutoPlay = true
                player.prepare()
                player.play()
            } else if (player.playWhenReady) {
                pendingAutoPlay = false
                player.pause()
            } else {
                pendingAutoPlay = true
                player.play()
            }
        }.onFailure { logs.error("player_toggle_failed", "media=${currentEntry?.id}", it) }
    }

    fun restart() {
        playbackError.clear()
        currentEntry?.id?.let(playbackIdentity::activate)
        if (player.playerError != null) player.prepare()
        player.seekTo(0L)
        player.play()
        publish()
    }

    fun setOnPlaybackEndedListener(listener: ((PlaybackEndedEvent) -> Unit)?) {
        onPlaybackEnded = listener
    }

    fun setOnMediaTransitionListener(listener: ((MediaEntry) -> Unit)?) {
        onMediaTransition = listener
    }

    fun appendQueue(entries: List<MediaEntry>): Int {
        val additions = entries.distinctBy(MediaEntry::id).filterNot { queueEntries.containsKey(it.id) }
        if (additions.isEmpty()) return 0
        return runCatching {
            additions.forEach { queueEntries[it.id] = it }
            player.addMediaItems(additions.map(::mediaItem))
            logs.info("player_queue_append", "added=${additions.size} total=${queueEntries.size}")
            additions.size
        }.onFailure { error ->
            additions.forEach { queueEntries.remove(it.id) }
            logs.error("player_queue_append_failed", "added=${additions.size}", error)
        }.getOrDefault(0)
    }

    fun pause() {
        pendingAutoPlay = false
        player.pause()
        publish()
    }

    fun setMuted(muted: Boolean) {
        player.volume = if (muted) 0f else 1f
        publish()
    }

    fun setVolume(volume: Float) {
        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val index = volumeIndexForFraction(volume, maxVolume)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
        publish()
    }

    fun seekTo(positionMs: Long) {
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0L }
        runCatching {
            player.seekTo(positionMs.coerceIn(0L, duration ?: Long.MAX_VALUE))
            publish()
        }.onFailure { logs.error("player_seek_failed", "media=${currentEntry?.id}", it) }
    }

    fun seekBy(deltaMs: Long) {
        seekTo(player.currentPosition + deltaMs)
    }

    fun setRepeatOne(enabled: Boolean) {
        player.repeatMode = if (enabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    fun stop() {
        pendingAutoPlay = false
        playbackError.clear()
        currentEntry = null
        renderedFirstFrameMediaId = null
        queueEntries.clear()
        playbackIdentity.invalidateThen {
            player.pause()
            player.clearMediaItems()
        }
        publish()
    }

    fun refreshPosition() = publish()

    fun prefetch(surface: MediaSurface, entries: List<MediaEntry>) {
        prefetchJob?.cancel()
        val generation = synchronized(prefetchLock) {
            prefetchGeneration += 1L
            activeCacheWriter?.cancel()
            activeCacheWriter = null
            prefetchGeneration
        }
        prefetchJob = scope.launch {
            val candidates = entries.take(3)
            candidates.forEach { entry ->
                ensureActive()
                runCatching { resolvePlayEntry(entry) }
                    .onFailure { logs.info("player_redirect_prewarm_failed", "media=${entry.id}") }
            }
            candidates.take(2).filterNot { mediaMimeType(it) == MimeTypes.APPLICATION_M3U8 }.forEach { entry ->
                ensureActive()
                runCatching { cacheProgressive(surface, entry, generation) }
            }
        }
    }

    fun cancelBackgroundPrefetch() {
        prefetchJob?.cancel()
        synchronized(prefetchLock) {
            activeCacheWriter?.cancel()
            activeCacheWriter = null
        }
    }

    fun cachedBytes(entry: MediaEntry): Long {
        val length = entry.size.takeIf { it > 0L } ?: return 0L
        return cache.getCachedBytes(cacheKeyFactory.buildCacheKey(playbackDataSpec(entry)), 0L, length)
    }

    fun currentMedia(): MediaEntry? = currentEntry

    fun currentPlaybackGeneration(): Long = playbackIdentity.generation

    fun release() {
        currentEntry = null
        queueEntries.clear()
        prefetchJob?.cancel()
        synchronized(prefetchLock) {
            prefetchGeneration += 1L
            activeCacheWriter?.cancel()
            activeCacheWriter = null
        }
        scope.cancel()
        runCatching { multiRangeExecutor.shutdownNow() }
        multiRangeChunkCache.clear()
        playbackIdentity.invalidateThen(player::release)
    }

    private fun cacheProgressive(surface: MediaSurface, entry: MediaEntry, generation: Long) {
        val target = when {
            surface == MediaSurface.SHORT && entry.size in 1..MAX_FULL_SHORT_BYTES -> entry.size
            surface == MediaSurface.SHORT -> SHORT_PREFIX_BYTES
            surface == MediaSurface.MOVIE && entry.size > LARGE_MOVIE_SIZE_BYTES -> LARGE_MOVIE_PREFIX_BYTES
            surface == MediaSurface.MOVIE -> MOVIE_PREFIX_BYTES
            else -> LONG_PREFIX_BYTES
        }
        val dataSpec = playbackDataSpec(entry).buildUpon()
            .setPosition(0L)
            .setLength(target)
            .build()
        val writer = CacheWriter(cacheDataSourceFactory.createDataSource(), dataSpec, null, null)
        synchronized(prefetchLock) {
            if (generation != prefetchGeneration) return
            activeCacheWriter = writer
        }
        try {
            writer.cache()
        } finally {
            synchronized(prefetchLock) {
                if (activeCacheWriter === writer) activeCacheWriter = null
            }
        }
    }

    @Throws(IOException::class)
    private fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        val uri = dataSpec.uri
        if (!uri.scheme.equals("https", ignoreCase = true) ||
            !uri.host.equals("short.deepfuck.you", ignoreCase = true) ||
            uri.port !in setOf(-1, 443) || uri.userInfo != null
        ) return dataSpec
        val match = PLAY_PATH.matchEntire(uri.path.orEmpty()) ?: return dataSpec
        val mediaId = match.groupValues[1].toLongOrNull() ?: return dataSpec
        val cacheKey = cacheKeyFactory.buildCacheKey(dataSpec)
        val forceRefresh = forceRefreshMediaIds.remove(mediaId)
        if (forceRefresh) resolvedPlayUrls.invalidate(cacheKey)
        val target = if (forceRefresh) {
            uri.buildUpon().appendQueryParameter("refresh", "true").build().toString()
        } else {
            uri.toString()
        }
        val resolved = resolvedPlayUrls.resolve(cacheKey) { api.resolvePlayUrl(target) }
        return dataSpec.withUri(Uri.parse(resolved))
    }

    private fun resolveDirectStreamDataSpec(
        dataSpec: DataSpec,
        baseHeaders: Map<String, String>,
    ): DataSpec {
        val uri = dataSpec.uri
        val originalUrl = uri.toString()
        val originHttpUrl = originalUrl.toHttpUrlOrNull() ?: return dataSpec
        val forceRefresh = forceRefreshStreamUrls.remove(originalUrl)
        val resolved = if (StreamRedirectResolver.isHlsUrl(originalUrl)) {
            originalUrl
        } else {
            val result = streamRedirectResolver.resolveWithMeta(originalUrl, baseHeaders, forceRefresh = forceRefresh)
            val shouldLog = synchronized(startupMetricLock) {
                if (!startup302Logged) {
                    startup302Logged = true
                    startup302Ms = result.costMs
                    startup302Cached = result.cached
                    true
                } else {
                    false
                }
            }
            if (shouldLog) {
                val elapsed = (System.currentTimeMillis() - prepareStartedAtMs).coerceAtLeast(0L)
                val targetHost = result.url.toHttpUrlOrNull()?.host.orEmpty()
                logs.info(
                    "startup_302",
                    "media=${currentEntry?.id} cached=${result.cached} costMs=${result.costMs} elapsedMs=$elapsed host=$targetHost bypass=${result.bypassed}",
                )
            }
            result.url
        }
        val targetHttpUrl = resolved.toHttpUrlOrNull() ?: originHttpUrl
        val mergedHeaders = StreamRedirectResolver.filterHeadersForTarget(
            originalUrl = originHttpUrl,
            targetUrl = targetHttpUrl,
            headers = baseHeaders,
        )
        return dataSpec.buildUpon()
            .setUri(Uri.parse(resolved))
            .setHttpRequestHeaders(mergedHeaders)
            .build()
    }

    private fun recordMultiRangeOpenMetric(metric: MultiRangeOpenMetric) {
        val elapsed = (System.currentTimeMillis() - prepareStartedAtMs).coerceAtLeast(0L)
        if (metric.position == 0L) {
            val shouldLog = synchronized(startupMetricLock) {
                if (!startupHeadOpenLogged) {
                    startupHeadOpenLogged = true
                    startupHeadOpenMs = metric.costMs
                    startupHeadHitMode = metric.hitMode
                    true
                } else {
                    false
                }
            }
            if (shouldLog) {
                logs.info(
                    "startup_head_open",
                    "media=${currentEntry?.id} hit=${metric.hitMode} costMs=${metric.costMs} elapsedMs=$elapsed total=${metric.totalLength}",
                )
            }
        } else {
            val shouldLog = synchronized(startupMetricLock) {
                if (!startupTailSeekLogged) {
                    startupTailSeekLogged = true
                    startupTailSeekMs = metric.costMs
                    startupTailSeekPos = metric.position
                    true
                } else {
                    false
                }
            }
            if (shouldLog) {
                logs.info(
                    "startup_tail_seek",
                    "media=${currentEntry?.id} pos=${metric.position} aligned=${metric.aligned} hit=${metric.hitMode} costMs=${metric.costMs} elapsedMs=$elapsed",
                )
            }
        }
    }

    private fun resolvePlayEntry(entry: MediaEntry) {
        resolveDataSpec(playbackDataSpec(entry))
    }

    private fun retryWithFreshRedirect(error: PlaybackException): Boolean {
        val entry = currentEntry ?: return false
        val dataSpec = playbackDataSpec(entry)
        val uri = dataSpec.uri
        if (uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("short.deepfuck.you", ignoreCase = true) &&
            uri.port in setOf(-1, 443) &&
            uri.userInfo == null
        ) {
            val mediaId = PLAY_PATH.matchEntire(uri.path.orEmpty())?.groupValues?.get(1)?.toLongOrNull()
            if (mediaId != null && redirectRetryMediaId != mediaId && error.isRetryableRedirectFailure()) {
                redirectRetryMediaId = mediaId
                resolvedPlayUrls.invalidate(cacheKeyFactory.buildCacheKey(dataSpec))
                forceRefreshMediaIds.add(mediaId)
                logs.info("player_redirect_retry", "media=$mediaId code=${error.errorCodeName}")
                val resumePlayback = player.playWhenReady
                playbackError.clear()
                player.prepare()
                player.playWhenReady = resumePlayback
                return true
            }
        }
        if (!currentCloudAcceleration && !currentUseRedirectCache) return false
        val playUrl = entry.playUrl
        if (!playUrl.startsWith("http://", ignoreCase = true) &&
            !playUrl.startsWith("https://", ignoreCase = true)
        ) return false
        if (StreamRedirectResolver.isHlsUrl(playUrl)) return false
        if (redirectRetryMediaId == entry.id || !error.isRetryableRedirectFailure()) return false

        redirectRetryMediaId = entry.id
        streamRedirectResolver.invalidate(playUrl)
        forceRefreshStreamUrls.add(playUrl)
        val resumePosition = player.currentPosition.coerceAtLeast(0L)
        val resumePlayback = player.playWhenReady
        logs.info("stream_redirect_retry", "media=${entry.id} code=${error.errorCodeName}")
        playbackError.clear()
        player.seekTo(resumePosition)
        player.prepare()
        player.playWhenReady = resumePlayback
        return true
    }

    private fun normalizeQueue(entry: MediaEntry, queue: List<MediaEntry>): List<MediaEntry> {
        val distinct = queue.distinctBy(MediaEntry::id)
        return if (distinct.any { it.id == entry.id }) distinct.map { if (it.id == entry.id) entry else it }
        else listOf(entry) + distinct
    }

    private fun mediaItem(entry: MediaEntry): MediaItem {
        val builder = MediaItem.Builder()
            .setMediaId(entry.id.toString())
            .setUri(playbackUrl(entry))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(entry.title)
                    .setArtist(entry.author)
                    .build(),
            )
            .setMimeType(mediaMimeType(entry))
        if (entry.externalSubtitles.isNotEmpty()) {
            val configs = entry.externalSubtitles.mapNotNull { sub ->
                if (sub.url.isBlank()) return@mapNotNull null
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
                    .setMimeType(sub.mimeType)
                    .setLanguage(sub.language.ifBlank { null })
                    .setLabel(sub.label.ifBlank { null })
                    .build()
            }
            if (configs.isNotEmpty()) {
                builder.setSubtitleConfigurations(configs)
            }
        }
        return builder.build()
    }

    private fun publish(error: String? = null) {
        playbackError.record(error)
        val entry = currentEntry
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        val posMs = player.currentPosition.coerceAtLeast(0L)
        val bufferedPosMs = player.bufferedPosition.coerceAtLeast(0L)
        val aheadMs = (bufferedPosMs - posMs).coerceAtLeast(0L)
        val targetBufferMs = if (hasRenderedFirstReady) REBUFFER_PLAYBACK_MS.toLong() else STARTUP_BUFFER_MS.toLong()
        val isBufferingNow = player.playbackState == Player.STATE_BUFFERING
        val speedBps = bandwidthTracker.bytesPerSecond()
        val readyPct = when {
            player.playbackState == Player.STATE_READY -> 100
            !isBufferingNow && player.playbackState == Player.STATE_IDLE -> -1
            aheadMs > 0L -> ((aheadMs * 100L) / targetBufferMs).toInt().coerceIn(1, 99)
            else -> -1
        }
        mutableSnapshot.value = PlayerSnapshot(
            mediaId = entry?.id,
            title = entry?.title.orEmpty(),
            isAudio = entry?.isAudio == true,
            isPlaying = player.isPlaying,
            playWhenReady = player.playWhenReady,
            isBuffering = isBufferingNow,
            volume = volumeFractionForIndex(
                audioManager.getStreamVolume(AudioManager.STREAM_MUSIC),
                audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
            ),
            positionMs = posMs,
            durationMs = duration,
            bufferedMs = bufferedPosMs,
            error = playbackError.error,
            playbackSpeed = player.playbackParameters.speed,
            bufferedPercentage = player.bufferedPercentage.coerceIn(0, 100),
            videoWidth = player.videoSize.width,
            videoHeight = player.videoSize.height,
            isReady = player.playbackState == Player.STATE_READY,
            isEnded = player.playbackState == Player.STATE_ENDED,
            downloadBytesPerSec = speedBps,
            bufferReadyPercent = readyPct,
            renderedFirstFrameMediaId = renderedFirstFrameMediaId,
        )
    }

    private companion object {
        val PLAY_PATH = Regex("^/api/videos/(\\d+)/play$")
        const val RESOLVED_URL_TTL_MS = 300_000L
        const val STARTUP_BUFFER_MS = 1_000
        const val REBUFFER_PLAYBACK_MS = 3_500
        const val MULTI_RANGE_POOL_THREADS = 20
        const val MAX_FULL_SHORT_BYTES = 96L * 1024 * 1024
        const val SHORT_PREFIX_BYTES = 24L * 1024 * 1024
        const val LONG_PREFIX_BYTES = 12L * 1024 * 1024
        const val MOVIE_PREFIX_BYTES = 24L * 1024 * 1024
        const val LARGE_MOVIE_PREFIX_BYTES = 32L * 1024 * 1024
        const val LARGE_MOVIE_SIZE_BYTES = 8L * 1024 * 1024 * 1024
        const val TVBOX_PREWARM_HEAD_BYTES = 1_536L * 1024
    }
}

private fun PlaybackException.isRetryableRedirectFailure(): Boolean {
    val responseCode = generateSequence(cause) { it.cause }
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
        .firstOrNull()
        ?.responseCode
    if (responseCode in setOf(401, 403, 404, 410)) return true
    return errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
}
