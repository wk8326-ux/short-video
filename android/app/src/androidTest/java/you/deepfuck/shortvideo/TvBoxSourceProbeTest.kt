package you.deepfuck.shortvideo

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import you.deepfuck.shortvideo.data.TvBoxRepository
import you.deepfuck.shortvideo.data.TvBoxSite
import you.deepfuck.shortvideo.data.TvBoxSpiderRuntime

/** Explicit opt-in diagnostic for a caller-selected subscription; URLs stay in the private test file. */
@RunWith(AndroidJUnit4::class)
class TvBoxSourceProbeTest {
    @Test fun inspectSelectedMoviePlayback() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val configUrl = args.getString("sourceConfig")
        assumeTrue(configUrl != null)
        val key = requireNotNull(args.getString("sourceKey"))
        val query = args.getString("movieQuery") ?: "抓特务"
        val context = instrumentation.targetContext
        val report = JSONObject().put("sourceKey", key).put("query", query)
        val output = File(context.cacheDir, "tvbox-source-probe.json")
        fun checkpoint(stage: String) {
            report.put("stage", stage)
            output.writeText(report.toString(2))
            println("TVBOX_SOURCE_PROBE $stage")
        }
        val repository = TvBoxRepository(context)
        val runtime = TvBoxSpiderRuntime(context)
        val originalConfig = repository.config()
        val originalSettings = repository.settings()
        var activity: ActivityScenario<TvBoxActivity>? = null
        try {
            checkpoint("import")
            val site = repository.importConfig(requireNotNull(configUrl)).sites.first { it.key == key }
            val sources = repository.sites()
            sources.forEach { repository.setSourceEnabled(it.id, false) }
            activity = ActivityScenario.launch(TvBoxActivity::class.java)
            val calls = JSONObject()
            report.put("calls", calls)
            // Preserve empty/invalid responses too; a subscription may implement only one search overload.
            fun call(method: String, vararg parameters: Any): JSONObject? {
                checkpoint(method + "-" + parameters.size)
                val entry = JSONObject()
                calls.put(method + "-" + parameters.size, entry)
                return try {
                    val sessionMethod = runtime.javaClass.getDeclaredMethod("session", TvBoxSite::class.java)
                        .apply { isAccessible = true }
                    val session = sessionMethod.invoke(runtime, site)
                    val invoke = session.javaClass.getDeclaredMethod("call", String::class.java, Array<Any>::class.java)
                        .apply { isAccessible = true }
                    val raw = invoke.invoke(session, method, parameters) as String
                    entry.put("raw", raw)
                    checkpoint(method + "-returned")
                    runCatching { JSONObject(raw) }.getOrNull()
                } catch (error: Throwable) {
                    entry.put("error", error.toString()).put("stack", error.stackTraceToString())
                    checkpoint(method + "-failed")
                    null
                }
            }
            val home = call("homeContent", false)
            val recommendations = call("homeVideoContent")
            val search = call("searchContent", query, false, "1")
            val searchLegacy = call("searchContent", query, false)
            fun items(payload: JSONObject?) = payload?.optJSONArray("list")?.let { list ->
                (0 until list.length()).mapNotNull { list.optJSONObject(it) }
            }.orEmpty()
            val candidates = (items(search) + items(searchLegacy) + items(home) + items(recommendations)).toMutableList()
            var movie = candidates.firstOrNull { it.optString("vod_name").contains(query) }
            if (movie == null) {
                val categories = home?.optJSONArray("class") ?: JSONArray()
                for (index in 0 until minOf(categories.length(), 6)) {
                    val category = categories.getJSONObject(index).getString("type_id")
                    checkpoint("category-$index")
                    val raw = runtime.request(site, mapOf("t" to category, "pg" to "1"))
                    report.put("category-$index", raw)
                    val page = items(runCatching { JSONObject(raw) }.getOrNull())
                    candidates += page
                    movie = page.firstOrNull { it.optString("vod_name").contains(query) }
                    if (movie != null) break
                }
            }
            movie = movie ?: candidates.firstOrNull()
                ?: error("片源的首页、搜索和分类均未返回影片，原始响应已保存在探针文件")
            report.put("selectedMovie", movie)
            report.put("exactMovieMatched", movie.optString("vod_name").contains(query))
            checkpoint("detail")
            val detail = JSONObject(runtime.request(site, mapOf("ids" to movie.getString("vod_id"))))
            report.put("detail", detail)
            val record = detail.getJSONArray("list").getJSONObject(0)
            val flags = record.optString("vod_play_from").split("$$$")
            val lines = record.getString("vod_play_url").split("$$$")
            val results = JSONArray()
            report.put("players", results)
            lines.take(2).forEachIndexed { index, line ->
                checkpoint("player-$index")
                val token = line.substringBefore('#').substringAfter('$')
                val result = JSONObject().put("flag", flags.getOrElse(index) { "" })
                results.put(result)
                checkpoint("raw-player-$index")
                result.put("rawResponse", call("playerContent", flags.getOrElse(index) { "" }, token, emptyList<String>()))
                checkpoint("raw-player-$index-returned")
                try { result.put("response", runtime.player(site, flags.getOrElse(index) { "" }, token)) }
                catch (error: Throwable) {
                    result.put("error", error.toString())
                    result.put("stack", error.stackTraceToString())
                }
            }
            checkpoint("complete")
        } catch (error: Throwable) {
            report.put("error", error.toString()).put("stack", error.stackTraceToString())
            checkpoint("failed")
            throw error
        } finally {
            activity?.close()
            runtime.close()
            originalConfig?.let { you.deepfuck.shortvideo.data.TvBoxStore(context).saveConfig(it) }
            repository.saveSettings(originalSettings)
            repository.close()
        }
    }
}
