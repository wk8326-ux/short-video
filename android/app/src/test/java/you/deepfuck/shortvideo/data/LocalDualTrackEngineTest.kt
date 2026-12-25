package you.deepfuck.shortvideo.data

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit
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
class LocalDualTrackEngineTest {
    private lateinit var context: Context
    private lateinit var cmsServer: MockWebServer
    private lateinit var alistServer: MockWebServer
    private lateinit var slowServer: MockWebServer

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        File(context.filesDir, "tvbox-v1").deleteRecursively()
        File(context.filesDir, "dualtrack-local-v1").deleteRecursively()

        cmsServer = MockWebServer().apply { start() }
        alistServer = MockWebServer().apply { start() }
        slowServer = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        cmsServer.shutdown()
        alistServer.shutdown()
        slowServer.shutdown()
    }

    @Test
    fun bundledInitCrudToggleDeleteImportAndFavoritesHistoryWorkLocally() {
        val engine = LocalDualTrackEngine(context)

        // Bundled tvbox.json auto-loaded on cold start (5 CMS sites)
        val initialSources = engine.sources()
        assertTrue(initialSources.any { it.provider == "tvbox" })
        val firstTvBox = initialSources.first { it.provider == "tvbox" }

        // Toggle & immediate persistence without server
        val disabled = engine.setSourceEnabled(firstTvBox.id, false)
        assertFalse(disabled.enabled)
        assertFalse(engine.sources().first { it.id == firstTvBox.id }.enabled)

        // Delete works immediately
        engine.deleteSource(firstTvBox.id)
        assertTrue(engine.sources().none { it.id == firstTvBox.id })

        // Add AList + TVBox source locally
        val alistBase = alistServer.url("/").toString().trimEnd('/')
        val addedAlist = engine.createOrUpdateSource(
            sourceId = null,
            name = "我的网盘",
            provider = "alist",
            baseUrl = alistBase,
            rootPath = "/movies",
            quality = "4K",
            token = "secret-token",
            anonymous = false,
            enabled = true,
        )
        assertEquals("alist", addedAlist.provider)
        assertTrue(addedAlist.tokenConfigured)

        // Redacted export omits secrets
        val exported = engine.exportSourceJson(addedAlist)
        assertFalse(exported.contains("secret-token"))

        // Import standard TVBox JSON
        val cmsUrl = cmsServer.url("/api.php/provide/vod/").toString()
        val (importedCount, allAfterImport) = engine.importSources(
            """{"sites":[{"key":"k1","name":"极速CMS","type":1,"api":"$cmsUrl"}]}""",
        )
        assertEquals(1, importedCount)
        assertTrue(allAfterImport.any { it.name == "极速CMS" && it.provider == "tvbox" })

        // Favorites & Watch History local persistence
        val mediaItem = V1MediaItem(
            id = "loc_test_1",
            title = "沙丘 2",
            category = "电影",
            year = 2024,
            qualityTag = "4K",
        )
        engine.putFavorite(mediaItem)
        assertEquals(1, engine.favorites().size)
        engine.saveHistory(mediaItem, episode = 1, episodesCount = 1, positionSec = 120.0, durationSec = 3600.0, routeId = "r1")
        assertEquals(1, engine.history().size)
        assertEquals(120.0, engine.history().single().positionSec, 0.01)

        engine.deleteFavorite("loc_test_1")
        assertTrue(engine.favorites().isEmpty())
        engine.clearAllHistory()
        assertTrue(engine.history().isEmpty())

        // Restore bundled sources preserves user's AList source
        val restored = engine.restoreBundledTvBoxSources()
        assertTrue(restored.any { it.id == addedAlist.id })
        assertTrue(restored.count { it.provider == "tvbox" } >= 5)
    }

    @Test
    fun pingAllIsolatesSlowSourceAndSearchDetailPlayAggregatesDualTrack() {
        alistServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when (request.path) {
                    "/api/fs/list" -> MockResponse().setBody(
                        """
                        {
                          "code": 200,
                          "data": {
                            "content": [
                              {"name": "测试大片.2025.4K.mp4", "is_dir": false, "size": 100000000}
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    "/api/fs/search" -> MockResponse().setBody(
                        """
                        {
                          "code": 200,
                          "data": {
                            "content": [
                              {"name": "测试大片.2025.4K.mp4", "parent": "/movies", "is_dir": false, "size": 100000000}
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    "/api/fs/get" -> {
                        assertTrue(body.contains("测试大片.2025.4K.mp4"))
                        MockResponse().setBody(
                            """{"code":200,"data":{"raw_url":"https://cdn.example.com/movie-4k.mp4"}}""",
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val cmsUrl = cmsServer.url("/vod").toString()
        cmsServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when {
                    url.queryParameter("ac") == "list" -> MockResponse().setBody(
                        """{"code":1,"class":[{"type_id":"1","type_name":"电影"}],"list":[]}""",
                    )
                    url.queryParameter("ids") == "99" -> MockResponse().setBody(
                        """
                        {
                          "code": 1,
                          "list": [
                            {
                              "vod_id": "99",
                              "vod_name": "测试大片",
                              "vod_pic": "https://img.example.com/p.jpg",
                              "vod_play_from": "极速线路",
                              "vod_play_url": "正片${'$'}https://vod.example.com/index.m3u8"
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                    url.queryParameter("ac") == "detail" -> MockResponse().setBody(
                        """
                        {
                          "code": 1,
                          "total": 1,
                          "pagecount": 1,
                          "list": [
                            {"vod_id": "99", "vod_name": "测试大片", "vod_pic": "https://img.example.com/p.jpg", "type_name": "电影"}
                          ]
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        // Slow source intentionally hangs for 5s so 4s call timeout / batch timeout isolates it
        slowServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setBody("{}").setHeadersDelay(5, TimeUnit.SECONDS)
        }

        val tvRepo = TvBoxRepository(context)
        // Clear bundled sites first to test deterministic set
        tvRepo.sites().forEach { tvRepo.removeSource(it.id) }

        var fakeNow = 10_000L
        val engine = LocalDualTrackEngine(context, tvBoxRepository = tvRepo, nowMs = { fakeNow })

        val alistSrc = engine.createOrUpdateSource(
            sourceId = null,
            name = "AList盘",
            provider = "alist",
            baseUrl = alistServer.url("/").toString().trimEnd('/'),
            rootPath = "/movies",
            quality = "4K",
            token = "",
            anonymous = true,
            enabled = true,
        )
        val fastCms = engine.createOrUpdateSource(
            sourceId = null,
            name = "快源CMS",
            provider = "tvbox",
            baseUrl = cmsUrl,
            rootPath = "/",
            quality = "1080P",
            token = "",
            enabled = true,
        )
        val slowCms = engine.createOrUpdateSource(
            sourceId = null,
            name = "超时源",
            provider = "tvbox",
            baseUrl = slowServer.url("/slow").toString(),
            rootPath = "/",
            quality = "1080P",
            token = "",
            enabled = true,
        )

        val pinged = engine.pingAllSources()
        val alistPing = pinged.first { it.id == alistSrc.id }
        val fastPing = pinged.first { it.id == fastCms.id }
        val slowPing = pinged.first { it.id == slowCms.id }
        assertTrue(alistPing.latencyMs != null && alistPing.failCount == 0)
        assertTrue(fastPing.latencyMs != null && fastPing.failCount == 0)
        assertEquals(1, slowPing.failCount)

        // Circuit trips to OPEN after 3 consecutive failures and cools down after 300s
        engine.reportSourceFailure(slowCms.id)
        engine.reportSourceFailure(slowCms.id)
        assertEquals("OPEN", engine.sources().first { it.id == slowCms.id }.circuitState)
        fakeNow += 305_000L
        assertEquals("HALF-OPEN", engine.sources().first { it.id == slowCms.id }.circuitState)

        // Search aggregates AList + fast CMS into one unified entry with 2 routes
        val search = engine.search("测试大片")
        assertEquals(1, search.items.size)
        val item = search.items.single()
        assertEquals(2, item.routesCount)

        val detail = engine.detail(item.id)
        assertEquals(2, detail.routes.size)
        // AList direct route comes first
        assertEquals("alist", detail.routes.first().provider)
        assertTrue(detail.routes.first().isDefault)

        val playDirect = engine.playInfo(item.id, detail.routes.first().routeId, 1)
        assertEquals("direct", playDirect.playMode)
        assertEquals("https://cdn.example.com/movie-4k.mp4", playDirect.mediaUrl)
        assertEquals("mp4", playDirect.format)

        val tvRoute = detail.routes.first { it.provider == "tvbox" }
        val playTv = engine.playInfo(item.id, tvRoute.routeId, 1)
        assertEquals("https://vod.example.com/index.m3u8", playTv.mediaUrl)
        assertEquals("hls", playTv.format)
    }

    @Test
    fun exploreSupportsPerSourceCategoriesAlistFoldersAndMultiPagePagination() {
        alistServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/api/fs/list") return MockResponse().setResponseCode(404)
                val req = org.json.JSONObject(request.body.readUtf8())
                val path = req.getString("path")
                return when (path) {
                    "/root" -> MockResponse().setBody(
                        """
                        {
                          "code": 200,
                          "data": {
                            "total": 1,
                            "content": [
                              {"name": "纪录片库", "is_dir": true, "size": 0}
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    "/root/纪录片库" -> MockResponse().setBody(
                        """
                        {
                          "code": 200,
                          "data": {
                            "total": 2,
                            "content": [
                              {"name": "海底世界", "is_dir": true, "size": 0},
                              {"name": "地球脉动.2024.4K.mp4", "is_dir": false, "size": 500000000}
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    "/root/纪录片库/海底世界" -> MockResponse().setBody(
                        """
                        {
                          "code": 200,
                          "data": {
                            "total": 1,
                            "content": [
                              {"name": "深海蓝鲸.1080P.mp4", "is_dir": false, "size": 300000000}
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setBody("""{"code":200,"data":{"total":0,"content":[]}}""")
                }
            }
        }

        val cmsUrl = cmsServer.url("/vod").toString()
        cmsServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val ac = url.queryParameter("ac")
                val pg = url.queryParameter("pg")?.toIntOrNull() ?: 1
                val t = url.queryParameter("t")
                return when {
                    ac == "list" -> MockResponse().setBody(
                        """
                        {
                          "code": 1,
                          "class": [
                            {"type_id": "10", "type_name": "动作片"},
                            {"type_id": "20", "type_name": "科幻片"}
                          ],
                          "list": []
                        }
                        """.trimIndent(),
                    )
                    ac == "detail" && t == "20" && pg == 1 -> MockResponse().setBody(
                        """
                        {
                          "code": 1,
                          "total": 2,
                          "pagecount": 2,
                          "list": [
                            {"vod_id": "201", "vod_name": "星际穿越", "vod_pic": "https://img.example.com/201.jpg"}
                          ]
                        }
                        """.trimIndent(),
                    )
                    ac == "detail" && t == "20" && pg == 2 -> MockResponse().setBody(
                        """
                        {
                          "code": 1,
                          "total": 2,
                          "pagecount": 2,
                          "list": [
                            {"vod_id": "202", "vod_name": "银翼杀手2049", "vod_pic": "https://img.example.com/202.jpg"}
                          ]
                        }
                        """.trimIndent(),
                    )
                    ac == "detail" -> MockResponse().setBody(
                        """
                        {
                          "code": 1,
                          "total": 1,
                          "pagecount": 1,
                          "list": [
                            {"vod_id": "101", "vod_name": "疾速追杀", "vod_pic": "https://img.example.com/101.jpg"}
                          ]
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val tvRepo = TvBoxRepository(context)
        tvRepo.sites().forEach { tvRepo.removeSource(it.id) }
        val engine = LocalDualTrackEngine(context, tvBoxRepository = tvRepo)

        val alistSrc = engine.createOrUpdateSource(
            sourceId = null,
            name = "网盘库",
            provider = "alist",
            baseUrl = alistServer.url("/").toString().trimEnd('/'),
            rootPath = "/root",
            quality = "4K",
            token = "",
            anonymous = true,
            enabled = true,
        )
        val cmsSrc = engine.createOrUpdateSource(
            sourceId = null,
            name = "影视CMS",
            provider = "tvbox",
            baseUrl = cmsUrl,
            rootPath = "/",
            quality = "1080P",
            token = "",
            enabled = true,
        )

        // 1. Single TVBox source exposes real CMS categories and true pagination
        val tvCatExplore = engine.explore(
            sourceId = cmsSrc.id,
            categoryId = "20",
            category = "科幻片",
            page = 1,
        )
        assertEquals(listOf("全部", "动作片", "科幻片"), tvCatExplore.categoryItems.map { it.name })
        assertTrue(tvCatExplore.hasMore)
        assertEquals("星际穿越", tvCatExplore.items.single().title)
        assertEquals("科幻片", tvCatExplore.items.single().category)

        val tvCatPage2 = engine.explore(
            sourceId = cmsSrc.id,
            categoryId = "20",
            category = "科幻片",
            page = 2,
        )
        assertFalse(tvCatPage2.hasMore)
        assertEquals("银翼杀手2049", tvCatPage2.items.single().title)

        // 2. Single AList source uses root folders as categories and supports folder drilling
        val alistCatExplore = engine.explore(
            sourceId = alistSrc.id,
            categoryId = "/root/纪录片库",
            category = "纪录片库",
            page = 1,
        )
        assertEquals(listOf("全部", "纪录片库"), alistCatExplore.categoryItems.map { it.name })
        assertEquals(listOf("/root/纪录片库/海底世界"), alistCatExplore.folders.map { it.path })
        assertTrue(alistCatExplore.items.any { it.title == "地球脉动" })

        val alistSubExplore = engine.explore(
            sourceId = alistSrc.id,
            categoryId = "/root/纪录片库",
            category = "纪录片库",
            folderPath = "/root/纪录片库/海底世界",
            page = 1,
        )
        assertEquals("深海蓝鲸", alistSubExplore.items.single().title)

        // 3. Aggregated mode collects real cross-source categories (no hardcoded fallback categories)
        val aggExplore = engine.explore(sourceId = null, page = 1)
        assertTrue(aggExplore.categories.contains("动作片"))
        assertTrue(aggExplore.categories.contains("科幻片"))
        assertTrue(aggExplore.categories.contains("纪录片库"))
        assertFalse(aggExplore.categories.contains("综艺"))
    }

    @Test
    fun embySourceCrudPreflightThreeTrackAggregationAndPlaybackWork() {
        val embyServer = MockWebServer().apply { start() }
        try {
            val reportedProgress = java.util.concurrent.atomic.AtomicBoolean(false)
            val playbackInfoCalls = java.util.concurrent.atomic.AtomicInteger(0)
            embyServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl?.encodedPath ?: ""
                    return when {
                        path == "/emby/Users/AuthenticateByName" -> {
                            val reqBody = org.json.JSONObject(request.body.readUtf8())
                            if (reqBody.optString("Pw") != "pw") {
                                MockResponse().setResponseCode(401)
                            } else {
                                MockResponse().setBody(
                                    """{"User":{"Id":"eu-1"},"AccessToken":"etok-1","ServerId":"esrv-1"}""",
                                )
                            }
                        }
                        path == "/emby/System/Info" -> MockResponse().setBody("""{"ServerName":"NAS Emby"}""")
                        path == "/emby/Users/eu-1/Views" -> MockResponse().setBody(
                            """{"Items":[{"Id":"ev-1","Name":"蓝光原盘","CollectionType":"movies"}]}""",
                        )
                        path == "/emby/Users/eu-1/Items" -> MockResponse().setBody(
                            """
                            {
                              "TotalRecordCount": 1,
                              "Items": [
                                {
                                  "Id": "e-100",
                                  "Name": "测试大片",
                                  "OriginalTitle": "Test Blockbuster",
                                  "Type": "Movie",
                                  "ProductionYear": 2024,
                                  "CommunityRating": 9.1,
                                  "Genres": ["科幻"],
                                  "ProductionLocations": ["中国"],
                                  "Overview": "Emby 刮削的高清简介。",
                                  "RunTimeTicks": 72000000000,
                                  "ImageTags": {"Primary": "ep-1"},
                                  "BackdropImageTags": ["eb-1"],
                                  "People": [{"Name": "张三", "Type": "Director"}, {"Name": "李四", "Type": "Actor"}],
                                  "MediaStreams": [{"Type": "Video", "Width": 3840, "Height": 2160, "VideoRangeType": "HDR10"}]
                                }
                              ]
                            }
                            """.trimIndent(),
                        )
                        path == "/emby/Users/eu-1/Items/e-100" -> MockResponse().setBody(
                            """
                            {
                              "Id": "e-100",
                              "Name": "测试大片",
                              "Type": "Movie",
                              "Overview": "Emby 刮削的高清简介。",
                              "RunTimeTicks": 72000000000,
                              "People": [{"Name": "张三", "Type": "Director"}, {"Name": "李四", "Type": "Actor"}],
                              "MediaSources": [{"Id": "ems-1", "Name": "4K REMUX", "Container": "mkv", "SupportsDirectPlay": true}]
                            }
                            """.trimIndent(),
                        )
                        path == "/emby/Items/e-100/PlaybackInfo" -> {
                            playbackInfoCalls.incrementAndGet()
                            MockResponse().setBody(
                                """
                                {
                                  "MediaSources": [
                                    {"Id": "ems-1", "Container": "mkv", "SupportsDirectPlay": true, "SupportsDirectStream": true}
                                  ]
                                }
                                """.trimIndent(),
                            )
                        }
                        path == "/emby/Sessions/Playing/Progress" -> {
                            reportedProgress.set(true)
                            MockResponse().setResponseCode(204)
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }

            alistServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/api/fs/list" -> MockResponse().setBody(
                        """{"code":200,"data":{"total":1,"content":[{"name":"测试大片.2024.4K.mp4","is_dir":false,"size":1000}]}}""",
                    )
                    "/api/fs/get" -> MockResponse().setBody(
                        """{"code":200,"data":{"raw_url":"https://cdn.example.com/alist.mp4"}}""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }

            val cmsUrl = cmsServer.url("/vod").toString()
            cmsServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val ac = request.requestUrl?.queryParameter("ac")
                    return if (ac == "detail") {
                        MockResponse().setBody(
                            """{"code":1,"total":1,"pagecount":1,"list":[{"vod_id":"99","vod_name":"测试大片","vod_pic":"https://tv.example.com/p.jpg","type_name":"电影","vod_play_from":"kuaibo","vod_play_url":"正片${'$'}https://vod.example.com/a.m3u8"}]}""",
                        )
                    } else {
                        MockResponse().setBody("""{"code":1,"class":[],"list":[]}""")
                    }
                }
            }

            val tvRepo = TvBoxRepository(context)
            tvRepo.sites().forEach { tvRepo.removeSource(it.id) }
            val engine = LocalDualTrackEngine(context, tvBoxRepository = tvRepo)

            val preflight = engine.preflightSource(
                provider = "emby",
                baseUrl = "",
                rootPath = "/",
                token = "",
                username = "tester",
                password = "pw",
                scheme = "http",
                host = embyServer.hostName,
                portText = embyServer.port.toString(),
            )
            assertTrue(preflight.ok)

            val embySrc = engine.createOrUpdateSource(
                sourceId = null,
                name = "",
                provider = "emby",
                baseUrl = "",
                rootPath = "/",
                quality = "4K",
                token = "",
                username = "tester",
                password = "pw",
                scheme = "http",
                host = embyServer.hostName,
                port = embyServer.port,
            )
            assertEquals("emby", embySrc.provider)
            assertEquals("NAS Emby", embySrc.name)
            assertEquals(embyServer.port, embySrc.port)

            // Edit-mode preflight reuses stored password when sourceId is provided
            val preflightNoPasswordNoId = engine.preflightSource(
                provider = "emby",
                baseUrl = "",
                rootPath = "/",
                token = "",
                username = "tester",
                password = "",
                scheme = "http",
                host = embyServer.hostName,
                portText = embyServer.port.toString(),
                sourceId = null,
            )
            assertFalse(preflightNoPasswordNoId.ok)
            assertEquals(401, preflightNoPasswordNoId.statusCode)

            val preflightEditSaved = engine.preflightSource(
                provider = "emby",
                baseUrl = "",
                rootPath = "/",
                token = "",
                username = "tester",
                password = "",
                scheme = "http",
                host = embyServer.hostName,
                portText = embyServer.port.toString(),
                sourceId = embySrc.id,
            )
            assertTrue(preflightEditSaved.ok)

            // Redacted export must not leak credentials
            val exported = engine.exportSourceJson(embySrc)
            assertFalse(exported.contains("etok-1"))
            assertFalse(exported.contains("\"pw\""))
            val exportedSource = org.json.JSONObject(exported).getJSONObject("source")
            assertEquals("emby", exportedSource.getString("provider"))
            assertFalse(exportedSource.has("password"))

            // Single Emby explore exposes real Emby libraries and scraped artwork/metadata
            val singleEmby = engine.explore(sourceId = embySrc.id, page = 1)
            assertEquals(listOf("全部", "蓝光原盘"), singleEmby.categoryItems.map { it.name })
            assertEquals("测试大片", singleEmby.items.single().title)
            assertEquals(9.1, singleEmby.items.single().rating, 0.01)
            assertTrue(singleEmby.items.single().posterUrl.contains("tag=ep-1"))

            // Aggregate all 3 tracks -> merged into 1 item with 3 routes & Emby scraped metadata priority
            engine.createOrUpdateSource(null, "AList盘", "alist", alistServer.url("/").toString().trimEnd('/'), "/", "4K", "", anonymous = true)
            engine.createOrUpdateSource(null, "TVBoxCMS", "tvbox", cmsUrl, "/", "1080P", "")

            val searchAll = engine.search("测试大片")
            assertEquals(1, searchAll.items.size)
            val merged = searchAll.items.single()
            assertEquals(3, merged.routesCount)
            assertTrue(merged.posterUrl.contains("tag=ep-1"))

            val detail = engine.detail(merged.id)
            assertEquals(3, detail.routes.size)
            assertEquals("Emby 刮削的高清简介。", detail.synopsis)
            assertEquals("张三", detail.director)

            val embyRoute = detail.routes.first { it.isEmbyTrack }
            val embyPlay = engine.playInfo(merged.id, embyRoute.routeId, 1)
            assertEquals("direct", embyPlay.playMode)
            assertEquals("mkv", embyPlay.format)
            assertTrue(embyPlay.mediaUrl.contains("/emby/Videos/e-100/stream.mkv?Static=true"))
            assertTrue(embyPlay.mediaUrl.contains("MediaSourceId=ems-1"))
            // Fast direct-play skips blocking synchronous POST /PlaybackInfo when MediaSources metadata was in detail
            assertEquals(0, playbackInfoCalls.get())

            // Second playInfo hit uses short-lived memory cache without extra HTTP call
            val embyPlayCached = engine.playInfo(merged.id, embyRoute.routeId, 1)
            assertEquals(embyPlay.mediaUrl, embyPlayCached.mediaUrl)
            assertEquals(0, playbackInfoCalls.get())

            // bypassCache falls back to full PlaybackInfo interrogation
            engine.playInfo(merged.id, embyRoute.routeId, 1, bypassCache = true)
            assertEquals(1, playbackInfoCalls.get())

            engine.reportEmbyPlayback(embyRoute.routeId, 1, 15_000L, isPaused = false, stopped = false)
            assertTrue(reportedProgress.get())
        } finally {
            embyServer.shutdown()
        }
    }

    @Test
    fun rankSearchItemsPrioritizesExactThenPrefixThenSubstringOverNoise() {
        val noise = V1MediaItem(
            id = "n1",
            title = "无关热播大片",
            qualityTag = "4K",
            rating = 9.5,
            year = 2026,
            routesCount = 5,
            sourceBadges = listOf(V1SourceBadge("emby", "Emby服")),
        )
        val substring = V1MediaItem(
            id = "s1",
            title = "大沙丘传奇",
            qualityTag = "4K",
            rating = 8.8,
            year = 2025,
            routesCount = 3,
            sourceBadges = listOf(V1SourceBadge("alist", "网盘")),
        )
        val prefixLong = V1MediaItem(
            id = "pl1",
            title = "沙丘：预言特别篇",
            qualityTag = "1080P",
            rating = 8.2,
            year = 2025,
            routesCount = 2,
            sourceBadges = listOf(V1SourceBadge("tvbox", "TVBox")),
        )
        val prefixShort = V1MediaItem(
            id = "ps1",
            title = "沙丘2",
            qualityTag = "1080P",
            rating = 8.0,
            year = 2024,
            routesCount = 1,
            sourceBadges = listOf(V1SourceBadge("tvbox", "TVBox")),
        )
        val exact = V1MediaItem(
            id = "e1",
            title = "沙丘",
            qualityTag = "1080P",
            rating = 7.0,
            year = 2021,
            routesCount = 1,
            sourceBadges = listOf(V1SourceBadge("tvbox", "TVBox")),
        )

        val ranked = LocalDualTrackEngine.rankSearchItems(
            items = listOf(noise, substring, prefixLong, prefixShort, exact),
            query = "沙丘",
        )
        assertEquals(
            listOf("沙丘", "沙丘2", "沙丘：预言特别篇", "大沙丘传奇", "无关热播大片"),
            ranked.map { it.title },
        )
    }
}
