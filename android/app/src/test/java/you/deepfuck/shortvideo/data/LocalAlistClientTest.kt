package you.deepfuck.shortvideo.data

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalAlistClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: LocalAlistClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = LocalAlistClient()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun loginExploreSearchFallbackAndResolveDirectUrlWorkAgainstAlistApi() {
        val seenAuthHeaders = mutableListOf<String>()
        var searchEnabled = true
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val body = request.body.readUtf8()
                seenAuthHeaders += request.getHeader("Authorization").orEmpty()
                return when (path) {
                    "/api/auth/login" -> {
                        val req = JSONObject(body)
                        assertEquals("admin", req.getString("username"))
                        assertEquals("pass123", req.getString("password"))
                        MockResponse().setBody("""{"code":200,"data":{"token":"tok-abc"}}""")
                    }
                    "/api/fs/list" -> {
                        val req = JSONObject(body)
                        when (req.getString("path")) {
                            "/media" -> MockResponse().setBody(
                                """
                                {
                                  "code": 200,
                                  "data": {
                                    "content": [
                                      {"name": "流浪地球2.2023.4K.mp4", "is_dir": false, "size": 200000000, "thumb": "/p/earth.jpg"},
                                      {"name": "三体", "is_dir": true, "size": 0, "thumb": "/p/threebody.jpg"},
                                      {"name": "readme.txt", "is_dir": false, "size": 100}
                                    ]
                                  }
                                }
                                """.trimIndent(),
                            )
                            "/media/三体" -> MockResponse().setBody(
                                """
                                {
                                  "code": 200,
                                  "data": {
                                    "content": [
                                      {"name": "E02.mkv", "is_dir": false, "size": 500000000},
                                      {"name": "E01.mkv", "is_dir": false, "size": 500000000},
                                      {"name": "cover.jpg", "is_dir": false, "size": 12000}
                                    ]
                                  }
                                }
                                """.trimIndent(),
                            )
                            else -> MockResponse().setBody("""{"code":200,"data":{"content":[]}}""")
                        }
                    }
                    "/api/fs/search" -> {
                        if (!searchEnabled) {
                            MockResponse().setBody("""{"code":500,"message":"search index disabled"}""")
                        } else {
                            MockResponse().setBody(
                                """
                                {
                                  "code": 200,
                                  "data": {
                                    "content": [
                                      {"name": "E01.mkv", "parent": "/media/三体", "is_dir": false, "size": 500000000, "thumb": "/p/tb1.jpg"}
                                    ]
                                  }
                                }
                                """.trimIndent(),
                            )
                        }
                    }
                    "/api/fs/get" -> {
                        val req = JSONObject(body)
                        assertEquals("/media/三体/E01.mkv", req.getString("path"))
                        MockResponse().setBody(
                            """
                            {
                              "code": 200,
                              "data": {
                                "raw_url": "https://cdn.example.com/threebody-e01.mkv",
                                "header": {"Referer": ["https://alist.example.com/"], "User-Agent": "CustomUA"}
                              }
                            }
                            """.trimIndent(),
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val base = server.url("/").toString().trimEnd('/')
        val preflightOk = client.preflight(base, "/media", token = "", username = "admin", password = "pass123", anonymous = false)
        assertTrue(preflightOk.ok)
        assertTrue(seenAuthHeaders.contains("tok-abc"))

        val source = LocalAlistSource(
            id = "alist-1",
            name = "测试网盘",
            baseUrl = base,
            rootPath = "/media",
            token = "tok-abc",
            anonymous = false,
        )
        val explored = client.exploreMedia(source)
        assertEquals(2, explored.size)
        val movie = explored.first { it.episodes.size == 1 }
        assertTrue(movie.title.contains("流浪地球2"))
        assertEquals(2023, movie.year)
        assertEquals("4K", movie.qualityTag)
        assertEquals("$base/p/earth.jpg", movie.posterUrl)

        val drama = explored.first { it.episodes.size == 2 }
        assertEquals("三体", drama.title)
        assertEquals("剧集", drama.category)
        assertEquals("/media/三体/E01.mkv", drama.episodes[0].path)
        assertEquals("/media/三体/E02.mkv", drama.episodes[1].path)

        val searchDirect = client.searchMedia(source, "三体")
        assertEquals(1, searchDirect.size)

        searchEnabled = false
        val searchFallback = client.searchMedia(source, "流浪地球")
        assertEquals(1, searchFallback.size)
        assertTrue(searchFallback.single().title.contains("流浪地球"))

        val (rawUrl, headers) = client.resolvePlayUrl(source, "/media/三体/E01.mkv")
        assertEquals("https://cdn.example.com/threebody-e01.mkv", rawUrl)
        assertEquals("https://alist.example.com/", headers["Referer"])
        assertEquals("CustomUA", headers["User-Agent"])

        val badPreflight = client.preflight("not-a-url", "/", token = "")
        assertFalse(badPreflight.ok)
    }

    @Test
    fun listRootCategoriesAndBrowseDirectorySupportFoldersSeriesAndPagination() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/api/fs/list") return MockResponse().setResponseCode(404)
                val req = JSONObject(request.body.readUtf8())
                val path = req.getString("path")
                val page = req.optInt("page", 1)
                return when (path) {
                    "/lib" -> MockResponse().setBody(
                        """
                        {
                          "code": 200,
                          "data": {
                            "total": 2,
                            "content": [
                              {"name": "4K电影", "is_dir": true, "size": 0, "thumb": "/t/4k.jpg"},
                              {"name": "连续剧", "is_dir": true, "size": 0, "thumb": "/t/tv.jpg"}
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    "/lib/4K电影" -> if (page == 1) {
                        MockResponse().setBody(
                            """
                            {
                              "code": 200,
                              "data": {
                                "total": 3,
                                "content": [
                                  {"name": "嵌套合集", "is_dir": true, "size": 0},
                                  {"name": "奥本海默.2023.4K.mp4", "is_dir": false, "size": 900000000}
                                ]
                              }
                            }
                            """.trimIndent(),
                        )
                    } else {
                        MockResponse().setBody(
                            """
                            {
                              "code": 200,
                              "data": {
                                "total": 3,
                                "content": [
                                  {"name": "沙丘2.2024.4K.mkv", "is_dir": false, "size": 800000000}
                                ]
                              }
                            }
                            """.trimIndent(),
                        )
                    }
                    "/lib/连续剧" -> MockResponse().setBody(
                        """
                        {
                          "code": 200,
                          "data": {
                            "total": 2,
                            "content": [
                              {"name": "繁花.EP01.mp4", "is_dir": false, "size": 500000000},
                              {"name": "繁花.EP02.mp4", "is_dir": false, "size": 500000000}
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setBody("""{"code":200,"data":{"total":0,"content":[]}}""")
                }
            }
        }

        val source = LocalAlistSource(
            id = "alist-lib",
            name = "分类盘",
            baseUrl = server.url("/").toString().trimEnd('/'),
            rootPath = "/lib",
            anonymous = true,
        )

        val rootCats = client.listRootCategories(source)
        assertEquals(listOf("全部", "4K电影", "连续剧"), rootCats.map { it.name })
        assertEquals("/lib/4K电影", rootCats[1].id)

        val page1 = client.browseDirectory(source, "/lib/4K电影", page = 1, perPage = 2)
        assertTrue(page1.hasMore)
        assertEquals(listOf("/lib/4K电影/嵌套合集"), page1.folders.map { it.path })
        assertEquals(1, page1.groups.size)
        assertEquals("4K电影", page1.groups.single().category)

        val page2 = client.browseDirectory(source, "/lib/4K电影", page = 2, perPage = 2)
        assertFalse(page2.hasMore)
        assertEquals(1, page2.groups.size)
        assertTrue(page2.groups.single().title.contains("沙丘2"))

        val seriesDir = client.browseDirectory(source, "/lib/连续剧", page = 1, perPage = 40)
        assertEquals(1, seriesDir.groups.size)
        assertEquals(2, seriesDir.groups.single().episodes.size)
    }
}
