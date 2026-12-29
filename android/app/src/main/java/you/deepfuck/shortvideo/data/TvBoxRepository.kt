package you.deepfuck.shortvideo.data

import android.content.Context
import android.text.Html
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import you.deepfuck.shortvideo.logging.PlaybackErrorReporter
import you.deepfuck.shortvideo.media.Ipv4PreferredDns

internal fun defaultTvBoxHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .dns(Ipv4PreferredDns())
    .connectionPool(ConnectionPool(16, 3, TimeUnit.MINUTES))
    .dispatcher(
        Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 8
        },
    )
    .connectTimeout(8, TimeUnit.SECONDS)
    .readTimeout(14, TimeUnit.SECONDS)
    .callTimeout(20, TimeUnit.SECONDS)
    .build()

/** Blocking, standalone CMS client. Call network methods from an IO dispatcher. */
class TvBoxRepository(
    context: Context,
    private val client: OkHttpClient = defaultTvBoxHttpClient(),
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val spiders: TvBoxSpiderTransport = TvBoxSpiderRuntime(context),
) {
    private val store = TvBoxStore(context)
    private val appContext = context.applicationContext
    private val errorReporter = PlaybackErrorReporter.get(appContext)
    private val movieSources = ConcurrentHashMap<Long, String>()
    private val pendingCalls = ConcurrentHashMap.newKeySet<Call>()
    private val requestGeneration = AtomicLong(0L)
    private val inFlightRequests = ConcurrentHashMap<String, CompletableFuture<Payload>>()
    private val feedPrefetchCache = ConcurrentHashMap<String, Pair<Long, TvBoxFeedPage>>()
    private val revalidatingKeys = ConcurrentHashMap.newKeySet<String>()
    private val revalidateThreadId = AtomicInteger(1)
    private val revalidateExecutor: ExecutorService = Executors.newFixedThreadPool(
        3,
        ThreadFactory { runnable ->
            Thread(runnable, "tvbox-swr-${revalidateThreadId.getAndIncrement()}").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY - 1
            }
        },
    )

    init {
        if (store.config() == null) {
            val bundled = bundledText()
            bundled?.let { store.saveConfig(TvBoxConfigCodec.decode(it, "asset:tvbox.json")) }
        }
    }

    fun config(): TvBoxConfig? = store.config()

    /** Validate first, then atomically add/update compatible sites without removing existing ones. */
    fun importConfig(input: String): TvBoxConfig {
        val text = input.trim()
        val url = text.toHttpUrlOrNull()
        val requestEpoch = requestGeneration.get()
        val payload = if (url != null) download(url.toString(), TvBoxConfigCodec.MAX_CONFIG_CHARS, requestEpoch) else text
        ensureRequestCurrent(requestEpoch)
        val parsed = decodeWithMultiRepoFallback(payload, url?.toString(), requestEpoch, depth = 0)
        ensureRequestCurrent(requestEpoch)
        return if (url != null) {
            val canonicalUrl = url.toString()
            val syncedAt = nowMs()
            store.updateConfig { previous ->
                TvBoxConfigCodec.syncSubscription(
                    previous = previous,
                    incoming = parsed,
                    subscriptionUrl = canonicalUrl,
                    syncedAtMs = syncedAt,
                    restoreRemoved = true,
                ).first
            }
        } else {
            store.updateConfig { previous -> TvBoxConfigCodec.merge(previous, parsed) }
        }
    }

    fun sites(): List<TvBoxSite> = config()?.sites.orEmpty()

    fun subscriptions(): List<TvBoxSubscription> {
        val cfg = config() ?: return emptyList()
        return TvBoxConfigCodec.mergeSubscriptions(cfg.subscriptions, emptyList(), cfg.origins, cfg.sites)
    }

    fun useBundledConfig(): TvBoxConfig {
        val text = bundledText() ?: throw TvBoxConfigException("应用未包含默认 tvbox.json 配置")
        return TvBoxConfigCodec.decode(text, "asset:tvbox.json").also(store::saveConfig)
    }

    fun refreshSubscription(
        url: String,
        restoreRemoved: Boolean = false,
    ): Pair<TvBoxConfig, TvBoxSubscriptionSyncSummary> {
        val parsedUrl = url.trim().toHttpUrlOrNull()
            ?: throw TvBoxConfigException("无效的订阅地址：$url")
        val canonicalUrl = parsedUrl.toString()
        val requestEpoch = requestGeneration.get()
        val payload = download(canonicalUrl, TvBoxConfigCodec.MAX_CONFIG_CHARS, requestEpoch)
        ensureRequestCurrent(requestEpoch)
        val parsed = decodeWithMultiRepoFallback(payload, canonicalUrl, requestEpoch, depth = 0)
        ensureRequestCurrent(requestEpoch)
        val syncedAt = nowMs()
        var summary = TvBoxSubscriptionSyncSummary()
        val updated = store.updateConfig { current ->
            val (next, diff) = TvBoxConfigCodec.syncSubscription(
                previous = current,
                incoming = parsed,
                subscriptionUrl = canonicalUrl,
                syncedAtMs = syncedAt,
                restoreRemoved = restoreRemoved,
            )
            summary = diff
            next
        }
        val affectedIds = updated.sites.filter { it.origin == canonicalUrl }.map { it.id }
        if (affectedIds.isNotEmpty()) store.clearCategoriesCache(affectedIds)
        return updated to summary
    }

    fun refreshAllSubscriptions(
        restoreRemoved: Boolean = false,
    ): Pair<TvBoxConfig, TvBoxSubscriptionSyncSummary> {
        val urls = subscriptions().map { it.url }
        if (urls.isEmpty()) {
            throw TvBoxConfigException("暂无已保存的订阅链接，请先通过 URL 导入 TVBox 配置")
        }
        val requestEpoch = requestGeneration.get()
        val parsedByUrl = linkedMapOf<String, TvBoxConfig>()
        val failedUrls = mutableListOf<String>()
        var firstError: Throwable? = null
        urls.forEach { subUrl ->
            ensureRequestCurrent(requestEpoch)
            runCatching {
                val payload = download(subUrl, TvBoxConfigCodec.MAX_CONFIG_CHARS, requestEpoch)
                ensureRequestCurrent(requestEpoch)
                decodeWithMultiRepoFallback(payload, subUrl, requestEpoch, depth = 0)
            }.onSuccess { parsed ->
                parsedByUrl[subUrl] = parsed
            }.onFailure { err ->
                if (err is CancellationException) throw err
                failedUrls += subUrl
                if (firstError == null) firstError = err
            }
        }
        if (parsedByUrl.isEmpty()) {
            throw firstError ?: TvBoxConfigException("订阅刷新失败，请检查网络连接")
        }
        ensureRequestCurrent(requestEpoch)
        val syncedAt = nowMs()
        var totalAdded = 0
        var totalUpdated = 0
        var totalRemoved = 0
        val updated = store.updateConfig { current ->
            var state = current
            parsedByUrl.forEach { (subUrl, parsed) ->
                val (next, diff) = TvBoxConfigCodec.syncSubscription(
                    previous = state,
                    incoming = parsed,
                    subscriptionUrl = subUrl,
                    syncedAtMs = syncedAt,
                    restoreRemoved = restoreRemoved,
                )
                state = next
                totalAdded += diff.added
                totalUpdated += diff.updated
                totalRemoved += diff.removed
            }
            state
        }
        store.clearCategoriesCache(null)
        return updated to TvBoxSubscriptionSyncSummary(
            subscriptionCount = parsedByUrl.size,
            added = totalAdded,
            updated = totalUpdated,
            removed = totalRemoved,
            failedUrls = failedUrls,
        )
    }

    fun removeSubscription(url: String, removeSites: Boolean = false): TvBoxConfig {
        val target = url.trim()
        return store.updateConfig { current ->
            val nextSites = if (removeSites) {
                current.sites.filterNot { it.origin == target }
            } else {
                current.sites.map { site ->
                    if (site.origin == target) site.copy(origin = null) else site
                }
            }
            val nextOrigins = current.origins.filterNot { it == target }
            val nextSubs = current.subscriptions
                .filterNot { it.url == target }
                .map { sub -> sub.copy(siteCount = nextSites.count { it.origin == sub.url }) }
            current.copy(
                sites = nextSites,
                origin = if (current.origin == target) nextOrigins.lastOrNull() else current.origin,
                origins = nextOrigins,
                subscriptions = nextSubs,
            )
        }
    }

    fun refreshConfig(): TvBoxConfig {
        val previous = config() ?: throw TvBoxConfigException("文本配置没有订阅地址，请重新导入或恢复默认配置")
        val origins = previous.origins.ifEmpty { listOfNotNull(previous.origin) }
        if (origins.isEmpty()) throw TvBoxConfigException("文本配置没有订阅地址，请重新导入或恢复默认配置")
        val requestEpoch = requestGeneration.get()
        val refreshed = origins.map { origin ->
            val text = if (origin == "asset:tvbox.json") {
                bundledText() ?: throw TvBoxConfigException("应用未包含默认 tvbox.json 配置")
            } else {
                download(origin, TvBoxConfigCodec.MAX_CONFIG_CHARS, requestEpoch)
            }
            ensureRequestCurrent(requestEpoch)
            origin to if (origin == "asset:tvbox.json") {
                TvBoxConfigCodec.decode(text, origin)
            } else {
                decodeWithMultiRepoFallback(text, origin, requestEpoch, depth = 0)
            }
        }
        ensureRequestCurrent(requestEpoch)
        val syncedAt = nowMs()
        return store.updateConfig { current ->
            refreshed.fold(current) { merged, (origin, next) ->
                if (TvBoxConfigCodec.isHttpSubscriptionOrigin(origin)) {
                    TvBoxConfigCodec.syncSubscription(
                        previous = merged,
                        incoming = next,
                        subscriptionUrl = origin,
                        syncedAtMs = syncedAt,
                        restoreRemoved = false,
                    ).first
                } else {
                    TvBoxConfigCodec.merge(merged, next, restoreRemoved = false)
                }
            }
        }
    }

    fun removeSource(id: String) {
        store.updateConfig { config -> config.copy(
            sites = config.sites.filterNot { source -> source.id == id },
            removedSites = (config.removedSites + config.sites.filter { it.id == id }
                .map(TvBoxConfigCodec::fingerprint)).distinct(),
        ) }
    }

    fun setSourceEnabled(id: String, enabled: Boolean) {
        store.updateConfig { it.copy(sites = it.sites.map { source -> if (source.id == id) source.copy(enabled = enabled) else source }) }
    }

    /** Create or update a single CMS type-1 site locally without dropping existing sites. */
    fun upsertCmsSite(
        existingId: String?,
        name: String,
        api: String,
        enabled: Boolean = true,
        layout: String? = null,
    ): TvBoxSite {
        val cleanName = name.trim().ifBlank { "未命名源" }
        val cleanApi = api.trim()
        val parsedUrl = cleanApi.toHttpUrlOrNull()
            ?: throw TvBoxConfigException("请输入有效的 HTTP(S) 接口地址")
        if (parsedUrl.username.isNotEmpty() || parsedUrl.password.isNotEmpty()) {
            throw TvBoxConfigException("TVBox 地址不能包含账号密码")
        }
        val canonicalApi = parsedUrl.newBuilder().fragment(null).build().toString()
        val normalizedLayout = layout?.let(TvBoxConfigCodec::normalizeLayout)
        var savedSite: TvBoxSite? = null
        store.updateConfig { config ->
            val existing = existingId?.let { id -> config.sites.firstOrNull { it.id == id } }
            if (existing != null) {
                val updated = existing.copy(
                    name = cleanName,
                    api = if (existing.type == 3 && existing.api.startsWith("csp_")) existing.api else canonicalApi,
                    enabled = enabled,
                    layout = normalizedLayout ?: existing.layout,
                )
                savedSite = updated
                config.copy(
                    sites = config.sites.map { site -> if (site.id == existing.id) updated else site },
                )
            } else {
                val keyBase = cleanName.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
                    .ifBlank { "cms" }
                val key = "${keyBase}_${tvBoxDigest(canonicalApi).take(6)}"
                val decoded = TvBoxConfigCodec.decode(
                    JSONObject().put(
                        "sites",
                        JSONArray().put(
                            JSONObject()
                                .put("key", key)
                                .put("name", cleanName)
                                .put("type", 1)
                                .put("api", canonicalApi)
                                .put("searchable", 1)
                                .put("enabled", enabled)
                                .put("layout", normalizedLayout ?: "grid"),
                        ),
                    ).toString(),
                    origin = "local:manual",
                )
                val nextSite = decoded.sites.first()
                savedSite = nextSite
                TvBoxConfigCodec.merge(config, decoded, restoreRemoved = true).let { merged ->
                    merged.copy(
                        sites = merged.sites.map { site ->
                            if (site.id == nextSite.id || TvBoxConfigCodec.fingerprint(site) == TvBoxConfigCodec.fingerprint(nextSite)) {
                                savedSite = site.copy(
                                    name = cleanName,
                                    api = canonicalApi,
                                    enabled = enabled,
                                    layout = normalizedLayout ?: site.layout,
                                )
                                savedSite!!
                            } else {
                                site
                            }
                        },
                    )
                }
            }
        }
        return savedSite ?: throw TvBoxConfigException("保存 TVBox 片源失败")
    }

    /** Export bundled-format redacted TVBox JSON containing one site or all sites. */
    fun exportTvBoxJson(siteId: String? = null): String {
        val targetSites = if (siteId == null) sites() else sites().filter { it.id == siteId }
        return JSONObject()
            .put(
                "sites",
                JSONArray().apply {
                    targetSites.forEach { site ->
                        put(
                            JSONObject()
                                .put("key", site.key)
                                .put("name", site.name)
                                .put("type", site.type)
                                .put("api", site.api)
                                .put("searchable", if (site.searchable) 1 else 0)
                                .put("enabled", site.enabled)
                                .apply {
                                    if (!site.spider.isNullOrBlank()) put("spider", site.spider)
                                    if (site.ext.isNotBlank()) put("ext", site.ext)
                                    if (site.layout == "feed" || site.layout == "live") put("layout", site.layout)
                                },
                        )
                    }
                },
            )
            .toString(2)
    }

    fun disabledSourceIds(): Set<String> = sites().filterNot { it.enabled }.map { it.id }.toSet()

    fun moveSource(id: String, delta: Int) {
        store.updateConfig { config ->
            val sources = config.sites.toMutableList()
            val index = sources.indexOfFirst { it.id == id }
            if (index >= 0) {
                val target = (index.toLong() + delta).coerceIn(0L, sources.lastIndex.toLong()).toInt()
                sources.add(target, sources.removeAt(index))
            }
            config.copy(sites = sources)
        }
    }

    /** In-flight requests cannot repopulate caches belonging to an earlier generation. */
    fun clearCache() {
        revalidatingKeys.clear()
        feedPrefetchCache.clear()
        spiders.clearCache()
        store.clearCache()
        movieSources.clear()
    }

    /** Cancels this repository's active requests while preserving cached pages and local state. */
    fun cancelPendingRequests() {
        requestGeneration.incrementAndGet()
        revalidatingKeys.clear()
        pendingCalls.toList().forEach(Call::cancel)
        spiders.cancel()
    }

    fun close() {
        cancelPendingRequests()
        runCatching { revalidateExecutor.shutdownNow() }
        spiders.close()
    }

    /** No requests: counts are -1 until an unfiltered CMS catalog response supplies a total. */
    fun sourceSummaries(): List<MovieSource> = sites().filter { it.enabled }.map { summary(it, store.state(it.id)) }

    /** One request only; category previews are fetched independently with [categoryPage]. */
    fun catalog(sourceId: String, forceRefresh: Boolean = false): TvBoxCatalog {
        val site = site(sourceId)
        val response = request(site, mapOf("ac" to "list", "pg" to "1"), forceRefresh) { value ->
            requireArray(value, "class")
        }
        val categories = parseCategories(response.value)
        val total = count(response.value, "total")
        store.updateResponseState(sourceId, response.url, response.generation, response.ticket) { state ->
            state.put("categories", response.value.getJSONArray("class"))
            state.put("categoriesSavedAt", nowMs())
            if (total >= 0) state.put("total", total)
        }
        val page = parsePage(site, null, 1, response)
        return TvBoxCatalog(summary(site, store.state(sourceId)), categories, page)
    }

    fun invalidateCategoriesCache(sourceId: String? = null) {
        store.clearCategoriesCache(sourceId?.let(::listOf))
    }

    fun categories(sourceId: String, forceRefresh: Boolean = false): List<TvBoxCategory> {
        val siteId = site(sourceId).id
        val state = store.state(siteId)
        val hasCached = state.has("categories")
        val savedAt = state.optLong("categoriesSavedAt", 0L)
        val isFresh = hasCached && savedAt > 0L && (nowMs() - savedAt) in 0L..CATEGORIES_TTL_MS
        if (!forceRefresh && isFresh) {
            return parseCategories(JSONObject().put("class", state.getJSONArray("categories")))
        }
        return try {
            catalog(sourceId, forceRefresh = true).categories
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (hasCached) {
                parseCategories(JSONObject().put("class", state.getJSONArray("categories")))
            } else {
                throw error
            }
        }
    }

    /**
     * Direct short-video feed loader for sites marked with `layout == "feed"`.
     * Sends `GET {api}?pg={page}&t={categoryId}&wd={query}&shuffle={shuffle}` directly without
     * hitting `ids=` detail or `play=` resolution endpoints.
     * Supports SWR caching for deterministic category/page views and short-lived prefetch hits for shuffle paging.
     */
    fun feedPage(
        sourceId: String,
        page: Int = 1,
        categoryId: String = "",
        query: String = "",
        shuffle: String = "",
        forceRefresh: Boolean = false,
        allowStaleWhileRevalidate: Boolean = false,
    ): TvBoxFeedPage {
        val safePage = page.coerceAtLeast(1)
        val site = site(sourceId)
        val cleanCat = categoryId.trim()
        val cleanQuery = query.trim()
        val cleanShuffle = shuffle.trim()
        val url = site.api.toHttpUrl().newBuilder().apply {
            listOf("ac", "pg", "t", "wd", "ids", "shuffle").forEach(::removeAllQueryParameters)
            addQueryParameter("pg", safePage.toString())
            cleanCat.takeIf { it.isNotEmpty() }?.let { addQueryParameter("t", it) }
            cleanQuery.takeIf { it.isNotEmpty() }?.let { addQueryParameter("wd", it) }
            cleanShuffle.takeIf { it.isNotEmpty() }?.let { addQueryParameter("shuffle", it) }
        }.build().toString()

        val prefetchKey = "${site.id}|$url"
        if (!forceRefresh && TvBoxCachePolicy.ENHANCED_CACHE_ENABLED) {
            val prefetched = feedPrefetchCache.remove(prefetchKey)
            if (prefetched != null && (nowMs() - prefetched.first) in 0L..FEED_PREFETCH_TTL_MS) {
                return prefetched.second.copy(fromCache = true)
            }
        }

        val canUseDiskCache = TvBoxCachePolicy.ENHANCED_CACHE_ENABLED &&
            cleanQuery.isEmpty() &&
            cleanShuffle.isEmpty()
        if (canUseDiskCache) {
            val requestEpoch = requestGeneration.get()
            val generation = store.generation()
            val cached = store.cached(site.id, url)
            val cachedValue = cached?.optJSONObject("payload")
            val age = nowMs() - (cached?.optLong("savedAt") ?: 0L)
            if (!forceRefresh && cachedValue != null && age in 0..CACHE_FRESH_MS) {
                return parseFeedPageRoot(site, safePage, cachedValue, fromCache = true)
            }
            if (allowStaleWhileRevalidate && !forceRefresh && cachedValue != null && age in (CACHE_FRESH_MS + 1)..CACHE_STALE_MS) {
                scheduleFeedRevalidate(site, url, requestEpoch, generation, cached?.optLong("ticket") ?: 0L)
                return parseFeedPageRoot(site, safePage, cachedValue, fromCache = true)
            }
        }

        val requestEpoch = requestGeneration.get()
        val generation = store.generation()
        val raw = download(url, MAX_RESPONSE_CHARS, requestEpoch)
        ensureRequestCurrent(requestEpoch)
        val root = try {
            JSONObject(raw.trim().removePrefix("\uFEFF"))
        } catch (error: Exception) {
            throw TvBoxProtocolException("短视频流响应不是有效 JSON", error)
        }
        val parsed = parseFeedPageRoot(site, safePage, root, fromCache = false)
        // Only persist deterministic non-shuffle pages into disk SWR cache so random feeds stay fresh.
        if (canUseDiskCache && parsed.shuffle.isEmpty() && parsed.items.isNotEmpty()) {
            val ticket = store.beginResponse(site.id, url, generation, 0L)
            if (ticket != null) {
                store.cache(site.id, url, root, nowMs(), generation, ticket)
            }
        }
        return parsed
    }

    fun prefetchNextFeedPage(
        sourceId: String,
        nextPage: Int,
        categoryId: String = "",
        query: String = "",
        shuffle: String = "",
    ) {
        if (!TvBoxCachePolicy.ENHANCED_CACHE_ENABLED || nextPage < 2) return
        if (revalidateExecutor.isShutdown) return
        val site = runCatching { site(sourceId) }.getOrNull() ?: return
        val cleanCat = categoryId.trim()
        val cleanQuery = query.trim()
        val cleanShuffle = shuffle.trim()
        val url = site.api.toHttpUrl().newBuilder().apply {
            listOf("ac", "pg", "t", "wd", "ids", "shuffle").forEach(::removeAllQueryParameters)
            addQueryParameter("pg", nextPage.toString())
            cleanCat.takeIf { it.isNotEmpty() }?.let { addQueryParameter("t", it) }
            cleanQuery.takeIf { it.isNotEmpty() }?.let { addQueryParameter("wd", it) }
            cleanShuffle.takeIf { it.isNotEmpty() }?.let { addQueryParameter("shuffle", it) }
        }.build().toString()
        val prefetchKey = "${site.id}|$url"
        val existing = feedPrefetchCache[prefetchKey]
        if (existing != null && (nowMs() - existing.first) in 0L..FEED_PREFETCH_TTL_MS) return
        if (!revalidatingKeys.add("feed-pre:$prefetchKey")) return
        val epoch = requestGeneration.get()
        runCatching {
            revalidateExecutor.execute {
                try {
                    if (epoch != requestGeneration.get()) return@execute
                    val page = feedPage(
                        sourceId = sourceId,
                        page = nextPage,
                        categoryId = cleanCat,
                        query = cleanQuery,
                        shuffle = cleanShuffle,
                        forceRefresh = false,
                        allowStaleWhileRevalidate = false,
                    )
                    if (epoch != requestGeneration.get() || page.items.isEmpty()) return@execute
                    if (feedPrefetchCache.size >= 32) {
                        val oldest = feedPrefetchCache.entries.minByOrNull { it.value.first }?.key
                        if (oldest != null) feedPrefetchCache.remove(oldest)
                    }
                    feedPrefetchCache[prefetchKey] = nowMs() to page
                } catch (_: Throwable) {
                } finally {
                    revalidatingKeys.remove("feed-pre:$prefetchKey")
                }
            }
        }.onFailure {
            revalidatingKeys.remove("feed-pre:$prefetchKey")
        }
    }

    private fun scheduleFeedRevalidate(
        site: TvBoxSite,
        url: String,
        requestEpoch: Long,
        generation: Long,
        cachedTicket: Long,
    ) {
        if (revalidateExecutor.isShutdown) return
        val key = "feed-swr:${site.id}|$url"
        if (!revalidatingKeys.add(key)) return
        runCatching {
            revalidateExecutor.execute {
                try {
                    if (requestEpoch != requestGeneration.get() || generation != store.generation()) return@execute
                    val ticket = store.beginResponse(site.id, url, generation, cachedTicket) ?: return@execute
                    val raw = download(url, MAX_RESPONSE_CHARS, requestEpoch)
                    val root = JSONObject(raw.trim().removePrefix("\uFEFF"))
                    val parsed = parseFeedPageRoot(site, 1, root, fromCache = false)
                    if (parsed.shuffle.isEmpty() && parsed.items.isNotEmpty() &&
                        requestEpoch == requestGeneration.get() && generation == store.generation()
                    ) {
                        store.cache(site.id, url, root, nowMs(), generation, ticket)
                    }
                } catch (_: Throwable) {
                } finally {
                    revalidatingKeys.remove(key)
                }
            }
        }.onFailure {
            revalidatingKeys.remove(key)
        }
    }

    private fun parseFeedPageRoot(
        site: TvBoxSite,
        safePage: Int,
        root: JSONObject,
        fromCache: Boolean,
    ): TvBoxFeedPage {
        val categories = if (root.optJSONArray("class") != null) parseCategories(root) else emptyList()
        val resolvedPage = count(root, "page").takeIf { it > 0 } ?: safePage
        val resolvedPageCount = count(root, "pagecount").takeIf { it > 0 } ?: resolvedPage
        val resolvedShuffle = root.text("shuffle")
        val listArray = root.optJSONArray("list") ?: JSONArray()
        val items = ArrayList<TvBoxFeedItem>(listArray.length())
        for (i in 0 until listArray.length()) {
            val item = listArray.optJSONObject(i) ?: continue
            val vodId = item.text("vod_id")
            val routes = extractFeedPlayRoutes(item)
            val playUrl = routes.firstOrNull()?.second.orEmpty()
            if (vodId.isEmpty() && playUrl.isEmpty()) continue
            items += TvBoxFeedItem(
                id = vodId.ifEmpty { "feed_${resolvedPage}_$i" },
                title = item.text("vod_name").ifEmpty { "未命名视频" },
                posterUrl = item.text("vod_pic"),
                remarks = item.text("vod_remarks"),
                content = item.text("vod_content"),
                playUrl = playUrl,
                playRoutes = routes,
            )
        }
        return TvBoxFeedPage(
            sourceId = site.id,
            page = resolvedPage,
            pageCount = resolvedPageCount,
            shuffle = resolvedShuffle,
            categories = categories,
            items = items,
            fromCache = fromCache,
        )
    }

    /**
     * Live-room loader for sites marked with `layout == "live"`.
     * Sends `GET {api}?pg={page}&t={categoryId}&wd={query}` and parses room metadata plus
     * `live_engine` ("web" | "media3") and `live_embed_url` / `play_url`.
     */
    fun livePage(
        sourceId: String,
        page: Int = 1,
        categoryId: String = "",
        query: String = "",
    ): TvBoxLivePage {
        val safePage = page.coerceAtLeast(1)
        val site = site(sourceId)
        val requestEpoch = requestGeneration.get()
        val url = site.api.toHttpUrl().newBuilder().apply {
            listOf("ac", "pg", "t", "wd", "ids", "shuffle").forEach(::removeAllQueryParameters)
            addQueryParameter("pg", safePage.toString())
            categoryId.trim().takeIf { it.isNotEmpty() }?.let { addQueryParameter("t", it) }
            query.trim().takeIf { it.isNotEmpty() }?.let { addQueryParameter("wd", it) }
        }.build().toString()

        val raw = download(url, MAX_RESPONSE_CHARS, requestEpoch)
        ensureRequestCurrent(requestEpoch)
        val root = try {
            JSONObject(raw.trim().removePrefix("\uFEFF"))
        } catch (error: Exception) {
            throw TvBoxProtocolException("直播源响应不是有效 JSON", error)
        }
        val categories = if (root.optJSONArray("class") != null) parseCategories(root) else emptyList()
        val resolvedPage = count(root, "page").takeIf { it > 0 } ?: safePage
        val resolvedPageCount = count(root, "pagecount").takeIf { it > 0 } ?: resolvedPage
        val baseHttpUrl = site.api.toHttpUrlOrNull()
        val defaultEmbedUrl = site.api.trimEnd('/') + "/embed"
        val listArray = root.optJSONArray("list") ?: JSONArray()
        val rooms = ArrayList<TvBoxLiveRoom>(listArray.length())
        for (i in 0 until listArray.length()) {
            val item = listArray.optJSONObject(i) ?: continue
            val vodId = item.text("vod_id")
            if (vodId.isEmpty()) continue
            val rawPlayUrl = extractFirstFeedPlayUrl(item)
            val playUrl = resolveRelativeUrl(baseHttpUrl, rawPlayUrl)
            val rawEmbedUrl = item.text("live_embed_url").ifEmpty { defaultEmbedUrl }
            val embedUrl = resolveRelativeUrl(baseHttpUrl, rawEmbedUrl)
            val avatarUrl = resolveRelativeUrl(baseHttpUrl, item.text("vod_pic"))
            val engineRaw = item.text("live_engine").lowercase()
            val engine = when {
                engineRaw == "media3" || (engineRaw.isEmpty() && playUrl.isNotEmpty()) -> "media3"
                else -> "web"
            }
            rooms += TvBoxLiveRoom(
                id = vodId,
                name = item.text("vod_name").ifEmpty { "直播间 ${i + 1}" },
                avatarUrl = avatarUrl,
                title = item.text("vod_content"),
                remarks = item.text("vod_remarks"),
                engine = engine,
                embedUrl = embedUrl,
                playUrl = playUrl,
                viewers = item.optInt("live_viewers", 0).coerceAtLeast(0),
                username = item.text("live_username"),
                provider = item.text("live_provider"),
            )
        }
        return TvBoxLivePage(
            sourceId = site.id,
            page = resolvedPage,
            pageCount = resolvedPageCount,
            categories = categories,
            rooms = rooms,
        )
    }

    private fun resolveRelativeUrl(base: okhttp3.HttpUrl?, raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed
        }
        return base?.resolve(trimmed)?.toString() ?: trimmed
    }

    private fun extractFirstFeedPlayUrl(item: JSONObject): String =
        extractFeedPlayRoutes(item).firstOrNull()?.second.orEmpty()

    private fun extractFeedPlayRoutes(item: JSONObject): List<Pair<String, String>> {
        val routes = mutableListOf<Pair<String, String>>()
        val seenUrls = hashSetOf<String>()
        val direct = item.text("play_url")
        val rawFrom = item.text("vod_play_from")
        val rawUrl = item.text("vod_play_url")

        val fromNames = if (rawFrom.isNotEmpty()) rawFrom.split("\u0024\u0024\u0024") else emptyList()
        if (direct.isNotEmpty()) {
            val firstName = fromNames.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: "直连"
            if (seenUrls.add(direct)) {
                routes += firstName to direct
            }
        }
        if (rawUrl.isNotEmpty()) {
            val groups = rawUrl.split("\u0024\u0024\u0024")
            groups.forEachIndexed { idx, group ->
                val firstEpisode = group.substringBefore('#').trim()
                if (firstEpisode.isEmpty()) return@forEachIndexed
                val url = if (firstEpisode.startsWith("http://", ignoreCase = true) ||
                    firstEpisode.startsWith("https://", ignoreCase = true)
                ) {
                    firstEpisode
                } else {
                    val sep = firstEpisode.indexOf('$')
                    if (sep >= 0) firstEpisode.substring(sep + 1).trim() else firstEpisode
                }
                if (url.isNotEmpty() && seenUrls.add(url)) {
                    val routeName = fromNames.getOrNull(idx)?.trim()?.takeIf { it.isNotEmpty() }
                        ?: if (idx == 0) "主线路" else "线路${idx + 1}"
                    routes += routeName to url
                }
            }
        }
        return routes
    }

    fun categoryPage(
        sourceId: String,
        categoryId: String?,
        page: Int = 1,
        query: String = "",
        forceRefresh: Boolean = false,
        allowStaleWhileRevalidate: Boolean = false,
    ): TvBoxPage {
        require(page >= 1) { "CMS pages start at 1" }
        val site = site(sourceId)
        if (query.isNotBlank() && !site.searchable) throw TvBoxProtocolException("Source '${site.name}' does not support search")
        val params = linkedMapOf("ac" to "detail", "pg" to page.toString())
        categoryId?.takeIf { it.isNotBlank() }?.let { params["t"] = it }
        query.trim().takeIf { it.isNotEmpty() }?.let { params["wd"] = it }
        val response = request(
            site = site,
            params = params,
            forceRefresh = forceRefresh,
            allowStaleWhileRevalidate = allowStaleWhileRevalidate,
        ) { requireArray(it, "list") }
        if (categoryId.isNullOrBlank() && query.isBlank()) {
            val total = count(response.value, "total")
            if (total >= 0) store.updateResponseState(sourceId, response.url, response.generation, response.ticket) {
                it.put("total", total)
            }
        }
        return parsePage(site, categoryId, page, response)
    }

    fun prefetchNextCategoryPage(sourceId: String, categoryId: String?, nextPage: Int) {
        if (!TvBoxCachePolicy.ENHANCED_CACHE_ENABLED || nextPage < 2) return
        if (revalidateExecutor.isShutdown) return
        val epoch = requestGeneration.get()
        runCatching {
            revalidateExecutor.execute {
                if (epoch != requestGeneration.get()) return@execute
                runCatching {
                    categoryPage(
                        sourceId = sourceId,
                        categoryId = categoryId,
                        page = nextPage,
                        forceRefresh = false,
                        allowStaleWhileRevalidate = false,
                    )
                }
            }
        }
    }

    fun page(
        sourceId: String,
        categoryId: String? = null,
        page: Int = 1,
        query: String = "",
        forceRefresh: Boolean = false,
    ): TvBoxPage = categoryPage(sourceId, categoryId, page, query, forceRefresh)

    fun search(sourceId: String, query: String, page: Int = 1): TvBoxPage =
        categoryPage(sourceId, null, page, query)

    /** Use this overload for displayed movies: their identity survives catalog eviction or clearing. */
    fun detail(movie: MovieItem, forceRefresh: Boolean = false): TvBoxDetail =
        detail(record(movie), forceRefresh)

    /** ID-only lookup requires a record still present in the local catalog or protected user data. */
    fun detail(movieId: Long, forceRefresh: Boolean = false): TvBoxDetail =
        detail(locate(movieId), forceRefresh)

    private fun detail(record: Record, forceRefresh: Boolean): TvBoxDetail {
        val remoteId = record.payload.text("vod_id")
        val response = request(record.site, mapOf("ac" to "detail", "ids" to remoteId), forceRefresh) { value ->
            val items = requireArray(value, "list")
            if ((0 until items.length()).none { items.optJSONObject(it)?.text("vod_id") == remoteId }) {
                throw TvBoxProtocolException("CMS detail response did not contain movie '$remoteId'")
            }
        }
        val items = response.value.getJSONArray("list")
        val payload = (0 until items.length()).mapNotNull { items.optJSONObject(it) }
            .first { it.text("vod_id") == remoteId }
        remember(record.site, listOf(payload), detail = true, response = response)
        return TvBoxDetail(record.site.id, remoteId, movie(record.site, payload, store.state(record.site.id)),
            playLines(record.site, payload), response.fromCache)
    }

    /** Pass the selected line and episode explicitly; parser/spider URLs are never sent to a backend. */
    fun resolvePlayback(detail: TvBoxDetail, lineId: String, episodeId: Long): MediaEntry {
        var siteName = ""
        var lineName = ""
        var episodeName = ""
        var lastRawUrl = ""
        try {
            val site = site(detail.sourceId)
            siteName = site.name
            val line = detail.playLines.firstOrNull { it.id == lineId }
                ?: throw TvBoxPlaybackException("所选播放线路不存在")
            lineName = line.name
            val episode = line.episodes.firstOrNull { it.id == episodeId }
                ?: throw TvBoxPlaybackException("线路「${line.name}」中没有所选剧集")
            episodeName = episode.name
            lastRawUrl = episode.url
            var resolved = when (site.type) {
                3 -> spiders.player(site, line.name, episode.url)
                4 -> resolveT4Playback(site, line.name, episode.url)
                else -> null
            }
            val playUrlPrefix = resolved?.optString("playUrl")
                ?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                .orEmpty()
            var rawUrl = (playUrlPrefix + (resolved?.optString("url")?.takeIf { it.isNotBlank() } ?: episode.url)).trim()
            lastRawUrl = rawUrl
            val parse = resolved?.optInt("parse", 0) ?: 0
            val looksLikeHtmlPage = rawUrl.substringBefore('?').substringBefore('#')
                .let { it.endsWith(".html", ignoreCase = true) || it.endsWith(".htm", ignoreCase = true) }
            if (parse != 0 || (resolved == null && looksLikeHtmlPage)) {
                rawUrl.toHttpUrlOrNull()
                    ?: throw TvBoxPlaybackException("剧集「${episode.name}」返回了无效的网页解析地址，请切换线路")
                resolved = spiders.sniff(rawUrl, tvBoxHeaders(resolved?.opt("header")))
                rawUrl = resolved?.optString("url")?.trim().orEmpty()
                lastRawUrl = rawUrl
            }
            val url = rawUrl.toHttpUrlOrNull() ?: run {
                val scheme = Regex("^[A-Za-z][A-Za-z0-9+.-]{0,23}:").find(rawUrl)?.value?.removeSuffix(":") ?: "无协议"
                throw TvBoxPlaybackException("剧集「${episode.name}」未解析成视频地址（${if (site.type == 3) "爬虫返回" else "片源返回"}：$scheme），请重试或切换线路")
            }
            return MediaEntry(
                id = episode.id,
                title = if (line.episodes.size == 1) detail.movie.title else "${detail.movie.title} - ${episode.name}",
                size = 0L,
                modified = detail.movie.modified,
                durationSeconds = null,
                playUrl = url.toString(),
                posterUrl = detail.movie.posterUrl,
                format = resolved?.optString("format")
                    ?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                    ?: format(url.encodedPath),
                requestHeaders = tvBoxHeaders(resolved?.opt("header")),
            )
        } catch (error: Throwable) {
            if (error !is CancellationException && error !is kotlinx.coroutines.CancellationException) {
                val code = when (error) {
                    is TvBoxHttpException -> "TVBOX_HTTP_${error.statusCode}"
                    is TvBoxPlaybackException -> "RESOLVE_PLAYBACK_INVALID_URL"
                    is TvBoxProtocolException -> "RESOLVE_PLAYBACK_PROTOCOL_ERROR"
                    else -> "RESOLVE_PLAYBACK_FAILED"
                }
                errorReporter.reportResolveFailure(
                    stage = "resolve_playback",
                    sourceId = detail.sourceId,
                    sourceName = siteName,
                    vodId = detail.remoteId,
                    vodTitle = detail.movie.title,
                    lineName = lineName.ifBlank { lineId },
                    episodeName = episodeName,
                    playUrl = lastRawUrl,
                    errorCode = code,
                    throwable = error,
                )
            }
            throw error
        }
    }

    fun settings(): TvBoxSettings = store.settings()

    fun saveSettings(settings: TvBoxSettings) = store.saveSettings(settings)

    fun favorites(sourceId: String? = null): List<MovieItem> = localMovies("favorites", sourceId)

    fun recent(sourceId: String? = null): List<MovieItem> = localMovies("recent", sourceId)

    /** Retains a displayed movie offline even after its cached catalog record was evicted. */
    fun setFavorite(movie: MovieItem, favorite: Boolean): MovieItem =
        setFavorite(record(movie), movie.id, favorite)

    fun setFavorite(movieId: Long, favorite: Boolean): MovieItem =
        setFavorite(locate(movieId), movieId, favorite)

    private fun setFavorite(record: Record, movieId: Long, favorite: Boolean): MovieItem {
        var payload = record.payload
        store.updateState(record.site.id) { state ->
            val favorites = state.objectOrNew("favorites")
            if (favorite) favorites.put(movieId.toString(), nowMs()) else favorites.remove(movieId.toString())
            val items = state.objectOrNew("items")
            val cached = items.optJSONObject(movieId.toString())?.optJSONObject("payload")
            if (cached != null) {
                payload = cached
            } else if (favorite) {
                items.put(movieId.toString(), JSONObject().put("payload", payload)
                    .put("detail", false).put("cachedAt", nowMs()))
                movieSources[movieId] = record.site.id
            }
            trimCatalog(state)
        }
        return movie(record.site, payload, store.state(record.site.id))
    }

    fun recordRecent(movie: MovieItem) = recordRecent(record(movie), movie.id)

    fun recordRecent(movieId: Long) = recordRecent(locate(movieId), movieId)

    private fun recordRecent(record: Record, movieId: Long) {
        store.updateState(record.site.id) { state ->
            val recent = state.objectOrNew("recent")
            recent.put(movieId.toString(), nowMs())
            recent.keys().asSequence().toList().sortedByDescending { recent.optLong(it) }
                .drop(200).forEach(recent::remove)
            retainRecord(state, record, movieId)
            trimCatalog(state)
        }
    }

    fun progress(movie: MovieItem): TvBoxProgress? {
        val record = record(movie)
        return savedProgress(record.site.id, movie.id, store.state(record.site.id))
    }

    fun progress(movieId: Long): TvBoxProgress? {
        val record = locate(movieId)
        return savedProgress(record.site.id, movieId, store.state(record.site.id))
    }

    fun saveProgress(
        movie: MovieItem,
        lineId: String,
        episodeId: Long,
        positionMs: Long,
        durationMs: Long,
    ): TvBoxProgress = saveProgress(record(movie), movie.id, lineId, episodeId, positionMs, durationMs)

    fun saveProgress(
        movieId: Long,
        lineId: String,
        episodeId: Long,
        positionMs: Long,
        durationMs: Long,
    ): TvBoxProgress = saveProgress(locate(movieId), movieId, lineId, episodeId, positionMs, durationMs)

    private fun saveProgress(
        record: Record,
        movieId: Long,
        lineId: String,
        episodeId: Long,
        positionMs: Long,
        durationMs: Long,
    ): TvBoxProgress {
        require(positionMs >= 0L && durationMs >= 0L) { "Playback times must not be negative" }
        val lines = playLines(record.site, record.payload)
        val line = lines.firstOrNull { it.id == lineId }
            ?: throw TvBoxPlaybackException("所选播放线路不存在")
        if (line.episodes.none { it.id == episodeId }) throw TvBoxPlaybackException("线路「${line.name}」中没有所选剧集")
        val saved = TvBoxProgress(record.site.id, movieId, lineId, episodeId,
            if (durationMs > 0) positionMs.coerceAtMost(durationMs) else positionMs, durationMs, nowMs())
        store.updateState(record.site.id) { state ->
            state.objectOrNew("progress").put(movieId.toString(), JSONObject()
                .put("lineId", lineId).put("episodeId", episodeId).put("positionMs", saved.positionMs)
                .put("durationMs", durationMs).put("updatedAtMs", saved.updatedAtMs))
            state.objectOrNew("recent").put(movieId.toString(), saved.updatedAtMs)
            retainRecord(state, record, movieId)
            trimCatalog(state)
        }
        return saved
    }

    private fun retainRecord(state: JSONObject, record: Record, movieId: Long) {
        val items = state.objectOrNew("items")
        if (!items.has(movieId.toString())) {
            items.put(movieId.toString(), JSONObject().put("payload", record.payload)
                .put("detail", true).put("cachedAt", nowMs()))
            movieSources[movieId] = record.site.id
        }
    }

    private fun localMovies(kind: String, sourceId: String?): List<MovieItem> = sites()
        .filter { sourceId == null || it.id == sourceId }.flatMap { site ->
            val state = store.state(site.id)
            val selected = state.optJSONObject(kind) ?: JSONObject()
            val records = state.optJSONObject("items") ?: JSONObject()
            selected.keys().asSequence().mapNotNull { id ->
                records.optJSONObject(id)?.optJSONObject("payload")?.let { selected.optLong(id) to movie(site, it, state) }
            }.toList()
        }.sortedByDescending { it.first }.map { it.second }

    private fun savedProgress(sourceId: String, movieId: Long, state: JSONObject): TvBoxProgress? =
        state.optJSONObject("progress")?.optJSONObject(movieId.toString())?.let { value ->
            TvBoxProgress(sourceId, movieId, value.getString("lineId"), value.getLong("episodeId"),
                value.optLong("positionMs"), value.optLong("durationMs"), value.optLong("updatedAtMs"))
        }

    private fun site(sourceId: String): TvBoxSite = sites().firstOrNull { it.id == sourceId }
        ?: throw TvBoxConfigException("TVBox 站点不存在：$sourceId")

    private data class Record(val site: TvBoxSite, val payload: JSONObject)

    private fun record(movie: MovieItem): Record {
        val ref = movie.tvBoxRef ?: return locate(movie.id)
        require(ref.remoteId.isNotBlank() && movie.id == tvBoxId(ref.sourceId, "movie", ref.remoteId)) {
            "TVBox movie reference does not match its source-scoped ID"
        }
        val source = site(ref.sourceId)
        val payload = try {
            JSONObject(ref.payloadJson)
        } catch (error: Exception) {
            throw TvBoxProtocolException("Invalid retained TVBox movie metadata", error)
        }
        if (payload.text("vod_id") != ref.remoteId) {
            throw TvBoxProtocolException("Retained TVBox movie metadata does not match its remote ID")
        }
        return Record(source, payload)
    }

    private fun locate(movieId: Long): Record {
        require(movieId < 0L) { "TVBox movie IDs must be negative; backend IDs are unsupported" }
        val sources = sites()
        val known = movieSources[movieId]
        sources.sortedBy { if (it.id == known) 0 else 1 }.forEach { site ->
            store.state(site.id).optJSONObject("items")?.optJSONObject(movieId.toString())
                ?.optJSONObject("payload")?.let {
                    movieSources[movieId] = site.id
                    return Record(site, it)
                }
        }
        throw TvBoxProtocolException("Unknown local TVBox movie: $movieId; load its source page first")
    }

    private fun summary(site: TvBoxSite, state: JSONObject): MovieSource {
        val categories = state.optJSONArray("categories") ?: JSONArray()
        val ids = (0 until categories.length()).mapNotNull { categories.optJSONObject(it)?.text("type_id") }
            .filter { it.isNotBlank() }.distinct()
        return MovieSource(site.id, site.name, "tvbox", ids.map { "${site.id}/$it" },
            if (state.has("categories")) ids.size else -1, count(state, "total"))
    }

    private fun parseCategories(payload: JSONObject): List<TvBoxCategory> {
        val categories = payload.optJSONArray("class") ?: return emptyList()
        return (0 until categories.length()).mapNotNull { index ->
            categories.optJSONObject(index)?.let { value ->
                value.text("type_id").takeIf { it.isNotBlank() }?.let { TvBoxCategory(it, value.text("type_name")) }
            }
        }.distinctBy { it.id }
    }

    private data class Payload(
        val value: JSONObject,
        val fromCache: Boolean,
        val generation: Long,
        val url: String,
        val ticket: Long,
    )

    private fun parsePage(site: TvBoxSite, categoryId: String?, requestedPage: Int, response: Payload): TvBoxPage {
        val value = response.value
        val array = value.optJSONArray("list") ?: JSONArray()
        val records = (0 until array.length()).mapNotNull { array.optJSONObject(it) }
            .filter { it.text("vod_id").isNotBlank() }.distinctBy { it.text("vod_id") }
        remember(site, records, response = response)
        val state = store.state(site.id)
        val items = records.map { movie(site, it, state) }
        val page = count(value, "page").takeIf { it > 0 } ?: requestedPage
        val total = count(value, "total")
        val limit = count(value, "limit").takeIf { it > 0 }
        val pageCount = count(value, "pagecount").takeIf { it >= 0 }
            ?: if (total >= 0 && limit != null) ((total.toLong() + limit - 1) / limit).toInt() else -1
        val next = when {
            items.isEmpty() -> null
            pageCount >= 0 -> (page + 1).takeIf { page < pageCount }
            limit != null && items.size < limit -> null
            else -> page + 1
        }
        return TvBoxPage(site.id, categoryId, page, items, total, pageCount, next, response.fromCache)
    }

    private fun remember(site: TvBoxSite, payloads: List<JSONObject>, detail: Boolean = false, response: Payload) {
        if (payloads.isEmpty()) return
        store.updateResponseState(site.id, response.url, response.generation, response.ticket) { state ->
            val items = state.objectOrNew("items")
            payloads.forEach { payload ->
                val id = tvBoxId(site.id, "movie", payload.text("vod_id")).toString()
                movieSources[id.toLong()] = site.id
                val old = items.optJSONObject(id)
                if (detail || old?.optBoolean("detail") != true) {
                    items.put(id, JSONObject().put("payload", payload).put("detail", detail).put("cachedAt", nowMs()))
                }
            }
            trimCatalog(state)
        }
    }

    private fun trimCatalog(state: JSONObject) {
        val items = state.optJSONObject("items") ?: return
        if (items.length() <= MAX_CATALOG_ITEMS) return
        val protectedIds = listOf("favorites", "progress", "recent").flatMap { key ->
            state.optJSONObject(key)?.keys()?.asSequence()?.toList().orEmpty()
        }.toSet()
        val unprotected = items.keys().asSequence().filterNot { it in protectedIds }
            .sortedBy { items.optJSONObject(it)?.optLong("cachedAt") ?: 0L }.toList()
        unprotected.take(items.length() - MAX_CATALOG_ITEMS).forEach { id ->
            items.remove(id)
            movieSources.remove(id.toLong())
        }
    }

    private fun movie(site: TvBoxSite, payload: JSONObject, state: JSONObject): MovieItem {
        val remoteId = payload.text("vod_id")
        val id = tvBoxId(site.id, "movie", remoteId)
        val progress = savedProgress(site.id, id, state)
        val lines = playLines(site, payload)
        val episode = progress?.let { saved -> lines.firstOrNull { it.id == saved.lineId }
            ?.episodes?.firstOrNull { it.id == saved.episodeId } } ?: lines.firstOrNull { it.episodes.isNotEmpty() }?.episodes?.first()
        val duration = progress?.durationMs?.takeIf { it > 0 }?.div(1_000.0)
        return MovieItem(
            id = id, videoId = episode?.id ?: id, title = payload.text("vod_name"),
            originalTitle = payload.textOrNull("vod_en"), year = payload.text("vod_year").toIntOrNull(),
            overview = Html.fromHtml(payload.text("vod_content"), Html.FROM_HTML_MODE_LEGACY).toString().trim(),
            posterUrl = payload.textOrNull("vod_pic")?.toHttpUrlOrNull()?.toString(), backdropUrl = null,
            rating = payload.text("vod_score").toDoubleOrNull()?.takeIf { it.isFinite() },
            runtimeMinutes = payload.text("vod_duration").trim().toIntOrNull(),
            matchStatus = "tvbox", matchConfidence = null, playUrl = episode?.url.orEmpty(),
            modified = payload.textOrNull("vod_time"), durationSeconds = duration,
            source = site.name, path = remoteId, format = episode?.url?.let(::format), metadataProvider = "tvbox",
            resumePositionMs = progress?.positionMs ?: 0L,
            favorite = state.optJSONObject("favorites")?.has(id.toString()) == true,
            tvBoxRef = TvBoxMovieRef(site.id, remoteId, payload.toString()),
        )
    }

    private fun playLines(site: TvBoxSite, payload: JSONObject): List<TvBoxPlayLine> {
        val urls = payload.text("vod_play_url")
        if (urls.isBlank()) return emptyList()
        val names = payload.text("vod_play_from").split("\u0024\u0024\u0024")
        val groups = urls.split("\u0024\u0024\u0024")
        val movieId = payload.text("vod_id")
        return groups.mapIndexed { lineIndex, group ->
            val name = names.getOrNull(lineIndex)?.trim().takeUnless { it.isNullOrBlank() } ?: "Line ${lineIndex + 1}"
            val lineId = "$lineIndex:$name"
            val episodes = group.split('#').mapIndexedNotNull { index, part ->
                val text = part.trim()
                if (text.isEmpty()) return@mapIndexedNotNull null
                val separator = if (text.startsWith("http://", true) || text.startsWith("https://", true)) -1 else text.indexOf('$')
                val label = if (separator >= 0) text.substring(0, separator).trim() else "Episode ${index + 1}"
                val url = if (separator >= 0) text.substring(separator + 1).trim() else text
                TvBoxEpisode(tvBoxId(site.id, "episode", "$movieId\n$lineId\n$index"),
                    label.ifEmpty { "Episode ${index + 1}" }, url, index)
            }
            TvBoxPlayLine(lineId, name, episodes)
        }
    }

    private fun request(
        site: TvBoxSite,
        params: Map<String, String>,
        forceRefresh: Boolean,
        allowStaleWhileRevalidate: Boolean = false,
        validate: (JSONObject) -> Unit,
    ): Payload {
        val requestEpoch = requestGeneration.get()
        val generation = store.generation()
        val url = if (site.type == 3) "spider://${tvBoxDigest(site.id)}/" +
            params.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${java.net.URLEncoder.encode(it.value, "UTF-8")}" }
        else site.api.toHttpUrl().newBuilder().apply {
            listOf("ac", "pg", "t", "wd", "ids").forEach(::removeAllQueryParameters)
            params.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build().toString()
        val cached = store.cached(site.id, url)
        val savedAt = cached?.optLong("savedAt") ?: 0L
        val age = nowMs() - savedAt
        val cachedValue = cached?.optJSONObject("payload")
        val isDetailLookup = params.containsKey("ids")
        if (!forceRefresh && !isDetailLookup && cachedValue != null && age in 0..CACHE_FRESH_MS) {
            validate(cachedValue)
            return Payload(cachedValue, true, generation, url, cached?.optLong("ticket") ?: 0L)
        }
        if (TvBoxCachePolicy.ENHANCED_CACHE_ENABLED &&
            allowStaleWhileRevalidate &&
            !forceRefresh &&
            !isDetailLookup &&
            cachedValue != null &&
            age in (CACHE_FRESH_MS + 1)..CACHE_STALE_MS
        ) {
            validate(cachedValue)
            scheduleBackgroundRevalidate(
                site = site,
                params = params,
                url = url,
                requestEpoch = requestEpoch,
                generation = generation,
                cachedTicket = cached?.optLong("ticket") ?: 0L,
                validate = validate,
            )
            return Payload(cachedValue, true, generation, url, cached?.optLong("ticket") ?: 0L)
        }
        if (!TvBoxCachePolicy.ENHANCED_CACHE_ENABLED) {
            return executeNetworkRequest(site, params, url, requestEpoch, generation, cached, cachedValue, age, isDetailLookup, validate)
        }
        val flightKey = "${site.id}|$url|$forceRefresh"
        val created = CompletableFuture<Payload>()
        val existing = inFlightRequests.putIfAbsent(flightKey, created)
        if (existing != null) {
            return try {
                existing.get()
            } catch (error: ExecutionException) {
                throw (error.cause ?: error)
            }
        }
        return try {
            val result = executeNetworkRequest(site, params, url, requestEpoch, generation, cached, cachedValue, age, isDetailLookup, validate)
            created.complete(result)
            result
        } catch (error: Throwable) {
            created.completeExceptionally(error)
            throw error
        } finally {
            inFlightRequests.remove(flightKey, created)
        }
    }

    private fun executeNetworkRequest(
        site: TvBoxSite,
        params: Map<String, String>,
        url: String,
        requestEpoch: Long,
        generation: Long,
        cached: JSONObject?,
        cachedValue: JSONObject?,
        age: Long,
        isDetailLookup: Boolean,
        validate: (JSONObject) -> Unit,
    ): Payload {
        val ticket = store.beginResponse(site.id, url, generation, cached?.optLong("ticket") ?: 0L)
            ?: throw CancellationException("TVBox request invalidated before it started")
        val text = try {
            if (site.type == 3) spiders.request(site, params) else download(url, MAX_RESPONSE_CHARS, requestEpoch)
        } catch (error: IOException) {
            val canFallback = error !is TvBoxHttpException || error.statusCode >= 500 || error.statusCode in setOf(408, 429)
            if (!isDetailLookup && canFallback && cachedValue != null && age in 0..CACHE_STALE_MS) {
                validate(cachedValue)
                return Payload(cachedValue, true, generation, url, ticket)
            }
            throw error
        }
        val trimmedText = text.trim().removePrefix("\uFEFF").trim()
        val payload = try {
            if (site.type == 0 || trimmedText.startsWith("<?xml", ignoreCase = true) || trimmedText.startsWith("<rss", ignoreCase = true)) {
                parseXmlCmsToJson(trimmedText)
            } else {
                JSONObject(TvBoxConfigCodec.stripJsonCommentsAndTrailingCommas(trimmedText))
            }
        } catch (error: Exception) {
            throw TvBoxProtocolException("Source '${site.name}' returned invalid CMS JSON", error)
        }
        if (payload.has("code") && payload.text("code") !in setOf("1", "200")) {
            throw TvBoxProtocolException("Source '${site.name}' rejected the request: ${payload.text("msg")}")
        }
        validate(payload)
        ensureRequestCurrent(requestEpoch)
        if (!isDetailLookup) store.cache(site.id, url, payload, nowMs(), generation, ticket)
        return Payload(payload, false, generation, url, ticket)
    }

    private fun scheduleBackgroundRevalidate(
        site: TvBoxSite,
        params: Map<String, String>,
        url: String,
        requestEpoch: Long,
        generation: Long,
        cachedTicket: Long,
        validate: (JSONObject) -> Unit,
    ) {
        if (revalidateExecutor.isShutdown) return
        val key = "${site.id}|$url"
        if (!revalidatingKeys.add(key)) return
        runCatching {
            revalidateExecutor.execute {
                try {
                    if (requestEpoch != requestGeneration.get() || generation != store.generation()) return@execute
                    val flightKey = "$key|false"
                    val created = CompletableFuture<Payload>()
                    if (inFlightRequests.putIfAbsent(flightKey, created) != null) return@execute
                    try {
                        val ticket = store.beginResponse(site.id, url, generation, cachedTicket) ?: return@execute
                        val text = if (site.type == 3) spiders.request(site, params) else download(url, MAX_RESPONSE_CHARS, requestEpoch)
                        val trimmedText = text.trim().removePrefix("\uFEFF").trim()
                        val payload = if (site.type == 0 || trimmedText.startsWith("<?xml", ignoreCase = true) || trimmedText.startsWith("<rss", ignoreCase = true)) {
                            parseXmlCmsToJson(trimmedText)
                        } else {
                            JSONObject(TvBoxConfigCodec.stripJsonCommentsAndTrailingCommas(trimmedText))
                        }
                        if (payload.has("code") && payload.text("code") !in setOf("1", "200")) return@execute
                        validate(payload)
                        if (requestEpoch != requestGeneration.get() || generation != store.generation()) return@execute
                        store.cache(site.id, url, payload, nowMs(), generation, ticket)
                        created.complete(Payload(payload, false, generation, url, ticket))
                    } catch (err: Throwable) {
                        created.completeExceptionally(err)
                    } finally {
                        inFlightRequests.remove(flightKey, created)
                    }
                } finally {
                    revalidatingKeys.remove(key)
                }
            }
        }.onFailure {
            revalidatingKeys.remove(key)
        }
    }

    private fun decodeWithMultiRepoFallback(
        payload: String,
        origin: String?,
        requestEpoch: Long,
        depth: Int,
    ): TvBoxConfig {
        val subUrls = if (depth < 2) TvBoxConfigCodec.extractSubRepoUrls(payload, origin) else emptyList()
        if (subUrls.isNotEmpty()) {
            var lastErr: Throwable? = null
            for (subUrl in subUrls.take(5)) {
                ensureRequestCurrent(requestEpoch)
                val subResult = runCatching {
                    val subPayload = download(subUrl, TvBoxConfigCodec.MAX_CONFIG_CHARS, requestEpoch)
                    decodeWithMultiRepoFallback(subPayload, subUrl, requestEpoch, depth + 1)
                }
                if (subResult.isSuccess) return subResult.getOrThrow()
                lastErr = subResult.exceptionOrNull()
            }
            if (lastErr != null) {
                throw TvBoxConfigException("多仓子线路加载失败：${lastErr.message}", lastErr)
            }
        }
        return TvBoxConfigCodec.decode(payload, origin)
    }

    private fun resolveT4Playback(site: TvBoxSite, flag: String, rawEpUrl: String): JSONObject? {
        if (rawEpUrl.toHttpUrlOrNull() != null &&
            (rawEpUrl.contains(".m3u8", ignoreCase = true) ||
                rawEpUrl.contains(".mp4", ignoreCase = true) ||
                rawEpUrl.contains(".mkv", ignoreCase = true))
        ) {
            return null
        }
        return runCatching {
            val url = site.api.toHttpUrl().newBuilder()
                .addQueryParameter("play", rawEpUrl)
                .addQueryParameter("flag", flag)
                .apply { if (site.ext.isNotBlank()) addQueryParameter("ext", site.ext) }
                .build()
                .toString()
            val raw = download(url, MAX_RESPONSE_CHARS, requestGeneration.get())
            JSONObject(TvBoxConfigCodec.stripJsonCommentsAndTrailingCommas(raw))
        }.getOrNull()
    }

    private fun parseXmlCmsToJson(xmlText: String): JSONObject {
        val factory = org.xmlpull.v1.XmlPullParserFactory.newInstance()
        val parser = factory.newPullParser()
        parser.setInput(java.io.StringReader(xmlText))
        val classes = JSONArray()
        val list = JSONArray()
        var page = 1
        var pageCount = 1
        var total = 0
        var inVideo = false
        var currentVideo: JSONObject? = null
        var playFroms = mutableListOf<String>()
        var playUrls = mutableListOf<String>()
        var currentTag = ""
        var currentAttrId = ""
        var currentDdFlag = ""
        var event = parser.eventType
        while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            when (event) {
                org.xmlpull.v1.XmlPullParser.START_TAG -> {
                    currentTag = parser.name.orEmpty().lowercase()
                    when (currentTag) {
                        "list" -> {
                            page = parser.getAttributeValue(null, "page")?.toIntOrNull() ?: 1
                            pageCount = parser.getAttributeValue(null, "pagecount")?.toIntOrNull() ?: 1
                            total = parser.getAttributeValue(null, "recordcount")?.toIntOrNull() ?: 0
                        }
                        "ty" -> {
                            currentAttrId = parser.getAttributeValue(null, "id").orEmpty()
                        }
                        "video" -> {
                            inVideo = true
                            currentVideo = JSONObject()
                            playFroms = mutableListOf()
                            playUrls = mutableListOf()
                        }
                        "dd" -> {
                            currentDdFlag = parser.getAttributeValue(null, "flag").orEmpty().ifBlank { "默认" }
                        }
                    }
                }
                org.xmlpull.v1.XmlPullParser.TEXT, org.xmlpull.v1.XmlPullParser.CDSECT -> {
                    val txt = parser.text.orEmpty().trim()
                    if (txt.isNotEmpty()) {
                        if (currentTag == "ty" && currentAttrId.isNotBlank()) {
                            classes.put(JSONObject().put("type_id", currentAttrId).put("type_name", txt))
                            currentAttrId = ""
                        } else if (inVideo && currentVideo != null) {
                            when (currentTag) {
                                "id" -> currentVideo.put("vod_id", txt)
                                "name" -> currentVideo.put("vod_name", txt)
                                "tid" -> currentVideo.put("type_id", txt)
                                "type" -> currentVideo.put("type_name", txt)
                                "pic" -> currentVideo.put("vod_pic", txt)
                                "note" -> currentVideo.put("vod_remarks", txt)
                                "last" -> currentVideo.put("vod_time", txt)
                                "year" -> currentVideo.put("vod_year", txt)
                                "area" -> currentVideo.put("vod_area", txt)
                                "des" -> currentVideo.put("vod_content", txt)
                                "dd" -> {
                                    playFroms += currentDdFlag
                                    playUrls += txt
                                }
                            }
                        }
                    }
                }
                org.xmlpull.v1.XmlPullParser.END_TAG -> {
                    if (parser.name.equals("video", ignoreCase = true) && currentVideo != null) {
                        if (playFroms.isNotEmpty()) {
                            currentVideo.put("vod_play_from", playFroms.joinToString("$$$"))
                            currentVideo.put("vod_play_url", playUrls.joinToString("$$$"))
                        }
                        list.put(currentVideo)
                        currentVideo = null
                        inVideo = false
                    }
                    currentTag = ""
                }
            }
            event = parser.next()
        }
        return JSONObject()
            .put("page", page)
            .put("pagecount", pageCount)
            .put("total", total)
            .put("class", classes)
            .put("list", list)
    }

    private fun bundledText(): String? = try {
        appContext.assets.open("tvbox.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (_: FileNotFoundException) {
        null
    }

    private fun download(url: String, maxChars: Int, requestEpoch: Long = requestGeneration.get()): String {
        val call = client.newCall(
            Request.Builder().url(url)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("Cache-Control", "no-cache")
                .header("Pragma", "no-cache")
                .header("Accept", "application/json,text/plain,*/*")
                .header("User-Agent", "okhttp/3.12.11").build(),
        )
        pendingCalls += call
        try {
            ensureRequestCurrent(requestEpoch)
            return try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw TvBoxHttpException(response.code, "CMS HTTP ${response.code}")
                    val body = response.body ?: throw TvBoxProtocolException("CMS response has no body")
                    body.charStream().use { reader ->
                        val output = StringBuilder()
                        val buffer = CharArray(8_192)
                        while (true) {
                            val read = reader.read(buffer)
                            if (read == -1) break
                            if (output.length.toLong() + read > maxChars) {
                                throw TvBoxProtocolException("CMS response is too large")
                            }
                            output.append(buffer, 0, read)
                        }
                        output.toString()
                    }
                }
            } catch (error: IOException) {
                if (requestEpoch != requestGeneration.get() || Thread.currentThread().isInterrupted) {
                    throw CancellationException("TVBox request cancelled").also { it.initCause(error) }
                }
                throw error
            }
        } finally {
            pendingCalls.remove(call)
        }
    }

    private fun ensureRequestCurrent(requestEpoch: Long) {
        if (requestEpoch != requestGeneration.get() || Thread.currentThread().isInterrupted) {
            throw CancellationException("TVBox request cancelled")
        }
    }

    private fun requireArray(value: JSONObject, key: String): JSONArray = value.optJSONArray(key)
        ?: throw TvBoxProtocolException("片源响应缺少 '$key' 数组")

    private fun count(value: JSONObject, key: String): Int = value.text(key).toIntOrNull()?.takeIf { it >= 0 } ?: -1

    private fun format(url: String): String? = url.substringBefore('?').substringBefore('#')
        .substringAfterLast('.', "").lowercase().takeIf { it in setOf("m3u8", "mp4", "mkv", "webm", "mpd", "ts") }

    companion object {
        private const val CACHE_FRESH_MS = 5 * 60_000L
        private const val CATEGORIES_TTL_MS = 15 * 60_000L
        private const val CACHE_STALE_MS = 7 * 24 * 60 * 60_000L
        private const val FEED_PREFETCH_TTL_MS = 3 * 60_000L
        private const val MAX_RESPONSE_CHARS = 16 * 1024 * 1024
        private const val MAX_CATALOG_ITEMS = 2_000
    }
}

private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key).trim()

private fun JSONObject.textOrNull(key: String): String? = text(key).takeIf { it.isNotEmpty() }

private fun JSONObject.objectOrNew(key: String): JSONObject = optJSONObject(key)
    ?: JSONObject().also { put(key, it) }
