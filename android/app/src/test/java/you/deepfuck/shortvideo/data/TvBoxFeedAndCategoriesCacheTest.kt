package you.deepfuck.shortvideo.data

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TvBoxFeedAndCategoriesCacheTest {
    private lateinit var context: Context
    private lateinit var server: MockWebServer
    private lateinit var repository: TvBoxRepository
    private var clock = 10_000_000L
    private val client = OkHttpClient.Builder()
        .retryOnConnectionFailure(false)
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .callTimeout(4, TimeUnit.SECONDS)
        .build()

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        File(context.filesDir, "tvbox-v1").deleteRecursively()
        server = MockWebServer()
        server.start()
        repository = TvBoxRepository(context, client, nowMs = { clock })
    }

    @After
    fun tearDown() {
        repository.close()
        server.shutdown()
        File(context.filesDir, "tvbox-v1").deleteRecursively()
    }

    @Test
    fun layoutDefaultsToGridAndRoundTripsThroughEncodeAndSubscriptionSync() {
        val raw = """
            {
              "sites": [
                {"key": "grid_default", "name": "Grid Default", "type": 4, "api": "https://example.com/a/"},
                {"key": "grid_other", "name": "Grid Other", "type": 4, "api": "https://example.com/b/", "layout": "unknown"},
                {"key": "pinksnake_t4", "name": "PinkSnake", "type": 4, "api": "https://example.com/ps/", "layout": "feed"}
              ]
            }
        """.trimIndent()
        val decoded = TvBoxConfigCodec.decode(raw, "https://example.com/config.json")
        assertEquals("grid", decoded.sites[0].layout)
        assertEquals("grid", decoded.sites[1].layout)
        assertEquals("feed", decoded.sites[2].layout)

        val encoded = TvBoxConfigCodec.encode(decoded)
        val reDecoded = TvBoxConfigCodec.decode(encoded.toString(), "https://example.com/config.json")
        assertEquals("feed", reDecoded.sites.first { it.key == "pinksnake_t4" }.layout)
        assertEquals("grid", reDecoded.sites.first { it.key == "grid_default" }.layout)

        // Subscription sync updates layout in place while preserving enabled flag
        val disabledFeed = reDecoded.copy(
            sites = reDecoded.sites.map {
                if (it.key == "pinksnake_t4") it.copy(enabled = false, layout = "grid") else it
            },
        )
        val (synced, summary) = TvBoxConfigCodec.syncSubscription(
            previous = disabledFeed,
            incoming = decoded,
            subscriptionUrl = "https://example.com/config.json",
            syncedAtMs = 123456L,
        )
        val updatedSite = synced.sites.first { it.key == "pinksnake_t4" }
        assertEquals("feed", updatedSite.layout)
        assertEquals(false, updatedSite.enabled)
        assertEquals(3, summary.updated)
    }

    @Test
    fun feedPageSendsShuffleCategorySearchAndExtractsDirectPlayUrl() {
        val feedApiUrl = server.url("/pinksnake/").toString()
        val configJson = """
            {"sites":[{"key":"pinksnake_t4","name":"PinkSnake","type":4,"api":"$feedApiUrl","layout":"feed"}]}
        """.trimIndent()
        val site = repository.importConfig(configJson).sites.first { it.key == "pinksnake_t4" || it.key == "xchina_t4" }

        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "class": [
                    {"type_id": "cat1", "type_name": "传媒剧情"},
                    {"type_id": "cat2", "type_name": "自拍日常"}
                  ],
                  "page": 1,
                  "pagecount": 5,
                  "shuffle": "uuid-abc-123",
                  "list": [
                    {
                      "vod_id": "v1",
                      "vod_name": "测试视频1",
                      "vod_pic": "https://img.test/1.jpg",
                      "vod_remarks": "传媒剧情",
                      "vod_content": "简介1",
                      "play_url": "https://cdn.test/1/index.m3u8",
                      "vod_play_url": "正片${'$'}https://cdn.test/fallback.m3u8"
                    },
                    {
                      "vod_id": "v2",
                      "vod_name": "测试视频2",
                      "vod_pic": "https://img.test/2.jpg",
                      "vod_remarks": "自拍日常",
                      "vod_content": "",
                      "play_url": "",
                      "vod_play_url": "第1集${'$'}https://cdn.test/2/index.m3u8#第2集${'$'}https://cdn.test/2b/index.m3u8"
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "page": 2,
                  "pagecount": 5,
                  "shuffle": "uuid-abc-123",
                  "list": [
                    {
                      "vod_id": "v3",
                      "vod_name": "测试视频3",
                      "vod_pic": "https://img.test/3.jpg",
                      "vod_remarks": "传媒剧情",
                      "play_url": "https://cdn.test/3/index.m3u8"
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )

        val p1 = repository.feedPage(site.id, page = 1)
        assertEquals(2, p1.categories.size)
        assertEquals("uuid-abc-123", p1.shuffle)
        assertEquals(1, p1.page)
        assertEquals(5, p1.pageCount)
        assertEquals(2, p1.items.size)
        assertEquals("https://cdn.test/1/index.m3u8", p1.items[0].playUrl)
        assertEquals("https://cdn.test/2/index.m3u8", p1.items[1].playUrl)

        val req1 = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("1", req1.requestUrl?.queryParameter("pg"))
        assertEquals(null, req1.requestUrl?.queryParameter("ids"))
        assertEquals(null, req1.requestUrl?.queryParameter("shuffle"))

        val p2 = repository.feedPage(site.id, page = 2, categoryId = "cat1", query = "测试", shuffle = p1.shuffle)
        assertEquals(1, p2.items.size)
        val req2 = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("2", req2.requestUrl?.queryParameter("pg"))
        assertEquals("cat1", req2.requestUrl?.queryParameter("t"))
        assertEquals("测试", req2.requestUrl?.queryParameter("wd"))
        assertEquals("uuid-abc-123", req2.requestUrl?.queryParameter("shuffle"))
    }

    @Test
    fun categoriesExpireAfterTtlAndSupportForceInvalidate() {
        val apiUrl = server.url("/xchina/").toString()
        val configJson = """
            {"sites":[{"key":"xchina_t4","name":"XChina","type":4,"api":"$apiUrl"}]}
        """.trimIndent()
        val site = repository.importConfig(configJson).sites.first { it.key == "pinksnake_t4" || it.key == "xchina_t4" }

        // First response: only 2 categories
        server.enqueue(
            MockResponse().setBody(
                """{"class":[{"type_id":"c0","type_name":"国产传媒"},{"type_id":"c3","type_name":"玩偶姐姐"}],"list":[]}""",
            ),
        )
        val initial = repository.categories(site.id)
        assertEquals(2, initial.size)
        assertEquals(1, server.requestCount)

        // Within 15-min TTL: served from cache without network call
        clock += 5 * 60_000L
        val cached = repository.categories(site.id)
        assertEquals(2, cached.size)
        assertEquals(1, server.requestCount)

        // Advance past 15-min TTL: automatically re-fetches updated categories
        clock += 16 * 60_000L
        server.enqueue(
            MockResponse().setBody(
                """{"class":[{"type_id":"c0","type_name":"国产传媒"},{"type_id":"c1","type_name":"麻豆视频"},{"type_id":"japan","type_name":"日本高清AV"}],"list":[]}""",
            ),
        )
        val refreshed = repository.categories(site.id)
        assertEquals(3, refreshed.size)
        assertTrue(refreshed.any { it.id == "japan" })
        assertEquals(2, server.requestCount)

        // Explicit invalidation forces immediate re-fetch even within TTL
        repository.invalidateCategoriesCache(site.id)
        server.enqueue(
            MockResponse().setBody(
                """{"class":[{"type_id":"c0","type_name":"国产传媒"},{"type_id":"c1","type_name":"麻豆视频"},{"type_id":"c2","type_name":"91制片厂"},{"type_id":"japan","type_name":"日本高清AV"}],"list":[]}""",
            ),
        )
        val afterInvalidate = repository.categories(site.id)
        assertEquals(4, afterInvalidate.size)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun swrReturnsStalePageImmediatelyAndRefreshesInBackground() {
        val apiUrl = server.url("/swr/").toString()
        val site = repository.importConfig(
            """{"sites":[{"key":"swr_site","name":"SWR","type":1,"api":"$apiUrl"}]}""",
        ).sites.first { it.key == "swr_site" }

        server.enqueue(
            MockResponse().setBody(
                """{"code":1,"page":1,"pagecount":1,"total":1,"list":[{"vod_id":"1","vod_name":"旧电影"}]}""",
            ),
        )
        val first = repository.categoryPage(site.id, null, page = 1, allowStaleWhileRevalidate = true)
        assertEquals("旧电影", first.items.single().title)
        assertEquals(1, server.requestCount)

        // Advance past 5-minute fresh window (still inside 7-day stale window)
        clock += 6 * 60_000L
        server.enqueue(
            MockResponse().setBody(
                """{"code":1,"page":1,"pagecount":1,"total":1,"list":[{"vod_id":"2","vod_name":"新电影"}]}""",
            ),
        )
        val stale = repository.categoryPage(site.id, null, page = 1, allowStaleWhileRevalidate = true)
        assertTrue(stale.fromCache)
        assertEquals("旧电影", stale.items.single().title)

        // Wait briefly for background SWR revalidation to complete
        val deadline = System.currentTimeMillis() + 3_000L
        while (server.requestCount < 2 && System.currentTimeMillis() < deadline) {
            Thread.sleep(25L)
        }
        assertEquals(2, server.requestCount)

        // Allow cache write to finalize then verify fresh hit serves updated content
        var refreshedTitle = ""
        val cacheDeadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < cacheDeadline) {
            val fresh = repository.categoryPage(site.id, null, page = 1, allowStaleWhileRevalidate = false)
            refreshedTitle = fresh.items.single().title
            if (refreshedTitle == "新电影") break
            Thread.sleep(25L)
        }
        assertEquals("新电影", refreshedTitle)
    }

    @Test
    fun singleFlightCoalescesConcurrentRequestsForSamePage() {
        val apiUrl = server.url("/flight/").toString()
        val site = repository.importConfig(
            """{"sites":[{"key":"flight_site","name":"Flight","type":1,"api":"$apiUrl"}]}""",
        ).sites.first { it.key == "flight_site" }

        server.enqueue(
            MockResponse()
                .setBodyDelay(150, TimeUnit.MILLISECONDS)
                .setBody("""{"code":1,"page":1,"pagecount":1,"total":1,"list":[{"vod_id":"7","vod_name":"并发影片"}]}"""),
        )

        val latch = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val futures = (1..4).map {
                pool.submit<TvBoxPage> {
                    latch.await()
                    repository.categoryPage(site.id, null, page = 1)
                }
            }
            latch.countDown()
            val results = futures.map { it.get(5, TimeUnit.SECONDS) }
            assertTrue(results.all { it.items.single().title == "并发影片" })
            assertEquals(1, server.requestCount)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun feedSourcesAreExcludedFromAggregatedWallAndGlobalSearch() {
        val wallApi = server.url("/wall/").toString()
        val feedApi = server.url("/feed/").toString()
        val engine = LocalDualTrackEngine(context, tvBoxRepository = repository)
        repository.sites().forEach { repository.removeSource(it.id) }
        repository.importConfig(
            """
            {
              "sites": [
                {"key": "wall_cms", "name": "电影墙源", "type": 1, "api": "$wallApi", "layout": "grid"},
                {"key": "feed_cms", "name": "短视频源", "type": 1, "api": "$feedApi", "layout": "feed"}
              ]
            }
            """.trimIndent(),
        )
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return if (path.startsWith("/feed/")) {
                    MockResponse().setBody("""{"code":1,"class":[],"page":1,"pagecount":1,"list":[{"vod_id":"f1","vod_name":"绝不该混入的短视频"}]}""")
                } else {
                    MockResponse().setBody("""{"code":1,"class":[{"type_id":"1","type_name":"电影"}],"page":1,"pagecount":1,"total":1,"list":[{"vod_id":"w1","vod_name":"正常电影"}]}""")
                }
            }
        }

        val wall = engine.explore()
        assertTrue(wall.items.any { it.title == "正常电影" })
        assertTrue(wall.items.none { it.title == "绝不该混入的短视频" })

        val search = engine.search("短视频")
        assertTrue(search.items.none { it.title == "绝不该混入的短视频" })
    }

    @Test
    fun feedPageParsesMultiRoutesAndCachesNonShufflePagesAndPrefetch() {
        val feedApiUrl = server.url("/multi-feed/").toString()
        val site = repository.importConfig(
            """{"sites":[{"key":"mf_t4","name":"MultiFeed","type":4,"api":"$feedApiUrl","layout":"feed"}]}""",
        ).sites.first { it.key == "mf_t4" }

        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "page": 1,
                  "pagecount": 3,
                  "list": [
                    {
                      "vod_id": "m1",
                      "vod_name": "双线短视频",
                      "vod_pic": "https://img.test/m1.jpg",
                      "vod_play_from": "直连${'$'}${'$'}${'$'}中转",
                      "vod_play_url": "正片${'$'}https://cdn.test/direct.m3u8${'$'}${'$'}${'$'}正片${'$'}https://proxy.test/proxy.m3u8"
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "page": 2,
                  "pagecount": 3,
                  "list": [
                    {
                      "vod_id": "m2",
                      "vod_name": "第2页短视频",
                      "vod_pic": "https://img.test/m2.jpg",
                      "play_url": "https://cdn.test/p2.m3u8"
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )

        val p1 = repository.feedPage(site.id, page = 1, categoryId = "hot", allowStaleWhileRevalidate = true)
        assertEquals(false, p1.fromCache)
        assertEquals(2, p1.items.single().playRoutes.size)
        assertEquals("直连", p1.items.single().playRoutes[0].first)
        assertEquals("中转", p1.items.single().playRoutes[1].first)

        // Second call within fresh TTL hits cache with zero extra HTTP requests
        val p1Cached = repository.feedPage(site.id, page = 1, categoryId = "hot", allowStaleWhileRevalidate = true)
        assertEquals(true, p1Cached.fromCache)
        assertEquals(1, server.requestCount)

        // Prefetch page 2 in background then verify immediate cache hit
        repository.prefetchNextFeedPage(site.id, nextPage = 2, categoryId = "hot")
        val deadline = System.currentTimeMillis() + 3000L
        while (server.requestCount < 2 && System.currentTimeMillis() < deadline) {
            Thread.sleep(25)
        }
        Thread.sleep(60)
        val p2 = repository.feedPage(site.id, page = 2, categoryId = "hot", allowStaleWhileRevalidate = true)
        assertEquals(true, p2.fromCache)
        assertEquals("m2", p2.items.single().id)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun permanentRoutePreferencePersistsAcrossReadsAndRespectsCircuitAndEmbyBoundary() {
        val store = LocalDualTrackStore(context)
        assertEquals(null, store.preferredRouteName("tvbox:src_lc"))
        store.savePreferredRouteName("tvbox:src_lc", "中转")
        assertEquals("中转", store.preferredRouteName("tvbox:src_lc"))
        store.savePreferredRouteName("tvbox:src_lc", "直连")
        assertEquals("直连", store.preferredRouteName("tvbox:src_lc"))

        val direct = V1MediaRoute(
            routeId = "r1", sourceId = "src_lc", provider = "tvbox",
            name = "直连", shortName = "直连", protocol = "TVBox", quality = "自动",
            latencyMs = 0, circuit = "CLOSED", health = "good", isDefault = true,
            episodes = emptyList(),
        )
        val proxy = V1MediaRoute(
            routeId = "r2", sourceId = "src_lc", provider = "tvbox",
            name = "中转", shortName = "中转", protocol = "TVBox", quality = "自动",
            latencyMs = 0, circuit = "CLOSED", health = "good", isDefault = false,
            episodes = emptyList(),
        )
        val emby = V1MediaRoute(
            routeId = "r_emby", sourceId = "emby_1", provider = "emby",
            name = "中转", shortName = "中转", protocol = "Emby", quality = "4K",
            latencyMs = 0, circuit = "CLOSED", health = "excellent", isDefault = false,
            episodes = emptyList(),
        )

        // New movie with no per-item history picks permanently remembered "中转"
        assertEquals("r2", you.deepfuck.shortvideo.resolvePreferredRouteId(listOf(direct, proxy), null, "中转"))
        // Emby route is never overridden by TVBox permanent preference
        assertEquals("r1", you.deepfuck.shortvideo.resolvePreferredRouteId(listOf(direct, emby), null, "中转"))
        // If remembered route is open-circuit, falls back to healthy direct route
        assertEquals(
            "r1",
            you.deepfuck.shortvideo.resolvePreferredRouteId(listOf(direct, proxy.copy(circuit = "OPEN")), null, "中转"),
        )
    }
}
