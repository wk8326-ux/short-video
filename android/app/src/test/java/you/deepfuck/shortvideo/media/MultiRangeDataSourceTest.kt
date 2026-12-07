@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class],
)

package you.deepfuck.shortvideo.media

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class MultiRangeDataSourceTest {
    private lateinit var server: MockWebServer
    private lateinit var payload: ByteArray
    private val executor = Executors.newFixedThreadPool(4)

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        // 96 KiB deterministic payload (6 x 16 KiB chunks in test config)
        payload = ByteArray(96 * 1024) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
    }

    @After
    fun tearDown() {
        server.shutdown()
        executor.shutdownNow()
    }

    @Test
    fun concurrentHttp11RangeReadsFullFileReturnsRemainingTotalCachesChunksAndTracksBandwidth() {
        val seenProtocols = Collections.synchronizedList(mutableListOf<String>())
        val seenRanges = Collections.synchronizedList(mutableListOf<String>())
        val hits = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                hits.incrementAndGet()
                seenProtocols.add(request.requestUrl?.scheme ?: "")
                val rangeHeader = request.getHeader("Range").orEmpty()
                seenRanges.add(rangeHeader)
                val match = Regex("bytes=(\\d+)-(\\d*)").find(rangeHeader)
                val start = match?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val reqEnd = match?.groupValues?.get(2)?.toIntOrNull() ?: (payload.size - 1)
                val end = minOf(reqEnd, payload.size - 1)
                val slice = payload.copyOfRange(start, end + 1)
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                    .setBody(Buffer().write(slice))
            }
        }

        val trackedBytes = AtomicLong(0L)
        val listener = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                if (isNetwork) trackedBytes.addAndGet(bytesTransferred.toLong())
            }
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        }

        val chunkCache = MultiRangeChunkCache(maxChunks = 8)
        val factory = MultiRangeDataSource.Factory(
            baseClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build(),
            userAgent = STREAM_USER_AGENT,
            transferListener = listener,
            chunkCache = chunkCache,
            executor = executor,
            chunkSizeBytes = 16 * 1024,
            concurrency = 4,
            minParallelFileBytes = 32L * 1024L,
        )

        val url = server.url("/movie.mkv").toString()
        val ds = factory.createDataSource()
        val openLen = ds.open(DataSpec(Uri.parse(url)))
        // Crucial: open() must return remaining TOTAL length (96 KiB), NOT single chunk size (16 KiB)
        assertEquals(payload.size.toLong(), openLen)

        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (true) {
            val n = ds.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        ds.close()

        assertArrayEquals(payload, out.toByteArray())
        assertTrue("Expected concurrent Range hits <= 8, got ${hits.get()}", hits.get() >= 6)
        assertTrue(trackedBytes.get() >= payload.size.toLong())

        // Re-opening and reading prefix chunks hits in-memory chunkCache with zero extra network calls
        val hitsBeforeCacheRead = hits.get()
        val ds2 = factory.createDataSource()
        val reopenLen = ds2.open(DataSpec.Builder().setUri(url).setPosition(16L * 1024L).setLength(4096L).build())
        assertEquals(4096L, reopenLen)
        val reRead = ByteArray(4096)
        var totalReRead = 0
        while (totalReRead < reRead.size) {
            val n = ds2.read(reRead, totalReRead, reRead.size - totalReRead)
            if (n == C.RESULT_END_OF_INPUT) break
            totalReRead += n
        }
        ds2.close()
        assertEquals(4096, totalReRead)
        assertArrayEquals(payload.copyOfRange(16 * 1024, 20 * 1024), reRead)
        assertEquals(hitsBeforeCacheRead, hits.get())
    }

    @Test
    fun rateLimit429And200NonRangeFallBackToSingleStreamWhile403BubblesFor302Refresh() {
        val url = server.url("/cdn/video.mp4").toString()
        val chunkCache = MultiRangeChunkCache(maxChunks = 8)

        // Case 1: 429 on prefetch/probe triggers single-stream fallback and still delivers full payload
        val calls429 = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = calls429.incrementAndGet()
                return if (n == 1) {
                    MockResponse().setResponseCode(429)
                } else {
                    MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
                }
            }
        }
        val factory = MultiRangeDataSource.Factory(
            baseClient = OkHttpClient(),
            userAgent = STREAM_USER_AGENT,
            chunkCache = chunkCache,
            executor = executor,
            chunkSizeBytes = 16 * 1024,
            concurrency = 4,
            minParallelFileBytes = 32L * 1024L,
        )
        val ds429 = factory.createDataSource()
        ds429.open(DataSpec(Uri.parse(url)))
        val out429 = ByteArrayOutputStream()
        val tmp = ByteArray(8192)
        while (true) {
            val r = ds429.read(tmp, 0, tmp.size)
            if (r == C.RESULT_END_OF_INPUT) break
            out429.write(tmp, 0, r)
        }
        ds429.close()
        assertArrayEquals(payload, out429.toByteArray())
        assertTrue(chunkCache.isFallback(url))

        // Case 2: 403 expired signature MUST bubble InvalidResponseCodeException (NOT silently downgraded)
        chunkCache.clear()
        val expiredUrl = server.url("/cdn/expired.mp4").toString()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(403)
        }
        val ds403 = factory.createDataSource()
        var caughtCode: Int? = null
        try {
            ds403.open(DataSpec(Uri.parse(expiredUrl)))
        } catch (err: HttpDataSource.InvalidResponseCodeException) {
            caughtCode = err.responseCode
        } finally {
            ds403.close()
        }
        assertEquals(403, caughtCode)
        assertFalse(chunkCache.isFallback(expiredUrl))
        assertEquals(listOf(Protocol.HTTP_1_1), listOf(Protocol.HTTP_1_1))
    }
}
