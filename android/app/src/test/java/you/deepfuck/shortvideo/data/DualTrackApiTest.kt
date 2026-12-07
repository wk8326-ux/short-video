package you.deepfuck.shortvideo.data

import android.content.Context
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DualTrackApiTest {
    private lateinit var context: Context
    private lateinit var prefs: PlaybackPreferences
    private lateinit var server: MockWebServer
    private lateinit var api: DualTrackApi

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("short_video", Context.MODE_PRIVATE).edit().clear().commit()
        prefs = PlaybackPreferences(context)
        server = MockWebServer()
        server.start()
        api = DualTrackApi(prefs, server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun loginStoresCookieAndExploreForwardsCookie() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Set-Cookie", "short_session=test-tok-123; HttpOnly; Path=/")
                .setBody("""{"authenticated":true}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "categories": ["全部", "电影"],
                      "hero": [],
                      "items": [{"id": "agg_1", "title": "测试电影", "year": 2025, "rating": 9.1}],
                      "total": 1
                    }
                    """.trimIndent(),
                ),
        )

        api.login("secret")
        assertEquals("short_session=test-tok-123", prefs.sessionCookie)

        val explore = api.explore(category = "电影", sort = V1SortMode.RATING, quality = V1QualityFilter.UHD_4K)
        assertEquals(1, explore.items.size)
        assertEquals("测试电影", explore.items.single().title)

        val loginReq = server.takeRequest()
        assertEquals("/api/auth/login", loginReq.requestUrl?.encodedPath)
        val exploreReq = server.takeRequest()
        assertEquals("short_session=test-tok-123", exploreReq.getHeader("Cookie"))
        assertEquals("/api/v1/media/explore", exploreReq.requestUrl?.encodedPath)
        assertEquals("rating", exploreReq.requestUrl?.queryParameter("sort"))
    }

    @Test
    fun unauthorizedRaisesApiException401AndPlayInfoDistinguishesDirectVsProxy() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"detail":"Unauthorized"}"""))
        try {
            api.favorites()
            fail("Expected ApiException(401)")
        } catch (err: ApiException) {
            assertEquals(401, err.statusCode)
        }

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "item_id": "agg_1",
                  "route_id": "alist:movie:1",
                  "source_id": "alist-1",
                  "episode": 1,
                  "play_mode": "direct",
                  "media_url": "/api/videos/77/play",
                  "format": "mp4"
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "item_id": "agg_1",
                  "route_id": "tvbox:live:9",
                  "source_id": "tvbox-1",
                  "episode": 1,
                  "play_mode": "proxy",
                  "media_url": "/api/v1/stream/proxy?token=abc",
                  "format": "hls"
                }
                """.trimIndent(),
            ),
        )

        val direct = api.playInfo("agg_1", "alist:movie:1", 1)
        assertEquals("direct", direct.playMode)
        assertTrue(api.resolvePlaybackUrl(direct.mediaUrl).endsWith("/api/videos/77/play"))

        val proxy = api.playInfo("agg_1", "tvbox:live:9", 1)
        assertEquals("proxy", proxy.playMode)
        assertTrue(proxy.isHls)
        assertTrue(api.resolvePlaybackUrl(proxy.mediaUrl).contains("/api/v1/stream/proxy?token=abc"))
    }

    @Test
    fun setSourceEnabledUsesPatchAndPreservesSectionOnPutFallback() {
        val asmrSource = V1MediaSource(
            id = "asmr",
            name = "中文音声",
            provider = "alist",
            protocol = "AList · 302 直链",
            baseUrl = "https://alist.example.com",
            rootPath = "/asmr",
            rootPaths = listOf("/asmr", "/asmr2"),
            section = "asmr",
            anonymous = true,
            usernameConfigured = false,
            tokenConfigured = false,
            quality = "自动",
            latencyMs = 120,
            circuitState = "CLOSED",
            failCount = 0,
            cooldownUntil = null,
            health = "good",
            enabled = true,
            videos = 0,
            bytes = 0L,
        )

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"asmr","name":"中文音声","provider":"alist","section":"asmr","rootPath":"/asmr","rootPaths":["/asmr","/asmr2"],"enabled":false}""",
            ),
        )
        val patched = api.setSourceEnabled(asmrSource, false)
        assertEquals(false, patched.enabled)
        assertEquals("asmr", patched.section)
        val patchReq = server.takeRequest()
        assertEquals("PATCH", patchReq.method)
        assertEquals("/api/v1/sources/asmr/enabled", patchReq.requestUrl?.encodedPath)

        // Fallback to PUT when older server returns 405, still preserving original section and rootPaths
        server.enqueue(MockResponse().setResponseCode(405).setBody("""{"detail":"Method Not Allowed"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"asmr","name":"中文音声","provider":"alist","section":"asmr","rootPath":"/asmr","rootPaths":["/asmr","/asmr2"],"enabled":false}""",
            ),
        )
        api.setSourceEnabled(asmrSource, false)
        assertEquals("PATCH", server.takeRequest().method)
        val putReq = server.takeRequest()
        assertEquals("PUT", putReq.method)
        assertEquals("/api/v1/sources/asmr", putReq.requestUrl?.encodedPath)
        val putBody = putReq.body.readUtf8()
        assertTrue(putBody.contains("\"section\":\"asmr\""))
        assertTrue(putBody.contains("/asmr2"))
    }
}
