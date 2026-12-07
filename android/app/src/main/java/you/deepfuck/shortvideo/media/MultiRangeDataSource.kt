@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class],
)

package you.deepfuck.shortvideo.media

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.regex.Pattern
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response

/**
 * Streaming in-memory buffer for a single Range chunk so download threads can feed [readAt]
 * progressively without waiting for the full chunk (or coalesced group) to finish.
 */
internal class StreamingChunkBuffer(expectedSize: Int) {
    private val lock = Object()
    private val data = ByteArray(expectedSize.coerceAtLeast(1))
    private var written = 0
    private var completed = false
    private var failure: IOException? = null
    private var cancelled = false

    fun append(src: ByteArray, len: Int, srcOffset: Int = 0) {
        if (len <= 0) return
        synchronized(lock) {
            if (cancelled || completed) return
            val room = data.size - written
            val copyLen = minOf(len, room)
            if (copyLen > 0) {
                System.arraycopy(src, srcOffset, data, written, copyLen)
                written += copyLen
            }
            lock.notifyAll()
        }
    }

    fun markCompleted() {
        synchronized(lock) {
            completed = true
            lock.notifyAll()
        }
    }

    fun markFailed(error: IOException) {
        synchronized(lock) {
            failure = error
            lock.notifyAll()
        }
    }

    fun cancel() {
        synchronized(lock) {
            cancelled = true
            lock.notifyAll()
        }
    }

    fun readAt(chunkOffset: Int, dest: ByteArray, destOffset: Int, maxLen: Int): Int {
        synchronized(lock) {
            while (chunkOffset >= written && !completed && failure == null && !cancelled) {
                try {
                    lock.wait(250L)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Chunk wait interrupted")
                }
            }
            if (cancelled) throw InterruptedIOException("Chunk read cancelled")
            if (chunkOffset < written) {
                val avail = minOf(written - chunkOffset, maxLen)
                System.arraycopy(data, chunkOffset, dest, destOffset, avail)
                return avail
            }
            failure?.let { throw it }
            return 0
        }
    }

    fun toCompletedByteArrayOrNull(): ByteArray? = synchronized(lock) {
        if (!completed || failure != null || cancelled || written <= 0) return@synchronized null
        if (written == data.size) data else data.copyOf(written)
    }
}

internal class InFlightChunk(
    val buffer: StreamingChunkBuffer,
    @Volatile var call: Call? = null,
)

internal sealed interface HotChunkLookup {
    data class Cached(val bytes: ByteArray) : HotChunkLookup
    data class InFlight(val chunk: InFlightChunk, val isCreator: Boolean) : HotChunkLookup
}

internal data class MultiRangeOpenMetric(
    val position: Long,
    val totalLength: Long,
    val aligned: Boolean,
    val hitMode: String,
    val costMs: Long,
)

/**
 * Shared chunk cache & hot-head in-flight registry scoped per active stream URL.
 * - Keeps up to [maxChunks] (default 48 x 512 KiB = 24 MiB).
 * - Protects hot head chunks (0..3) from LRU eviction and preserves them across prewarm / close / tail seeks.
 * - Cancels previous shared hot-head downloads immediately on URL switch or clear().
 */
internal class MultiRangeChunkCache(
    private val maxChunks: Int = 48,
) {
    private val lock = Any()
    private var activeUrl: String? = null
    private val chunks = LinkedHashMap<Long, ByteArray>(maxChunks + 2, 0.75f, true)
    private val sharedInFlight = HashMap<Long, InFlightChunk>()
    private var activeTotalLength: Long = C.LENGTH_UNSET.toLong()
    private val fallbackUrls = HashSet<String>()

    fun ensureUrl(url: String) {
        val toCancel = synchronized(lock) {
            if (activeUrl == url) return@synchronized emptyList()
            val prev = sharedInFlight.values.toList()
            sharedInFlight.clear()
            chunks.clear()
            activeUrl = url
            activeTotalLength = C.LENGTH_UNSET.toLong()
            prev
        }
        cancelAll(toCancel)
    }

    fun get(url: String, chunkIndex: Long): ByteArray? = synchronized(lock) {
        if (activeUrl != url) null else chunks[chunkIndex]
    }

    fun put(url: String, chunkIndex: Long, bytes: ByteArray) {
        synchronized(lock) {
            if (activeUrl != url) return
            chunks[chunkIndex] = bytes
            evictLocked()
        }
    }

    fun getSharedInFlight(url: String, chunkIndex: Long): InFlightChunk? = synchronized(lock) {
        if (activeUrl != url) null else sharedInFlight[chunkIndex]
    }

    fun acquireHotChunkOrCached(
        url: String,
        chunkIndex: Long,
        expectedLen: Int,
    ): HotChunkLookup? = synchronized(lock) {
        if (activeUrl != url) return@synchronized null
        chunks[chunkIndex]?.let { return@synchronized HotChunkLookup.Cached(it) }
        sharedInFlight[chunkIndex]?.let { return@synchronized HotChunkLookup.InFlight(it, isCreator = false) }
        val created = InFlightChunk(StreamingChunkBuffer(expectedLen))
        sharedInFlight[chunkIndex] = created
        HotChunkLookup.InFlight(created, isCreator = true)
    }

    /**
     * Atomically publishes completed bytes into [chunks] BEFORE removing [entry] from [sharedInFlight]
     * under the same lock, eliminating any gap where readers miss both maps.
     */
    fun completeHotInFlight(
        url: String,
        chunkIndex: Long,
        entry: InFlightChunk,
        completedBytes: ByteArray?,
    ) {
        synchronized(lock) {
            if (activeUrl == url && completedBytes != null) {
                chunks[chunkIndex] = completedBytes
                evictLocked()
            }
            if (sharedInFlight[chunkIndex] === entry) {
                sharedInFlight.remove(chunkIndex)
            }
        }
    }

    fun removeHotInFlight(url: String, chunkIndex: Long, entry: InFlightChunk) {
        synchronized(lock) {
            if (sharedInFlight[chunkIndex] === entry) {
                sharedInFlight.remove(chunkIndex)
            }
        }
    }

    fun isHotHeadChunk(chunkIndex: Long): Boolean =
        chunkIndex in 0L..MultiRangeDataSource.HOT_HEAD_MAX_CHUNK_IDX

    fun totalLength(url: String): Long = synchronized(lock) {
        if (activeUrl == url) activeTotalLength else C.LENGTH_UNSET.toLong()
    }

    fun setTotalLength(url: String, totalLength: Long) {
        synchronized(lock) {
            if (activeUrl == url && totalLength > 0L) {
                activeTotalLength = totalLength
            }
        }
    }

    fun isFallback(url: String): Boolean = synchronized(lock) { url in fallbackUrls }

    fun markFallback(url: String) {
        synchronized(lock) { fallbackUrls.add(url) }
    }

    fun clear() {
        val toCancel = synchronized(lock) {
            val prev = sharedInFlight.values.toList()
            sharedInFlight.clear()
            chunks.clear()
            activeUrl = null
            activeTotalLength = C.LENGTH_UNSET.toLong()
            fallbackUrls.clear()
            prev
        }
        cancelAll(toCancel)
    }

    private fun evictLocked() {
        while (chunks.size > maxChunks) {
            val eldestNonHot = chunks.entries.firstOrNull { !isHotHeadChunk(it.key) }?.key
                ?: break
            chunks.remove(eldestNonHot)
        }
    }

    private fun cancelAll(entries: List<InFlightChunk>) {
        entries.forEach { entry ->
            runCatching { entry.call?.cancel() }
            entry.buffer.cancel()
        }
    }
}

private class RateLimitedRangeException(val code: Int, message: String) : IOException(message)

/**
 * Concurrent HTTP/1.1 Range DataSource:
 * - Forces HTTP/1.1 so concurrent Range requests open truly independent TCP connections.
 * - Uses 512 KiB chunks for hot head (0..3) so startup saturates 4-8 links immediately.
 * - Coalesces steady-state chunks (>= 4) into 2 MiB (4-slot) Range requests fed progressively
 *   into 512 KiB cache slots so fast CDNs reach peak TCP throughput while QPS drops 4x.
 * - Unaligned opens start at the exact requested offset without wasting prefix bytes or polluting chunk cache.
 * - Supports silent detail-page prewarm of chunks 0..3 reused on play().
 */
internal class MultiRangeDataSource(
    private val client: OkHttpClient,
    private val userAgent: String,
    private val chunkCache: MultiRangeChunkCache,
    private val executor: ExecutorService,
    private val bandwidthListener: TransferListener? = null,
    private val onOpenMetric: ((MultiRangeOpenMetric) -> Unit)? = null,
    private val chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
    private val concurrency: Int = DEFAULT_CONCURRENCY,
    private val minParallelFileBytes: Long = DEFAULT_MIN_PARALLEL_FILE_BYTES,
    private val onFallback: ((reason: String, code: Int, position: Long) -> Unit)? = null,
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(
        baseClient: OkHttpClient,
        private val userAgent: String,
        private val transferListener: TransferListener? = null,
        private val chunkCache: MultiRangeChunkCache = MultiRangeChunkCache(),
        private val executor: ExecutorService,
        private val onOpenMetric: ((MultiRangeOpenMetric) -> Unit)? = null,
        private val chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
        private val concurrency: Int = DEFAULT_CONCURRENCY,
        private val minParallelFileBytes: Long = DEFAULT_MIN_PARALLEL_FILE_BYTES,
        private val onFallback: ((reason: String, code: Int, position: Long) -> Unit)? = null,
    ) : DataSource.Factory {
        // Dedicated or shared HTTP/1.1 pool ensuring each concurrent Range fetch uses its own TCP socket
        private val parallelHttpClient: OkHttpClient = baseClient.newBuilder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 80
                    maxRequestsPerHost = 32
                },
            )
            .build()

        override fun createDataSource(): MultiRangeDataSource =
            MultiRangeDataSource(
                client = parallelHttpClient,
                userAgent = userAgent,
                chunkCache = chunkCache,
                executor = executor,
                bandwidthListener = transferListener,
                onOpenMetric = onOpenMetric,
                chunkSizeBytes = chunkSizeBytes,
                concurrency = concurrency,
                minParallelFileBytes = minParallelFileBytes,
                onFallback = onFallback,
            )

        /**
         * Silently prewarms the hot head (chunks 0..3, up to 2 MiB) into [chunkCache] while the user
         * views the detail screen, sharing the same HTTP/1.1 connection pool and TLS session.
         */
        fun prewarmHotHead(
            url: String,
            headers: Map<String, String> = emptyMap(),
        ) {
            val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            if (scheme !in setOf("http", "https") ||
                StreamRedirectResolver.isHlsUrl(url) ||
                chunkCache.isFallback(url)
            ) return

            chunkCache.ensureUrl(url)
            if (chunkCache.get(url, 0L) != null || chunkCache.getSharedInFlight(url, 0L) != null) {
                return
            }

            val firstChunkEnd = chunkSizeBytes - 1L
            val req = buildStaticRangeRequest(url, headers, userAgent, 0L, firstChunkEnd)
            val call = parallelHttpClient.newCall(req)
            var resp: Response? = null
            try {
                resp = call.execute()
                if (resp.code != 206) {
                    resp.close()
                    return
                }
                val parsedRange = parseContentRange(resp.header("Content-Range"))
                val totalLen = parsedRange?.second ?: -1L
                if (totalLen <= minParallelFileBytes) {
                    resp.close()
                    return
                }
                chunkCache.setTotalLength(url, totalLen)
                val baseSpec = DataSpec.Builder()
                    .setUri(uri)
                    .setHttpRequestHeaders(headers)
                    .build()

                val expected0 = minOf(chunkSizeBytes.toLong(), totalLen).toInt()
                when (val lookup0 = chunkCache.acquireHotChunkOrCached(url, 0L, expected0)) {
                    is HotChunkLookup.InFlight -> {
                        if (!lookup0.isCreator) {
                            resp.close()
                            runCatching { call.cancel() }
                        } else {
                            lookup0.chunk.call = call
                            val adoptedResp = resp
                            resp = null
                            val ds = createDataSource()
                            val chunkSpec = baseSpec.buildUpon().setPosition(0L).setLength(expected0.toLong()).build()
                            executor.execute {
                                ds.pumpResponseIntoBuffer(
                                    url = url,
                                    chunkIdx = 0L,
                                    call = call,
                                    existingResponse = adoptedResp,
                                    expectedBytes = expected0,
                                    chunkBuf = lookup0.chunk.buffer,
                                    chunkDataSpec = chunkSpec,
                                    sharedEntry = lookup0.chunk,
                                    reportBandwidth = false,
                                )
                            }
                        }
                    }
                    else -> {
                        resp.close()
                        runCatching { call.cancel() }
                    }
                }

                // Trigger remaining hot-head chunks (1..3) concurrently up to file length
                val maxHotIdx = minOf(HOT_HEAD_MAX_CHUNK_IDX, (totalLen - 1L) / chunkSizeBytes)
                for (hotIdx in 1L..maxHotIdx) {
                    val start = hotIdx * chunkSizeBytes
                    val expected = minOf(chunkSizeBytes.toLong(), totalLen - start).toInt()
                    when (val lookup = chunkCache.acquireHotChunkOrCached(url, hotIdx, expected)) {
                        is HotChunkLookup.InFlight -> if (lookup.isCreator) {
                            val subReq = buildStaticRangeRequest(url, headers, userAgent, start, start + expected - 1L)
                            val subCall = parallelHttpClient.newCall(subReq)
                            lookup.chunk.call = subCall
                            val ds = createDataSource()
                            val chunkSpec = baseSpec.buildUpon().setPosition(start).setLength(expected.toLong()).build()
                            executor.execute {
                                ds.pumpResponseIntoBuffer(
                                    url = url,
                                    chunkIdx = hotIdx,
                                    call = subCall,
                                    existingResponse = null,
                                    expectedBytes = expected,
                                    chunkBuf = lookup.chunk.buffer,
                                    chunkDataSpec = chunkSpec,
                                    sharedEntry = lookup.chunk,
                                    reportBandwidth = false,
                                )
                            }
                        }
                        else -> Unit
                    }
                }

                // Also prewarm the final 512 KiB tail chunk (MKV Cues / MP4 moov) so startup_tail_seek hits memory
                val tailIdx = (totalLen - 1L) / chunkSizeBytes
                if (tailIdx > maxHotIdx) {
                    val tailStart = tailIdx * chunkSizeBytes
                    val tailExpected = minOf(chunkSizeBytes.toLong(), totalLen - tailStart).toInt()
                    when (val lookup = chunkCache.acquireHotChunkOrCached(url, tailIdx, tailExpected)) {
                        is HotChunkLookup.InFlight -> if (lookup.isCreator) {
                            val tailReq = buildStaticRangeRequest(url, headers, userAgent, tailStart, tailStart + tailExpected - 1L)
                            val tailCall = parallelHttpClient.newCall(tailReq)
                            lookup.chunk.call = tailCall
                            val ds = createDataSource()
                            val tailSpec = baseSpec.buildUpon().setPosition(tailStart).setLength(tailExpected.toLong()).build()
                            executor.execute {
                                ds.pumpResponseIntoBuffer(
                                    url = url,
                                    chunkIdx = tailIdx,
                                    call = tailCall,
                                    existingResponse = null,
                                    expectedBytes = tailExpected,
                                    chunkBuf = lookup.chunk.buffer,
                                    chunkDataSpec = tailSpec,
                                    sharedEntry = lookup.chunk,
                                    reportBandwidth = false,
                                )
                            }
                        }
                        else -> Unit
                    }
                }
            } catch (_: Throwable) {
                resp?.close()
            }
        }
    }

    private data class UnalignedHeadChunk(
        val baseOffset: Long,
        val endExclusive: Long,
        val buffer: StreamingChunkBuffer,
        @Volatile var call: Call? = null,
    )

    private data class CoalescedSlot(
        val chunkIdx: Long,
        val expectedBytes: Int,
        val inFlight: InFlightChunk,
    )

    private var currentDataSpec: DataSpec? = null
    private var currentUrl: String = ""
    private var currentHeaders: Map<String, String> = emptyMap()
    private var opened = false

    private var parallelMode = false
    private var readPosition = 0L
    private var openStartPosition = 0L
    private var bytesReadThisOpen = 0L
    private var totalFileLength = C.LENGTH_UNSET.toLong()
    private var bytesRemaining = C.LENGTH_UNSET.toLong()
    private var requestEndExclusive = Long.MAX_VALUE

    // Concurrent chunk state (non-hot aligned chunks + unaligned exact-offset head belong to this open() only)
    private val localInFlightChunks = ConcurrentHashMap<Long, InFlightChunk>()
    @Volatile
    private var unalignedHead: UnalignedHeadChunk? = null

    // Single-stream fallback state
    private var singleCall: Call? = null
    private var singleResponse: Response? = null
    private var singleStream: InputStream? = null

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        val openStartNs = System.nanoTime()
        val url = dataSpec.uri.toString()
        currentDataSpec = dataSpec
        currentUrl = url
        currentHeaders = dataSpec.httpRequestHeaders
        readPosition = dataSpec.position.coerceAtLeast(0L)
        openStartPosition = readPosition
        bytesReadThisOpen = 0L
        parallelMode = false
        unalignedHead = null
        requestEndExclusive = if (dataSpec.length != C.LENGTH_UNSET.toLong() && dataSpec.length > 0L) {
            readPosition + dataSpec.length
        } else {
            Long.MAX_VALUE
        }
        transferInitializing(dataSpec)

        val lowerScheme = dataSpec.uri.scheme?.lowercase(Locale.ROOT)
        if (lowerScheme !in setOf("http", "https") ||
            StreamRedirectResolver.isHlsUrl(url) ||
            chunkCache.isFallback(url)
        ) {
            val len = openSingleStream(dataSpec, readPosition)
            notifyOpenMetric(readPosition, len, aligned = false, hitMode = "single", startNs = openStartNs)
            return len
        }

        chunkCache.ensureUrl(url)
        val cachedTotal = chunkCache.totalLength(url)
        val firstChunkIdx = readPosition / chunkSizeBytes
        val isAligned = (readPosition % chunkSizeBytes == 0L)
        val isSmallExplicitRange = dataSpec.length in 1L..(chunkSizeBytes / 2).toLong()

        // Fast hit 1: completed aligned chunk already in cache (e.g. from prewarm or hot head)
        val cachedFirstChunk = chunkCache.get(url, firstChunkIdx)
        if (cachedFirstChunk != null && cachedTotal > 0L) {
            if (readPosition >= cachedTotal) {
                bytesRemaining = 0L
                opened = true
                transferStarted(dataSpec)
                notifyOpenMetric(readPosition, cachedTotal, isAligned, hitMode = "cache", startNs = openStartNs)
                return 0L
            }
            parallelMode = true
            totalFileLength = cachedTotal
            val openLen = computeOpenLength(dataSpec, cachedTotal, readPosition)
            bytesRemaining = openLen
            opened = true
            transferStarted(dataSpec)
            if (!isSmallExplicitRange && shouldEscalatePrefetch()) {
                schedulePrefetchWindow(firstChunkIdx, windowBudget(cachedTotal, readPosition))
            }
            notifyOpenMetric(readPosition, cachedTotal, isAligned, hitMode = "cache", startNs = openStartNs)
            return openLen
        }

        // Fast hit 2: shared hot-head chunk (0..3) still downloading in background from prewarm or earlier open()
        if (cachedTotal > 0L && chunkCache.isHotHeadChunk(firstChunkIdx)) {
            val sharedHead = chunkCache.getSharedInFlight(url, firstChunkIdx)
            if (sharedHead != null) {
                if (readPosition >= cachedTotal) {
                    bytesRemaining = 0L
                    opened = true
                    transferStarted(dataSpec)
                    notifyOpenMetric(readPosition, cachedTotal, isAligned, hitMode = "inflight", startNs = openStartNs)
                    return 0L
                }
                parallelMode = true
                totalFileLength = cachedTotal
                val openLen = computeOpenLength(dataSpec, cachedTotal, readPosition)
                bytesRemaining = openLen
                opened = true
                transferStarted(dataSpec)
                if (!isSmallExplicitRange && shouldEscalatePrefetch()) {
                    schedulePrefetchWindow(firstChunkIdx, windowBudget(cachedTotal, readPosition))
                }
                notifyOpenMetric(readPosition, cachedTotal, isAligned, hitMode = "inflight", startNs = openStartNs)
                return openLen
            }
        }

        if (isSmallExplicitRange) {
            val len = openSingleStream(dataSpec, readPosition)
            notifyOpenMetric(readPosition, cachedTotal.takeIf { it > 0L } ?: len, isAligned, hitMode = "single", startNs = openStartNs)
            return len
        }

        // First probe + initial fetch starting strictly from readPosition (never rewind to chunkStart)
        val chunkBoundaryEnd = (firstChunkIdx + 1L) * chunkSizeBytes - 1L
        val boundedEnd = if (cachedTotal > 0L) minOf(chunkBoundaryEnd, cachedTotal - 1L) else chunkBoundaryEnd
        val reqEndInclusive = if (dataSpec.length != C.LENGTH_UNSET.toLong() && dataSpec.length > 0L) {
            minOf(boundedEnd, readPosition + dataSpec.length - 1L)
        } else {
            boundedEnd
        }

        val req = buildStaticRangeRequest(url, currentHeaders, userAgent, readPosition, reqEndInclusive)
        val call = client.newCall(req)
        var resp: Response? = null
        try {
            resp = call.execute()
            val code = resp.code
            if (code == 401 || code == 403) {
                val msg = resp.message
                resp.close()
                throw invalidCodeException(code, msg, dataSpec, resp)
            }
            if (code == 429 || code == 503) {
                resp.close()
                chunkCache.markFallback(url)
                onFallback?.invoke("open_http_$code", code, readPosition)
                val len = openSingleStream(dataSpec, readPosition)
                notifyOpenMetric(readPosition, len, isAligned, hitMode = "single", startNs = openStartNs)
                return len
            }
            if (!resp.isSuccessful) {
                val msg = resp.message
                resp.close()
                throw invalidCodeException(code, msg, dataSpec, resp)
            }

            if (code != 206) {
                chunkCache.markFallback(url)
                onFallback?.invoke("open_non_206", code, readPosition)
                val len = adoptSingleResponse(dataSpec, call, resp, skipBytes = readPosition)
                notifyOpenMetric(readPosition, len, isAligned, hitMode = "single", startNs = openStartNs)
                return len
            }

            val parsedRange = parseContentRange(resp.header("Content-Range"))
            val totalLen = parsedRange?.second ?: -1L
            if (totalLen <= 0L || totalLen <= minParallelFileBytes) {
                val bodyStart = parsedRange?.first ?: readPosition
                val skip = (readPosition - bodyStart).coerceAtLeast(0L)
                val len = if (totalLen in 1L..minParallelFileBytes) {
                    adoptSingleResponse(dataSpec, call, resp, skipBytes = skip, overrideRemaining = totalLen - readPosition)
                } else {
                    adoptSingleResponse(dataSpec, call, resp, skipBytes = skip)
                }
                notifyOpenMetric(readPosition, totalLen.takeIf { it > 0L } ?: len, isAligned, hitMode = "single", startNs = openStartNs)
                return len
            }

            // Confirmed large file with HTTP 206 support -> switch to concurrent streaming mode
            parallelMode = true
            totalFileLength = totalLen
            chunkCache.setTotalLength(url, totalLen)
            val openLen = computeOpenLength(dataSpec, totalLen, readPosition)
            bytesRemaining = openLen
            opened = true
            transferStarted(dataSpec)

            if (openLen <= 0L) {
                resp.close()
                notifyOpenMetric(readPosition, totalLen, isAligned, hitMode = "network", startNs = openStartNs)
                return 0L
            }

            val chunkStart = firstChunkIdx * chunkSizeBytes
            val fullChunkEnd = minOf(chunkBoundaryEnd, totalLen - 1L)
            val isFullAlignedChunk = isAligned && reqEndInclusive >= fullChunkEnd

            if (isFullAlignedChunk) {
                val expectedChunkLen = minOf(chunkSizeBytes.toLong(), totalLen - chunkStart).toInt()
                if (chunkCache.isHotHeadChunk(firstChunkIdx)) {
                    when (val lookup = chunkCache.acquireHotChunkOrCached(url, firstChunkIdx, expectedChunkLen)) {
                        is HotChunkLookup.Cached -> {
                            resp.close()
                            runCatching { call.cancel() }
                        }
                        is HotChunkLookup.InFlight -> {
                            if (!lookup.isCreator) {
                                resp.close()
                                runCatching { call.cancel() }
                            } else {
                                lookup.chunk.call = call
                                val adoptedResp = resp
                                resp = null
                                val chunkSpec = dataSpecForRange(dataSpec, chunkStart, expectedChunkLen.toLong())
                                executor.execute {
                                    pumpResponseIntoBuffer(
                                        url = url,
                                        chunkIdx = firstChunkIdx,
                                        call = call,
                                        existingResponse = adoptedResp,
                                        expectedBytes = expectedChunkLen,
                                        chunkBuf = lookup.chunk.buffer,
                                        chunkDataSpec = chunkSpec,
                                        sharedEntry = lookup.chunk,
                                        reportBandwidth = true,
                                    )
                                }
                            }
                        }
                        null -> {
                            resp.close()
                            runCatching { call.cancel() }
                        }
                    }
                } else {
                    val firstBuf = StreamingChunkBuffer(expectedChunkLen)
                    val inFlight = InFlightChunk(firstBuf, call)
                    localInFlightChunks[firstChunkIdx] = inFlight
                    val adoptedResp = resp
                    resp = null
                    val chunkSpec = dataSpecForRange(dataSpec, chunkStart, expectedChunkLen.toLong())
                    executor.execute {
                        pumpResponseIntoBuffer(
                            url = url,
                            chunkIdx = firstChunkIdx,
                            call = call,
                            existingResponse = adoptedResp,
                            expectedBytes = expectedChunkLen,
                            chunkBuf = firstBuf,
                            chunkDataSpec = chunkSpec,
                            sharedEntry = null,
                            reportBandwidth = true,
                        )
                    }
                }
                if (shouldEscalatePrefetch()) {
                    schedulePrefetchWindow(firstChunkIdx, windowBudget(totalLen, readPosition))
                }
            } else {
                // Unaligned offset (e.g. tail Cues/moov probe or resume seek) or explicit truncated range:
                // stream privately starting at exact readPosition without polluting aligned chunkCache.
                val headEndExclusive = minOf(reqEndInclusive + 1L, totalLen)
                val expectedHeadLen = (headEndExclusive - readPosition).toInt().coerceAtLeast(1)
                val headBuf = StreamingChunkBuffer(expectedHeadLen)
                val head = UnalignedHeadChunk(
                    baseOffset = readPosition,
                    endExclusive = headEndExclusive,
                    buffer = headBuf,
                    call = call,
                )
                unalignedHead = head
                val adoptedResp = resp
                resp = null
                val headSpec = dataSpecForRange(dataSpec, readPosition, expectedHeadLen.toLong())
                executor.execute {
                    pumpUnalignedHeadIntoBuffer(
                        call = call,
                        existingResponse = adoptedResp,
                        expectedBytes = expectedHeadLen,
                        head = head,
                        chunkDataSpec = headSpec,
                    )
                }
                if (headEndExclusive < minOf(totalLen, requestEndExclusive) && shouldEscalatePrefetch()) {
                    schedulePrefetchWindow(firstChunkIdx + 1L, windowBudget(totalLen, readPosition))
                }
            }

            notifyOpenMetric(readPosition, totalLen, isAligned, hitMode = "network", startNs = openStartNs)
            return openLen
        } catch (err: IOException) {
            resp?.close()
            throw err
        }
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val spec = currentDataSpec ?: return C.RESULT_END_OF_INPUT
        if (!parallelMode) {
            return readFromSingleStream(buffer, offset, length)
        }

        val maxToRead = if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            minOf(length.toLong(), bytesRemaining).toInt()
        } else {
            length
        }
        if (maxToRead <= 0) return C.RESULT_END_OF_INPUT

        while (true) {
            if (totalFileLength > 0L && readPosition >= totalFileLength) {
                return C.RESULT_END_OF_INPUT
            }

            // Consume exact-offset unaligned head segment first (without touching chunkCache)
            val activeHead = unalignedHead
            if (activeHead != null && readPosition in activeHead.baseOffset until activeHead.endExclusive) {
                val headOffset = (readPosition - activeHead.baseOffset).toInt()
                val headMax = minOf(maxToRead, (activeHead.endExclusive - readPosition).toInt())
                val readCount = try {
                    activeHead.buffer.readAt(headOffset, buffer, offset, headMax)
                } catch (rateErr: RateLimitedRangeException) {
                    return fallbackToSingleStream(
                        spec,
                        buffer,
                        offset,
                        length,
                        reason = "head_http_${rateErr.code}",
                        code = rateErr.code,
                    )
                } catch (err: IOException) {
                    cancelLocalInFlight()
                    throw err
                }
                if (readCount == 0) {
                    if (readPosition < activeHead.endExclusive) {
                        return C.RESULT_END_OF_INPUT
                    }
                    unalignedHead = null
                    continue
                }
                readPosition += readCount
                bytesReadThisOpen += readCount
                if (readPosition >= activeHead.endExclusive) {
                    unalignedHead = null
                }
                if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                    bytesRemaining -= readCount
                }
                if (shouldEscalatePrefetch() &&
                    activeHead.endExclusive < minOf(totalFileLength, requestEndExclusive)
                ) {
                    schedulePrefetchWindow(
                        activeHead.endExclusive / chunkSizeBytes,
                        windowBudget(totalFileLength, readPosition),
                    )
                }
                bytesTransferred(readCount)
                return readCount
            }

            val chunkIdx = readPosition / chunkSizeBytes
            val chunkOffset = (readPosition % chunkSizeBytes).toInt()
            if (shouldEscalatePrefetch()) {
                schedulePrefetchWindow(chunkIdx, windowBudget(totalFileLength, readPosition))
            }

            val cachedBytes = chunkCache.get(currentUrl, chunkIdx)
            val readCount = if (cachedBytes != null) {
                if (chunkOffset >= cachedBytes.size) return C.RESULT_END_OF_INPUT
                val avail = minOf(cachedBytes.size - chunkOffset, maxToRead)
                System.arraycopy(cachedBytes, chunkOffset, buffer, offset, avail)
                avail
            } else {
                when (val resolved = acquireAlignedChunk(chunkIdx, spec)) {
                    is AlignedChunkSource.Cached -> {
                        if (chunkOffset >= resolved.bytes.size) return C.RESULT_END_OF_INPUT
                        val avail = minOf(resolved.bytes.size - chunkOffset, maxToRead)
                        System.arraycopy(resolved.bytes, chunkOffset, buffer, offset, avail)
                        avail
                    }
                    is AlignedChunkSource.InFlight -> {
                        try {
                            resolved.chunk.buffer.readAt(chunkOffset, buffer, offset, maxToRead)
                        } catch (rateErr: RateLimitedRangeException) {
                            return fallbackToSingleStream(
                                spec,
                                buffer,
                                offset,
                                length,
                                reason = "chunk_http_${rateErr.code}",
                                code = rateErr.code,
                            )
                        } catch (err: IOException) {
                            cancelLocalInFlight()
                            throw err
                        }
                    }
                }
            }

            if (readCount == 0) {
                val chunkEnd = minOf((chunkIdx + 1L) * chunkSizeBytes, if (totalFileLength > 0L) totalFileLength else Long.MAX_VALUE)
                if (readPosition < chunkEnd) {
                    return C.RESULT_END_OF_INPUT
                }
                continue
            }

            readPosition += readCount
            bytesReadThisOpen += readCount
            if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                bytesRemaining -= readCount
            }
            bytesTransferred(readCount)
            return readCount
        }
    }

    override fun getUri(): Uri? = currentDataSpec?.uri

    override fun close() {
        // Keep shared hot-head (0..3) in-flight downloads running into chunkCache across tail seeks!
        cancelLocalInFlight()
        closeSingleStream()
        currentDataSpec = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private sealed interface AlignedChunkSource {
        data class Cached(val bytes: ByteArray) : AlignedChunkSource
        data class InFlight(val chunk: InFlightChunk) : AlignedChunkSource
    }

    private fun shouldEscalatePrefetch(): Boolean {
        if (openStartPosition == 0L) return true
        val threshold = minOf(
            LAZY_PREFETCH_THRESHOLD_BYTES,
            (chunkSizeBytes / 2).toLong().coerceAtLeast(1L),
        )
        return bytesReadThisOpen >= threshold
    }

    private fun fallbackToSingleStream(
        spec: DataSpec,
        buffer: ByteArray,
        offset: Int,
        length: Int,
        reason: String = "rate_limited",
        code: Int = 429,
    ): Int {
        cancelLocalInFlight()
        chunkCache.markFallback(currentUrl)
        onFallback?.invoke(reason, code, readPosition)
        parallelMode = false
        val resumeSpec = spec.buildUpon()
            .setPosition(readPosition)
            .setLength(bytesRemaining)
            .build()
        openSingleStream(resumeSpec, readPosition)
        return readFromSingleStream(buffer, offset, length)
    }

    private fun windowBudget(totalLen: Long, pos: Long): Int {
        if (totalLen <= 0L) return concurrency
        val remainingFromPos = totalLen - pos
        return if (remainingFromPos in 0L..TAIL_PROBE_WINDOW_BYTES) {
            minOf(concurrency, 2)
        } else {
            concurrency
        }
    }

    private fun schedulePrefetchWindow(currentChunkIdx: Long, maxConnections: Int = concurrency) {
        val spec = currentDataSpec ?: return
        val total = totalFileLength
        if (total <= 0L || maxConnections <= 0) return
        val cappedEnd = minOf(total, requestEndExclusive)
        if (cappedEnd <= 0L) return
        val maxChunkIdx = (cappedEnd - 1L) / chunkSizeBytes

        var activeConnections = 0
        var cursor = currentChunkIdx
        while (cursor <= maxChunkIdx && activeConnections < maxConnections) {
            if (chunkCache.isHotHeadChunk(cursor)) {
                val cached = chunkCache.get(currentUrl, cursor) != null
                if (!cached) {
                    val alreadyInFlight = chunkCache.getSharedInFlight(currentUrl, cursor) != null
                    if (!alreadyInFlight) {
                        acquireHotSingleChunk(cursor, spec)
                    }
                    activeConnections += 1
                }
                cursor += 1L
                continue
            }

            // Steady state (chunkIdx >= 4): coalesce into 4-slot (2 MiB) aligned groups per HTTP connection
            val groupStart = maxOf(
                HOT_HEAD_MAX_CHUNK_IDX + 1L,
                (cursor / STEADY_COALESCE_CHUNKS) * STEADY_COALESCE_CHUNKS,
            )
            val groupEnd = minOf(groupStart + STEADY_COALESCE_CHUNKS - 1L, maxChunkIdx)
            val fetchStart = maxOf(cursor, groupStart)
            var hasUncached = false
            var hasUnscheduled = false
            for (slot in fetchStart..groupEnd) {
                if (chunkCache.get(currentUrl, slot) == null) {
                    hasUncached = true
                    if (!localInFlightChunks.containsKey(slot)) {
                        hasUnscheduled = true
                    }
                }
            }
            if (hasUnscheduled) {
                scheduleSteadyCoalescedRange(fetchStart, groupEnd, spec)
            }
            if (hasUncached) {
                activeConnections += 1
            }
            cursor = groupEnd + 1L
        }
    }

    private fun acquireAlignedChunk(chunkIdx: Long, dataSpec: DataSpec): AlignedChunkSource {
        chunkCache.get(currentUrl, chunkIdx)?.let { return AlignedChunkSource.Cached(it) }
        if (chunkCache.isHotHeadChunk(chunkIdx)) {
            return acquireHotSingleChunk(chunkIdx, dataSpec)
        }
        localInFlightChunks[chunkIdx]?.let { return AlignedChunkSource.InFlight(it) }

        val cappedEnd = minOf(totalFileLength, requestEndExclusive)
        val maxChunkIdx = ((cappedEnd - 1L) / chunkSizeBytes).coerceAtLeast(chunkIdx)
        val groupStart = (chunkIdx / STEADY_COALESCE_CHUNKS) * STEADY_COALESCE_CHUNKS
        val groupEnd = minOf(groupStart + STEADY_COALESCE_CHUNKS - 1L, maxChunkIdx)
        scheduleSteadyCoalescedRange(chunkIdx, groupEnd, dataSpec)

        chunkCache.get(currentUrl, chunkIdx)?.let { return AlignedChunkSource.Cached(it) }
        val scheduled = localInFlightChunks[chunkIdx]
        if (scheduled != null) {
            return AlignedChunkSource.InFlight(scheduled)
        }
        return acquireSingleNonHotFallback(chunkIdx, dataSpec)
    }

    private fun acquireHotSingleChunk(chunkIdx: Long, dataSpec: DataSpec): AlignedChunkSource {
        val chunkStart = chunkIdx * chunkSizeBytes
        val expectedLen = minOf(chunkSizeBytes.toLong(), (totalFileLength - chunkStart).coerceAtLeast(1L)).toInt()
        val rangeEnd = chunkStart + expectedLen - 1L
        val chunkSpec = dataSpecForRange(dataSpec, chunkStart, expectedLen.toLong())

        when (val lookup = chunkCache.acquireHotChunkOrCached(currentUrl, chunkIdx, expectedLen)) {
            is HotChunkLookup.Cached -> return AlignedChunkSource.Cached(lookup.bytes)
            is HotChunkLookup.InFlight -> {
                if (lookup.isCreator) {
                    val req = buildStaticRangeRequest(currentUrl, currentHeaders, userAgent, chunkStart, rangeEnd)
                    val call = client.newCall(req)
                    lookup.chunk.call = call
                    val urlSnapshot = currentUrl
                    executor.execute {
                        pumpResponseIntoBuffer(
                            url = urlSnapshot,
                            chunkIdx = chunkIdx,
                            call = call,
                            existingResponse = null,
                            expectedBytes = expectedLen,
                            chunkBuf = lookup.chunk.buffer,
                            chunkDataSpec = chunkSpec,
                            sharedEntry = lookup.chunk,
                            reportBandwidth = true,
                        )
                    }
                }
                return AlignedChunkSource.InFlight(lookup.chunk)
            }
            null -> return acquireSingleNonHotFallback(chunkIdx, dataSpec)
        }
    }

    private fun acquireSingleNonHotFallback(chunkIdx: Long, dataSpec: DataSpec): AlignedChunkSource {
        chunkCache.get(currentUrl, chunkIdx)?.let { return AlignedChunkSource.Cached(it) }
        localInFlightChunks[chunkIdx]?.let { return AlignedChunkSource.InFlight(it) }
        val chunkStart = chunkIdx * chunkSizeBytes
        val expectedLen = minOf(chunkSizeBytes.toLong(), (totalFileLength - chunkStart).coerceAtLeast(1L)).toInt()
        val buf = StreamingChunkBuffer(expectedLen)
        val created = InFlightChunk(buf)
        val existing = localInFlightChunks.putIfAbsent(chunkIdx, created)
        if (existing != null) return AlignedChunkSource.InFlight(existing)
        val rangeEnd = chunkStart + expectedLen - 1L
        val chunkSpec = dataSpecForRange(dataSpec, chunkStart, expectedLen.toLong())
        val req = buildStaticRangeRequest(currentUrl, currentHeaders, userAgent, chunkStart, rangeEnd)
        val call = client.newCall(req)
        created.call = call
        val urlSnapshot = currentUrl
        executor.execute {
            pumpResponseIntoBuffer(
                url = urlSnapshot,
                chunkIdx = chunkIdx,
                call = call,
                existingResponse = null,
                expectedBytes = expectedLen,
                chunkBuf = buf,
                chunkDataSpec = chunkSpec,
                sharedEntry = null,
                reportBandwidth = true,
            )
        }
        return AlignedChunkSource.InFlight(created)
    }

    /**
     * Coalesces contiguous uncached/unscheduled steady-state slots within [startChunkIdx..endChunkIdxInclusive]
     * into one HTTP Range request, feeding each 512 KiB cache slot progressively as bytes arrive.
     */
    private fun scheduleSteadyCoalescedRange(
        startChunkIdx: Long,
        endChunkIdxInclusive: Long,
        dataSpec: DataSpec,
    ) {
        if (startChunkIdx > endChunkIdxInclusive || totalFileLength <= 0L) return
        // Find the first uncached, unscheduled contiguous run starting at or after startChunkIdx
        var runStart: Long? = null
        val slots = mutableListOf<CoalescedSlot>()
        for (slotIdx in startChunkIdx..endChunkIdxInclusive) {
            val isCached = chunkCache.get(currentUrl, slotIdx) != null
            val alreadyScheduled = localInFlightChunks.containsKey(slotIdx)
            if (isCached || alreadyScheduled) {
                if (runStart != null) break
                continue
            }
            val slotStartByte = slotIdx * chunkSizeBytes
            if (slotStartByte >= totalFileLength) break
            val expectedLen = minOf(chunkSizeBytes.toLong(), totalFileLength - slotStartByte).toInt()
            val entry = InFlightChunk(StreamingChunkBuffer(expectedLen))
            if (localInFlightChunks.putIfAbsent(slotIdx, entry) != null) {
                if (runStart != null) break
                continue
            }
            if (runStart == null) runStart = slotIdx
            slots.add(CoalescedSlot(slotIdx, expectedLen, entry))
        }
        if (slots.isEmpty()) return

        val firstByte = slots.first().chunkIdx * chunkSizeBytes
        val totalExpectedBytes = slots.sumOf { it.expectedBytes }
        val lastByteInclusive = firstByte + totalExpectedBytes - 1L
        val req = buildStaticRangeRequest(currentUrl, currentHeaders, userAgent, firstByte, lastByteInclusive)
        val call = client.newCall(req)
        slots.forEach { it.inFlight.call = call }
        val groupSpec = dataSpecForRange(dataSpec, firstByte, totalExpectedBytes.toLong())
        val urlSnapshot = currentUrl
        executor.execute {
            pumpCoalescedSlotsIntoBuffers(
                url = urlSnapshot,
                call = call,
                slots = slots,
                totalExpectedBytes = totalExpectedBytes,
                groupDataSpec = groupSpec,
            )
        }
    }

    private fun pumpCoalescedSlotsIntoBuffers(
        url: String,
        call: Call,
        slots: List<CoalescedSlot>,
        totalExpectedBytes: Int,
        groupDataSpec: DataSpec,
    ) {
        var response: Response? = null
        var slotPos = 0
        var slotWritten = 0
        try {
            response = call.execute()
            val code = response.code
            if (code == 429 || code == 503) {
                val err = RateLimitedRangeException(code, "HTTP $code")
                failRemainingSlots(slots, fromPos = 0, err = err)
                return
            }
            if (code == 401 || code == 403 || !response.isSuccessful) {
                val err = invalidCodeException(code, response.message, groupDataSpec, response)
                failRemainingSlots(slots, fromPos = 0, err = err)
                return
            }
            val stream = response.body?.byteStream()
            if (stream == null) {
                completeRemainingSlots(slots, fromPos = 0)
                return
            }
            val ioBuf = ByteArray(16 * 1024)
            var totalRead = 0
            while (totalRead < totalExpectedBytes && slotPos < slots.size && !call.isCanceled()) {
                val n = stream.read(ioBuf, 0, minOf(ioBuf.size, totalExpectedBytes - totalRead))
                if (n < 0) break
                if (n <= 0) continue

                totalRead += n
                bandwidthListener?.onBytesTransferred(this, groupDataSpec, true, n)

                var consumed = 0
                while (consumed < n && slotPos < slots.size) {
                    val slot = slots[slotPos]
                    val remainingInSlot = slot.expectedBytes - slotWritten
                    val sliceLen = minOf(n - consumed, remainingInSlot)
                    if (sliceLen > 0) {
                        slot.inFlight.buffer.append(ioBuf, sliceLen, srcOffset = consumed)
                        consumed += sliceLen
                        slotWritten += sliceLen
                    }
                    if (slotWritten >= slot.expectedBytes) {
                        slot.inFlight.buffer.markCompleted()
                        slot.inFlight.buffer.toCompletedByteArrayOrNull()?.let { completed ->
                            chunkCache.put(url, slot.chunkIdx, completed)
                        }
                        localInFlightChunks.remove(slot.chunkIdx, slot.inFlight)
                        slotPos += 1
                        slotWritten = 0
                    }
                }
            }

            if (call.isCanceled()) {
                cancelRemainingSlots(slots, fromPos = slotPos)
            } else if (slotPos < slots.size) {
                // Handle clean early EOF at real stream end
                if (slotWritten > 0) {
                    val tailSlot = slots[slotPos]
                    tailSlot.inFlight.buffer.markCompleted()
                    tailSlot.inFlight.buffer.toCompletedByteArrayOrNull()?.let { completed ->
                        chunkCache.put(url, tailSlot.chunkIdx, completed)
                    }
                    slotPos += 1
                }
                completeRemainingSlots(slots, fromPos = slotPos)
            }
        } catch (err: IOException) {
            if (call.isCanceled()) {
                cancelRemainingSlots(slots, fromPos = slotPos)
            } else {
                failRemainingSlots(slots, fromPos = slotPos, err = err)
            }
        } finally {
            response?.close()
            slots.forEach { slot ->
                localInFlightChunks.remove(slot.chunkIdx, slot.inFlight)
            }
        }
    }

    private fun failRemainingSlots(slots: List<CoalescedSlot>, fromPos: Int, err: IOException) {
        for (i in fromPos until slots.size) {
            slots[i].inFlight.buffer.markFailed(err)
        }
    }

    private fun cancelRemainingSlots(slots: List<CoalescedSlot>, fromPos: Int) {
        for (i in fromPos until slots.size) {
            slots[i].inFlight.buffer.cancel()
        }
    }

    private fun completeRemainingSlots(slots: List<CoalescedSlot>, fromPos: Int) {
        for (i in fromPos until slots.size) {
            slots[i].inFlight.buffer.markCompleted()
        }
    }

    private fun pumpResponseIntoBuffer(
        url: String,
        chunkIdx: Long,
        call: Call,
        existingResponse: Response?,
        expectedBytes: Int,
        chunkBuf: StreamingChunkBuffer,
        chunkDataSpec: DataSpec,
        sharedEntry: InFlightChunk?,
        reportBandwidth: Boolean,
    ) {
        var response: Response? = existingResponse
        try {
            if (response == null) {
                response = call.execute()
                val code = response.code
                if (code == 429 || code == 503) {
                    chunkBuf.markFailed(RateLimitedRangeException(code, "HTTP $code"))
                    if (sharedEntry != null) chunkCache.removeHotInFlight(url, chunkIdx, sharedEntry)
                    return
                }
                if (code == 401 || code == 403 || !response.isSuccessful) {
                    chunkBuf.markFailed(invalidCodeException(code, response.message, chunkDataSpec, response))
                    if (sharedEntry != null) chunkCache.removeHotInFlight(url, chunkIdx, sharedEntry)
                    return
                }
            }
            val stream = response.body?.byteStream()
            if (stream == null) {
                chunkBuf.markCompleted()
                if (sharedEntry != null) {
                    chunkCache.completeHotInFlight(url, chunkIdx, sharedEntry, chunkBuf.toCompletedByteArrayOrNull())
                }
                return
            }
            val ioBuf = ByteArray(16 * 1024)
            var totalRead = 0
            while (totalRead < expectedBytes && !call.isCanceled()) {
                val n = stream.read(ioBuf, 0, minOf(ioBuf.size, expectedBytes - totalRead))
                if (n < 0) break
                if (n > 0) {
                    chunkBuf.append(ioBuf, n)
                    totalRead += n
                    if (reportBandwidth) {
                        bandwidthListener?.onBytesTransferred(this, chunkDataSpec, true, n)
                    }
                }
            }
            if (call.isCanceled()) {
                chunkBuf.cancel()
                if (sharedEntry != null) chunkCache.removeHotInFlight(url, chunkIdx, sharedEntry)
            } else {
                chunkBuf.markCompleted()
                val completedBytes = chunkBuf.toCompletedByteArrayOrNull()
                if (sharedEntry != null) {
                    // Atomically put into chunkCache BEFORE removing from sharedInFlight
                    chunkCache.completeHotInFlight(url, chunkIdx, sharedEntry, completedBytes)
                } else if (completedBytes != null) {
                    chunkCache.put(url, chunkIdx, completedBytes)
                }
            }
        } catch (err: IOException) {
            if (call.isCanceled()) {
                chunkBuf.cancel()
            } else {
                chunkBuf.markFailed(err)
            }
            if (sharedEntry != null) chunkCache.removeHotInFlight(url, chunkIdx, sharedEntry)
        } finally {
            response?.close()
            if (sharedEntry == null) {
                localInFlightChunks.remove(chunkIdx)
            }
        }
    }

    private fun pumpUnalignedHeadIntoBuffer(
        call: Call,
        existingResponse: Response?,
        expectedBytes: Int,
        head: UnalignedHeadChunk,
        chunkDataSpec: DataSpec,
    ) {
        var response: Response? = existingResponse
        try {
            if (response == null) {
                response = call.execute()
                val code = response.code
                if (code == 429 || code == 503) {
                    head.buffer.markFailed(RateLimitedRangeException(code, "HTTP $code"))
                    return
                }
                if (code == 401 || code == 403 || !response.isSuccessful) {
                    head.buffer.markFailed(invalidCodeException(code, response.message, chunkDataSpec, response))
                    return
                }
            }
            val stream = response.body?.byteStream()
            if (stream == null) {
                head.buffer.markCompleted()
                return
            }
            val ioBuf = ByteArray(16 * 1024)
            var totalRead = 0
            while (totalRead < expectedBytes && !call.isCanceled()) {
                val n = stream.read(ioBuf, 0, minOf(ioBuf.size, expectedBytes - totalRead))
                if (n < 0) break
                if (n > 0) {
                    head.buffer.append(ioBuf, n)
                    totalRead += n
                    bandwidthListener?.onBytesTransferred(this, chunkDataSpec, true, n)
                }
            }
            if (call.isCanceled()) {
                head.buffer.cancel()
            } else {
                head.buffer.markCompleted()
            }
        } catch (err: IOException) {
            if (call.isCanceled()) {
                head.buffer.cancel()
            } else {
                head.buffer.markFailed(err)
            }
        } finally {
            response?.close()
        }
    }

    private fun openSingleStream(dataSpec: DataSpec, startPos: Long): Long {
        val endPos = if (dataSpec.length != C.LENGTH_UNSET.toLong() && dataSpec.length > 0L) {
            startPos + dataSpec.length - 1L
        } else {
            null
        }
        val req = buildStaticRangeRequest(dataSpec.uri.toString(), dataSpec.httpRequestHeaders, userAgent, startPos, endPos)
        val call = client.newCall(req)
        val resp = call.execute()
        val code = resp.code
        if (!resp.isSuccessful) {
            val msg = resp.message
            resp.close()
            throw invalidCodeException(code, msg, dataSpec, resp)
        }
        val skip = if (code == 206) 0L else startPos
        return adoptSingleResponse(dataSpec, call, resp, skipBytes = skip)
    }

    private fun adoptSingleResponse(
        dataSpec: DataSpec,
        call: Call,
        resp: Response,
        skipBytes: Long,
        overrideRemaining: Long? = null,
    ): Long {
        val stream = resp.body?.byteStream()
            ?: run {
                resp.close()
                throw IOException("Empty response body")
            }
        if (skipBytes > 0L) {
            skipFully(stream, skipBytes)
        }
        singleCall = call
        singleResponse = resp
        singleStream = stream

        val contentLen = resp.body?.contentLength() ?: -1L
        val computedRemaining = when {
            overrideRemaining != null && overrideRemaining >= 0L -> overrideRemaining
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            contentLen > 0L -> (contentLen - skipBytes).coerceAtLeast(0L)
            else -> C.LENGTH_UNSET.toLong()
        }
        bytesRemaining = computedRemaining
        opened = true
        transferStarted(dataSpec)
        return computedRemaining
    }

    private fun readFromSingleStream(buffer: ByteArray, offset: Int, length: Int): Int {
        val stream = singleStream ?: return C.RESULT_END_OF_INPUT
        val spec = currentDataSpec ?: return C.RESULT_END_OF_INPUT
        val maxRead = if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            minOf(length.toLong(), bytesRemaining).toInt()
        } else {
            length
        }
        if (maxRead <= 0) return C.RESULT_END_OF_INPUT
        val n = stream.read(buffer, offset, maxRead)
        if (n < 0) return C.RESULT_END_OF_INPUT
        if (n > 0) {
            readPosition += n
            if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                bytesRemaining -= n
            }
            bandwidthListener?.onBytesTransferred(this, spec, true, n)
            bytesTransferred(n)
        }
        return n
    }

    private fun closeSingleStream() {
        runCatching { singleCall?.cancel() }
        runCatching { singleStream?.close() }
        runCatching { singleResponse?.close() }
        singleCall = null
        singleStream = null
        singleResponse = null
    }

    private fun cancelLocalInFlight() {
        unalignedHead?.let { head ->
            runCatching { head.call?.cancel() }
            head.buffer.cancel()
        }
        unalignedHead = null
        localInFlightChunks.values.forEach { entry ->
            runCatching { entry.call?.cancel() }
            entry.buffer.cancel()
        }
        localInFlightChunks.clear()
    }

    private fun dataSpecForRange(baseSpec: DataSpec, position: Long, length: Long): DataSpec =
        baseSpec.buildUpon()
            .setPosition(position)
            .setLength(length)
            .build()

    private fun notifyOpenMetric(
        position: Long,
        totalLength: Long,
        aligned: Boolean,
        hitMode: String,
        startNs: Long,
    ) {
        val costMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
        onOpenMetric?.invoke(
            MultiRangeOpenMetric(
                position = position,
                totalLength = totalLength,
                aligned = aligned,
                hitMode = hitMode,
                costMs = costMs,
            ),
        )
    }

    private fun skipFully(stream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val skipBuf = ByteArray(8192)
        while (remaining > 0L) {
            val skipped = stream.read(skipBuf, 0, minOf(skipBuf.size.toLong(), remaining).toInt())
            if (skipped < 0) throw IOException("Stream ended before requested offset $bytesToSkip")
            remaining -= skipped
        }
    }

    private fun computeOpenLength(dataSpec: DataSpec, totalLen: Long, pos: Long): Long {
        val remaining = (totalLen - pos).coerceAtLeast(0L)
        return if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, remaining)
        } else {
            remaining
        }
    }

    private fun invalidCodeException(
        code: Int,
        message: String,
        dataSpec: DataSpec,
        response: Response,
    ): HttpDataSource.InvalidResponseCodeException =
        HttpDataSource.InvalidResponseCodeException(
            code,
            message,
            null,
            response.headers.toMultimap(),
            dataSpec,
            ByteArray(0),
        )

    companion object {
        const val DEFAULT_CHUNK_SIZE_BYTES = 512 * 1024 // 512 KiB cache slots
        const val DEFAULT_CONCURRENCY = 6
        const val DEFAULT_MIN_PARALLEL_FILE_BYTES = 10L * 1024L * 1024L
        const val HOT_HEAD_MAX_CHUNK_IDX = 3L
        const val STEADY_COALESCE_CHUNKS = 4
        private const val TAIL_PROBE_WINDOW_BYTES = 2L * 1024L * 1024L
        private const val LAZY_PREFETCH_THRESHOLD_BYTES = 256L * 1024L

        private val CONTENT_RANGE_PATTERN = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+|\\*)")

        internal fun parseContentRange(header: String?): Pair<Long, Long>? {
            if (header.isNullOrBlank()) return null
            val m = CONTENT_RANGE_PATTERN.matcher(header.trim())
            if (!m.find()) return null
            val start = m.group(1)?.toLongOrNull() ?: return null
            val total = m.group(3)?.takeIf { it != "*" }?.toLongOrNull() ?: return null
            return start to total
        }

        private fun buildStaticRangeRequest(
            url: String,
            headers: Map<String, String>,
            userAgent: String,
            rangeStart: Long,
            rangeEndInclusive: Long?,
        ): Request {
            val builder = Request.Builder().url(url).get()
            var hasUa = false
            headers.forEach { (k, v) ->
                if (k.equals("User-Agent", ignoreCase = true) && v.isNotBlank()) hasUa = true
                if (!k.equals("Range", ignoreCase = true) && v.isNotBlank()) {
                    builder.header(k, v)
                }
            }
            if (!hasUa && userAgent.isNotBlank()) {
                builder.header("User-Agent", userAgent)
            }
            if (rangeStart > 0L || rangeEndInclusive != null) {
                val rangeVal = if (rangeEndInclusive != null) {
                    "bytes=$rangeStart-$rangeEndInclusive"
                } else {
                    "bytes=$rangeStart-"
                }
                builder.header("Range", rangeVal)
            }
            return builder.build()
        }
    }
}
