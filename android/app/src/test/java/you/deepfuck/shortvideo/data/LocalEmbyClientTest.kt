package you.deepfuck.shortvideo.data

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalEmbyClientTest {
    private lateinit var context: Context
    private lateinit var store: LocalDualTrackStore
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        File(context.filesDir, "dualtrack-local-v1").deleteRecursively()
        store = LocalDualTrackStore(context)
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun parseEndpointHandlesRawHostFullUrlAndPorts() {
        val parsed1 = LocalEmbyClient.parseEndpointInput("https", "emby.example.com", "8920")
        assertEquals("https", parsed1.scheme)
        assertEquals("emby.example.com", parsed1.host)
        assertEquals(8920, parsed1.port)

        val parsed2 = LocalEmbyClient.parseEndpointInput("http", "https://media.example.org:8443/sub/", "")
        assertEquals("https", parsed2.scheme)
        assertEquals("media.example.org/sub", parsed2.host)
        assertEquals(8443, parsed2.port)

        val parsed3 = LocalEmbyClient.parseEndpointInput("https", "nas.local", "")
        assertEquals("https", parsed3.scheme)
        assertEquals("nas.local", parsed3.host)
        assertEquals(null, parsed3.port)
    }

    @Test
    fun loginReloginOn401MetadataBrowseMultiSeasonAndPlaybackResolutionWork() {
        val authCalls = AtomicInteger(0)
        val forceExpiredToken = AtomicBoolean(true)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath ?: ""
                val token = request.getHeader("X-Emby-Token").orEmpty()
                return when {
                    path == "/emby/Users/AuthenticateByName" -> {
                        val n = authCalls.incrementAndGet()
                        MockResponse().setBody(
                            """
                            {
                              "User": {"Id": "u-1"},
                              "AccessToken": "tok-$n",
                              "ServerId": "srv-1"
                            }
                            """.trimIndent(),
                        )
                    }
                    path == "/emby/System/Info" -> MockResponse().setBody(
                        """{"ServerName": "家庭影院 Emby", "Version": "4.8.10"}""",
                    )
                    path == "/emby/Users/u-1/Views" -> MockResponse().setBody(
                        """
                        {
                          "Items": [
                            {"Id": "view-mov", "Name": "精选电影", "CollectionType": "movies"},
                            {"Id": "view-tv", "Name": "追剧合集", "CollectionType": "tvshows"},
                            {"Id": "view-mus", "Name": "无损音乐", "CollectionType": "music"}
                          ]
                        }
                        """.trimIndent(),
                    )
                    path == "/emby/Users/u-1/Items" -> {
                        if (token == "tok-1" && forceExpiredToken.getAndSet(false)) {
                            return MockResponse().setResponseCode(401)
                        }
                        val parentId = request.requestUrl?.queryParameter("ParentId")
                        val startIndex = request.requestUrl?.queryParameter("StartIndex")?.toIntOrNull() ?: 0
                        when {
                            parentId == "view-mov" && startIndex == 0 -> MockResponse().setBody(
                                """
                                {
                                  "TotalRecordCount": 2,
                                  "Items": [
                                    {
                                      "Id": "m-1",
                                      "Name": "沙丘2",
                                      "OriginalTitle": "Dune: Part Two",
                                      "Type": "Movie",
                                      "ProductionYear": 2024,
                                      "CommunityRating": 8.6,
                                      "Genres": ["科幻", "冒险"],
                                      "ProductionLocations": ["美国", "加拿大"],
                                      "Overview": "保罗·厄崔迪与弗雷曼人共同对抗哈克南家族。",
                                      "RunTimeTicks": 99600000000,
                                      "ImageTags": {"Primary": "p-tag-1"},
                                      "BackdropImageTags": ["b-tag-1"],
                                      "People": [
                                        {"Name": "丹尼斯·维伦纽瓦", "Type": "Director"},
                                        {"Name": "提莫西·查拉梅", "Type": "Actor"},
                                        {"Name": "赞达亚", "Type": "Actor"}
                                      ],
                                      "MediaStreams": [
                                        {"Type": "Video", "Width": 3840, "Height": 2160, "VideoRangeType": "DOVIWithHDR10"}
                                      ]
                                    }
                                  ]
                                }
                                """.trimIndent(),
                            )
                            parentId == "view-mov" && startIndex == 1 -> MockResponse().setBody(
                                """
                                {
                                  "TotalRecordCount": 2,
                                  "Items": [
                                    {
                                      "Id": "m-2",
                                      "Name": "星际穿越",
                                      "Type": "Movie",
                                      "ProductionYear": 2014,
                                      "ImageTags": {"Primary": "p-tag-2"}
                                    }
                                  ]
                                }
                                """.trimIndent(),
                            )
                            else -> MockResponse().setBody("""{"TotalRecordCount":0,"Items":[]}""")
                        }
                    }
                    path == "/emby/Users/u-1/Items/tv-1" -> MockResponse().setBody(
                        """
                        {
                          "Id": "tv-1",
                          "Name": "三体",
                          "Type": "Series",
                          "Overview": "纳米科学家汪淼进入三体游戏探索真相。",
                          "People": [{"Name": "杨磊", "Type": "Director"}, {"Name": "张鲁一", "Type": "Actor"}]
                        }
                        """.trimIndent(),
                    )
                    path == "/emby/Shows/tv-1/Seasons" -> MockResponse().setBody(
                        """
                        {
                          "Items": [
                            {"Id": "sea-1", "Name": "第一季", "IndexNumber": 1},
                            {"Id": "sea-2", "Name": "第二季", "IndexNumber": 2}
                          ]
                        }
                        """.trimIndent(),
                    )
                    path == "/emby/Shows/tv-1/Episodes" -> MockResponse().setBody(
                        """
                        {
                          "Items": [
                            {"Id": "ep-1", "Name": "幽灵倒计时", "IndexNumber": 1, "SeasonId": "sea-1", "RunTimeTicks": 27000000000},
                            {"Id": "ep-2", "Name": "红岸基地", "IndexNumber": 2, "SeasonId": "sea-1", "RunTimeTicks": 27600000000},
                            {"Id": "ep-3", "Name": "黑暗森林", "IndexNumber": 1, "SeasonId": "sea-2", "RunTimeTicks": 28000000000}
                          ]
                        }
                        """.trimIndent(),
                    )
                    path == "/emby/Items/m-1/PlaybackInfo" -> MockResponse().setBody(
                        """
                        {
                          "MediaSources": [
                            {
                              "Id": "ms-direct",
                              "Container": "mkv",
                              "SupportsDirectPlay": true,
                              "SupportsDirectStream": true,
                              "VideoRangeType": "HDR10"
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                    path == "/emby/Items/m-2/PlaybackInfo" -> MockResponse().setBody(
                        """
                        {
                          "MediaSources": [
                            {
                              "Id": "ms-hls",
                              "Container": "mkv",
                              "SupportsDirectPlay": false,
                              "SupportsDirectStream": false,
                              "TranscodingUrl": "/emby/videos/m-2/master.m3u8?MediaSourceId=ms-hls&api_key=tok-2"
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = LocalEmbyClient(store = store)
        val preflight = client.preflight("http", server.hostName, server.port.toString(), "alice", "secret")
        assertTrue(preflight.ok)
        assertTrue(preflight.detail.contains("家庭影院 Emby"))
        assertTrue(preflight.detail.contains("2 个媒体库")) // music library filtered out

        val saved = store.upsertEmbySource(
            sourceId = null,
            name = "家庭影院",
            scheme = "http",
            host = server.hostName,
            port = server.port,
            username = "alice",
            password = "secret",
            quality = "自动",
            enabled = true,
        )

        val cats = client.listLibraryCategories(saved)
        assertEquals(listOf("全部", "精选电影", "追剧合集"), cats.map { it.name })

        // Force token into expired tok-1 before browse to prove 401 triggers transparent re-login to tok-2
        forceExpiredToken.set(true)
        val page1 = client.browseItems(saved, parentViewId = "view-mov", categoryLabel = "精选电影", page = 1, pageSize = 1)
        assertTrue(page1.hasMore)
        assertEquals(2, page1.total)
        val dune = page1.items.single()
        assertEquals("沙丘2", dune.title)
        assertEquals("Dune: Part Two", dune.originalTitle)
        assertEquals(8.6, dune.rating, 0.01)
        assertEquals("美国", dune.region)
        assertEquals("4K DoVi", dune.qualityTag)
        assertEquals("丹尼斯·维伦纽瓦", dune.director)
        assertEquals("提莫西·查拉梅 / 赞达亚", dune.cast)
        assertTrue(dune.posterUrl.contains("/emby/Items/m-1/Images/Primary?"))
        assertTrue(dune.posterUrl.contains("tag=p-tag-1"))
        assertTrue(dune.backdropUrl.contains("/emby/Items/m-1/Images/Backdrop/0?"))
        assertTrue(dune.backdropUrl.contains("tag=b-tag-1"))
        assertTrue(authCalls.get() >= 2)

        val page2 = client.browseItems(saved, parentViewId = "view-mov", categoryLabel = "精选电影", page = 2, pageSize = 1)
        assertFalse(page2.hasMore)
        assertEquals("星际穿越", page2.items.single().title)

        // Series maps each season into its own route with episodes & metadata
        val detail = client.fetchDetailRoutes(saved, "tv-1", latencyMs = 15, circuit = "CLOSED", healthBadge = "15ms")
        assertEquals(2, detail.routes.size)
        assertEquals("家庭影院-第一季", detail.routes[0].shortName)
        assertEquals(2, detail.routes[0].episodes.size)
        assertEquals("第1集 · 幽灵倒计时", detail.routes[0].episodes[0].title)
        assertEquals("家庭影院-第二季", detail.routes[1].shortName)
        assertEquals(1, detail.routes[1].episodes.size)
        assertEquals("杨磊", detail.director)

        // Direct Play first, HLS transcoding fallback when direct disabled
        val directStream = client.resolvePlayInfo(saved, "m-1", null)
        assertEquals("direct", directStream.playMode)
        assertEquals("mkv", directStream.format)
        assertTrue(directStream.mediaUrl.contains("/emby/Videos/m-1/stream.mkv?Static=true"))
        assertTrue(directStream.mediaUrl.contains("MediaSourceId=ms-direct"))

        val hlsStream = client.resolvePlayInfo(saved, "m-2", null)
        assertEquals("hls", hlsStream.playMode)
        assertEquals("hls", hlsStream.format)
        assertTrue(hlsStream.mediaUrl.contains("/emby/videos/m-2/master.m3u8"))
    }

    @Test
    fun worksWithoutEmbyUrlPrefixOnReverseProxyServers() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath ?: ""
                return when (path) {
                    "/emby/Users/AuthenticateByName" -> MockResponse().setResponseCode(404)
                    "/Users/AuthenticateByName" -> MockResponse().setBody(
                        """{"User":{"Id":"u-root"},"AccessToken":"root-tok","ServerId":"s-root"}""",
                    )
                    "/System/Info" -> MockResponse().setBody("""{"ServerName":"反代服"}""")
                    "/Users/u-root/Views" -> MockResponse().setBody(
                        """{"Items":[{"Id":"v1","Name":"4K电影","CollectionType":"movies"}]}""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = LocalEmbyClient(store = store)
        val preflight = client.preflight("http", server.hostName, server.port.toString(), "demo", "")
        assertTrue(preflight.ok)
        assertTrue(preflight.detail.contains("反代服"))
    }
}
