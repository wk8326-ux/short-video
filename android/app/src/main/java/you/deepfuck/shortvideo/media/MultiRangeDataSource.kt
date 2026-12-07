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
 * progressively without waiting for the entire 2 MiB chunk to finish.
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

/**
 * Shared chunk cache & fallback registry scoped per active stream URL.
 * Keeps up to [maxChunks] (default 8 x 2 MiB = 16 MiB) to accelerate trailer/header/Cues re-reads.
 */
internal class MultiRangeChunkCache(
    private val maxChunks: Int = 8,
) {
    private val lock = Any()
    private var activeUrl: String? = null
    private val chunks = LinkedHashMap<Long, ByteArray>(maxChunks + 2, 0.75f, true)
    private var activeTotalLength: Long = C.LENGTH_UNSET.toLong()
    private val fallbackUrls = HashSet<String>()

    fun ensureUrl(url: String) {
        synchronized(lock) {
            if (activeUrl != url) {
                chunks.clear()
                activeUrl = url
                activeTotalLength = C.LENGTH_UNSET.toLong()
            }
        }
    }

    fun get(url: String, chunkIndex: Long): ByteArray? = synchronized(lock) {
        if (activeUrl != url) null else chunks[chunkIndex]
    }

    fun put(url: String, chunkIndex: Long, bytes: ByteArray) {
        synchronized(lock) {
            if (activeUrl != url) return
            chunks[chunkIndex] = bytes
            while (chunks.size > maxChunks) {
                val eldest = chunks.entries.firstOrNull()?.key ?: break
                chunks.remove(eldest)
            }
        }
    }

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
        synchronized(lock) {
            chunks.clear()
            activeUrl = null
            activeTotalLength = C.LENGTH_UNSET.toLong()
            fallbackUrls.clear()
        }
    }
}

private class RateLimitedRangeException(val code: Int, message: String) : IOException(message)

/**
 * Concurrent HTTP/1.1 Range DataSource:
 * - Forces HTTP/1.1 so concurrent Range requests open truly independent TCP connections.
 * - Uses 2 MiB chunks with streaming progressive feed + sliding prefetch window.
 * - Always returns remaining total content length from open() so MKV/MP4 Cue/moov seek stays accurate.
 * - Falls back to single-stream on 200 / 429 / 503, while bubbling 401/403 to refresh expired 302 URLs.
 */
internal class MultiRangeDataSource(
    private val client: OkHttpClient,
    private val userAgent: String,
    private val chunkCache: MultiRangeChunkCache,
    private val executor: ExecutorService,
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
        private val chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
        private val concurrency: Int = DEFAULT_CONCURRENCY,
        private val minParallelFileBytes: Long = DEFAULT_MIN_PARALLEL_FILE_BYTES,
    ) : DataSource.Factory {
        // Dedicated HTTP/1.1 pool ensures each concurrent Range fetch uses its own TCP connection
        private val parallelHttpClient: OkHttpClient = baseClient.newBuilder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 32
                    maxRequestsPerHost = 12
                },
            )
            .build()

        override fun createDataSource(): MultiRangeDataSource =
            MultiRangeDataSource(
                client = parallelHttpClient,
                userAgent = userAgent,
                chunkCache = chunkCache,
                executor = executor,
                chunkSizeBytes = chunkSizeBytes,
                concurrency = concurrency,
                minParallelFileBytes = minParallelFileBytes,
            ).apply {
                transferListener?.let(::addTransferListener)
            }
    }

    private data class InFlightChunk(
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

    // Concurrent chunk state
    private val inFlightChunks = ConcurrentHashMap<Long, InFlightChunk>()
    private val transferNotifyLock = Any()

    // Single-stream fallback state
    private var singleCall: Call? = null
    private var singleResponse: Response? = null
    private var singleStream: InputStream? = null

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        val url = dataSpec.uri.toString()
        currentDataSpec = dataSpec
        currentUrl = url
        currentHeaders = dataSpec.httpRequestHeaders
        readPosition = dataSpec.position.coerceAtLeast(0L)
        parallelMode = false
        transferInitializing(dataSpec)

        val lowerScheme = dataSpec.uri.scheme?.lowercase(Locale.ROOT)
        if (lowerScheme !in setOf("http", "https") ||
            StreamRedirectResolver.isHlsUrl(url) ||
            chunkCache.isFallback(url)
        ) {
            return openSingleStream(dataSpec, readPosition)
        }

        chunkCache.ensureUrl(url)
        val cachedTotal = chunkCache.totalLength(url)
        val firstChunkIdx = readPosition / chunkSizeBytes
        val cachedFirstChunk = chunkCache.get(url, firstChunkIdx)

        // Small explicit byte-range request (e.g. tiny metadata probe) avoids spinning up extra prefetch
        val isSmallExplicitRange = dataSpec.length in 1L..(chunkSizeBytes / 2).toLong()

        if (cachedFirstChunk != null && cachedTotal > 0L) {
            if (readPosition >= cachedTotal) {
                bytesRemaining = 0L
                opened = true
                transferStarted(dataSpec)
                return 0L
            }
            parallelMode = true
            totalFileLength = cachedTotal
            val openLen = computeOpenLength(dataSpec, cachedTotal, readPosition)
            bytesRemaining = openLen
            opened = true
            transferStarted(dataSpec)
            if (!isSmallExplicitRange) {
                schedulePrefetchWindow(firstChunkIdx)
            }
            return openLen
        }

        if (isSmallExplicitRange) {
            return openSingleStream(dataSpec, readPosition)
        }

        // First probe + initial chunk fetch in one request (zero extra RTT)
        val chunkStart = firstChunkIdx * chunkSizeBytes
        val chunkEndInclusive = if (cachedTotal > 0L) {
            minOf(chunkStart + chunkSizeBytes - 1L, cachedTotal - 1L)
        } else {
            chunkStart + chunkSizeBytes - 1L
        }
        val req = buildRangeRequest(url, currentHeaders, chunkStart, chunkEndInclusive)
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
                return openSingleStream(dataSpec, readPosition)
            }
            if (!resp.isSuccessful) {
                val msg = resp.message
                resp.close()
                throw invalidCodeException(code, msg, dataSpec, resp)
            }

            if (code != 206) {
                // Origin ignored Range (returned 200) -> consume directly as single stream without wasting bytes
                chunkCache.markFallback(url)
                return adoptSingleResponse(dataSpec, call, resp, skipBytes = readPosition)
            }

            val parsedRange = parseContentRange(resp.header("Content-Range"))
            val totalLen = parsedRange?.second ?: -1L
            if (totalLen <= 0L || totalLen <= minParallelFileBytes) {
                val bodyStart = parsedRange?.first ?: chunkStart
                val skip = (readPosition - bodyStart).coerceAtLeast(0L)
                if (totalLen in 1L..minParallelFileBytes) {
                    return adoptSingleResponse(dataSpec, call, resp, skipBytes = skip, overrideRemaining = totalLen - readPosition)
                }
                return adoptSingleResponse(dataSpec, call, resp, skipBytes = skip)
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
                return 0L
            }

            val actualChunkLen = minOf(chunkSizeBytes.toLong(), totalLen - chunkStart).toInt()
            val firstBuf = StreamingChunkBuffer(actualChunkLen)
            val inFlight = InFlightChunk(firstBuf, call)
            inFlightChunks[firstChunkIdx] = inFlight
            val adoptedResp = resp
            resp = null // ownership moved to background pump

            executor.execute {
                pumpResponseIntoBuffer(
                    url = url,
                    chunkIdx = firstChunkIdx,
                    call = call,
                    existingResponse = adoptedResp,
                    expectedBytes = actualChunkLen,
                    chunkBuf = firstBuf,
                    dataSpec = dataSpec,
                )
            }
            schedulePrefetchWindow(firstChunkIdx)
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
            val chunkIdx = readPosition / chunkSizeBytes
            val chunkOffset = (readPosition % chunkSizeBytes).toInt()
            schedulePrefetchWindow(chunkIdx)

            val cachedBytes = chunkCache.get(currentUrl, chunkIdx)
            val readCount = if (cachedBytes != null) {
                if (chunkOffset >= cachedBytes.size) return C.RESULT_END_OF_INPUT
                val avail = minOf(cachedBytes.size - chunkOffset, maxToRead)
                System.arraycopy(cachedBytes, chunkOffset, buffer, offset, avail)
                avail
            } else {
                val activeChunk = ensureChunkScheduled(chunkIdx, spec)
                try {
                    activeChunk.buffer.readAt(chunkOffset, buffer, offset, maxToRead)
                } catch (rateErr: RateLimitedRangeException) {
                    // 429 / 503 rate-limit -> gracefully downgrade to single stream from exact readPosition
                    cancelAllInFlight()
                    chunkCache.markFallback(currentUrl)
                    parallelMode = false
                    val resumeSpec = spec.buildUpon()
                        .setPosition(readPosition)
                        .setLength(bytesRemaining)
                        .build()
                    openSingleStream(resumeSpec, readPosition)
                    return readFromSingleStream(buffer, offset, length)
                } catch (err: IOException) {
                    // Preserve 401/403 HttpDataSource.InvalidResponseCodeException for outer 302 refresh
                    cancelAllInFlight()
                    throw err
                }
            }

            if (readCount == 0) {
                // Reached end of cached/streamed chunk; if file still continues, advance loop to next chunk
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
            return readCount
        }
    }

    override fun getUri(): Uri? = currentDataSpec?.uri

    override fun close() {
        cancelAllInFlight()
        closeSingleStream()
        currentDataSpec = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun schedulePrefetchWindow(currentChunkIdx: Long) {
        val spec = currentDataSpec ?: return
        val total = totalFileLength
        if (total <= 0L) return
        val maxChunkIdx = (total - 1L) / chunkSizeBytes
        for (i in 0 until concurrency) {
            val targetIdx = currentChunkIdx + i
            if (targetIdx > maxChunkIdx) break
            if (chunkCache.get(currentUrl, targetIdx) != null) continue
            if (inFlightChunks.containsKey(targetIdx)) continue
            ensureChunkScheduled(targetIdx, spec)
        }
    }

    private fun ensureChunkScheduled(chunkIdx: Long, dataSpec: DataSpec): InFlightChunk {
        inFlightChunks[chunkIdx]?.let { return it }
        val chunkStart = chunkIdx * chunkSizeBytes
        val expectedLen = minOf(chunkSizeBytes.toLong(), (totalFileLength - chunkStart).coerceAtLeast(1L)).toInt()
        val buf = StreamingChunkBuffer(expectedLen)
        val created = InFlightChunk(buf)
        val existing = inFlightChunks.putIfAbsent(chunkIdx, created)
        if (existing != null) return existing

        val rangeEnd = chunkStart + expectedLen - 1L
        val req = buildRangeRequest(currentUrl, currentHeaders, chunkStart, rangeEnd)
        val call = client.newCall(req)
        created.call = call
        executor.execute {
            pumpResponseIntoBuffer(
                url = currentUrl,
                chunkIdx = chunkIdx,
                call = call,
                existingResponse = null,
                expectedBytes = expectedLen,
                chunkBuf = buf,
                dataSpec = dataSpec,
            )
        }
        return created
    }

    private fun pumpResponseIntoBuffer(
        url: String,
        chunkIdx: Long,
        call: Call,
        existingResponse: Response?,
        expectedBytes: Int,
        chunkBuf: StreamingChunkBuffer,
        dataSpec: DataSpec,
    ) {
        var response: Response? = existingResponse
        try {
            if (response == null) {
                response = call.execute()
                val code = response.code
                if (code == 429 || code == 503) {
                    chunkBuf.markFailed(RateLimitedRangeException(code, "HTTP $code"))
                    return
                }
                if (code == 401 || code == 403 || !response.isSuccessful) {
                    chunkBuf.markFailed(invalidCodeException(code, response.message, dataSpec, response))
                    return
                }
            }
            val stream = response.body?.byteStream()
            if (stream == null) {
                chunkBuf.markCompleted()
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
                    synchronized(transferNotifyLock) {
                        if (opened) bytesTransferred(n)
                    }
                }
            }
            if (call.isCanceled()) {
                chunkBuf.cancel()
            } else {
                chunkBuf.markCompleted()
                chunkBuf.toCompletedByteArrayOrNull()?.let { completedBytes ->
                    chunkCache.put(url, chunkIdx, completedBytes)
                }
            }
        } catch (err: IOException) {
            if (call.isCanceled()) {
                chunkBuf.cancel()
            } else {
                chunkBuf.markFailed(err)
            }
        } finally {
            response?.close()
            inFlightChunks.remove(chunkIdx)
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
            synchronized(transferNotifyLock) {
                bytesTransferred(n)
            }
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

    private fun cancelAllInFlight() {
        inFlightChunks.values.forEach { entry ->
            runCatching { entry.call?.cancel() }
            entry.buffer.cancel()
        }
        inFlightChunks.clear()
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
        const val DEFAULT_CHUNK_SIZE_BYTES = 2 * 1024 * 1024 // 2 MiB chunks minimize TCP slow-start & QPS limits
        const val DEFAULT_CONCURRENCY = 4
        const val DEFAULT_MIN_PARALLEL_FILE_BYTES = 10L * 1024L * 1024L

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
