package you.deepfuck.shortvideo.media

import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.PlaceholderDataSource
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import you.deepfuck.shortvideo.data.MediaEntry

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class StreamRedirectResolverTest {
    private lateinit var embyServer: MockWebServer
    private lateinit var alistServer: MockWebServer
    private lateinit var cdnServer: MockWebServer

    @Before
    fun setUp() {
        embyServer = MockWebServer().apply { start() }
        alistServer = MockWebServer().apply { start() }
        cdnServer = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        embyServer.shutdown()
        alistServer.shutdown()
        cdnServer.shutdown()
    }

    @Test
    fun resolvesMultiHopRedirectOnceCachesResultAndStripsAuthHeadersCrossOrigin() {
        val embyHits = AtomicInteger(0)
        val alistHits = AtomicInteger(0)
        val cdnHits = AtomicInteger(0)
        val embyMethod = AtomicReference("")
        val embyRange = AtomicReference("")
        val embyUa = AtomicReference("")
        val embyToken = AtomicReference<String?>(null)
        val alistToken = AtomicReference<String?>(null)
        val alistAuthHeader = AtomicReference<String?>(null)
        val cdnToken = AtomicReference<String?>(null)
        val cdnAuth = AtomicReference<String?>(null)

        var cdnTarget = cdnServer.url("/video.mkv?auth=sig1").toString()
        val alistTarget = alistServer.url("/d/movie.mkv").toString()

        embyServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                embyHits.incrementAndGet()
                embyMethod.set(request.method.orEmpty())
                embyRange.set(request.getHeader("Range").orEmpty())
                embyUa.set(request.getHeader("User-Agent").orEmpty())
                embyToken.set(request.getHeader("X-Emby-Token"))
                return MockResponse().setResponseCode(302).setHeader("Location", alistTarget)
            }
        }
        alistServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                alistHits.incrementAndGet()
                alistToken.set(request.getHeader("X-Emby-Token"))
                alistAuthHeader.set(request.getHeader("X-Emby-Authorization"))
                return MockResponse().setResponseCode(302).setHeader("Location", cdnTarget)
            }
        }
        cdnServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                cdnHits.incrementAndGet()
                cdnToken.set(request.getHeader("X-Emby-Token"))
                cdnAuth.set(request.getHeader("Authorization"))
                return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-0/1024").setBody("x")
            }
        }

        val cache = ResolvedPlayUrlCache(ttlMs = 300_000L)
        val client = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build()
        val resolver = StreamRedirectResolver(client, cache)
        val originUrl = embyServer.url("/emby/Videos/m1/stream.mkv?Static=true&api_key=emby-secret").toString()
        val headers = mapOf(
            "X-Emby-Token" to "emby-secret",
            "X-Emby-Authorization" to "MediaBrowser Client=\"MediaVault\"",
            "User-Agent" to "MediaVault-Android",
        )

        val resolved1 = resolver.resolve(originUrl, headers)
        val resolved2 = resolver.resolve(originUrl, headers)
        assertEquals(cdnTarget, resolved1)
        assertEquals(cdnTarget, resolved2)
        assertEquals(1, embyHits.get())
        assertEquals(1, alistHits.get())
        // Final signed media CDN URL must not be probed with an extra wasted GET bytes=0-0 round-trip
        assertEquals(0, cdnHits.get())
        assertEquals("GET", embyMethod.get())
        assertEquals("bytes=0-0", embyRange.get())
        assertEquals("MediaVault-Android", embyUa.get())
        assertEquals("emby-secret", embyToken.get())
        assertNull(alistToken.get())
        assertNull(alistAuthHeader.get())
        assertNull(cdnToken.get())
        assertNull(cdnAuth.get())

        // forceRefresh invalidates stale cache and re-resolves updated Location
        cdnTarget = cdnServer.url("/video.mkv?auth=sig2").toString()
        val refreshed = resolver.resolve(originUrl, headers, forceRefresh = true)
        assertEquals(cdnTarget, refreshed)
        assertEquals(2, embyHits.get())
    }

    @Test
    fun sameOriginDirectStreamPreservesHeadersAndCachesOriginalUrl() {
        val hits = AtomicInteger(0)
        val seenToken = AtomicReference<String?>(null)
        val seenUa = AtomicReference("")
        embyServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                hits.incrementAndGet()
                seenToken.set(request.getHeader("X-Emby-Token"))
                seenUa.set(request.getHeader("User-Agent").orEmpty())
                return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-0/100").setBody("a")
            }
        }
        val resolver = StreamRedirectResolver(OkHttpClient(), ResolvedPlayUrlCache(ttlMs = 300_000L))
        val directUrl = embyServer.url("/emby/Videos/10/stream.mp4?Static=true").toString()
        val headers = mapOf("X-Emby-Token" to "tok-local")

        assertEquals(directUrl, resolver.resolve(directUrl, headers))
        assertEquals(directUrl, resolver.resolve(directUrl, headers))
        assertEquals(1, hits.get())
        assertEquals("tok-local", seenToken.get())
        assertTrue(seenUa.get().contains("MediaVault/"))
        assertFalse(seenUa.get().lowercase().contains("okhttp"))

        val sameOriginFiltered = StreamRedirectResolver.filterHeadersForTarget(
            originalUrl = directUrl.toHttpUrl(),
            targetUrl = directUrl.toHttpUrl(),
            headers = headers,
        )
        assertEquals("tok-local", sameOriginFiltered["X-Emby-Token"])

        val crossOriginFiltered = StreamRedirectResolver.filterHeadersForTarget(
            originalUrl = directUrl.toHttpUrl(),
            targetUrl = cdnServer.url("/file.mp4"),
            headers = mapOf(
                "X-Emby-Token" to "tok-local",
                "X-Emby-Authorization" to "auth",
                "Authorization" to "Bearer abc",
                "User-Agent" to "CustomUA",
            ),
        )
        assertFalse(crossOriginFiltered.containsKey("X-Emby-Token"))
        assertFalse(crossOriginFiltered.containsKey("X-Emby-Authorization"))
        assertFalse(crossOriginFiltered.containsKey("Authorization"))
        assertEquals("CustomUA", crossOriginFiltered["User-Agent"])
        assertTrue(StreamRedirectResolver.isHlsUrl("https://cdn.example.com/live/master.m3u8?token=1"))
    }

    @Test
    fun mediaMimeTypeRespectsMkvAndAllowsNullForUnknownContainers() {
        val mkv = MediaEntry(
            id = 1L,
            title = "mkv",
            size = 0L,
            modified = null,
            durationSeconds = null,
            playUrl = "https://example.com/stream",
            posterUrl = null,
            format = "mkv",
            kind = "video",
        )
        val unknown = MediaEntry(
            id = 2L,
            title = "unknown",
            size = 0L,
            modified = null,
            durationSeconds = null,
            playUrl = "https://example.com/stream",
            posterUrl = null,
            format = null,
            kind = "video",
        )
        assertEquals("video/x-matroska", mediaMimeType(mkv))
        assertNull(mediaMimeType(unknown))
    }

    @Test
    fun bandwidthTrackerComputesWindowedSpeedAndResetsOnIdle() {
        var nowMs = 10_000L
        val tracker = RealtimeBandwidthTracker(clockMs = { nowMs })
        val ds = PlaceholderDataSource.INSTANCE
        val spec = DataSpec(Uri.parse("https://cdn.example.com/movie.mkv"))

        tracker.onBytesTransferred(ds, spec, true, 512 * 1024)
        nowMs += 500L
        tracker.onBytesTransferred(ds, spec, true, 512 * 1024)
        val bps = tracker.bytesPerSecond()
        assertTrue("Expected positive bandwidth rate, got $bps", bps >= 1024L * 1024L)
        assertEquals(1024L * 1024L, tracker.transferredBytes())

        // After idle threshold without new network bytes, rate resets to 0
        nowMs += 3_000L
        assertEquals(0L, tracker.bytesPerSecond())

        tracker.reset()
        assertEquals(0L, tracker.transferredBytes())
    }

    @Test
    fun nonRedirectHostBypassesSubsequentProbesUntilForceRefreshAndIgnores5xxErrors() {
        val hits = AtomicInteger(0)
        var redirectTarget: String? = null
        var statusCode = 500
        embyServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                hits.incrementAndGet()
                val target = redirectTarget
                return if (target != null) {
                    MockResponse().setResponseCode(302).setHeader("Location", target)
                } else if (statusCode == 206) {
                    MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-0/100").setBody("a")
                } else {
                    MockResponse().setResponseCode(statusCode)
                }
            }
        }
        val resolver = StreamRedirectResolver(OkHttpClient(), ResolvedPlayUrlCache(ttlMs = 300_000L))
        val urlErr = embyServer.url("/emby/Videos/1/stream.mp4?Static=true").toString()
        val url1 = embyServer.url("/emby/Videos/2/stream.mp4?Static=true").toString()
        val url2 = embyServer.url("/emby/Videos/3/stream.mp4?Static=true").toString()

        // 500 error must NOT mark host as non-redirect
        val errRes = resolver.resolveWithMeta(urlErr)
        assertEquals(urlErr, errRes.url)
        assertFalse(errRes.bypassed)
        assertEquals(1, hits.get())

        // First real 206 response marks host as non-redirect
        statusCode = 206
        val res1 = resolver.resolveWithMeta(url1)
        assertEquals(url1, res1.url)
        assertFalse(res1.bypassed)
        assertEquals(2, hits.get())

        // Different video on same non-redirect host bypasses probe completely (0 extra network calls)
        val res2 = resolver.resolveWithMeta(url2)
        assertEquals(url2, res2.url)
        assertTrue(res2.bypassed)
        assertTrue(res2.cached)
        assertEquals(0L, res2.costMs)
        assertEquals(2, hits.get())

        // When server later switches to 302, forceRefresh clears bypass and follows redirect
        val cdnTarget = cdnServer.url("/movie.mkv?sign=ok").toString()
        redirectTarget = cdnTarget
        val res3 = resolver.resolveWithMeta(url2, forceRefresh = true)
        assertEquals(cdnTarget, res3.url)
        assertFalse(res3.bypassed)
        assertEquals(3, hits.get())
    }
}
