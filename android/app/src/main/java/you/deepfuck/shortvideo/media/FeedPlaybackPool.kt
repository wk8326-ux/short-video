@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class],
)

package you.deepfuck.shortvideo.media

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import you.deepfuck.shortvideo.data.TvBoxFeedItem
import you.deepfuck.shortvideo.logging.PlaybackErrorReporter
import you.deepfuck.shortvideo.logging.PlaybackTelemetryContext

data class FeedPlayerSnapshot(
    val activeSlotIndex: Int = 0,
    val activeItemId: String? = null,
    val isPlaying: Boolean = false,
    val playWhenReady: Boolean = false,
    val isBuffering: Boolean = false,
    val isReady: Boolean = false,
    val firstFrameRendered: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val error: String? = null,
)

/**
 * Lightweight 2-slot ExoPlayer pool dedicated to vertical short-video feeds:
 * - Slot A renders the visible item while Slot B pre-buffers & decodes the next item muted to STATE_READY.
 * - Shares MediaCacheStore (512MB SimpleCache) and 302 redirect caching for instant swipe-to-play.
 * - Always enables LoudnessNormalizerAudioProcessor to unify inconsistent TVBox short-video loudness.
 * - Completely isolated from the long-form PlaybackEngine so Emby / AList / movie playback stays untouched.
 */
class FeedPlaybackPool(
    context: Context,
    private val preferredRouteNameProvider: ((sourceId: String) -> String?)? = null,
    private val onRouteSucceeded: ((sourceId: String, routeName: String) -> Unit)? = null,
    private val sourceNameProvider: ((sourceId: String) -> String)? = null,
) {
    private val appContext = context.applicationContext
    private val errorReporter = PlaybackErrorReporter.get(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cache = MediaCacheStore.get(appContext)
    private val cacheKeyFactory = StableCacheKeyFactory()
    private val redirectCache = ResolvedPlayUrlCache(ttlMs = 300_000L, maxEntries = 128)
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .dns(Ipv4PreferredDns())
        .connectionPool(ConnectionPool(12, 3, TimeUnit.MINUTES))
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 24
                maxRequestsPerHost = 10
            },
        )
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
    private val redirectResolver = StreamRedirectResolver(httpClient, redirectCache)

    private val upstreamFactory = ResolvingDataSource.Factory(
        OkHttpDataSource.Factory(httpClient)
            .setUserAgent(STREAM_USER_AGENT),
    ) { spec -> resolveFeedDataSpec(spec) }

    private val cacheDataSourceFactory: CacheDataSource.Factory = CacheDataSource.Factory()
        .setCache(cache)
        .setCacheKeyFactory(cacheKeyFactory)
        .setUpstreamDataSourceFactory(upstreamFactory)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    private val prewarmLock = Any()
    private var prewarmJob: Job? = null
    private var browserPrewarmJob: Job? = null
    private val activeWriters = ConcurrentHashMap.newKeySet<CacheWriter>()

    private inner class Slot(val index: Int) {
        val normalizer = LoudnessNormalizerAudioProcessor(initialEnabled = true)
        val player: ExoPlayer = createFeedPlayer(normalizer)
        var itemId: String? = null
        var itemTitle: String = ""
        var sourceId: String = ""
        var sourceName: String = ""
        var playUrl: String = ""
        var routeName: String = ""
        var orderedRoutes: List<Pair<String, String>> = emptyList()
        var routeCursor: Int = 0
        var firstFrameRendered: Boolean = false
        var isReady: Boolean = false
        var error: String? = null

        init {
            player.addListener(
                object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            isReady = true
                            error = null
                            if (activeSlotIndex == index && sourceId.isNotBlank() && routeName.isNotBlank() && orderedRoutes.size > 1) {
                                onRouteSucceeded?.invoke(sourceId, routeName)
                            }
                        } else if (playbackState == Player.STATE_IDLE) {
                            isReady = false
                        }
                        if (activeSlotIndex == index) publish()
                    }

                    override fun onRenderedFirstFrame() {
                        firstFrameRendered = true
                        if (activeSlotIndex == index && sourceId.isNotBlank() && routeName.isNotBlank() && orderedRoutes.size > 1) {
                            onRouteSucceeded?.invoke(sourceId, routeName)
                        }
                        if (activeSlotIndex == index) publish()
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (activeSlotIndex == index) publish()
                    }

                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        if (activeSlotIndex == index) publish()
                    }

                    override fun onPlayerError(playbackException: PlaybackException) {
                        if (tryNextRouteOnFailure()) return
                        error = playbackException.errorCodeName
                        val fmt = if (StreamRedirectResolver.isHlsUrl(playUrl)) "m3u8" else inferFeedFormat(playUrl)
                        errorReporter.reportPlayerError(
                            stage = "feed_player_error",
                            telemetry = PlaybackTelemetryContext(
                                sourceId = sourceId,
                                sourceName = sourceName,
                                vodId = itemId.orEmpty(),
                                vodTitle = itemTitle,
                                lineName = routeName,
                                episodeName = "",
                            ),
                            fallbackTitle = itemTitle,
                            fallbackVodId = itemId,
                            playUrl = playUrl,
                            format = fmt,
                            positionMs = player.currentPosition.coerceAtLeast(0L),
                            durationMs = player.duration,
                            error = playbackException,
                        )
                        if (activeSlotIndex == index) publish()
                    }
                },
            )
        }

        private fun tryNextRouteOnFailure(): Boolean {
            val nextIdx = routeCursor + 1
            if (nextIdx >= orderedRoutes.size) return false
            val (nextName, nextUrl) = orderedRoutes[nextIdx]
            if (nextUrl.isBlank()) return false
            routeCursor = nextIdx
            routeName = nextName
            playUrl = nextUrl
            firstFrameRendered = false
            isReady = false
            error = null
            player.setMediaItem(buildMediaItem(itemId.orEmpty(), nextUrl))
            player.playWhenReady = (activeSlotIndex == index)
            player.prepare()
            if (activeSlotIndex == index) player.play() else player.pause()
            if (activeSlotIndex == index) publish()
            return true
        }

        fun bindAndPrepare(
            item: TvBoxFeedItem,
            feedSourceId: String,
            playWhenReady: Boolean,
            volume: Float,
            speed: Float,
        ) {
            val routes = resolveOrderedFeedRoutes(item, feedSourceId)
            val chosen = routes.firstOrNull()
            itemId = item.id
            itemTitle = item.title
            sourceId = feedSourceId
            sourceName = sourceNameProvider?.invoke(feedSourceId).orEmpty()
            orderedRoutes = routes
            routeCursor = 0
            routeName = chosen?.first.orEmpty()
            playUrl = chosen?.second ?: item.playUrl
            firstFrameRendered = false
            isReady = false
            error = null
            normalizer.enabled = true
            player.volume = volume
            player.setPlaybackSpeed(speed)
            player.repeatMode = Player.REPEAT_MODE_ONE
            if (playUrl.isBlank()) {
                player.stop()
                player.clearMediaItems()
                error = "当前视频缺少可播直链"
                return
            }
            player.setMediaItem(buildMediaItem(item.id, playUrl))
            player.playWhenReady = playWhenReady
            player.prepare()
            if (playWhenReady) player.play() else player.pause()
        }

        fun clear() {
            itemId = null
            itemTitle = ""
            sourceId = ""
            sourceName = ""
            playUrl = ""
            routeName = ""
            orderedRoutes = emptyList()
            routeCursor = 0
            firstFrameRendered = false
            isReady = false
            error = null
            player.playWhenReady = false
            player.pause()
            player.clearMediaItems()
        }
    }

    private fun resolveOrderedFeedRoutes(item: TvBoxFeedItem, sourceId: String): List<Pair<String, String>> {
        val base = if (item.playRoutes.isNotEmpty()) {
            item.playRoutes.filter { it.second.isNotBlank() }
        } else if (item.playUrl.isNotBlank()) {
            listOf("主线路" to item.playUrl)
        } else {
            emptyList()
        }
        if (base.size <= 1 || sourceId.isBlank()) return base
        val preferred = preferredRouteNameProvider?.invoke(sourceId)?.trim().orEmpty()
        if (preferred.isEmpty()) return base
        val matchIdx = base.indexOfFirst { it.first.equals(preferred, ignoreCase = true) }
        if (matchIdx <= 0) return base
        return listOf(base[matchIdx]) + base.filterIndexed { i, _ -> i != matchIdx }
    }

    private fun inferFeedFormat(url: String): String {
        val path = url.toHttpUrlOrNull()?.encodedPath?.lowercase(Locale.ROOT)
            ?: url.substringBefore('?').lowercase(Locale.ROOT)
        return when {
            path.endsWith(".m3u8") || path.endsWith(".m3u") -> "m3u8"
            path.endsWith(".mp4") -> "mp4"
            path.endsWith(".flv") -> "flv"
            path.endsWith(".mkv") -> "mkv"
            path.endsWith(".webm") -> "webm"
            path.endsWith(".ts") -> "ts"
            else -> "unknown"
        }
    }

    private val slots: Array<Slot> = arrayOf(Slot(0), Slot(1))
    private var activeSlotIndex: Int = 0
    private var currentSpeed: Float = 1.0f

    private val mutableSnapshot = MutableStateFlow(FeedPlayerSnapshot())
    val snapshot: StateFlow<FeedPlayerSnapshot> = mutableSnapshot.asStateFlow()

    private fun createFeedPlayer(normalizer: LoudnessNormalizerAudioProcessor): ExoPlayer {
        val renderersFactory = object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(normalizer))
                .build()
        }.setEnableDecoderFallback(true)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                4_000,  // minBufferMs
                15_000, // maxBufferMs
                250,    // bufferForPlaybackMs: snappy short-video start
                600,    // bufferForPlaybackAfterRebufferMs
            )
            .setTargetBufferBytes(16 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(true)
            .setBackBuffer(4_000, true)
            .build()

        return ExoPlayer.Builder(appContext, renderersFactory)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(cacheDataSourceFactory))
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    true,
                )
                setHandleAudioBecomingNoisy(true)
            }
    }

    fun playAt(items: List<TvBoxFeedItem>, index: Int, forceReload: Boolean = false, sourceId: String = "") {
        val target = items.getOrNull(index) ?: return
        val currentSlot = slots[activeSlotIndex]
        val otherIndex = 1 - activeSlotIndex
        val standbySlot = slots[otherIndex]
        val expectedUrl = resolveOrderedFeedRoutes(target, sourceId).firstOrNull()?.second ?: target.playUrl

        if (!forceReload && currentSlot.itemId == target.id && currentSlot.playUrl == expectedUrl && currentSlot.error == null) {
            currentSlot.player.volume = 1f
            currentSlot.player.setPlaybackSpeed(currentSpeed)
            currentSlot.player.playWhenReady = true
            currentSlot.player.play()
            publish()
            prewarmNext(items, index, sourceId)
            return
        }

        if (!forceReload && standbySlot.itemId == target.id && standbySlot.playUrl == expectedUrl && standbySlot.error == null) {
            // Instant zero-stall promotion from pre-decoded standby slot
            currentSlot.player.playWhenReady = false
            currentSlot.player.pause()
            currentSlot.player.volume = 0f

            activeSlotIndex = otherIndex
            standbySlot.player.volume = 1f
            standbySlot.player.setPlaybackSpeed(currentSpeed)
            standbySlot.player.playWhenReady = true
            standbySlot.player.play()
            publish()
            prewarmNext(items, index, sourceId)
            return
        }

        // Fallback: load target directly into active slot
        standbySlot.player.playWhenReady = false
        standbySlot.player.pause()
        standbySlot.player.volume = 0f

        currentSlot.bindAndPrepare(
            item = target,
            feedSourceId = sourceId,
            playWhenReady = true,
            volume = 1f,
            speed = currentSpeed,
        )
        publish()
        prewarmNext(items, index, sourceId)
    }

    fun playerForItem(itemId: String): ExoPlayer? {
        val active = slots[activeSlotIndex]
        if (active.itemId == itemId) return active.player
        val standby = slots[1 - activeSlotIndex]
        if (standby.itemId == itemId) return standby.player
        return null
    }

    fun firstFrameRenderedForItem(itemId: String): Boolean {
        val active = slots[activeSlotIndex]
        if (active.itemId == itemId) return active.firstFrameRendered
        val standby = slots[1 - activeSlotIndex]
        if (standby.itemId == itemId) return standby.firstFrameRendered
        return false
    }

    private fun prewarmNext(items: List<TvBoxFeedItem>, activeIndex: Int, sourceId: String) {
        val nextItem = items.getOrNull(activeIndex + 1)
        val standbySlot = slots[1 - activeSlotIndex]
        if (nextItem != null) {
            val nextUrl = resolveOrderedFeedRoutes(nextItem, sourceId).firstOrNull()?.second ?: nextItem.playUrl
            if (nextUrl.isNotBlank()) {
                if (standbySlot.itemId != nextItem.id || standbySlot.playUrl != nextUrl || standbySlot.error != null) {
                    standbySlot.bindAndPrepare(
                        item = nextItem,
                        feedSourceId = sourceId,
                        playWhenReady = false,
                        volume = 0f,
                        speed = currentSpeed,
                    )
                }
            } else {
                standbySlot.clear()
            }
        } else {
            standbySlot.clear()
        }

        // Aggressive concurrent precache for next 3 items (+1, +2, +3) bounded by Semaphore(2)
        val cacheUrls = listOfNotNull(
            items.getOrNull(activeIndex + 1),
            items.getOrNull(activeIndex + 2),
            items.getOrNull(activeIndex + 3),
        ).mapNotNull { item ->
            (resolveOrderedFeedRoutes(item, sourceId).firstOrNull()?.second ?: item.playUrl)
                .takeIf { it.isNotBlank() }
        }.distinct()
        cancelCachePrewarm()
        if (cacheUrls.isEmpty()) return
        prewarmJob = scope.launch {
            val gate = Semaphore(2)
            cacheUrls.map { url ->
                async {
                    gate.withPermit {
                        ensureActive()
                        runCatching { prewarmMediaHead(url, MAX_FEED_PRECACHE_BYTES) }
                    }
                }
            }.awaitAll()
        }
    }

    /**
     * Lightweight browser-mode prewarm (no decoder slot consumed):
     * resolves 302 redirect and caches the first ~1.5MB / first HLS segment to SimpleCache.
     */
    fun prewarmSingleForBrowser(item: TvBoxFeedItem, sourceId: String = "") {
        val url = resolveOrderedFeedRoutes(item, sourceId).firstOrNull()?.second ?: item.playUrl
        if (url.isBlank()) return
        browserPrewarmJob?.cancel()
        browserPrewarmJob = scope.launch {
            runCatching { prewarmMediaHead(url, BROWSER_PRECACHE_BYTES) }
        }
    }

    /**
     * Aggressive browser-mode prewarm for waterfall feed:
     * concurrently pre-caches the first 3 visible cards (~1MB each) so tapping any first-screen card starts instantly.
     */
    fun prewarmBatchForBrowser(items: List<TvBoxFeedItem>, sourceId: String = "") {
        val urls = items.take(3).mapNotNull { item ->
            (resolveOrderedFeedRoutes(item, sourceId).firstOrNull()?.second ?: item.playUrl)
                .takeIf { it.isNotBlank() }
        }.distinct()
        if (urls.isEmpty()) return
        browserPrewarmJob?.cancel()
        browserPrewarmJob = scope.launch {
            val gate = Semaphore(2)
            urls.map { url ->
                async {
                    gate.withPermit {
                        ensureActive()
                        runCatching { prewarmMediaHead(url, BROWSER_BATCH_PRECACHE_BYTES) }
                    }
                }
            }.awaitAll()
        }
    }

    fun togglePlayback() {
        val slot = slots[activeSlotIndex]
        if (slot.player.playerError != null) {
            slot.error = null
            slot.player.prepare()
            slot.player.playWhenReady = true
            slot.player.play()
        } else if (slot.player.playWhenReady) {
            slot.player.playWhenReady = false
            slot.player.pause()
        } else {
            slot.player.playWhenReady = true
            slot.player.play()
        }
        publish()
    }

    fun pause() {
        slots.forEach { slot ->
            slot.player.playWhenReady = false
            slot.player.pause()
        }
        publish()
    }

    fun seekTo(positionMs: Long) {
        val player = slots[activeSlotIndex].player
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0L }
        player.seekTo(positionMs.coerceIn(0L, duration ?: Long.MAX_VALUE))
        publish()
    }

    fun seekBy(deltaMs: Long) {
        val player = slots[activeSlotIndex].player
        seekTo(player.currentPosition + deltaMs)
    }

    fun setSpeed(speed: Float) {
        val bounded = speed.coerceIn(0.5f, 3.0f)
        currentSpeed = bounded
        slots[activeSlotIndex].player.setPlaybackSpeed(bounded)
        publish()
    }

    fun cycleSpeed(): Float {
        val idx = FEED_SPEEDS.indexOfFirst { kotlin.math.abs(it - currentSpeed) < 0.05f }
        val next = FEED_SPEEDS[(idx + 1) % FEED_SPEEDS.size]
        setSpeed(next)
        return next
    }

    fun refreshPosition() {
        publish()
    }

    fun stopAndClear() {
        cancelCachePrewarm()
        browserPrewarmJob?.cancel()
        slots.forEach { it.clear() }
        publish()
    }

    fun release() {
        cancelCachePrewarm()
        browserPrewarmJob?.cancel()
        scope.cancel()
        slots.forEach { runCatching { it.player.release() } }
    }

    private fun cancelCachePrewarm() {
        prewarmJob?.cancel()
        synchronized(prewarmLock) {
            activeWriters.toList().forEach { writer ->
                runCatching { writer.cancel() }
                activeWriters.remove(writer)
            }
        }
    }

    private fun prewarmMediaHead(rawUrl: String, maxBytes: Long) {
        val url = rawUrl.trim()
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return
        }
        if (StreamRedirectResolver.isHlsUrl(url)) {
            prewarmHlsHead(url, maxBytes)
            return
        }
        val resolved = redirectResolver.resolve(url, forceRefresh = false)
        val spec = DataSpec.Builder()
            .setUri(Uri.parse(resolved))
            .setPosition(0L)
            .setLength(maxBytes)
            .build()
        cacheDataSpec(spec)
    }

    private fun prewarmHlsHead(playlistUrl: String, maxBytes: Long) {
        val firstSegmentUrl = resolveFirstHlsSegment(playlistUrl, depth = 0) ?: return
        val spec = DataSpec.Builder()
            .setUri(Uri.parse(firstSegmentUrl))
            .setPosition(0L)
            .setLength(maxBytes)
            .build()
        cacheDataSpec(spec)
    }

    private fun resolveFirstHlsSegment(playlistUrl: String, depth: Int): String? {
        if (depth > 2) return null
        val baseHttp = playlistUrl.toHttpUrlOrNull() ?: return null
        val req = Request.Builder()
            .url(baseHttp)
            .header("User-Agent", STREAM_USER_AGENT)
            .get()
            .build()
        val lines = runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body ?: return null
                BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8)).use { reader ->
                    buildList {
                        var line: String?
                        var count = 0
                        while (count < 120) {
                            line = reader.readLine() ?: break
                            add(line!!.trim())
                            count++
                        }
                    }
                }
            }
        }.getOrNull() ?: return null

        val firstMediaRef = lines.firstOrNull { it.isNotEmpty() && !it.startsWith('#') } ?: return null
        val resolved = baseHttp.resolve(firstMediaRef)?.toString() ?: return null
        return if (StreamRedirectResolver.isHlsUrl(resolved)) {
            resolveFirstHlsSegment(resolved, depth + 1)
        } else {
            resolved
        }
    }

    private fun cacheDataSpec(spec: DataSpec) {
        val writer = CacheWriter(cacheDataSourceFactory.createDataSource(), spec, null, null)
        activeWriters += writer
        try {
            writer.cache()
        } finally {
            activeWriters.remove(writer)
        }
    }

    private fun resolveFeedDataSpec(dataSpec: DataSpec): DataSpec {
        val original = dataSpec.uri.toString()
        if (StreamRedirectResolver.isHlsUrl(original)) return dataSpec
        val resolved = redirectResolver.resolve(original, forceRefresh = false)
        return if (resolved == original) dataSpec else dataSpec.withUri(Uri.parse(resolved))
    }

    private fun buildMediaItem(itemId: String, playUrl: String): MediaItem {
        val isHls = playUrl.contains(".m3u8", ignoreCase = true)
        return MediaItem.Builder()
            .setMediaId(itemId)
            .setUri(playUrl)
            .apply {
                if (isHls) setMimeType(MimeTypes.APPLICATION_M3U8)
            }
            .build()
    }

    private fun publish() {
        val slot = slots[activeSlotIndex]
        val player = slot.player
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        mutableSnapshot.value = FeedPlayerSnapshot(
            activeSlotIndex = activeSlotIndex,
            activeItemId = slot.itemId,
            isPlaying = player.isPlaying,
            playWhenReady = player.playWhenReady,
            isBuffering = player.playbackState == Player.STATE_BUFFERING,
            isReady = slot.isReady || player.playbackState == Player.STATE_READY,
            firstFrameRendered = slot.firstFrameRendered,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = duration,
            bufferedMs = player.bufferedPosition.coerceAtLeast(0L),
            playbackSpeed = player.playbackParameters.speed,
            error = slot.error,
        )
    }

    companion object {
        val FEED_SPEEDS: List<Float> = listOf(1.0f, 1.25f, 1.5f, 2.0f, 0.75f)
        private const val MAX_FEED_PRECACHE_BYTES = 2L * 1024 * 1024
        private const val BROWSER_PRECACHE_BYTES = 1_536L * 1024
        private const val BROWSER_BATCH_PRECACHE_BYTES = 1_024L * 1024
    }
}
