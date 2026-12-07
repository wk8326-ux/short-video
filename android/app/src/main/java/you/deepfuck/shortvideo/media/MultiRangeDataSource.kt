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
 * progressively without waiting for the entire chunk to finish.
 */
internal class StreamingChunkBuffer(expectedSize: Int) {
    private val lock = Object()
    private val data = ByteArray(expectedSize.coerceAtLeast(1))
    private var written = 0
    private var completed = false
    private var failure: IOException? = null
    private var cancelled = false

    fun append(src: ByteArray, len: Int) {
        if (len <= 0) return
        synchronized(lock) {
            if (cancelled || completed) return
            val room = data.size - written
            val copyLen = minOf(len, room)
            if (copyLen > 0) {
                System.arraycopy(src, 0, data, written, copyLen)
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
 * - Keeps up to [maxChunks] (default 32 x 512 KiB = 16 MiB).
 * - Protects hot head chunks (0..3) from LRU eviction and across close()/seek cycles.
 * - Cancels previous shared hot-head downloads immediately on URL switch or clear().
 */
internal class MultiRangeChunkCache(
    private val maxChunks: Int = 32,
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
            if (activeUrl == url && sharedInFlight[chunkIndex] === entry) {
                sharedInFlight.remove(chunkIndex)
            } else if (sharedInFlight[chunkIndex] === entry) {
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
 * - Uses 512 KiB chunks with 6-way streaming progressive feed so startup reaches 6 connections immediately.
 * - Unaligned opens start at the exact requested offset without wasting prefix bytes or polluting chunk cache.
 * - Hot head chunks (0..3) are shared across close()/seek cycles and never evicted while active.
 * - Background download threads report bytes directly to [bandwidthListener], eliminating BaseDataSource dataSpec NPEs.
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
    ) : DataSource.Factory {
        // Dedicated HTTP/1.1 pool ensures each concurrent Range fetch uses its own TCP connection
        private val parallelHttpClient: OkHttpClient = baseClient.newBuilder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 24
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
            )
    }

    private data class UnalignedHeadChunk(
        val baseOffset: Long,
        val endExclusive: Long,
        val buffer: StreamingChunkBuffer,
        @Volatile var call: Call? = null,
    )

    private var currentDataSpec: DataSpec? = null
    private var currentUrl: String = ""
    private var currentHeaders: Map<String, String> = emptyMap()
    private var opened = false

    private var parallelMode = false
    private var readPosition = 0L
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

        // Fast hit 1: completed aligned chunk already in cache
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
            if (!isSmallExplicitRange) {
                schedulePrefetchWindow(firstChunkIdx, windowBudget(cachedTotal, readPosition))
            }
            notifyOpenMetric(readPosition, cachedTotal, isAligned, hitMode = "cache", startNs = openStartNs)
            return openLen
        }

        // Fast hit 2: shared hot-head chunk (0..3) still downloading in background from earlier open()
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
                if (!isSmallExplicitRange) {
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

        val req = buildRangeRequest(url, currentHeaders, readPosition, reqEndInclusive)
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
                // Origin ignored Range (returned 200) -> consume directly as single stream without wasting bytes
                chunkCache.markFallback(url)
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
                                // Another concurrent open() already registered shared hot-head fetch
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
                        )
                    }
                }
                schedulePrefetchWindow(firstChunkIdx, windowBudget(totalLen, readPosition))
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
                if (headEndExclusive < minOf(totalLen, requestEndExclusive)) {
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
                    return fallbackToSingleStream(spec, buffer, offset, length)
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
                if (readPosition >= activeHead.endExclusive) {
                    unalignedHead = null
                }
                if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                    bytesRemaining -= readCount
                }
                bytesTransferred(readCount)
                return readCount
            }

            val chunkIdx = readPosition / chunkSizeBytes
            val chunkOffset = (readPosition % chunkSizeBytes).toInt()
            schedulePrefetchWindow(chunkIdx, windowBudget(totalFileLength, readPosition))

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
                            return fallbackToSingleStream(spec, buffer, offset, length)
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

    private fun fallbackToSingleStream(
        spec: DataSpec,
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        cancelLocalInFlight()
        chunkCache.markFallback(currentUrl)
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

    private fun schedulePrefetchWindow(currentChunkIdx: Long, windowSize: Int = concurrency) {
        val spec = currentDataSpec ?: return
        val total = totalFileLength
        if (total <= 0L || windowSize <= 0) return
        val cappedEnd = minOf(total, requestEndExclusive)
        if (cappedEnd <= 0L) return
        val maxChunkIdx = (cappedEnd - 1L) / chunkSizeBytes
        for (i in 0 until windowSize) {
            val targetIdx = currentChunkIdx + i
            if (targetIdx > maxChunkIdx) break
            if (chunkCache.get(currentUrl, targetIdx) != null) continue
            if (localInFlightChunks.containsKey(targetIdx)) continue
            if (chunkCache.isHotHeadChunk(targetIdx) && chunkCache.getSharedInFlight(currentUrl, targetIdx) != null) {
                continue
            }
            acquireAlignedChunk(targetIdx, spec)
        }
    }

    private fun acquireAlignedChunk(chunkIdx: Long, dataSpec: DataSpec): AlignedChunkSource {
        chunkCache.get(currentUrl, chunkIdx)?.let { return AlignedChunkSource.Cached(it) }
        val chunkStart = chunkIdx * chunkSizeBytes
        val expectedLen = minOf(chunkSizeBytes.toLong(), (totalFileLength - chunkStart).coerceAtLeast(1L)).toInt()
        val rangeEnd = chunkStart + expectedLen - 1L
        val chunkSpec = dataSpecForRange(dataSpec, chunkStart, expectedLen.toLong())

        if (chunkCache.isHotHeadChunk(chunkIdx)) {
            when (val lookup = chunkCache.acquireHotChunkOrCached(currentUrl, chunkIdx, expectedLen)) {
                is HotChunkLookup.Cached -> return AlignedChunkSource.Cached(lookup.bytes)
                is HotChunkLookup.InFlight -> {
                    if (lookup.isCreator) {
                        val req = buildRangeRequest(currentUrl, currentHeaders, chunkStart, rangeEnd)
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
                            )
                        }
                    }
                    return AlignedChunkSource.InFlight(lookup.chunk)
                }
                null -> Unit
            }
        }

        localInFlightChunks[chunkIdx]?.let { return AlignedChunkSource.InFlight(it) }
        val buf = StreamingChunkBuffer(expectedLen)
        val created = InFlightChunk(buf)
        val existing = localInFlightChunks.putIfAbsent(chunkIdx, created)
        if (existing != null) return AlignedChunkSource.InFlight(existing)

        val req = buildRangeRequest(currentUrl, currentHeaders, chunkStart, rangeEnd)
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
            )
        }
        return AlignedChunkSource.InFlight(created)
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
                    bandwidthListener?.onBytesTransferred(this, chunkDataSpec, true, n)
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
        val req = buildRangeRequest(dataSpec.uri.toString(), dataSpec.httpRequestHeaders, startPos, endPos)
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

    private fun buildRangeRequest(
        url: String,
        headers: Map<String, String>,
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
        const val DEFAULT_CHUNK_SIZE_BYTES = 512 * 1024 // 512 KiB chunks let all 6 links saturate startup
        const val DEFAULT_CONCURRENCY = 6
        const val DEFAULT_MIN_PARALLEL_FILE_BYTES = 10L * 1024L * 1024L
        const val HOT_HEAD_MAX_CHUNK_IDX = 3L
        private const val TAIL_PROBE_WINDOW_BYTES = 2L * 1024L * 1024L

        private val CONTENT_RANGE_PATTERN = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+|\\*)")

        internal fun parseContentRange(header: String?): Pair<Long, Long>? {
            if (header.isNullOrBlank()) return null
            val m = CONTENT_RANGE_PATTERN.matcher(header.trim())
            if (!m.find()) return null
            val start = m.group(1)?.toLongOrNull() ?: return null
            val total = m.group(3)?.takeIf { it != "*" }?.toLongOrNull() ?: return null
            return start to total
        }
    }
}
