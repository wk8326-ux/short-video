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
}
