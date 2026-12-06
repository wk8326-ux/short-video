@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package you.deepfuck.shortvideo

import android.app.Application
import androidx.media3.common.Player
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import you.deepfuck.shortvideo.data.MovieItem
import you.deepfuck.shortvideo.data.TvBoxRepository

/** Uses caller-supplied subscriptions or test CMS fixtures, never our application backend. */
@RunWith(AndroidJUnit4::class)
class TvBoxDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as Application

    @Test
    fun bundledSourcesBrowseAndRenderVideoDirectly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicSites") == "true")
        val repository = TvBoxRepository(app)
        val onlySites = InstrumentationRegistry.getArguments().getString("siteKeys")?.split(',')
        val sites = repository.useBundledConfig().sites.filter { onlySites == null || it.key in onlySites }
        val failures = mutableListOf<String>()
        ActivityScenario.launch(TvBoxActivity::class.java).use { scenario ->
            lateinit var model: TvBoxMovieViewModel
            scenario.onActivity { model = ViewModelProvider(it)[TvBoxMovieViewModel::class.java] }
            await("initial sources") { model.state.value.sites.isNotEmpty() }
            sites.forEach { site ->
                try {
                    onMain { model.selectSource(site.id) }
                    await("${site.name} catalog", 45_000) {
                        val state = model.state.value.catalog
                        state.movieGroups.any { it.items.isNotEmpty() } || (!model.state.value.refreshing && state.movieError != null)
                    }
                    val state = model.state.value.catalog
                    val movie = state.movieGroups.firstOrNull { it.items.isNotEmpty() }?.items?.first()
                        ?: error(state.movieError ?: "Empty CMS catalog")
                    onMain { model.selectMovie(movie) }
                    await("${site.name} detail", 35_000) {
                        !model.state.value.catalog.movieDetailLoading
                    }
                    check(model.state.value.detail != null) { model.state.value.catalog.movieError ?: "Missing detail" }
                    onMain { model.play() }
                    await("${site.name} rendered frames", 90_000) {
                        onMain {
                            model.playback.refreshPosition()
                            val counters = model.playback.player.videoDecoderCounters
                            counters?.ensureUpdated()
                            (counters?.renderedOutputBufferCount ?: 0) > 10 && model.playback.player.currentPosition > 1_000
                        }
                    }
                    println("TVBOX_SMOKE ${site.name}: PASS categories=${state.movieGroups.size} total=${state.movieTotal} rendered=true")
                } catch (error: Throwable) {
                    val reason = "${site.name}: ${error.message}; CMS=${model.state.value.catalog.movieError}; player=${model.playback.snapshot.value.error}"
                    failures += reason
                    println("TVBOX_SMOKE FAIL $reason")
                } finally {
                    onMain { model.closeDetail() }
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** Opt in with sourceConfig and comma-separated sourceKeys; movieQuery selects a specific title. */
    @Test
    fun importedSubscriptionSourcesRenderVideo() {
        val args = InstrumentationRegistry.getArguments()
        val config = args.getString("sourceConfig")?.trim().orEmpty()
        val keys = args.getString("sourceKeys").orEmpty().split(',').map(String::trim).filter(String::isNotEmpty).distinct()
        assumeTrue("Requires explicit sourceConfig and sourceKeys", config.isNotEmpty() && keys.isNotEmpty())
        val query = args.getString("movieQuery")?.trim()?.takeIf(String::isNotEmpty)
        val failures = mutableListOf<String>()
        fun failure(key: String, stage: String, error: Throwable) {
            val reason = "source=${smokeText(key)} stage=$stage reason=${smokeText(error.message ?: error.javaClass.simpleName)}"
            failures += reason
            println("TVBOX_SUBSCRIPTION FAIL $reason")
        }
        val repository = TvBoxRepository(app)
        val originalSettings = repository.settings()
        val originalSites = repository.sites()
        try {
            val imported = repository.importConfig(config)
            println("TVBOX_SUBSCRIPTION import=PASS requested=${keys.size}")
            keys.forEach { key ->
                var stage = "source"
                try {
                    val matches = imported.sites.filter { it.key == key }
                    check(matches.size == 1) { "Expected exactly one imported source for this key; found ${matches.size}" }
                    val site = matches.single()
                    if (!site.enabled) repository.setSourceEnabled(site.id, true)
                    repository.saveSettings(originalSettings.copy(selectedSourceId = site.id))
                    // A fresh Activity/VM per source prevents earlier source generations from satisfying waits.
                    ActivityScenario.launch(TvBoxActivity::class.java).use { scenario ->
                        lateinit var model: TvBoxMovieViewModel
                        scenario.onActivity { model = ViewModelProvider(it)[TvBoxMovieViewModel::class.java] }
                        try {
                            stage = "category"
                            await("selected source categories", 180_000) {
                                val state = model.state.value
                                if (state.catalog.selectedMovieSourceId != site.id) return@await false
                                state.importError?.let { error(it) }
                                state.catalog.movieError?.let { error(it) }
                                // Empty early previews are not an empty catalog: wait for all sibling requests.
                                !state.refreshing && !state.catalog.movieLoading && !state.catalog.movieGroupsLoading &&
                                    state.totalCategories > 0 && state.completedCategories == state.totalCategories &&
                                    state.catalog.movieGroups.all { it.sourceId.startsWith("${site.id}/") }
                            }
                            onMain { model.selectSource(site.id) }
                            val groups = model.state.value.catalog.movieGroups
                            println("TVBOX_SUBSCRIPTION source=${smokeText(key)} category=PASS count=${groups.size} " +
                                "completed=${model.state.value.completedCategories} notice=${smokeText(model.state.value.notice)}")
                            val previews = groups.flatMap { it.items }.filter(::ordinarySmokeMovie)
                            var movie = if (query == null) previews.firstOrNull() else
                                previews.firstOrNull { it.title.equals(query, ignoreCase = true) }
                                    ?: previews.firstOrNull { it.title.contains(query, ignoreCase = true) }
                            // Previews hold only six entries; inspect full category first pages before giving up.
                            if (movie == null) {
                                for (group in groups) {
                                    onMain { model.openCategory(group.sourceId) }
                                    await("selected category page", 60_000) {
                                        val state = model.state.value.catalog
                                        state.selectedMovieSourceId == site.id && state.openMovieGroupId == group.sourceId &&
                                            !state.openMovieGroupLoading
                                    }
                                    val page = model.state.value.catalog
                                    if (page.openMovieGroupError != null) {
                                        println("TVBOX_SUBSCRIPTION source=${smokeText(key)} categoryPage=FAIL " +
                                            "category=${smokeText(group.name)} reason=${smokeText(page.openMovieGroupError)}")
                                        continue
                                    }
                                    val candidates = page.openMovieGroupItems.filter(::ordinarySmokeMovie)
                                    movie = if (query == null) candidates.firstOrNull() else
                                        candidates.firstOrNull { it.title.equals(query, ignoreCase = true) }
                                            ?: candidates.firstOrNull { it.title.contains(query, ignoreCase = true) }
                                    if (movie != null) break
                                }
                            }
                            val selected = movie ?: error(if (query == null) "No ordinary movie in category first pages" else
                                "Requested title not found in category first pages: ${smokeText(query)}")
                            println("TVBOX_SUBSCRIPTION source=${smokeText(key)} movie=${smokeText(selected.title)}")
                            stage = "detail"
                            onMain { model.selectMovie(selected) }
                            await("selected movie detail", 60_000) {
                                val state = model.state.value
                                state.catalog.movieError?.let { error(it) }
                                state.catalog.selectedMovieSourceId == site.id && !state.catalog.movieDetailLoading &&
                                    state.detail?.sourceId == site.id && state.detail?.movie?.id == selected.id
                            }
                            val detail = requireNotNull(model.state.value.detail)
                            check(detail.playLines.isNotEmpty()) { "Movie has no playback lines" }
                            println("TVBOX_SUBSCRIPTION source=${smokeText(key)} detail=PASS lines=${detail.playLines.size}")
                            val attempts = mutableListOf<String>()
                            var passed = false
                            for ((index, line) in detail.playLines.take(2).withIndex()) {
                                stage = "resolve"
                                try {
                                    val episode = line.episodes.firstOrNull() ?: error("Line has no first episode")
                                    onMain { model.stopPlayback(); model.playback.stop(); model.selectLine(index) }
                                    val previousCounters = onMain { model.playback.player.videoDecoderCounters }
                                    val previousFrames = onMain {
                                        previousCounters?.ensureUpdated()
                                        previousCounters?.renderedOutputBufferCount ?: 0
                                    }
                                    onMain { model.playEpisode(0) }
                                    await("first episode resolved", 60_000) {
                                        val state = model.state.value
                                        state.catalog.movieError?.let { error(it) }
                                        !state.playbackResolving && state.playing && state.selectedLine == index &&
                                            state.catalog.nowPlaying?.id == episode.id
                                    }
                                    println("TVBOX_SUBSCRIPTION source=${smokeText(key)} line=${index + 1} resolve=PASS")
                                    stage = "player"
                                    await("new episode decoder frames and time", 90_000) {
                                        onMain {
                                            val player = model.playback.player
                                            player.playerError?.let { error(it.errorCodeName) }
                                            model.playback.snapshot.value.error?.let { error(it) }
                                            val counters = player.videoDecoderCounters
                                            counters?.ensureUpdated()
                                            val frames = (counters?.renderedOutputBufferCount ?: 0) -
                                                if (counters === previousCounters) previousFrames else 0
                                            model.state.value.catalog.nowPlaying?.id == episode.id &&
                                                player.currentMediaItem?.mediaId == episode.id.toString() &&
                                                frames > 10 && player.currentPosition > 1_000 && player.isPlaying
                                        }
                                    }
                                    stage = "seek"
                                    assertSmokeSeek(model, episode.id)
                                    passed = true
                                    println("TVBOX_SUBSCRIPTION source=${smokeText(key)} line=${index + 1} " +
                                        "PASS renderedFrames>10 positionMs>1000 seek=true")
                                    break
                                } catch (error: Throwable) {
                                    val reason = "line=${index + 1} stage=$stage reason=${smokeText(error.message ?: error.javaClass.simpleName)}"
                                    attempts += reason
                                    println("TVBOX_SUBSCRIPTION source=${smokeText(key)} attempt=FAIL $reason")
                                } finally {
                                    onMain { model.stopPlayback(); model.playback.stop() }
                                }
                            }
                            stage = "playback"
                            check(passed) { attempts.joinToString("; ") }
                        } finally {
                            onMain { model.closeDetail(); model.closeCategory(); model.playback.stop() }
                        }
                    }
                } catch (error: Throwable) {
                    failure(key, stage, error)
                }
            }
        } catch (error: Throwable) {
            failure("subscription", "import", error)
        } finally {
            // Keep imported additions for the caller's external backup/restore; restore prior user choices.
            originalSites.forEachIndexed { index, site ->
                try {
                    val current = repository.sites().indexOfFirst { it.id == site.id }
                    if (current >= 0) {
                        repository.setSourceEnabled(site.id, site.enabled)
                        repository.moveSource(site.id, index - current)
                    }
                } catch (error: Throwable) {
                    failure(site.key, "restore-source", error)
                }
            }
            try { repository.saveSettings(originalSettings) }
            catch (error: Throwable) { failure("settings", "restore", error) }
            finally { repository.close() }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private fun ordinarySmokeMovie(movie: MovieItem): Boolean {
        val remoteId = movie.tvBoxRef?.remoteId ?: movie.path
        // All local TVBox movie IDs are negative hashes; filter the source's original vod_id instead.
        return (remoteId?.toLongOrNull() ?: 0L) >= 0 && movie.title.isNotBlank() &&
            !Regex("广告|推广|公告|加群|交流群|发布页|防失联|备用网址|永久地址|下载.*(?:APP|客户端)", RegexOption.IGNORE_CASE)
                .containsMatchIn(movie.title)
    }

    private fun smokeText(value: String?): String = value.orEmpty()
        .replace(Regex("(?i)(?:[a-z][a-z0-9+.-]*://|https?%3a%2f%2f|//)[^\\s<>\\\"']+"), "[URL]")
        .replace(Regex("[\\r\\n\\t]+"), " ").take(600)

    private fun assertSmokeSeek(model: TvBoxMovieViewModel, episodeId: Long) {
        var seekObserved = false
        val target = onMain {
            val player = model.playback.player
            check(player.isCurrentMediaItemSeekable) { "Video is not seekable" }
            val position = player.currentPosition
            val target = if (player.duration > 0 && player.duration - position < 7_000) (position - 5_000).coerceAtLeast(0)
                else position + 5_000
            check(kotlin.math.abs(target - position) >= 1_000) { "Video too short for a meaningful seek" }
            target
        }
        val before = onMain { model.playback.player.videoDecoderCounters }
        val framesBefore = onMain { before?.ensureUpdated(); before?.renderedOutputBufferCount ?: 0 }
        val listener = object : Player.Listener {
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK && newPosition.mediaItem?.mediaId == episodeId.toString() &&
                    kotlin.math.abs(newPosition.positionMs - target) < 1_000) seekObserved = true
            }
        }
        try {
            onMain { model.playback.player.addListener(listener); model.playback.seekTo(target) }
            await("seek acknowledged and decoder resumed", 35_000) {
                onMain {
                    val player = model.playback.player
                    player.playerError?.let { error(it.errorCodeName) }
                    val counters = player.videoDecoderCounters
                    counters?.ensureUpdated()
                    val frames = (counters?.renderedOutputBufferCount ?: 0) - if (counters === before) framesBefore else 0
                    seekObserved && player.currentMediaItem?.mediaId == episodeId.toString() && player.isPlaying &&
                        player.currentPosition >= target + 250 && player.currentPosition < target + 5_000 && frames > 10
                }
            }
        } finally {
            onMain { model.playback.player.removeListener(listener) }
        }
    }

    @Test fun javaScriptSpiderBrowsesSearchesAndPlays() = exerciseFixture("js")
    @Test fun dexJarSpiderBrowsesSearchesAndPlays() = exerciseFixture("jar")
    @Test fun javaScriptProxyPlaylistPlays() = exerciseFixture("js-proxy")
    @Test fun javaScriptWebSnifferFindsAndPlaysMedia() = exerciseFixture("js-sniff")
    @Test fun dexJarLocalProxyPlaylistPlays() = exerciseFixture("jar-proxy")
    @Test fun dexJarStaticProxyPlaylistPlays() = exerciseFixture("jar-static-proxy")
    @Test fun globalJavaScriptSpiderPlays() = exerciseFixture("global-js")
    @Test fun drpyRuntimeLoadsRelativeRuleAndPlays() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("drpy") == "true")
        exerciseFixture("drpy")
    }
    @Test fun importBrowseDecodeSeekFavoriteAndClearCacheWithoutBackend() = exerciseFixture("cms")

    private fun exerciseFixture(kind: String) {
        val url = InstrumentationRegistry.getArguments().getString("cmsConfig")
            ?: "http://127.0.0.1:18765/config.json"
        val repository = TvBoxRepository(app)
        val original = repository.config()
        val fixtureUrl = if (kind == "cms") url else url.substringBeforeLast('/') + "/$kind-config.json"
        repository.sites().forEach { repository.removeSource(it.id) }
        val selected = repository.importConfig(fixtureUrl).sites.single()
        repository.saveSettings(repository.settings().copy(selectedSourceId = selected.id))
        try {
            val search = repository.search(selected.id, "test")
            assertEquals(1, search.items.size)
            assertEquals(selected.id, search.sourceId)
            ActivityScenario.launch(TvBoxActivity::class.java).use { scenario ->
                lateinit var model: TvBoxMovieViewModel
                scenario.onActivity { model = ViewModelProvider(it)[TvBoxMovieViewModel::class.java] }
                await("category preview") {
                    model.state.value.catalog.movieGroups.any { it.items.isNotEmpty() }
                }
                if (kind != "drpy") assertEquals(1, model.state.value.catalog.movieTotal)
                assertEquals(1, model.state.value.catalog.movieSources.single().libraryCount)
                val movie = model.state.value.catalog.movieGroups.first().items.first()
                onMain { model.selectMovie(movie) }
                await("fresh detail") {
                    model.state.value.catalog.movieError?.let { throw AssertionError("Detail failed: $it") }
                    model.state.value.detail != null
                }
                assertTrue(model.state.value.detail!!.playLines.single().episodes.isNotEmpty())
                onMain { model.play() }
                if (kind == "jar-static-proxy") assertStaticProxyRequests(model)
                await("rendered HLS frames", 35_000) {
                    onMain {
                        model.playback.refreshPosition()
                        val counters = model.playback.player.videoDecoderCounters
                        counters?.ensureUpdated()
                        (counters?.renderedOutputBufferCount ?: 0) > 10 &&
                            model.playback.snapshot.value.positionMs > 1_000
                    }
                }
                onMain { model.playback.pause() }
                await("paused player") { onMain { !model.playback.player.isPlaying && !model.playback.player.playWhenReady } }
                Thread.sleep(150)
                val pausedAt = onMain { model.playback.player.currentPosition }
                Thread.sleep(350)
                assertTrue(kotlin.math.abs(onMain { model.playback.player.currentPosition } - pausedAt) < 200)
                onMain { model.playback.seekTo(6_000); model.playback.togglePlayback() }
                await("seeked playback") {
                    onMain { model.playback.player.currentPosition > 6_500 && model.playback.player.isPlaying }
                }
                if (model.state.value.detail!!.movie.favorite) {
                    onMain { model.toggleFavorite(model.state.value.detail!!.movie) }
                    await("reset fixture favorite") {
                        !model.state.value.detail!!.movie.favorite && repository.favorites().none { it.id == movie.id }
                    }
                }
                onMain { model.toggleFavorite(model.state.value.detail!!.movie) }
                await("saved favorite") {
                    model.state.value.detail!!.movie.favorite && repository.favorites().any { it.id == movie.id }
                }
                onMain { model.stopPlayback() }
                await("saved progress") { (repository.progress(movie.id)?.positionMs ?: 0) > 6_000 }
                onMain { model.clearCache() }
                await("cleared and reloaded cache") { !model.state.value.importing && !model.state.value.refreshing }
                assertTrue(repository.favorites().any { it.id == movie.id })
                assertTrue((repository.progress(movie.id)?.positionMs ?: 0) > 6_000)
                if (kind != "drpy") assertEquals(1, model.state.value.catalog.movieTotal)
                val before = repository.config()
                onMain { model.importConfig("{broken") }
                await("invalid import feedback") { model.state.value.importError != null }
                assertEquals(before, repository.config())
                println("TVBOX_TYPE3 $kind PASS browse=true search=true detail=true rendered=true seek=true progress=true")
            }
        } finally {
            repository.close()
            if (original?.origin == "asset:tvbox.json") repository.useBundledConfig()
        }
    }

    private fun assertStaticProxyRequests(model: TvBoxMovieViewModel) {
        await("static proxy resolved") {
            model.state.value.catalog.movieError?.let { throw AssertionError("Static proxy resolve failed: $it") }
            model.state.value.playing && !model.state.value.playbackResolving
        }
        val entry = requireNotNull(model.state.value.catalog.nowPlaying)
        assertTrue("proxy:// must become a local HTTP URL", entry.playUrl.startsWith("http://127.0.0.1:"))
        assertTrue(entry.playUrl.contains("/proxy?do=playlist&"))
        assertTrue("nested signature must stay encoded", entry.playUrl.contains("signature%3Da%252Bb%252Fc%253D%26part%3D1"))
        val client = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build()
        try {
            val request = Request.Builder().url(entry.playUrl).apply {
                entry.requestHeaders.forEach { (name, value) -> header(name, value) }
            }
            client.newCall(request.head().build()).execute().use { response ->
                assertEquals(200, response.code)
                assertEquals("application/vnd.apple.mpegurl", response.header("Content-Type"))
                assertEquals("static", response.header("X-TVBox-Proxy"))
                assertEquals("", response.body?.string().orEmpty())
            }
            client.newCall(request.get().build()).execute().use { response ->
                assertEquals(200, response.code)
                assertEquals("static", response.header("X-TVBox-Proxy"))
                val playlist = response.body?.string().orEmpty()
                assertTrue("proxy must return the generated HLS playlist", playlist.startsWith("#EXTM3U"))
                assertTrue("segments must point to the local protected media", playlist.contains("/protected/sample-0.ts"))
                assertFalse("relative segments cannot use the proxy route as a base", Regex("(?m)^sample-\\d+\\.ts$").containsMatchIn(playlist))
            }
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    private fun await(description: String, timeout: Long = 20_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(100)
        }
        throw AssertionError("Timed out: $description")
    }

    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return result!!.getOrThrow()
    }
}
