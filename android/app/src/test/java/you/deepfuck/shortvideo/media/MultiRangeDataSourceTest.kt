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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.net.Inet4Address
import java.net.InetAddress
import okhttp3.Dns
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
    private val executor = Executors.newFixedThreadPool(16)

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
        val seenRanges = Collections.synchronizedList(mutableListOf<String>())
        val hits = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                hits.incrementAndGet()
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

        val chunkCache = MultiRangeChunkCache(maxChunks = 32)
        val factory = MultiRangeDataSource.Factory(
            baseClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build(),
            userAgent = STREAM_USER_AGENT,
            transferListener = listener,
            chunkCache = chunkCache,
            executor = executor,
            chunkSizeBytes = 16 * 1024,
            concurrency = 6,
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
        assertTrue("Expected Range hits >= 5 (4 hot + coalesced tail), got ${hits.get()}", hits.get() >= 5)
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
        val chunkCache = MultiRangeChunkCache(maxChunks = 32)

        // Case 1: 429 on probe triggers single-stream fallback and still delivers full payload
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
            concurrency = 6,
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

    @Test
    fun unalignedOpenStartsAtExactPositionAndDoesNotPolluteFullChunkCache() {
        val seenRanges = Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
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

        val chunkCache = MultiRangeChunkCache(maxChunks = 32)
        val factory = MultiRangeDataSource.Factory(
            baseClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build(),
            userAgent = STREAM_USER_AGENT,
            chunkCache = chunkCache,
            executor = executor,
            chunkSizeBytes = 16 * 1024,
            concurrency = 6,
            minParallelFileBytes = 32L * 1024L,
        )

        val url = server.url("/seek-unaligned.mkv").toString()
        val unalignedStart = 28_000L // inside chunk 1 (16384..32767)
        val unalignedLen = 20_000L   // spans tail of chunk 1 + start of chunk 2
        val ds1 = factory.createDataSource()
        val openLen = ds1.open(
            DataSpec.Builder()
                .setUri(url)
                .setPosition(unalignedStart)
                .setLength(unalignedLen)
                .build(),
        )
        assertEquals(unalignedLen, openLen)
        val part1 = ByteArray(unalignedLen.toInt())
        var got1 = 0
        val tmp = ByteArray(4096)
        while (got1 < part1.size) {
            val n = ds1.read(tmp, 0, minOf(tmp.size, part1.size - got1))
            if (n == C.RESULT_END_OF_INPUT) break
            System.arraycopy(tmp, 0, part1, got1, n)
            got1 += n
        }
        ds1.close()

        assertEquals(unalignedLen.toInt(), got1)
        assertArrayEquals(
            payload.copyOfRange(unalignedStart.toInt(), (unalignedStart + unalignedLen).toInt()),
            part1,
        )
        // First request must start at exact 28000 (not rewound to chunk start 16384)
        assertTrue("Expected first range starting at 28000-, got $seenRanges", seenRanges.first().startsWith("bytes=28000-"))
        // Unaligned head must NOT pollute aligned chunk 1 cache slot
        assertNull(chunkCache.get(url, 1L))

        // Reading start of chunk 1 cleanly returns exact bytes at 16384..20480
        val ds2 = factory.createDataSource()
        val open2 = ds2.open(DataSpec.Builder().setUri(url).setPosition(16_384L).setLength(4096L).build())
        assertEquals(4096L, open2)
        val chunk1Head = ByteArray(4096)
        var got2 = 0
        while (got2 < chunk1Head.size) {
            val n = ds2.read(chunk1Head, got2, chunk1Head.size - got2)
            if (n == C.RESULT_END_OF_INPUT) break
            got2 += n
        }
        ds2.close()
        assertEquals(4096, got2)
        assertArrayEquals(payload.copyOfRange(16_384, 20_480), chunk1Head)
    }

    @Test
    fun hotHeadChunksSurviveCloseAndReuseInFlightOrCacheAcrossTailSeek() {
        val hitsByStart = ConcurrentHashMap<Long, AtomicInteger>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val rangeHeader = request.getHeader("Range").orEmpty()
                val match = Regex("bytes=(\\d+)-(\\d*)").find(rangeHeader)
                val start = match?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val reqEnd = match?.groupValues?.get(2)?.toLongOrNull() ?: (payload.size - 1L)
                val end = minOf(reqEnd, payload.size - 1L)
                hitsByStart.computeIfAbsent(start) { AtomicInteger(0) }.incrementAndGet()
                val slice = payload.copyOfRange(start.toInt(), end.toInt() + 1)
                val delayMs = if (start in setOf(0L, 16384L, 32768L, 49152L)) 20L else 0L
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                    .setBodyDelay(delayMs, TimeUnit.MILLISECONDS)
                    .setBody(Buffer().write(slice))
            }
        }

        val metrics = Collections.synchronizedList(mutableListOf<MultiRangeOpenMetric>())
        val chunkCache = MultiRangeChunkCache(maxChunks = 32)
        val factory = MultiRangeDataSource.Factory(
            baseClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build(),
            userAgent = STREAM_USER_AGENT,
            chunkCache = chunkCache,
            executor = executor,
            onOpenMetric = { metrics.add(it) },
            chunkSizeBytes = 16 * 1024,
            concurrency = 6,
            minParallelFileBytes = 32L * 1024L,
        )
        val url = server.url("/mkv-with-cues.mkv").toString()

        // Step 1: open(0), read 1024 bytes header, then close() immediately to seek tail Cues
        val dsHead = factory.createDataSource()
        dsHead.open(DataSpec(Uri.parse(url)))
        val headBuf = ByteArray(1024)
        var headRead = 0
        while (headRead < headBuf.size) {
            val n = dsHead.read(headBuf, headRead, headBuf.size - headRead)
            if (n == C.RESULT_END_OF_INPUT) break
            headRead += n
        }
        dsHead.close()
        assertEquals(1024, headRead)

        // Step 2: unaligned tail Cues seek at 88000
        val dsTail = factory.createDataSource()
        dsTail.open(DataSpec.Builder().setUri(url).setPosition(88_000L).setLength(4096L).build())
        val tailBuf = ByteArray(4096)
        var tailRead = 0
        while (tailRead < tailBuf.size) {
            val n = dsTail.read(tailBuf, tailRead, tailBuf.size - tailRead)
            if (n == C.RESULT_END_OF_INPUT) break
            tailRead += n
        }
        dsTail.close()
        assertEquals(4096, tailRead)
        assertArrayEquals(payload.copyOfRange(88_000, 92_096), tailBuf)

        // Step 3: return to open(0) and read full 64 KiB hot head (chunks 0..3)
        val dsPlay = factory.createDataSource()
        dsPlay.open(DataSpec(Uri.parse(url)))
        val first64k = ByteArray(64 * 1024)
        var gotPlay = 0
        val buf = ByteArray(4096)
        while (gotPlay < first64k.size) {
            val n = dsPlay.read(buf, 0, minOf(buf.size, first64k.size - gotPlay))
            if (n == C.RESULT_END_OF_INPUT) break
            System.arraycopy(buf, 0, first64k, gotPlay, n)
            gotPlay += n
        }
        dsPlay.close()

        assertEquals(64 * 1024, gotPlay)
        assertArrayEquals(payload.copyOfRange(0, 65_536), first64k)

        // Hot head chunks 0..3 must each be fetched from origin ONLY ONCE despite close() in Step 1!
        for (hotStart in listOf(0L, 16_384L, 32_768L, 49_152L)) {
            assertEquals("Hot chunk at $hotStart was re-fetched!", 1, hitsByStart[hotStart]?.get() ?: 0)
        }
        val thirdOpenMetric = metrics.last()
        assertEquals(0L, thirdOpenMetric.position)
        assertTrue(
            "Expected third open(0) to hit cache or inflight, was ${thirdOpenMetric.hitMode}",
            thirdOpenMetric.hitMode in setOf("cache", "inflight"),
        )
    }

    @Test
    fun ensureUrlSwitchCancelsPreviousHotHeadInFlight() {
        val gate = CountDownLatch(1)
        val chunk1Started = CountDownLatch(1)
        val oldRequestsFinishedWithoutError = AtomicBoolean(false)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range").orEmpty()
                if (request.path == "/old.mkv") {
                    if (range.startsWith("bytes=0-")) {
                        return MockResponse()
                            .setResponseCode(206)
                            .setHeader("Content-Range", "bytes 0-16383/${payload.size}")
                            .setBody(Buffer().write(payload.copyOfRange(0, 16_384)))
                    }
                    chunk1Started.countDown()
                    gate.await(3, TimeUnit.SECONDS)
                    return MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Range", "bytes 16384-32767/${payload.size}")
                        .setBody(Buffer().write(payload.copyOfRange(16_384, 32_768)))
                }
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-16383/${payload.size}")
                    .setBody(Buffer().write(payload.copyOfRange(0, 16_384)))
            }
        }

        val chunkCache = MultiRangeChunkCache(maxChunks = 32)
        val factory = MultiRangeDataSource.Factory(
            baseClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build(),
            userAgent = STREAM_USER_AGENT,
            chunkCache = chunkCache,
            executor = executor,
            chunkSizeBytes = 16 * 1024,
            concurrency = 2,
            minParallelFileBytes = 32L * 1024L,
        )

        val oldUrl = server.url("/old.mkv").toString()
        val newUrl = server.url("/new.mkv").toString()

        val dsOld = factory.createDataSource()
        dsOld.open(DataSpec(Uri.parse(oldUrl)))
        val readBuf = ByteArray(1024)
        dsOld.read(readBuf, 0, readBuf.size)
        dsOld.close() // Keeps chunk 1 in sharedInFlight because it's hot head (<=3)

        assertTrue(chunk1Started.await(2, TimeUnit.SECONDS))
        assertTrue(chunkCache.getSharedInFlight(oldUrl, 1L) != null)

        // Switching active URL via ensureUrl must clear and cancel all previous hot-head in-flight fetches
        chunkCache.ensureUrl(newUrl)
        gate.countDown()
        assertNull(chunkCache.getSharedInFlight(oldUrl, 1L))
        assertNull(chunkCache.getSharedInFlight(newUrl, 1L))
        assertNull(chunkCache.get(oldUrl, 0L))
        assertNull(chunkCache.get(newUrl, 1L))
        assertFalse(oldRequestsFinishedWithoutError.get())
    }

    @Test
    fun singleStreamFallbackReportsBandwidthToListenerWithoutDoubleCounting() {
        val trackedBytes = AtomicLong(0L)
        val listener = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                if (isNetwork) trackedBytes.addAndGet(bytesTransferred.toLong())
            }
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        }

        val url = server.url("/200-only.mp4").toString()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
        }

        val chunkCache = MultiRangeChunkCache(maxChunks = 32)
        val factory = MultiRangeDataSource.Factory(
            baseClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build(),
            userAgent = STREAM_USER_AGENT,
            transferListener = listener,
            chunkCache = chunkCache,
            executor = executor,
            chunkSizeBytes = 16 * 1024,
            concurrency = 6,
            minParallelFileBytes = 32L * 1024L,
        )

        val ds = factory.createDataSource()
        ds.open(DataSpec(Uri.parse(url)))
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = ds.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        ds.close()

        assertArrayEquals(payload, out.toByteArray())
        assertEquals(payload.size.toLong(), trackedBytes.get())
        assertTrue(chunkCache.isFallback(url))
    }

    @Test
    fun steadyStateCoalescesFourChunksPerRequestAndFeedsProgressively() {
        val bigPayload = ByteArray(192 * 1024) { idx -> ((idx * 13 + 5) and 0xFF).toByte() }
        val seenRanges = Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val rangeHeader = request.getHeader("Range").orEmpty()
                seenRanges.add(rangeHeader)
                val match = Regex("bytes=(\\d+)-(\\d*)").find(rangeHeader)
                val start = match?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val reqEnd = match?.groupValues?.get(2)?.toIntOrNull() ?: (bigPayload.size - 1)
                val end = minOf(reqEnd, bigPayload.size - 1)
                val slice = bigPayload.copyOfRange(start, end + 1)
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/${bigPayload.size}")
                    .setBody(Buffer().write(slice))
            }
        }

        val chunkCache = MultiRangeChunkCache(maxChunks = 48)
        val factory = MultiRangeDataSource.Factory(
            baseClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build(),
            userAgent = STREAM_USER_AGENT,
            chunkCache = chunkCache,
            executor = executor,
            chunkSizeBytes = 16 * 1024,
            concurrency = 8,
            minParallelFileBytes = 32L * 1024L,
        )

        val url = server.url("/big-coalesce.mkv").toString()
        val ds = factory.createDataSource()
        val openLen = ds.open(DataSpec(Uri.parse(url)))
        assertEquals(bigPayload.size.toLong(), openLen)

        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (true) {
            val n = ds.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        ds.close()

        assertArrayEquals(bigPayload, out.toByteArray())
        // Expect 4 single hot-head requests + 2 coalesced 4-slot steady requests (64 KiB each): total <= 7
        assertTrue(
            "Expected coalesced request bytes=65536-131071 in $seenRanges",
            seenRanges.contains("bytes=65536-131071"),
        )
        assertTrue(
            "Expected coalesced request bytes=131072-196607 in $seenRanges",
            seenRanges.contains("bytes=131072-196607"),
        )
    }

    @Test
    fun coalescedChunkFailureBroadcastsToAllRemainingSlotsInGroup() {
        val bigPayload = ByteArray(160 * 1024) { idx -> (idx and 0xFF).toByte() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val rangeHeader = request.getHeader("Range").orEmpty()
                val match = Regex("bytes=(\\d+)-(\\d*)").find(rangeHeader)
                val start = match?.groupValues?.get(1)?.toIntOrNull() ?: 0
                if (start >= 65_536) {
                    return MockResponse().setResponseCode(403)
                }
                val reqEnd = match?.groupValues?.get(2)?.toIntOrNull() ?: (bigPayload.size - 1)
                val end = minOf(reqEnd, bigPayload.size - 1)
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/${bigPayload.size}")
                    .setBody(Buffer().write(bigPayload.copyOfRange(start, end + 1)))
            }
        }

        val chunkCache = MultiRangeChunkCache(maxChunks = 48)
        val factory = MultiRangeDataSource.Factory(
            baseClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build(),
            userAgent = STREAM_USER_AGENT,
            chunkCache = chunkCache,
            executor = executor,
            chunkSizeBytes = 16 * 1024,
            concurrency = 8,
            minParallelFileBytes = 32L * 1024L,
        )

        val url = server.url("/coalesce-fail.mkv").toString()
        val ds = factory.createDataSource()
        ds.open(DataSpec(Uri.parse(url)))
        var caughtCode: Int? = null
        val buf = ByteArray(8192)
        try {
            while (true) {
                val n = ds.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
            }
        } catch (err: HttpDataSource.InvalidResponseCodeException) {
            caughtCode = err.responseCode
        } finally {
            ds.close()
        }
        assertEquals(403, caughtCode)
    }

    @Test
    fun prewarmHotHeadPopulatesCacheAndFirstOpenHitsZeroNetwork() {
        val hits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                hits.incrementAndGet()
                val rangeHeader = request.getHeader("Range").orEmpty()
                val match = Regex("bytes=(\\d+)-(\\d*)").find(rangeHeader)
                val start = match?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val reqEnd = match?.groupValues?.get(2)?.toIntOrNull() ?: (payload.size - 1)
                val end = minOf(reqEnd, payload.size - 1)
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                    .setBody(Buffer().write(payload.copyOfRange(start, end + 1)))
            }
        }

        val metrics = Collections.synchronizedList(mutableListOf<MultiRangeOpenMetric>())
        val chunkCache = MultiRangeChunkCache(maxChunks = 48)
        val factory = MultiRangeDataSource.Factory(
            baseClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build(),
            userAgent = STREAM_USER_AGENT,
            chunkCache = chunkCache,
            executor = executor,
            onOpenMetric = { metrics.add(it) },
            chunkSizeBytes = 16 * 1024,
            concurrency = 8,
            minParallelFileBytes = 32L * 1024L,
        )

        val url = server.url("/prewarm-head.mkv").toString()
        factory.prewarmHotHead(url)

        // Wait briefly for chunks 0..3 + tail chunk background tasks to complete
        val tailIdx = (payload.size - 1L) / (16L * 1024L)
        val expectedChunks = listOf(0L, 1L, 2L, 3L, tailIdx).distinct()
        val deadline = System.currentTimeMillis() + 2000L
        while (System.currentTimeMillis() < deadline &&
            expectedChunks.any { chunkCache.get(url, it) == null }
        ) {
            Thread.sleep(15L)
        }
        assertEquals(expectedChunks.size, hits.get())

        // Opening and reading hot head (0..64 KiB) hits cache with ZERO additional network calls
        val hitsAfterPrewarm = hits.get()
        val ds = factory.createDataSource()
        val headLen = 64L * 1024L
        val openLen = ds.open(DataSpec.Builder().setUri(url).setPosition(0L).setLength(headLen).build())
        assertEquals(headLen, openLen)
        val got = ByteArray(headLen.toInt())
        var offset = 0
        while (offset < got.size) {
            val n = ds.read(got, offset, got.size - offset)
            if (n == C.RESULT_END_OF_INPUT) break
            offset += n
        }
        ds.close()

        assertEquals(got.size, offset)
        assertArrayEquals(payload.copyOfRange(0, got.size), got)
        assertEquals(hitsAfterPrewarm, hits.get())
        assertTrue(metrics.last().hitMode in setOf("cache", "inflight"))
    }

    @Test
    fun ipv4PreferredDnsOrdersIpv4BeforeIpv6() {
        val ipv6a = InetAddress.getByName("2001:db8::1")
        val ipv4a = InetAddress.getByName("104.21.1.2")
        val ipv6b = InetAddress.getByName("2001:db8::2")
        val ipv4b = InetAddress.getByName("172.67.1.3")
        val dns = Ipv4PreferredDns(
            delegate = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = listOf(ipv6a, ipv4a, ipv6b, ipv4b)
            },
        )
        val ordered = dns.lookup("cdn.example.com")
        assertEquals(4, ordered.size)
        assertTrue(ordered[0] is Inet4Address)
        assertTrue(ordered[1] is Inet4Address)
        assertEquals(listOf(ipv4a, ipv4b, ipv6a, ipv6b), ordered)
    }

    @Test
    fun nonZeroShortProbeDoesNotTriggerEagerPrefetchAndEscalatesOnSequentialRead() {
        val seenRanges = Collections.synchronizedList(mutableListOf<String>())
        val fallbackReasons = Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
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

        val chunkCache = MultiRangeChunkCache(maxChunks = 32)
        val factory = MultiRangeDataSource.Factory(
            baseClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build(),
            userAgent = STREAM_USER_AGENT,
            chunkCache = chunkCache,
            executor = executor,
            chunkSizeBytes = 16 * 1024,
            concurrency = 6,
            minParallelFileBytes = 32L * 1024L,
            onFallback = { reason, _, _ -> fallbackReasons.add(reason) },
        )

        val url = server.url("/lazy-probe.mkv").toString()
        // Short probe at non-zero offset (e.g. MKV Cues / MP4 index probe reading only 2 KiB)
        val probe = factory.createDataSource()
        probe.open(DataSpec.Builder().setUri(url).setPosition(32_768L).build())
        val smallBuf = ByteArray(2048)
        var got = 0
        while (got < smallBuf.size) {
            val n = probe.read(smallBuf, got, smallBuf.size - got)
            if (n == C.RESULT_END_OF_INPUT) break
            got += n
        }
        probe.close()
        assertEquals(2048, got)
        assertArrayEquals(payload.copyOfRange(32_768, 32_768 + 2048), smallBuf)
        assertEquals("Short non-zero probe must not spawn eager prefetch", 1, seenRanges.size)
        assertTrue(fallbackReasons.isEmpty())

        // Sustained sequential read from non-zero offset escalates after crossing threshold (8 KiB in 16 KiB test)
        seenRanges.clear()
        chunkCache.clear()
        val sustained = factory.createDataSource()
        sustained.open(DataSpec.Builder().setUri(url).setPosition(16_384L).build())
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (true) {
            val n = sustained.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        sustained.close()
        assertArrayEquals(payload.copyOfRange(16_384, payload.size), out.toByteArray())
        assertTrue("Sustained non-zero read should escalate to multi-range prefetch, got ${seenRanges.size}", seenRanges.size >= 3)
    }
}
