@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class],
)

package you.deepfuck.shortvideo.media

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import java.io.ByteArrayOutputStream
import java.util.Collections
import okhttp3.OkHttpClient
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class StreamRoutingTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun shouldUseCloudAccelerationRoutesCloudDirectOnlyAndBypassesTvBoxAndHls() {
        // Emby / AList non-HLS direct stream -> accelerated
        assertTrue(shouldUseCloudAcceleration(enableCloudAcceleration = true, isHlsStream = false))
        // Emby HLS transcode -> bypassed
        assertFalse(shouldUseCloudAcceleration(enableCloudAcceleration = true, isHlsStream = true))
        // TVBox non-HLS MP4 / spider -> bypassed
        assertFalse(shouldUseCloudAcceleration(enableCloudAcceleration = false, isHlsStream = false))
        // TVBox HLS -> bypassed
        assertFalse(shouldUseCloudAcceleration(enableCloudAcceleration = false, isHlsStream = true))
    }

    @Test
    fun nativeDirectFactorySendsZeroProbeRequestsPreservesCustomUaAndRefererAndTracksBandwidth() {
        val m3u8Body = "#EXTM3U\n#EXTINF:5,\nseg0.ts\n".toByteArray()
        val tsBody = ByteArray(24 * 1024) { idx -> ((idx * 17 + 3) and 0xFF).toByte() }
        val recordedRequests = Collections.synchronizedList(mutableListOf<RecordedRequest>())

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recordedRequests.add(request)
                return when (request.path) {
                    "/live/index.m3u8" -> MockResponse()
                        .setResponseCode(200)
                        .setBody(Buffer().write(m3u8Body))
                    "/live/seg0.ts" -> MockResponse()
                        .setResponseCode(200)
                        .setBody(Buffer().write(tsBody))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val customHeaders = mapOf(
            "User-Agent" to "TvBoxCustomAgent/9.1",
            "Referer" to "https://tv.example.com/watch",
        )
        val tracker = RealtimeBandwidthTracker()
        val httpClient = OkHttpClient()
        val customFactory = buildNativeDirectDataSourceFactory(
            httpClient = httpClient,
            requestHeaders = customHeaders,
            transferListener = tracker,
        )

        // Fetch .m3u8 + .ts with custom site headers
        val ds1 = customFactory.createDataSource()
        ds1.open(DataSpec(Uri.parse(server.url("/live/index.m3u8").toString())))
        val m3u8Read = readAll(ds1)
        ds1.close()
        assertArrayEquals(m3u8Body, m3u8Read)

        val ds2 = customFactory.createDataSource()
        ds2.open(DataSpec(Uri.parse(server.url("/live/seg0.ts").toString())))
        val tsRead = readAll(ds2)
        ds2.close()
        assertArrayEquals(tsBody, tsRead)

        // Strictly 2 HTTP requests: ZERO extra Range: bytes=0-0 302 probes
        assertEquals(2, recordedRequests.size)
        recordedRequests.forEach { req ->
            assertNull(req.getHeader("Range"))
            assertEquals("TvBoxCustomAgent/9.1", req.getHeader("User-Agent"))
            assertEquals("https://tv.example.com/watch", req.getHeader("Referer"))
        }
        assertEquals((m3u8Body.size + tsBody.size).toLong(), tracker.transferredBytes())

        // Without custom User-Agent, falls back to STREAM_USER_AGENT
        val defaultFactory = buildNativeDirectDataSourceFactory(
            httpClient = httpClient,
            requestHeaders = mapOf("Referer" to "https://tv2.example.com/"),
            transferListener = tracker,
        )
        val ds3 = defaultFactory.createDataSource()
        ds3.open(DataSpec(Uri.parse(server.url("/live/seg0.ts").toString())))
        readAll(ds3)
        ds3.close()
        assertEquals(3, recordedRequests.size)
        assertEquals(STREAM_USER_AGENT, recordedRequests[2].getHeader("User-Agent"))
        assertEquals("https://tv2.example.com/", recordedRequests[2].getHeader("Referer"))
    }

    private fun readAll(ds: androidx.media3.datasource.DataSource): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (true) {
            val n = ds.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
