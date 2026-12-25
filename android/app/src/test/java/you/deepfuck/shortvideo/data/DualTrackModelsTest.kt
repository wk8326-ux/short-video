package you.deepfuck.shortvideo.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DualTrackModelsTest {
    @Test
    fun mediaDetailAndPlayInfoParseSnakeAndCamelFields() {
        val rawDetail = JSONObject(
            """
            {
              "id": "agg_abc123",
              "title": "沙丘2",
              "category": "电影",
              "year": 2024,
              "rating": 8.9,
              "quality_tag": "4K HDR",
              "episodes_count": 1,
              "duration": 9900,
              "poster_url": "/api/v1/media/image-proxy?url=https%3A%2F%2Fimg.test%2F1.jpg",
              "palette": ["#112233", "#223344", "#334455"],
              "source_badges": [{"provider": "alist", "label": "AList"}],
              "routes": [
                {
                  "route_id": "src-1:movie:1",
                  "source_id": "src-1",
                  "provider": "alist",
                  "name": "主站网盘 (4K HDR)",
                  "short_name": "主站网盘",
                  "protocol": "AList · 302 直链",
                  "quality": "4K HDR",
                  "latency": 22,
                  "circuit": "CLOSED",
                  "health": "excellent",
                  "is_default": true,
                  "episodes": [{"episode_id": "ep1", "num": 1, "name": "正片", "title": "正片", "duration": 9900}]
                }
              ]
            }
            """.trimIndent(),
        )
        val detail = V1MediaDetail.fromJson(rawDetail)
        assertEquals("agg_abc123", detail.item.id)
        assertEquals("4K HDR", detail.item.qualityTag)
        assertEquals(1, detail.routes.size)
        assertTrue(detail.routes.first().isAlistTrack)
        assertFalse(detail.routes.first().isOpenCircuit)

        val playInfo = V1PlayInfo.fromJson(
            JSONObject(
                """
                {
                  "item_id": "agg_abc123",
                  "route_id": "src-1:movie:1",
                  "source_id": "src-1",
                  "episode": 1,
                  "play_mode": "direct",
                  "media_url": "/api/videos/88/play",
                  "format": "mp4",
                  "playback_headers": {},
                  "fallback_chain": [{"route_id": "tv-1:tvbox:9", "name": "备用", "provider": "tvbox"}]
                }
                """.trimIndent(),
            ),
        )
        assertEquals("direct", playInfo.playMode)
        assertEquals("/api/videos/88/play", playInfo.mediaUrl)
        assertFalse(playInfo.isHls)
        assertEquals(1, playInfo.fallbackChain.size)
    }

    @Test
    fun tvboxExportJsonIsStrictlyRedacted() {
        val src = V1MediaSource(
            id = "tv-1",
            name = "主力 CMS",
            provider = "tvbox",
            protocol = "TVBox · CMS API",
            baseUrl = "https://cms.example.com/api.php/provide/vod",
            rootPath = "/",
            rootPaths = listOf("/"),
            section = "movie",
            anonymous = false,
            usernameConfigured = true,
            tokenConfigured = true,
            quality = "1080P",
            latencyMs = 85,
            circuitState = "CLOSED",
            failCount = 0,
            cooldownUntil = null,
            health = "good",
            enabled = true,
            videos = 0,
            bytes = 0L,
        )
        val json = JSONObject(src.toRedactedExportJson()).getJSONObject("source")
        assertEquals("", json.optString("token"))
        assertFalse(json.has("password"))
        assertEquals("主力 CMS", json.getString("name"))
    }

    @Test
    fun mediaSourceFromJsonPreservesLiveAndFeedLayouts() {
        val liveSrc = V1MediaSource.fromJson(
            JSONObject("""{"id":"tv-live","name":"SWAG 纯净直播","provider":"tvbox","layout":"live"}"""),
        )
        val feedSrc = V1MediaSource.fromJson(
            JSONObject("""{"id":"tv-feed","name":"短视频","provider":"tvbox","layout":"feed"}"""),
        )
        val defaultSrc = V1MediaSource.fromJson(
            JSONObject("""{"id":"tv-grid","name":"电影墙","provider":"tvbox","layout":"other"}"""),
        )
        assertEquals("live", liveSrc.layout)
        assertEquals("feed", feedSrc.layout)
        assertEquals("grid", defaultSrc.layout)
    }
}
