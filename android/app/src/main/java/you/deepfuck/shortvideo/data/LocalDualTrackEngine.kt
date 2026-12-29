package you.deepfuck.shortvideo.data

import android.content.Context
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import you.deepfuck.shortvideo.logging.PlaybackErrorReporter

/**
 * Pure local Dual-Track media engine running directly on the Android device:
 * - AList / OpenList track: direct HTTP API & direct media URLs (no intermediary server)
 * - TVBox track: reuses TvBoxRepository (CMS type 1 & Type 3 JAR/JS spiders)
 * - Local persistence for favorites, watch history, source health & circuit breaker.
 */
class LocalDualTrackEngine(
    context: Context,
    private val tvBoxRepository: TvBoxRepository = TvBoxRepository(context),
    private val alistClient: LocalAlistClient = LocalAlistClient(),
    private val store: LocalDualTrackStore = LocalDualTrackStore(context),
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val embyClient: LocalEmbyClient = LocalEmbyClient(store = store, httpClient = httpClient),
) {
    private val appContext = context.applicationContext
    private val errorReporter = PlaybackErrorReporter.get(appContext)
    private val pingClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(3500, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .callTimeout(4000, TimeUnit.MILLISECONDS)
        .build()

    private class BoundedTtlCache<K : Any, V : Any>(
        private val maxEntries: Int,
        private val ttlMs: Long,
        private val clockMs: () -> Long,
    ) {
        private data class Entry<V>(val value: V, val savedAtMs: Long)
        private val lock = Any()
        private val map = object : LinkedHashMap<K, Entry<V>>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Entry<V>>): Boolean =
                size > maxEntries
        }

        operator fun get(key: K): V? = synchronized(lock) {
            val entry = map[key] ?: return@synchronized null
            if (ttlMs > 0L && clockMs() - entry.savedAtMs > ttlMs) {
                map.remove(key)
                return@synchronized null
            }
            entry.value
        }

        operator fun set(key: K, value: V) {
            synchronized(lock) {
                map[key] = Entry(value, clockMs())
            }
        }

        fun putAll(entries: Map<K, V>) {
            if (entries.isEmpty()) return
            val now = clockMs()
            synchronized(lock) {
                entries.forEach { (k, v) -> map[k] = Entry(v, now) }
            }
        }

        val values: List<V>
            get() = synchronized(lock) {
                val now = clockMs()
                map.values.mapNotNull { entry ->
                    if (ttlMs > 0L && now - entry.savedAtMs > ttlMs) null else entry.value
                }
            }

        fun clear() = synchronized(lock) { map.clear() }
    }

    private val aggregatedRecords = BoundedTtlCache<String, AggregatedRecord>(maxEntries = 600, ttlMs = 30L * 60_000L, clockMs = nowMs)
    private val alistExploreCache = ConcurrentHashMap<String, CachedAlistGroups>()
    private val alistCategoriesCache = ConcurrentHashMap<String, CachedAlistCategories>()
    private val embyCategoriesCache = ConcurrentHashMap<String, CachedAlistCategories>()
    private val tvBoxCategoriesCache = ConcurrentHashMap<String, CachedTvBoxCategories>()
    private val detailCache = BoundedTtlCache<String, V1MediaDetail>(maxEntries = 120, ttlMs = 15L * 60_000L, clockMs = nowMs)

    // ===== Source Management =====

    fun sources(): List<V1MediaSource> {
        val now = nowMs()
        val healthMap = store.allHealth()
        val embyList = store.listEmbySources().map { src ->
            toV1MediaSource(src, resolveEffectiveHealth(healthMap[src.id], now))
        }
        val alistList = store.listAlistSources().map { src ->
            toV1MediaSource(src, resolveEffectiveHealth(healthMap[src.id], now))
        }
        val tvBoxList = tvBoxRepository.sites().map { site ->
            toV1MediaSource(site, resolveEffectiveHealth(healthMap[site.id], now))
        }
        return embyList + alistList + tvBoxList
    }

    fun createOrUpdateSource(
        sourceId: String?,
        name: String,
        provider: String,
        baseUrl: String,
        rootPath: String,
        quality: String,
        token: String,
        username: String = "",
        password: String = "",
        anonymous: Boolean = true,
        enabled: Boolean = true,
        scheme: String = "http",
        host: String = "",
        port: Int? = null,
        layout: String? = null,
    ): V1MediaSource {
        val normalizedProvider = provider.trim().lowercase(Locale.ROOT)
        val cleanQuality = quality.trim().ifBlank { "自动" }
        return when (normalizedProvider) {
            "tvbox" -> {
                val site = tvBoxRepository.upsertCmsSite(
                    existingId = sourceId,
                    name = name,
                    api = baseUrl,
                    enabled = enabled,
                    layout = layout,
                )
                store.updateHealth(site.id) { it.copy(quality = cleanQuality) }
                val health = resolveEffectiveHealth(store.getHealth(site.id), nowMs())
                alistExploreCache.clear()
                tvBoxCategoriesCache.remove(site.id)
                invalidatePlayInfoCacheForSource(site.id)
                toV1MediaSource(site, health)
            }
            "emby" -> {
                val rawHostInput = host.trim().ifBlank { baseUrl.trim() }
                val rawPortInput = port?.toString().orEmpty()
                val parsed = LocalEmbyClient.parseEndpointInput(scheme, rawHostInput, rawPortInput)
                val cleanUser = username.trim()
                if (cleanUser.isEmpty()) throw IllegalArgumentException("请输入 Emby 用户名")
                val initialSaved = store.upsertEmbySource(
                    sourceId = sourceId,
                    name = name,
                    scheme = parsed.scheme,
                    host = parsed.host,
                    port = parsed.port,
                    username = cleanUser,
                    password = password,
                    quality = cleanQuality,
                    enabled = enabled,
                )
                val saved = if (name.isBlank()) {
                    val probedName = runCatching { embyClient.probeSession(initialSaved).serverName }
                        .getOrNull()
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                    if (probedName != null) {
                        store.upsertEmbySource(
                            sourceId = initialSaved.id,
                            name = probedName,
                            scheme = initialSaved.scheme,
                            host = initialSaved.host,
                            port = initialSaved.port,
                            username = initialSaved.username,
                            password = password,
                            quality = cleanQuality,
                            enabled = enabled,
                        )
                    } else {
                        initialSaved
                    }
                } else {
                    initialSaved
                }
                store.updateHealth(saved.id) { it.copy(quality = cleanQuality) }
                embyCategoriesCache.remove(saved.id)
                invalidatePlayInfoCacheForSource(saved.id)
                val health = resolveEffectiveHealth(store.getHealth(saved.id), nowMs())
                toV1MediaSource(saved, health)
            }
            else -> {
                val cleanBase = LocalAlistClient.validateBaseUrl(baseUrl)
                val saved = store.upsertAlistSource(
                    sourceId = sourceId,
                    name = name,
                    baseUrl = cleanBase,
                    rootPath = rootPath,
                    quality = cleanQuality,
                    token = token,
                    username = username,
                    password = password,
                    anonymous = anonymous,
                    enabled = enabled,
                )
                store.updateHealth(saved.id) { it.copy(quality = cleanQuality) }
                alistExploreCache.remove(saved.id)
                alistCategoriesCache.remove(saved.id)
                invalidatePlayInfoCacheForSource(saved.id)
                val health = resolveEffectiveHealth(store.getHealth(saved.id), nowMs())
                toV1MediaSource(saved, health)
            }
        }
    }

    fun setSourceEnabled(sourceId: String, enabled: Boolean): V1MediaSource {
        val updatedEmby = store.setEmbySourceEnabled(sourceId, enabled)
        if (updatedEmby != null) {
            val health = resolveEffectiveHealth(store.getHealth(updatedEmby.id), nowMs())
            return toV1MediaSource(updatedEmby, health)
        }
        val updatedAlist = store.setAlistSourceEnabled(sourceId, enabled)
        if (updatedAlist != null) {
            val health = resolveEffectiveHealth(store.getHealth(updatedAlist.id), nowMs())
            return toV1MediaSource(updatedAlist, health)
        }
        val site = tvBoxRepository.sites().firstOrNull { it.id == sourceId }
            ?: throw NoSuchElementException("片源不存在：$sourceId")
        tvBoxRepository.setSourceEnabled(site.id, enabled)
        val updatedSite = tvBoxRepository.sites().firstOrNull { it.id == sourceId }
            ?: site.copy(enabled = enabled)
        val health = resolveEffectiveHealth(store.getHealth(updatedSite.id), nowMs())
        return toV1MediaSource(updatedSite, health)
    }

    fun deleteSource(sourceId: String) {
        val removedEmby = store.deleteEmbySource(sourceId)
        if (removedEmby) {
            embyCategoriesCache.remove(sourceId)
            invalidatePlayInfoCacheForSource(sourceId)
            store.deleteHealth(sourceId)
            return
        }
        val removedAlist = store.deleteAlistSource(sourceId)
        if (removedAlist) {
            alistExploreCache.remove(sourceId)
            alistCategoriesCache.remove(sourceId)
            invalidatePlayInfoCacheForSource(sourceId)
            store.deleteHealth(sourceId)
            return
        }
        val existedInTvBox = tvBoxRepository.sites().any { it.id == sourceId }
        if (!existedInTvBox) {
            throw NoSuchElementException("片源不存在：$sourceId")
        }
        tvBoxRepository.removeSource(sourceId)
        tvBoxCategoriesCache.remove(sourceId)
        invalidatePlayInfoCacheForSource(sourceId)
        store.deleteHealth(sourceId)
    }

    fun importSources(rawInput: String): Pair<Int, List<V1MediaSource>> {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("请输入 JSON 或订阅链接")

        // 1. Direct JSON object check (could be dual-track export format {"sources":[...]} / {"source":{...}} or standard TVBox {"sites":[...]})
        if (trimmed.startsWith("{")) {
            val json = runCatching { JSONObject(trimmed) }.getOrNull()
            if (json != null && (json.has("sources") || json.has("source"))) {
                var imported = 0
                val entries = buildList {
                    json.optJSONArray("sources")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            arr.optJSONObject(i)?.let { add(it) }
                        }
                    }
                    json.optJSONObject("source")?.let { add(it) }
                }
                if (entries.isEmpty()) throw IllegalArgumentException("JSON 中没有可导入的 sources/source 数据")
                entries.forEach { entry ->
                    val p = entry.optString("provider", "tvbox").lowercase(Locale.ROOT)
                    val base = entry.optString("baseUrl", entry.optString("api")).trim()
                    val hostVal = entry.optString("host").trim()
                    if (base.isBlank() && hostVal.isBlank()) return@forEach
                    val name = entry.optString("name", "导入源")
                    val root = entry.optString("rootPath", "/")
                    val quality = entry.optString("quality", "自动")
                    val token = entry.optString("token", "")
                    val username = entry.optString("username", "")
                    val password = entry.optString("password", "")
                    val anon = entry.optBoolean("anonymous", token.isBlank() && username.isBlank())
                    val enabled = entry.optBoolean("enabled", true)
                    val schemeVal = entry.optString("scheme", "http")
                    val portVal = if (entry.isNull("port") || !entry.has("port")) null else entry.optInt("port").takeIf { it in 1..65535 }
                    val mappedProvider = when (p) {
                        "alist", "openlist" -> "alist"
                        "emby" -> "emby"
                        else -> "tvbox"
                    }
                    createOrUpdateSource(
                        sourceId = null,
                        name = name,
                        provider = mappedProvider,
                        baseUrl = base,
                        rootPath = root,
                        quality = quality,
                        token = token,
                        username = username,
                        password = password,
                        anonymous = anon,
                        enabled = enabled,
                        scheme = schemeVal,
                        host = hostVal,
                        port = portVal,
                    )
                    imported += 1
                }
                alistCategoriesCache.clear()
                embyCategoriesCache.clear()
                return imported to sources()
            }
        }

        // 2. Standard TVBox JSON / URL / Base64 / Hex (CMS type 1 & Type 3 spiders)
        val beforeIds = tvBoxRepository.sites().map { it.id }.toSet()
        val importedConfig = tvBoxRepository.importConfig(trimmed)
        tvBoxCategoriesCache.clear()
        val newCount = importedConfig.sites.count { it.id !in beforeIds }
            .let { added -> if (added > 0) added else importedConfig.sites.size }
        return newCount to sources()
    }

    fun tvBoxSubscriptions(): List<TvBoxSubscription> = tvBoxRepository.subscriptions()

    fun refreshAllTvBoxSubscriptions(): Pair<TvBoxSubscriptionSyncSummary, List<V1MediaSource>> {
        val (_, summary) = tvBoxRepository.refreshAllSubscriptions(restoreRemoved = false)
        tvBoxCategoriesCache.clear()
        return summary to sources()
    }

    fun refreshTvBoxSubscription(url: String): Pair<TvBoxSubscriptionSyncSummary, List<V1MediaSource>> {
        val (_, summary) = tvBoxRepository.refreshSubscription(url, restoreRemoved = false)
        tvBoxCategoriesCache.clear()
        return summary to sources()
    }

    fun removeTvBoxSubscription(url: String, removeSites: Boolean): List<V1MediaSource> {
        tvBoxRepository.removeSubscription(url, removeSites)
        tvBoxCategoriesCache.clear()
        return sources()
    }

    fun refreshStaleTvBoxSubscriptionsIfNeeded(
        staleThresholdMs: Long = 12L * 60 * 60_000L,
    ): Pair<TvBoxSubscriptionSyncSummary, List<V1MediaSource>>? {
        val now = nowMs()
        val stale = tvBoxRepository.subscriptions().filter { sub ->
            sub.lastSyncedAtMs <= 0L || (now - sub.lastSyncedAtMs) >= staleThresholdMs
        }
        if (stale.isEmpty()) return null
        var added = 0
        var updated = 0
        var removed = 0
        var synced = 0
        val failed = mutableListOf<String>()
        stale.forEach { sub ->
            runCatching { tvBoxRepository.refreshSubscription(sub.url, restoreRemoved = false) }
                .onSuccess { (_, diff) ->
                    synced += 1
                    added += diff.added
                    updated += diff.updated
                    removed += diff.removed
                }
                .onFailure {
                    failed += sub.url
                }
        }
        if (synced == 0) return null
        tvBoxCategoriesCache.clear()
        return TvBoxSubscriptionSyncSummary(
            subscriptionCount = synced,
            added = added,
            updated = updated,
            removed = removed,
            failedUrls = failed,
        ) to sources()
    }

    fun restoreBundledTvBoxSources(): List<V1MediaSource> {
        tvBoxRepository.useBundledConfig()
        tvBoxCategoriesCache.clear()
        return sources()
    }

    fun exportSourceJson(source: V1MediaSource): String {
        return if (source.provider == "tvbox") {
            tvBoxRepository.exportTvBoxJson(source.id)
        } else {
            source.toRedactedExportJson()
        }
    }

    // ===== Preflight & Health Ping =====

    fun preflightSource(
        provider: String,
        baseUrl: String,
        rootPath: String,
        token: String,
        username: String = "",
        password: String = "",
        anonymous: Boolean = true,
        scheme: String = "http",
        host: String = "",
        portText: String = "",
        sourceId: String? = null,
    ): V1PreflightResult {
        val normalized = provider.trim().lowercase(Locale.ROOT)
        if (normalized == "emby") {
            val savedEmby = sourceId?.takeIf { it.isNotBlank() }?.let(store::getEmbySource)
            val effectiveUser = username.ifBlank { savedEmby?.username.orEmpty() }
            val effectivePass = password.ifEmpty { savedEmby?.password.orEmpty() }
            return embyClient.preflight(
                scheme = scheme,
                host = host.ifBlank { baseUrl },
                portText = portText,
                username = effectiveUser,
                password = effectivePass,
            )
        }
        if (normalized == "alist" || normalized == "openlist") {
            val savedAlist = sourceId?.takeIf { it.isNotBlank() }?.let(store::getAlistSource)
            val effectiveToken = token.ifBlank { savedAlist?.token.orEmpty() }
            val effectiveUser = username.ifBlank { savedAlist?.username.orEmpty() }
            val effectivePass = password.ifEmpty { savedAlist?.password.orEmpty() }
            val usedSavedCredentials = (effectiveToken.isNotBlank() || effectiveUser.isNotBlank() || effectivePass.isNotBlank())
            val effectiveAnon = if (usedSavedCredentials) false else anonymous
            return alistClient.preflight(
                baseUrl = baseUrl,
                rootPath = rootPath,
                token = effectiveToken,
                username = effectiveUser,
                password = effectivePass,
                anonymous = effectiveAnon,
            )
        }
        return pingTvBoxUrl(baseUrl)
    }

    fun pingAllSources(): List<V1MediaSource> {
        val embySources = store.listEmbySources()
        val alistSources = store.listAlistSources()
        val tvBoxSites = tvBoxRepository.sites()
        val totalCount = embySources.size + alistSources.size + tvBoxSites.size
        if (totalCount == 0) return emptyList()

        val existingHealth = store.allHealth()
        val now = nowMs()
        val updates = ConcurrentHashMap<String, LocalSourceHealth>()
        val pool = Executors.newFixedThreadPool(minOf(6, totalCount))
        try {
            val tasks = buildList<Callable<Unit>> {
                embySources.forEach { src ->
                    add(Callable {
                        val res = embyClient.preflight(
                            scheme = src.scheme,
                            host = src.host,
                            portText = src.port?.toString().orEmpty(),
                            username = src.username,
                            password = src.password,
                        )
                        val prev = existingHealth[src.id] ?: LocalSourceHealth(quality = src.quality)
                        updates[src.id] = applyProbeResult(prev, res.ok, res.latencyMs, now)
                        Unit
                    })
                }
                alistSources.forEach { src ->
                    add(Callable {
                        val res = alistClient.preflight(
                            baseUrl = src.baseUrl,
                            rootPath = src.rootPath,
                            token = src.token,
                            username = src.username,
                            password = src.password,
                            anonymous = src.anonymous,
                        )
                        val prev = existingHealth[src.id] ?: LocalSourceHealth(quality = src.quality)
                        updates[src.id] = applyProbeResult(prev, res.ok, res.latencyMs, now)
                        Unit
                    })
                }
                tvBoxSites.forEach { site ->
                    add(Callable {
                        val prev = existingHealth[site.id] ?: LocalSourceHealth()
                        if (site.type == 3) {
                            val res = runCatching { tvBoxRepository.catalog(site.id, forceRefresh = true) }
                            updates[site.id] = applyProbeResult(prev, res.isSuccess, if (res.isSuccess) 60 else 0, now)
                        } else {
                            val res = pingTvBoxUrl(site.api)
                            updates[site.id] = applyProbeResult(prev, res.ok, res.latencyMs, now)
                        }
                        Unit
                    })
                }
            }
            pool.invokeAll(tasks, PING_BATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }

        // Fill timeout results for tasks cancelled before finishing
        embySources.forEach { src ->
            if (!updates.containsKey(src.id)) {
                val prev = existingHealth[src.id] ?: LocalSourceHealth(quality = src.quality)
                updates[src.id] = applyProbeResult(prev, ok = false, latencyMs = 0, nowMs = now)
            }
        }
        alistSources.forEach { src ->
            if (!updates.containsKey(src.id)) {
                val prev = existingHealth[src.id] ?: LocalSourceHealth(quality = src.quality)
                updates[src.id] = applyProbeResult(prev, ok = false, latencyMs = 0, nowMs = now)
            }
        }
        tvBoxSites.forEach { site ->
            if (!updates.containsKey(site.id)) {
                val prev = existingHealth[site.id] ?: LocalSourceHealth()
                updates[site.id] = applyProbeResult(prev, ok = false, latencyMs = 0, nowMs = now)
            }
        }
        store.bulkUpdateHealth(updates)
        return sources()
    }

    fun reportSourceFailure(sourceId: String) {
        invalidatePlayInfoCacheForSource(sourceId)
        val now = nowMs()
        store.updateHealth(sourceId) { prev ->
            applyProbeResult(prev, ok = false, latencyMs = 0, nowMs = now)
        }
    }

    // ===== Explore / Search / Detail / Playback =====

    fun explore(
        category: String = "全部",
        sort: V1SortMode = V1SortMode.HOT,
        quality: V1QualityFilter = V1QualityFilter.ALL,
        limit: Int = 90,
        sourceId: String? = null,
        categoryId: String? = null,
        folderPath: String? = null,
        page: Int = 1,
        forceRefresh: Boolean = false,
    ): V1ExploreResponse {
        val safePage = page.coerceAtLeast(1)
        val now = nowMs()
        if (forceRefresh) {
            if (!sourceId.isNullOrBlank()) {
                tvBoxCategoriesCache.remove(sourceId)
                tvBoxRepository.invalidateCategoriesCache(sourceId)
            } else {
                tvBoxCategoriesCache.clear()
                tvBoxRepository.invalidateCategoriesCache(null)
            }
        }
        val healthMap = store.allHealth()
        val enabledEmby = store.listEmbySources().filter { it.enabled }
        val enabledAlist = store.listAlistSources().filter { it.enabled }
        val enabledTvBox = tvBoxRepository.sites().filter { it.enabled }

        if (!sourceId.isNullOrBlank()) {
            enabledEmby.firstOrNull { it.id == sourceId }?.let { src ->
                return exploreSingleEmby(
                    source = src,
                    now = now,
                    categoryName = category,
                    categoryId = categoryId,
                    sort = sort,
                    quality = quality,
                    limit = limit,
                    page = safePage,
                ).also { recoverSourceCircuitOnBrowseSuccess(src.id, healthMap[src.id], now) }
            }
            enabledTvBox.firstOrNull { it.id == sourceId }?.let { site ->
                return exploreSingleTvBox(
                    site = site,
                    healthMap = healthMap,
                    categoryName = category,
                    categoryId = categoryId,
                    sort = sort,
                    quality = quality,
                    limit = limit,
                    page = safePage,
                    forceRefresh = forceRefresh,
                ).also { recoverSourceCircuitOnBrowseSuccess(site.id, healthMap[site.id], now) }
            }
            enabledAlist.firstOrNull { it.id == sourceId }?.let { src ->
                return exploreSingleAlist(
                    source = src,
                    now = now,
                    categoryName = category,
                    categoryId = categoryId,
                    folderPath = folderPath,
                    sort = sort,
                    quality = quality,
                    limit = limit,
                    page = safePage,
                ).also { recoverSourceCircuitOnBrowseSuccess(src.id, healthMap[src.id], now) }
            }
            // Explicit single-source request must never fall through to all-source aggregation.
            return V1ExploreResponse(
                categories = listOf("全部"),
                hero = emptyList(),
                items = emptyList(),
                total = 0,
                categoryItems = listOf(V1CatalogCategory("", "全部")),
                folders = emptyList(),
                currentFolderPath = null,
                page = safePage,
                hasMore = false,
            )
        }

        val activeEmby = enabledEmby.filter { !isCircuitOpen(healthMap[it.id], now) }
        val activeAlist = enabledAlist.filter { !isCircuitOpen(healthMap[it.id], now) }
        val activeTvBox = enabledTvBox.filter { !isCircuitOpen(healthMap[it.id], now) }

        val wallTvBox = activeTvBox.filter { it.layout != "feed" && it.layout != "live" }
        return exploreAggregated(
            activeEmby = activeEmby,
            activeAlist = activeAlist,
            activeTvBox = wallTvBox,
            healthMap = healthMap,
            now = now,
            categoryName = category,
            categoryId = categoryId,
            sort = sort,
            quality = quality,
            limit = limit,
            page = safePage,
        )
    }

    private fun exploreSingleEmby(
        source: LocalEmbySource,
        now: Long,
        categoryName: String,
        categoryId: String?,
        sort: V1SortMode,
        quality: V1QualityFilter,
        limit: Int,
        page: Int,
    ): V1ExploreResponse {
        val catItems = runCatching { loadEmbyCategoriesCached(source, now) }
            .getOrDefault(listOf(V1CatalogCategory("", "全部")))
        val effectiveViewId = categoryId?.takeIf { it.isNotBlank() }
            ?: categoryName.takeIf { it.isNotBlank() && it != "全部" }?.let { label ->
                catItems.firstOrNull { it.name == label }?.id?.takeIf { it.isNotBlank() }
            }
        val resolvedCatLabel = catItems.firstOrNull { it.id == effectiveViewId }?.name

        val embyPage = embyClient.browseItems(
            source = source,
            parentViewId = effectiveViewId,
            categoryLabel = resolvedCatLabel,
            sort = sort,
            quality = quality,
            page = page,
            pageSize = 42,
        )
        val candidates = embyPage.items.map { media -> SourceCandidate.Emby(source, media) }
        val aggregated = aggregateCandidates(candidates)
        aggregated.forEach { rec -> aggregatedRecords[rec.item.id] = rec }

        val items = aggregated.map { it.item }.take(limit)
        val hero = if (page == 1 && effectiveViewId == null) {
            pickRandomHeroItems(items)
        } else {
            emptyList()
        }
        return V1ExploreResponse(
            categories = catItems.map { it.name },
            hero = hero,
            items = items,
            total = embyPage.total.takeIf { it > 0 } ?: items.size,
            categoryItems = catItems,
            folders = emptyList(),
            currentFolderPath = null,
            page = page,
            hasMore = embyPage.hasMore,
        )
    }

    private fun exploreSingleTvBox(
        site: TvBoxSite,
        healthMap: Map<String, LocalSourceHealth>,
        categoryName: String,
        categoryId: String?,
        sort: V1SortMode,
        quality: V1QualityFilter,
        limit: Int,
        page: Int,
        forceRefresh: Boolean = false,
    ): V1ExploreResponse {
        val cats = runCatching { loadTvBoxCategoriesCached(site, forceRefresh = forceRefresh) }.getOrDefault(emptyList())
        val catItems = buildList {
            add(V1CatalogCategory("", "全部"))
            cats.distinctBy { it.id }.forEach { add(V1CatalogCategory(it.id, it.name)) }
        }
        val effectiveCatId = categoryId?.takeIf { it.isNotBlank() }
            ?: categoryName.takeIf { it.isNotBlank() && it != "全部" }?.let { label ->
                cats.firstOrNull { it.name == label }?.id
            }
        val resolvedCatLabel = cats.firstOrNull { it.id == effectiveCatId }?.name

        val tvPage = tvBoxRepository.categoryPage(
            sourceId = site.id,
            categoryId = effectiveCatId,
            page = page,
            forceRefresh = forceRefresh,
            allowStaleWhileRevalidate = TvBoxCachePolicy.ENHANCED_CACHE_ENABLED && !forceRefresh,
        )
        if (!forceRefresh && tvPage.nextPage != null) {
            tvBoxRepository.prefetchNextCategoryPage(site.id, effectiveCatId, tvPage.nextPage)
        }
        val sourceQuality = healthMap[site.id]?.quality ?: "自动"
        val candidates = tvPage.items.map { movie ->
            SourceCandidate.TvBox(
                site = site,
                movie = movie,
                sourceQuality = sourceQuality,
                overrideCategory = resolvedCatLabel,
            )
        }
        val aggregated = aggregateCandidates(candidates)
        aggregated.forEach { rec -> aggregatedRecords[rec.item.id] = rec }

        val filtered = filterAndSortItems(
            items = aggregated.map { it.item },
            quality = quality,
            sort = sort,
            preserveOrderOnHot = true,
        )
        val hero = if (page == 1 && effectiveCatId == null) {
            pickRandomHeroItems(filtered)
        } else {
            emptyList()
        }
        val hasMore = tvPage.nextPage != null || (tvPage.pageCount > page && tvPage.items.isNotEmpty())
        return V1ExploreResponse(
            categories = catItems.map { it.name },
            hero = hero,
            items = filtered.take(limit),
            total = tvPage.total.takeIf { it > 0 } ?: filtered.size,
            categoryItems = catItems,
            folders = emptyList(),
            currentFolderPath = null,
            page = page,
            hasMore = hasMore,
        )
    }

    private fun exploreSingleAlist(
        source: LocalAlistSource,
        now: Long,
        categoryName: String,
        categoryId: String?,
        folderPath: String?,
        sort: V1SortMode,
        quality: V1QualityFilter,
        limit: Int,
        page: Int,
    ): V1ExploreResponse {
        val catItems = runCatching { loadAlistCategoriesCached(source, now) }
            .getOrDefault(listOf(V1CatalogCategory("", "全部")))
        val matchedCatPath = categoryId?.takeIf { it.isNotBlank() }
            ?: categoryName.takeIf { it.isNotBlank() && it != "全部" }?.let { label ->
                catItems.firstOrNull { it.name == label }?.id?.takeIf { it.isNotBlank() }
            }
        val effectivePath = folderPath?.takeIf { it.isNotBlank() }
            ?: matchedCatPath
            ?: source.rootPath

        val browse = alistClient.browseDirectory(source, effectivePath, page = page, perPage = 40)
        val allGroups = if (page == 1 && matchedCatPath == null && folderPath.isNullOrBlank()) {
            val subGroups = runCatching { loadAlistGroupsCached(source, now) }.getOrDefault(emptyList())
            (browse.groups + subGroups).distinctBy { it.groupKey }
        } else {
            browse.groups
        }
        val candidates = allGroups.map { g -> SourceCandidate.Alist(source, g) }
        val aggregated = aggregateCandidates(candidates)
        aggregated.forEach { rec -> aggregatedRecords[rec.item.id] = rec }

        val filtered = filterAndSortItems(
            items = aggregated.map { it.item },
            quality = quality,
            sort = sort,
            preserveOrderOnHot = true,
        )
        val isRootOverview = page == 1 && matchedCatPath == null && folderPath.isNullOrBlank()
        val hero = if (isRootOverview) {
            pickRandomHeroItems(filtered)
        } else {
            emptyList()
        }
        return V1ExploreResponse(
            categories = catItems.map { it.name },
            hero = hero,
            items = filtered.take(limit),
            total = browse.total.takeIf { it > 0 } ?: filtered.size,
            categoryItems = catItems,
            folders = if (page == 1) browse.folders else emptyList(),
            currentFolderPath = browse.currentPath,
            page = page,
            hasMore = browse.hasMore,
        )
    }

    private fun exploreAggregated(
        activeEmby: List<LocalEmbySource>,
        activeAlist: List<LocalAlistSource>,
        activeTvBox: List<TvBoxSite>,
        healthMap: Map<String, LocalSourceHealth>,
        now: Long,
        categoryName: String,
        categoryId: String?,
        sort: V1SortMode,
        quality: V1QualityFilter,
        limit: Int,
        page: Int,
    ): V1ExploreResponse {
        val totalSources = activeEmby.size + activeAlist.size + activeTvBox.size
        val embyCatMap = ConcurrentHashMap<String, List<V1CatalogCategory>>()
        val alistCatMap = ConcurrentHashMap<String, List<V1CatalogCategory>>()
        val tvCatMap = ConcurrentHashMap<String, List<TvBoxCategory>>()

        if (totalSources > 0) {
            val catPool = Executors.newFixedThreadPool(minOf(6, totalSources))
            try {
                val catFutures = buildList<Future<Unit>> {
                    activeEmby.forEach { src ->
                        add(catPool.submit(Callable {
                            embyCatMap[src.id] = runCatching { loadEmbyCategoriesCached(src, now) }
                                .getOrDefault(listOf(V1CatalogCategory("", "全部")))
                            Unit
                        }))
                    }
                    activeAlist.forEach { src ->
                        add(catPool.submit(Callable {
                            alistCatMap[src.id] = runCatching { loadAlistCategoriesCached(src, now) }
                                .getOrDefault(listOf(V1CatalogCategory("", "全部")))
                            Unit
                        }))
                    }
                    activeTvBox.forEach { site ->
                        add(catPool.submit(Callable {
                            tvCatMap[site.id] = runCatching { loadTvBoxCategoriesCached(site) }
                                .getOrDefault(emptyList())
                            Unit
                        }))
                    }
                }
                val catDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4L)
                for (f in catFutures) {
                    val rem = (catDeadline - System.nanoTime()).coerceAtLeast(1L)
                    runCatching { f.get(rem, TimeUnit.NANOSECONDS) }
                }
            } finally {
                catPool.shutdownNow()
            }
        }

        // Aggregate real category names ranked by cross-source frequency
        val freq = linkedMapOf<String, Int>()
        embyCatMap.values.flatten().forEach { cat ->
            val n = cat.name.trim()
            if (n.isNotEmpty() && n != "全部") freq[n] = (freq[n] ?: 0) + 1
        }
        tvCatMap.values.flatten().forEach { cat ->
            val n = cat.name.trim()
            if (n.isNotEmpty() && n != "全部") freq[n] = (freq[n] ?: 0) + 1
        }
        alistCatMap.values.flatten().forEach { cat ->
            val n = cat.name.trim()
            if (n.isNotEmpty() && n != "全部") freq[n] = (freq[n] ?: 0) + 1
        }
        val rankedNames = freq.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(24)
        val catItems = listOf(V1CatalogCategory("", "全部")) + rankedNames.map { V1CatalogCategory(it, it) }

        val targetCatName = categoryId?.takeIf { it.isNotBlank() && it != "全部" }
            ?: categoryName.takeIf { it.isNotBlank() && it != "全部" }

        val candidates = mutableListOf<SourceCandidate>()
        var anyHasMore = false

        if (totalSources > 0) {
            val pool = Executors.newFixedThreadPool(minOf(6, totalSources))
            try {
                val futures = buildList<Future<Pair<List<SourceCandidate>, Boolean>>> {
                    activeEmby.forEach { src ->
                        add(pool.submit(Callable {
                            val views = embyCatMap[src.id].orEmpty()
                            val matchedView = if (targetCatName == null) {
                                null
                            } else {
                                views.firstOrNull {
                                    it.id.isNotBlank() && (
                                        it.name.equals(targetCatName, ignoreCase = true) ||
                                            it.name.contains(targetCatName, ignoreCase = true) ||
                                            targetCatName.contains(it.name, ignoreCase = true)
                                        )
                                } ?: return@Callable emptyList<SourceCandidate>() to false
                            }
                            val embyPage = embyClient.browseItems(
                                source = src,
                                parentViewId = matchedView?.id,
                                categoryLabel = matchedView?.name,
                                sort = sort,
                                quality = quality,
                                page = page,
                                pageSize = 36,
                            )
                            embyPage.items.map { m -> SourceCandidate.Emby(src, m) } to embyPage.hasMore
                        }))
                    }
                    activeAlist.forEach { src ->
                        add(pool.submit(Callable {
                            if (targetCatName == null) {
                                if (page == 1) {
                                    val groups = loadAlistGroupsCached(src, now)
                                    groups.map { g -> SourceCandidate.Alist(src, g) } to false
                                } else {
                                    emptyList<SourceCandidate>() to false
                                }
                            } else {
                                val dirs = alistCatMap[src.id].orEmpty()
                                val matched = dirs.firstOrNull {
                                    it.id.isNotBlank() && (
                                        it.name.equals(targetCatName, ignoreCase = true) ||
                                            it.name.contains(targetCatName, ignoreCase = true) ||
                                            targetCatName.contains(it.name, ignoreCase = true)
                                        )
                                }
                                if (matched == null) {
                                    emptyList<SourceCandidate>() to false
                                } else {
                                    val browse = alistClient.browseDirectory(src, matched.id, page = page, perPage = 40)
                                    browse.groups.map { g -> SourceCandidate.Alist(src, g) } to browse.hasMore
                                }
                            }
                        }))
                    }
                    activeTvBox.forEach { site ->
                        add(pool.submit(Callable {
                            val siteCats = tvCatMap[site.id].orEmpty()
                            val matchedCat = if (targetCatName == null) {
                                null
                            } else {
                                siteCats.firstOrNull {
                                    it.name.equals(targetCatName, ignoreCase = true) ||
                                        it.name.contains(targetCatName, ignoreCase = true) ||
                                        targetCatName.contains(it.name, ignoreCase = true)
                                } ?: return@Callable emptyList<SourceCandidate>() to false
                            }
                            val tvPage = tvBoxRepository.categoryPage(
                                sourceId = site.id,
                                categoryId = matchedCat?.id,
                                page = page,
                                forceRefresh = false,
                                allowStaleWhileRevalidate = TvBoxCachePolicy.ENHANCED_CACHE_ENABLED,
                            )
                            val sourceQuality = healthMap[site.id]?.quality ?: "自动"
                            val list = tvPage.items.map { movie ->
                                SourceCandidate.TvBox(
                                    site = site,
                                    movie = movie,
                                    sourceQuality = sourceQuality,
                                    overrideCategory = matchedCat?.name,
                                )
                            }
                            val more = tvPage.nextPage != null || (tvPage.pageCount > page && tvPage.items.isNotEmpty())
                            list to more
                        }))
                    }
                }
                val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(EXPLORE_TIMEOUT_SECONDS)
                for (future in futures) {
                    val remainingNs = (deadlineNs - System.nanoTime()).coerceAtLeast(1L)
                    runCatching { future.get(remainingNs, TimeUnit.NANOSECONDS) }
                        .onSuccess { (list, more) ->
                            candidates.addAll(list)
                            if (more) anyHasMore = true
                        }
                }
            } finally {
                pool.shutdownNow()
            }
        }

        val aggregated = aggregateCandidates(candidates)
        aggregated.forEach { rec -> aggregatedRecords[rec.item.id] = rec }

        val filtered = filterAndSortItems(
            items = aggregated.map { it.item },
            quality = quality,
            sort = sort,
            preserveOrderOnHot = false,
        )
        val hero = if (page == 1 && targetCatName == null) {
            pickRandomHeroItems(filtered)
        } else {
            emptyList()
        }

        return V1ExploreResponse(
            categories = catItems.map { it.name },
            hero = hero,
            items = filtered.take(limit),
            total = filtered.size,
            categoryItems = catItems,
            folders = emptyList(),
            currentFolderPath = null,
            page = page,
            hasMore = anyHasMore,
        )
    }

    private fun filterAndSortItems(
        items: List<V1MediaItem>,
        quality: V1QualityFilter,
        sort: V1SortMode,
        preserveOrderOnHot: Boolean,
    ): List<V1MediaItem> {
        val byQuality = items.filter { item ->
            quality == V1QualityFilter.ALL ||
                item.qualityTag.contains("4K", ignoreCase = true) ||
                item.qualityTag.contains("2160", ignoreCase = true)
        }
        return when (sort) {
            V1SortMode.HOT -> if (preserveOrderOnHot) {
                byQuality
            } else {
                byQuality.sortedWith(
                    compareByDescending<V1MediaItem> { it.routesCount }
                        .thenByDescending { it.hot }
                        .thenByDescending { it.year },
                )
            }
            V1SortMode.RATING -> byQuality.sortedWith(
                compareByDescending<V1MediaItem> { it.rating }.thenByDescending { it.hot },
            )
            V1SortMode.YEAR -> byQuality.sortedWith(
                compareByDescending<V1MediaItem> { it.year }.thenByDescending { it.hot },
            )
            V1SortMode.TITLE -> byQuality.sortedWith(
                compareBy<V1MediaItem> { it.title.lowercase(Locale.ROOT) }.thenByDescending { it.year },
            )
        }
    }

    fun search(
        query: String,
        sourceFilter: V1SourceFilter = V1SourceFilter.ALL,
    ): V1SearchResponse = searchStreaming(query, sourceFilter, onPartial = null)

    /**
     * Streams aggregated search results incrementally as each source responds via
     * ExecutorCompletionService so fast Emby/AList sources render immediately without waiting
     * for slow TVBox sites.
     */
    fun searchStreaming(
        query: String,
        sourceFilter: V1SourceFilter = V1SourceFilter.ALL,
        onPartial: ((V1SearchResponse) -> Unit)? = null,
    ): V1SearchResponse {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return V1SearchResponse(query = "", items = emptyList(), sourcesQueried = 0, sourcesCompleted = 0, sourcesFailed = 0)
        }
        val now = nowMs()
        val healthMap = store.allHealth()
        val embyTargets = if (sourceFilter == V1SourceFilter.ALL || sourceFilter == V1SourceFilter.EMBY) {
            store.listEmbySources().filter { it.enabled && !isCircuitOpen(healthMap[it.id], now) }
        } else {
            emptyList()
        }
        val alistTargets = if (sourceFilter == V1SourceFilter.ALL || sourceFilter == V1SourceFilter.ALIST) {
            store.listAlistSources().filter { it.enabled && !isCircuitOpen(healthMap[it.id], now) }
        } else {
            emptyList()
        }
        val tvBoxTargets = if (sourceFilter == V1SourceFilter.ALL || sourceFilter == V1SourceFilter.TVBOX) {
            tvBoxRepository.sites().filter {
                it.enabled && it.searchable && it.layout != "feed" && it.layout != "live" && !isCircuitOpen(healthMap[it.id], now)
            }
        } else {
            emptyList()
        }

        val queried = embyTargets.size + alistTargets.size + tvBoxTargets.size
        if (queried == 0) {
            return V1SearchResponse(query = cleanQuery, items = emptyList(), sourcesQueried = 0, sourcesCompleted = 0, sourcesFailed = 0)
        }

        val candidates = mutableListOf<SourceCandidate>()
        var completed = 0
        var failed = 0
        val pool = Executors.newFixedThreadPool(minOf(6, queried))
        val completion = ExecutorCompletionService<List<SourceCandidate>>(pool)
        try {
            embyTargets.forEach { src ->
                completion.submit {
                    embyClient.searchItems(src, cleanQuery).map { m -> SourceCandidate.Emby(src, m) }
                }
            }
            alistTargets.forEach { src ->
                completion.submit {
                    alistClient.searchMedia(src, cleanQuery).map { g -> SourceCandidate.Alist(src, g) }
                }
            }
            tvBoxTargets.forEach { site ->
                completion.submit {
                    val page = tvBoxRepository.search(site.id, cleanQuery, page = 1)
                    page.items.map { movie ->
                        SourceCandidate.TvBox(
                            site = site,
                            movie = movie,
                            sourceQuality = healthMap[site.id]?.quality ?: "自动",
                        )
                    }
                }
            }

            val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(SEARCH_TIMEOUT_SECONDS)
            var received = 0
            while (received < queried) {
                val remainingNs = deadlineNs - System.nanoTime()
                if (remainingNs <= 0L) {
                    failed += (queried - received)
                    break
                }
                val finished = runCatching { completion.poll(remainingNs, TimeUnit.NANOSECONDS) }.getOrNull()
                if (finished == null) {
                    failed += (queried - received)
                    break
                }
                received += 1
                val result = runCatching { finished.get() }
                if (result.isSuccess) {
                    completed += 1
                    val batch = result.getOrDefault(emptyList())
                    if (batch.isNotEmpty()) {
                        candidates.addAll(batch)
                        if (onPartial != null) {
                            val partialAgg = aggregateCandidates(candidates)
                            partialAgg.forEach { rec -> aggregatedRecords[rec.item.id] = rec }
                            onPartial(
                                V1SearchResponse(
                                    query = cleanQuery,
                                    items = rankSearchItems(partialAgg.map { it.item }, cleanQuery),
                                    sourcesQueried = queried,
                                    sourcesCompleted = completed,
                                    sourcesFailed = failed,
                                ),
                            )
                        }
                    }
                } else {
                    failed += 1
                }
            }
        } finally {
            pool.shutdownNow()
        }

        val aggregated = aggregateCandidates(candidates)
        aggregated.forEach { rec -> aggregatedRecords[rec.item.id] = rec }
        return V1SearchResponse(
            query = cleanQuery,
            items = rankSearchItems(aggregated.map { it.item }, cleanQuery),
            sourcesQueried = queried,
            sourcesCompleted = completed,
            sourcesFailed = failed,
        )
    }

    fun detail(itemId: String, fallbackItem: V1MediaItem? = null): V1MediaDetail {
        var record = aggregatedRecords[itemId]
        if (record == null && fallbackItem != null && fallbackItem.title.isNotBlank()) {
            // Rehydrate candidates from active sources if opened cold from persisted Favorites / History
            search(fallbackItem.title, V1SourceFilter.ALL)
            record = aggregatedRecords[itemId] ?: aggregatedRecords.values.firstOrNull {
                normalizeTitle(it.item.title) == normalizeTitle(fallbackItem.title)
            }
        }
        if (record == null) {
            val cachedDetail = detailCache[itemId]
            if (cachedDetail != null) return cachedDetail
            if (fallbackItem != null) {
                return V1MediaDetail(
                    item = fallbackItem,
                    synopsis = "该条目来自本地收藏或历史，请确认对应片源已开启且网络可达后重试。",
                    routes = emptyList(),
                )
            }
            throw NoSuchElementException("未找到影片详情，请刷新列表后重试")
        }

        val now = nowMs()
        val healthMap = store.allHealth()
        val embyById = store.listEmbySources().associateBy { it.id }
        val alistById = store.listAlistSources().associateBy { it.id }
        val tvBoxById = tvBoxRepository.sites().associateBy { it.id }
        val routes = mutableListOf<V1MediaRoute>()
        var director = ""
        var cast = ""
        var synopsis = ""
        var people: List<V1PersonItem> = emptyList()
        var genres: List<String> = emptyList()
        var tags: List<String> = emptyList()
        var studios: List<V1StudioItem> = emptyList()
        var logoUrl = record.item.logoUrl
        var similarItems: List<V1MediaItem> = emptyList()
        var mediaSpecs: List<String> = emptyList()
        var officialRating = ""
        var embyResumeEpisode: Int? = null
        var embyResumePositionSec = 0.0
        var embyResumeRouteId: String? = null

        val pool = Executors.newFixedThreadPool(minOf(4, record.candidates.size.coerceAtLeast(1)))
        try {
            val futures = record.candidates.map { candidate ->
                pool.submit(Callable {
                    when (candidate) {
                        is SourceCandidate.Emby -> {
                            val src = embyById[candidate.source.id] ?: candidate.source
                            val health = resolveEffectiveHealth(healthMap[src.id], now)
                            val embyDetail = embyClient.fetchDetailRoutes(
                                source = src,
                                embyItemId = candidate.media.embyId,
                                latencyMs = health.latencyMs ?: 30,
                                circuit = health.circuitState,
                                healthBadge = deriveHealthBadge(health),
                            )
                            val bindings = embyDetail.episodeTargetsByRoute.mapValues { (_, epMap) ->
                                EmbyRouteBinding(src.id, epMap)
                            }
                            val simRecords = if (embyDetail.similarItems.isNotEmpty()) {
                                aggregateCandidates(embyDetail.similarItems.map { SourceCandidate.Emby(src, it) })
                            } else {
                                emptyList()
                            }
                            simRecords.forEach { aggregatedRecords[it.item.id] = it }
                            ResolvedCandidateRoutes(
                                routes = embyDetail.routes,
                                director = embyDetail.director.ifBlank { candidate.director },
                                cast = embyDetail.cast.ifBlank { candidate.cast },
                                synopsis = embyDetail.synopsis.ifBlank { candidate.synopsis },
                                people = embyDetail.people,
                                genres = embyDetail.genres,
                                tags = embyDetail.tags,
                                studios = embyDetail.studios,
                                logoUrl = embyDetail.logoUrl.ifBlank { candidate.logoUrl },
                                similarItems = simRecords.map { it.item },
                                mediaSpecs = embyDetail.mediaSpecs,
                                officialRating = embyDetail.officialRating,
                                embyResumeEpisode = embyDetail.resumeEpisode,
                                embyResumePositionSec = embyDetail.resumePositionSec,
                                embyResumeRouteId = embyDetail.resumeRouteId,
                                embyBindings = bindings,
                            )
                        }
                        is SourceCandidate.Alist -> {
                            val src = alistById[candidate.source.id] ?: candidate.source
                            val health = resolveEffectiveHealth(healthMap[src.id], now)
                            val eps = candidate.group.episodes.map { ep ->
                                V1EpisodeItem(
                                    episodeId = ep.path,
                                    num = ep.num,
                                    name = ep.name,
                                    title = ep.name,
                                    duration = 2700,
                                )
                            }
                            ResolvedCandidateRoutes(
                                routes = listOf(
                                    V1MediaRoute(
                                        routeId = "alist:${src.id}:${encodeKey(candidate.group.groupKey)}",
                                        sourceId = src.id,
                                        provider = "alist",
                                        name = "${src.name} · 直连",
                                        shortName = src.name,
                                        protocol = "AList · 302 直链",
                                        quality = candidate.group.qualityTag,
                                        latencyMs = health.latencyMs ?: 35,
                                        circuit = health.circuitState,
                                        health = deriveHealthBadge(health),
                                        isDefault = false,
                                        episodes = eps,
                                    ),
                                ),
                                director = "",
                                cast = "",
                                synopsis = "AList 网盘直连播放（共 ${eps.size} 集）",
                            )
                        }
                        is SourceCandidate.TvBox -> {
                            val site = tvBoxById[candidate.site.id] ?: candidate.site
                            val health = resolveEffectiveHealth(healthMap[site.id], now)
                            val tvDetail = tvBoxRepository.detail(candidate.movie)
                            val routeBindings = mutableMapOf<String, TvBoxRouteBinding>()
                            val mappedRoutes = tvDetail.playLines.map { line ->
                                val eps = line.episodes.mapIndexed { idx, ep ->
                                    V1EpisodeItem(
                                        episodeId = "${line.id}:${ep.id}",
                                        num = idx + 1,
                                        name = ep.name,
                                        title = ep.name,
                                        duration = 2700,
                                    )
                                }
                                val routeId = "tvbox:${encodeKey(site.id)}:${tvDetail.movie.id}:${encodeKey(line.id)}"
                                routeBindings[routeId] = TvBoxRouteBinding(tvDetail, line.id)
                                ResolvedCandidateRoutes(
                                    routes = listOf(
                                        V1MediaRoute(
                                            routeId = routeId,
                                            sourceId = site.id,
                                            provider = "tvbox",
                                            name = if (tvDetail.playLines.size > 1) "${site.name} · ${line.name}" else site.name,
                                            shortName = if (tvDetail.playLines.size > 1) "${site.name}-${line.name}" else site.name,
                                            protocol = if (site.type == 3) "TVBox · 爬虫" else "TVBox · CMS",
                                            quality = health.quality.takeIf { it != "自动" }
                                                ?: LocalAlistClient.extractQuality(
                                                    "${candidate.movie.overview} ${candidate.movie.title}",
                                                    "1080P",
                                                ),
                                            latencyMs = health.latencyMs ?: 120,
                                            circuit = health.circuitState,
                                            health = deriveHealthBadge(health),
                                            isDefault = false,
                                            episodes = eps,
                                        ),
                                    ),
                                    director = "",
                                    cast = "",
                                    synopsis = tvDetail.movie.overview.ifBlank { "TVBox 本地直连线路" },
                                )
                            }
                            ResolvedCandidateRoutes(
                                routes = mappedRoutes.flatMap { it.routes },
                                director = "",
                                cast = "",
                                synopsis = tvDetail.movie.overview.ifBlank { "TVBox 本地直连线路" },
                                tvBoxDetail = tvDetail,
                                routeBindings = routeBindings,
                            )
                        }
                    }
                })
            }

            futures.forEach { future ->
                runCatching { future.get(8, TimeUnit.SECONDS) }.onSuccess { res ->
                    routes.addAll(res.routes)
                    if (synopsis.isBlank() && res.synopsis.isNotBlank()) synopsis = res.synopsis
                    if (director.isBlank() && res.director.isNotBlank()) director = res.director
                    if (cast.isBlank() && res.cast.isNotBlank()) cast = res.cast
                    if (people.isEmpty() && res.people.isNotEmpty()) people = res.people
                    if (genres.isEmpty() && res.genres.isNotEmpty()) genres = res.genres
                    if (tags.isEmpty() && res.tags.isNotEmpty()) tags = res.tags
                    if (studios.isEmpty() && res.studios.isNotEmpty()) studios = res.studios
                    if (logoUrl.isBlank() && res.logoUrl.isNotBlank()) logoUrl = res.logoUrl
                    if (similarItems.isEmpty() && res.similarItems.isNotEmpty()) similarItems = res.similarItems
                    if (mediaSpecs.isEmpty() && res.mediaSpecs.isNotEmpty()) mediaSpecs = res.mediaSpecs
                    if (officialRating.isBlank() && res.officialRating.isNotBlank()) officialRating = res.officialRating
                    if (embyResumeEpisode == null && res.embyResumeEpisode != null) {
                        embyResumeEpisode = res.embyResumeEpisode
                        embyResumePositionSec = res.embyResumePositionSec
                        embyResumeRouteId = res.embyResumeRouteId
                    }
                    res.tvBoxDetail?.let { tvDetail ->
                        detailCache["tvbox:${tvDetail.sourceId}:${tvDetail.movie.id}"] =
                            V1MediaDetail(item = record.item, routes = res.routes)
                    }
                    tvBoxRouteBindings.putAll(res.routeBindings)
                    embyRouteBindings.putAll(res.embyBindings)
                }
            }
        } finally {
            pool.shutdownNow()
        }

        val sortedRoutes = routes.sortedWith(
            compareBy<V1MediaRoute> { it.isOpenCircuit }
                .thenByDescending { it.isEmbyTrack || it.isAlistTrack }
                .thenBy { it.latencyMs },
        ).mapIndexed { index, route ->
            route.copy(isDefault = index == 0)
        }

        val maxEps = sortedRoutes.maxOfOrNull { it.episodes.size } ?: record.item.episodesCount
        val resolvedDetail = V1MediaDetail(
            item = record.item.copy(
                episodesCount = maxEps.coerceAtLeast(1),
                routesCount = sortedRoutes.size.coerceAtLeast(1),
            ),
            director = director,
            cast = cast,
            synopsis = synopsis.ifBlank { "暂无剧情简介。" },
            routes = sortedRoutes,
            people = people,
            genres = genres,
            tags = tags,
            studios = studios,
            logoUrl = logoUrl,
            similarItems = similarItems,
            mediaSpecs = mediaSpecs,
            officialRating = officialRating,
            embyResumeEpisode = embyResumeEpisode,
            embyResumePositionSec = embyResumePositionSec,
            embyResumeRouteId = embyResumeRouteId,
        )
        detailCache[itemId] = resolvedDetail
        if (fallbackItem != null && fallbackItem.id != itemId) {
            detailCache[fallbackItem.id] = resolvedDetail
        }
        return resolvedDetail
    }

    fun discoverByFacet(
        personId: String? = null,
        personName: String? = null,
        genre: String? = null,
        tag: String? = null,
        studioId: String? = null,
        studioName: String? = null,
        preferredSourceId: String? = null,
    ): List<V1MediaItem> {
        val enabledEmby = store.listEmbySources().filter { it.enabled }
        val orderedEmby = if (!preferredSourceId.isNullOrBlank()) {
            enabledEmby.sortedByDescending { it.id == preferredSourceId }
        } else {
            enabledEmby
        }
        val candidates = mutableListOf<SourceCandidate>()
        for (src in orderedEmby) {
            val found = runCatching {
                embyClient.queryByFacet(
                    source = src,
                    personId = personId,
                    genre = genre,
                    tag = tag,
                    studioId = studioId,
                    studio = studioName,
                    limit = 48,
                )
            }.getOrDefault(emptyList())
            found.forEach { media ->
                candidates += SourceCandidate.Emby(src, media)
            }
            if (candidates.isNotEmpty() && src.id == preferredSourceId) break
        }
        if (candidates.isNotEmpty()) {
            val records = aggregateCandidates(candidates)
            records.forEach { aggregatedRecords[it.item.id] = it }
            return records.map { it.item }
        }
        val fallbackQuery = personName?.takeIf { it.isNotBlank() }
            ?: studioName?.takeIf { it.isNotBlank() }
            ?: genre?.takeIf { it.isNotBlank() }
            ?: tag?.takeIf { it.isNotBlank() }
            ?: return emptyList()
        return search(fallbackQuery, V1SourceFilter.ALL).items
    }

    private val tvBoxRouteBindings = BoundedTtlCache<String, TvBoxRouteBinding>(maxEntries = 240, ttlMs = 30L * 60_000L, clockMs = nowMs)
    private val embyRouteBindings = BoundedTtlCache<String, EmbyRouteBinding>(maxEntries = 240, ttlMs = 30L * 60_000L, clockMs = nowMs)
    private val activeEmbyMediaSourceByRouteEp = ConcurrentHashMap<String, String>()
    private val playInfoCache = ConcurrentHashMap<String, CachedPlayInfo>()

    private fun invalidatePlayInfoCacheForSource(sourceId: String) {
        val iterator = playInfoCache.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.info.sourceId == sourceId) {
                iterator.remove()
            }
        }
    }

    fun sourceDisplayName(sourceId: String): String {
        val raw = sourceId.trim()
        if (raw.isEmpty()) return ""
        val stripped = raw.removePrefix("tvbox:").removePrefix("alist:").removePrefix("emby:")
        tvBoxRepository.config()?.sites?.firstOrNull { it.id == stripped || it.id == raw }?.let { return it.name }
        store.getAlistSource(stripped)?.let { return it.name }
        store.getEmbySource(stripped)?.let { return it.name }
        return raw
    }

    fun playInfo(
        itemId: String,
        routeId: String? = null,
        episode: Int = 1,
        bypassCache: Boolean = false,
    ): V1PlayInfo {
        var resolvedDetail: V1MediaDetail? = null
        var selectedRoute: V1MediaRoute? = null
        var targetEpisode: V1EpisodeItem? = null
        var reportedByTvBox = false
        try {
            val detail = detailCache[itemId] ?: detail(itemId)
            resolvedDetail = detail
            val route = routeId?.let { target ->
                detail.routes.firstOrNull { it.routeId == target }
            } ?: detail.routes.firstOrNull { !it.isOpenCircuit }
                ?: detail.routes.firstOrNull()
                ?: throw IOException("当前影片暂无可用播放线路")
            selectedRoute = route

            val epIndex = (episode.coerceAtLeast(1) - 1)
                .coerceIn(0, (route.episodes.size - 1).coerceAtLeast(0))
            val ep = route.episodes.getOrNull(epIndex)
                ?: throw IOException("线路「${route.shortName}」没有第 $episode 集")
            targetEpisode = ep

            val cacheKey = "${detail.item.id}|${route.routeId}|${ep.num}"
            val now = nowMs()
            if (!bypassCache) {
                val cached = playInfoCache[cacheKey]
                if (cached != null && now - cached.fetchedAtMs <= PLAY_INFO_CACHE_TTL_MS) {
                    return cached.info
                }
            } else {
                playInfoCache.remove(cacheKey)
            }

            val fallbackChain = detail.routes
                .filter { it.routeId != route.routeId }
                .map { V1FallbackRouteRef(it.routeId, it.shortName, it.provider) }

            val resultInfo: V1PlayInfo = if (route.isEmbyTrack) {
                val embySource = store.getEmbySource(route.sourceId)
                    ?: throw IOException("Emby 片源已被移除")
                val binding = embyRouteBindings[route.routeId]
                val target = binding?.episodeTargets?.get(ep.num)
                    ?: binding?.episodeTargets?.values?.elementAtOrNull(epIndex)
                    ?: EmbyPlayableTarget(ep.episodeId, null)
                val resolved = (if (!bypassCache) embyClient.buildFastDirectStream(embySource, target) else null)
                    ?: embyClient.resolvePlayInfo(
                        source = embySource,
                        playableItemId = target.playableItemId,
                        preferredMediaSourceId = target.mediaSourceId,
                    )
                resolved.mediaSourceId?.let { msId ->
                    activeEmbyMediaSourceByRouteEp["${route.routeId}:${ep.num}"] = msId
                }
                V1PlayInfo(
                    itemId = detail.item.id,
                    routeId = route.routeId,
                    sourceId = route.sourceId,
                    episode = ep.num,
                    playMode = resolved.playMode,
                    mediaUrl = resolved.mediaUrl,
                    format = resolved.format,
                    playbackHeaders = resolved.headers,
                    audioTracks = emptyList(),
                    fallbackChain = fallbackChain,
                    externalSubtitles = resolved.externalSubtitles,
                )
            } else if (route.isAlistTrack) {
                val alistSource = store.getAlistSource(route.sourceId)
                    ?: throw IOException("AList 片源已被移除")
                val (rawUrl, headers) = alistClient.resolvePlayUrl(alistSource, ep.episodeId)
                val format = inferFormatFromUrl(rawUrl)
                V1PlayInfo(
                    itemId = detail.item.id,
                    routeId = route.routeId,
                    sourceId = route.sourceId,
                    episode = ep.num,
                    playMode = "direct",
                    mediaUrl = rawUrl,
                    format = format,
                    playbackHeaders = headers,
                    audioTracks = emptyList(),
                    fallbackChain = fallbackChain,
                )
            } else {
                val binding = tvBoxRouteBindings[route.routeId]
                    ?: throw IOException("请先重新打开详情页再播放")
                val episodeId = ep.episodeId.substringAfterLast(":").toLongOrNull()
                    ?: throw IOException("无效的剧集标识")

                val resolved = try {
                    tvBoxRepository.resolvePlayback(binding.detail, binding.lineId, episodeId)
                } catch (err: Throwable) {
                    reportedByTvBox = true
                    throw err
                }
                val initialFmt = normalizePlayFormat(resolved.format) ?: inferFormatFromUrl(resolved.playUrl)
                val format = if (initialFmt == "unknown") {
                    probeStreamFormat(resolved.playUrl, resolved.requestHeaders)
                } else {
                    initialFmt
                }
                V1PlayInfo(
                    itemId = detail.item.id,
                    routeId = route.routeId,
                    sourceId = route.sourceId,
                    episode = ep.num,
                    playMode = "direct",
                    mediaUrl = resolved.playUrl,
                    format = format,
                    playbackHeaders = resolved.requestHeaders,
                    audioTracks = emptyList(),
                    fallbackChain = fallbackChain,
                )
            }

            if (playInfoCache.size >= 32) {
                playInfoCache.entries
                    .filter { now - it.value.fetchedAtMs > PLAY_INFO_CACHE_TTL_MS }
                    .forEach { playInfoCache.remove(it.key) }
                if (playInfoCache.size >= 32) {
                    playInfoCache.entries.minByOrNull { it.value.fetchedAtMs }?.let { playInfoCache.remove(it.key) }
                }
            }
            playInfoCache[cacheKey] = CachedPlayInfo(resultInfo, now)
            return resultInfo
        } catch (error: Throwable) {
            if (!reportedByTvBox && error !is java.util.concurrent.CancellationException && error !is kotlinx.coroutines.CancellationException) {
                val srcId = selectedRoute?.sourceId.orEmpty()
                errorReporter.reportResolveFailure(
                    stage = "play_info",
                    sourceId = srcId,
                    sourceName = if (srcId.isNotBlank()) sourceDisplayName(srcId) else selectedRoute?.name.orEmpty(),
                    vodId = resolvedDetail?.item?.id ?: itemId,
                    vodTitle = resolvedDetail?.item?.title.orEmpty(),
                    lineName = selectedRoute?.shortName ?: routeId.orEmpty(),
                    episodeName = targetEpisode?.name ?: "第${episode}集",
                    playUrl = "",
                    errorCode = "PLAY_INFO_FAILED",
                    throwable = error,
                )
            }
            throw error
        }
    }

    fun reportEmbyPlayback(
        routeId: String?,
        episode: Int,
        positionMs: Long,
        isPaused: Boolean,
        stopped: Boolean,
    ) {
        if (routeId.isNullOrBlank()) return
        val binding = embyRouteBindings[routeId] ?: return
        val source = store.getEmbySource(binding.sourceId) ?: return
        val target = binding.episodeTargets[episode]
            ?: binding.episodeTargets.values.firstOrNull()
            ?: return
        val msId = activeEmbyMediaSourceByRouteEp["$routeId:$episode"] ?: target.mediaSourceId
        embyClient.reportPlaybackProgress(
            source = source,
            playableItemId = target.playableItemId,
            mediaSourceId = msId,
            positionMs = positionMs,
            isPaused = isPaused,
            stopped = stopped,
        )
    }

    // ===== Favorites & Watch History (Local Persistence) =====

    fun favorites(): List<V1FavoriteRecord> = store.listFavorites()

    fun putFavorite(item: V1MediaItem): V1FavoriteRecord = store.putFavorite(item)

    fun deleteFavorite(itemId: String) {
        store.deleteFavorite(itemId)
    }

    fun history(): List<V1WatchHistoryRecord> = store.listHistory()

    fun saveHistory(
        item: V1MediaItem,
        episode: Int,
        episodesCount: Int,
        positionSec: Double,
        durationSec: Double,
        routeId: String?,
    ): V1WatchHistoryRecord = store.saveHistory(item, episode, episodesCount, positionSec, durationSec, routeId)

    fun deleteHistoryItem(itemId: String) {
        store.deleteHistoryItem(itemId)
    }

    fun clearAllHistory() {
        store.clearHistory()
    }

    // ===== Permanent Route Preferences =====

    fun preferredRouteName(prefKey: String): String? = store.preferredRouteName(prefKey)

    fun savePreferredRouteName(prefKey: String, routeName: String) {
        store.savePreferredRouteName(prefKey, routeName)
    }

    // ===== Images & Cache =====

    fun resolveImageUrl(rawUrl: String?, @Suppress("UNUSED_PARAMETER") widthHint: Int = 540): String {
        val value = rawUrl?.trim().orEmpty()
        if (value.isEmpty()) return ""
        return if (value.startsWith("http://", ignoreCase = true) || value.startsWith("https://", ignoreCase = true)) {
            value
        } else {
            ""
        }
    }

    fun createImageLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
        .okHttpClient {
            httpClient.newBuilder()
                .followRedirects(true)
                .followSslRedirects(true)
                .addInterceptor { chain ->
                    val req = chain.request()
                    val embyToken = embyClient.cachedTokenForHost(req.url)
                    if (embyToken != null && req.header("X-Emby-Token").isNullOrBlank()) {
                        chain.proceed(
                            req.newBuilder()
                                .header("X-Emby-Token", embyToken)
                                .header("X-Emby-Authorization", embyClient.authHeaderValue())
                                .build(),
                        )
                    } else {
                        chain.proceed(req)
                    }
                }
                .build()
        }
        .memoryCache {
            MemoryCache.Builder(context)
                .maxSizePercent(0.25)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(context.cacheDir.resolve("movie-posters"))
                .maxSizeBytes(256L * 1024 * 1024)
                .build()
        }
        .crossfade(180)
        .build()

    fun exportFullBackup(): String {
        val tvBoxJson = tvBoxRepository.config()?.let { TvBoxConfigCodec.encode(it) }
        return store.exportBackupObject(tvBoxJson).toString(2)
    }

    fun importFullBackup(rawJson: String): String {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("请粘贴备份 JSON 内容")
        val root = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: throw IllegalArgumentException("备份内容不是有效的 JSON")
        if (root.optString("schema") != "mediavault-backup-v1" &&
            !root.has("emby_sources") &&
            !root.has("alist_sources") &&
            !root.has("tvbox_config")
        ) {
            throw IllegalArgumentException("未识别的备份格式，请粘贴本应用导出的全量备份 JSON")
        }
        val counts = store.importBackupObject(root)
        var tvBoxCount = 0
        root.optJSONObject("tvbox_config")?.let { tvObj ->
            runCatching {
                val cfg = tvBoxRepository.importConfig(tvObj.toString())
                tvBoxCount = cfg.sites.size
            }
        }
        clearCaches()
        return "备份恢复成功：Emby ${counts.embyCount}、AList ${counts.alistCount}、TVBox $tvBoxCount、收藏 ${counts.favoritesCount}、历史 ${counts.historyCount}"
    }

    fun clearCaches() {
        aggregatedRecords.clear()
        alistExploreCache.clear()
        alistCategoriesCache.clear()
        embyCategoriesCache.clear()
        tvBoxCategoriesCache.clear()
        detailCache.clear()
        tvBoxRouteBindings.clear()
        embyRouteBindings.clear()
        activeEmbyMediaSourceByRouteEp.clear()
        tvBoxRepository.clearCache()
    }

    // ===== Internal Helpers =====

    private fun loadEmbyCategoriesCached(source: LocalEmbySource, now: Long): List<V1CatalogCategory> {
        val cached = embyCategoriesCache[source.id]
        if (cached != null && now - cached.savedAtMs in 0..ALIST_EXPLORE_CACHE_MS) {
            return cached.categories
        }
        val fresh = embyClient.listLibraryCategories(source)
        embyCategoriesCache[source.id] = CachedAlistCategories(fresh, now)
        return fresh
    }

    private fun loadTvBoxCategoriesCached(
        site: TvBoxSite,
        forceRefresh: Boolean = false,
    ): List<TvBoxCategory> {
        val now = nowMs()
        if (!forceRefresh) {
            val cached = tvBoxCategoriesCache[site.id]
            if (cached != null && now - cached.savedAtMs in 0..TVBOX_CATEGORIES_CACHE_MS) {
                return cached.categories
            }
        }
        val cats = tvBoxRepository.categories(site.id, forceRefresh = forceRefresh)
        if (cats.isNotEmpty()) tvBoxCategoriesCache[site.id] = CachedTvBoxCategories(cats, now)
        return cats
    }

    fun loadTvBoxFeedPage(
        sourceId: String,
        page: Int = 1,
        categoryId: String = "",
        query: String = "",
        shuffle: String = "",
        forceRefresh: Boolean = false,
        allowStaleWhileRevalidate: Boolean = true,
    ): TvBoxFeedPage = tvBoxRepository.feedPage(
        sourceId = sourceId,
        page = page,
        categoryId = categoryId,
        query = query,
        shuffle = shuffle,
        forceRefresh = forceRefresh,
        allowStaleWhileRevalidate = allowStaleWhileRevalidate,
    )

    fun prefetchTvBoxFeedPage(
        sourceId: String,
        nextPage: Int,
        categoryId: String = "",
        query: String = "",
        shuffle: String = "",
    ) {
        tvBoxRepository.prefetchNextFeedPage(
            sourceId = sourceId,
            nextPage = nextPage,
            categoryId = categoryId,
            query = query,
            shuffle = shuffle,
        )
    }

    fun loadTvBoxLivePage(
        sourceId: String,
        page: Int = 1,
        categoryId: String = "",
        query: String = "",
    ): TvBoxLivePage = tvBoxRepository.livePage(
        sourceId = sourceId,
        page = page,
        categoryId = categoryId,
        query = query,
    )

    private fun loadAlistCategoriesCached(source: LocalAlistSource, now: Long): List<V1CatalogCategory> {
        val cached = alistCategoriesCache[source.id]
        if (cached != null && now - cached.savedAtMs in 0..ALIST_EXPLORE_CACHE_MS) {
            return cached.categories
        }
        val fresh = alistClient.listRootCategories(source)
        alistCategoriesCache[source.id] = CachedAlistCategories(fresh, now)
        return fresh
    }

    private fun loadAlistGroupsCached(source: LocalAlistSource, now: Long): List<LocalAlistMediaGroup> {
        val cached = alistExploreCache[source.id]
        if (cached != null && now - cached.savedAtMs in 0..ALIST_EXPLORE_CACHE_MS) {
            return cached.groups
        }
        val fresh = alistClient.exploreMedia(source, maxItems = 60)
        alistExploreCache[source.id] = CachedAlistGroups(fresh, now)
        return fresh
    }

    private fun pingTvBoxUrl(rawUrl: String): V1PreflightResult {
        val clean = rawUrl.trim()
        val parsed = clean.toHttpUrlOrNull()
            ?: return V1PreflightResult(false, 0, 0, "TVBox · CMS", "请输入合法的 HTTP(S) 地址")
        val targetUrl = if (parsed.queryParameter("ac").isNullOrBlank()) {
            parsed.newBuilder().addQueryParameter("ac", "list").addQueryParameter("pg", "1").build()
        } else {
            parsed
        }
        val req = Request.Builder()
            .url(targetUrl)
            .header("User-Agent", "ShortVideo-CMS/1.0")
            .header("Accept", "application/json,text/plain,*/*")
            .get()
            .build()
        val startedNs = System.nanoTime()
        return try {
            pingClient.newCall(req).execute().use { response ->
                val latency = ((System.nanoTime() - startedNs) / 1_000_000L).toInt().coerceAtLeast(1)
                val body = response.body?.string().orEmpty().trim().removePrefix("\uFEFF")
                if (!response.isSuccessful) {
                    return V1PreflightResult(false, response.code, latency, "TVBox · CMS", "HTTP ${response.code}")
                }
                val json = runCatching { JSONObject(body) }.getOrNull()
                if (json == null) {
                    return V1PreflightResult(false, response.code, latency, "TVBox · CMS", "返回非 JSON 内容")
                }
                val hasValidStructure = json.has("class") || json.has("list") || json.has("sites")
                if (!hasValidStructure) {
                    return V1PreflightResult(false, response.code, latency, "TVBox · CMS", "缺少 class / list / sites 字段")
                }
                val count = json.optJSONArray("list")?.length()
                    ?: json.optJSONArray("sites")?.length()
                    ?: json.optJSONArray("class")?.length()
                    ?: 0
                V1PreflightResult(true, response.code, latency, "TVBox · CMS", "接口可达（返回 $count 条数据）")
            }
        } catch (error: Throwable) {
            val latency = ((System.nanoTime() - startedNs) / 1_000_000L).toInt().coerceAtLeast(1)
            V1PreflightResult(false, 0, latency, "TVBox · CMS", error.message ?: "请求超时或网络异常")
        }
    }

    private fun aggregateCandidates(candidates: List<SourceCandidate>): List<AggregatedRecord> {
        val grouped = linkedMapOf<String, MutableList<SourceCandidate>>()
        candidates.forEach { cand ->
            val key = normalizeTitle(cand.title)
            if (key.isNotBlank()) {
                grouped.getOrPut(key) { mutableListOf() }.add(cand)
            }
        }
        return grouped.entries.map { (normKey, list) ->
            val sorted = list.sortedBy { cand ->
                when (cand) {
                    is SourceCandidate.Emby -> 0
                    is SourceCandidate.Alist -> 1
                    is SourceCandidate.TvBox -> 2
                }
            }
            val primary = sorted.first()
            val itemId = "loc_${LocalDualTrackStore.sha256Short(normKey)}"
            val badges = sorted.map { cand ->
                when (cand) {
                    is SourceCandidate.Emby -> V1SourceBadge("emby", cand.source.name)
                    is SourceCandidate.Alist -> V1SourceBadge("alist", cand.source.name)
                    is SourceCandidate.TvBox -> V1SourceBadge("tvbox", cand.site.name)
                }
            }.distinctBy { "${it.provider}:${it.label}" }
            val poster = sorted.firstNotNullOfOrNull { it.posterUrl.takeIf(String::isNotBlank) }.orEmpty()
            val backdrop = sorted.firstNotNullOfOrNull { it.backdropUrl.takeIf(String::isNotBlank) } ?: poster
            val logo = sorted.firstNotNullOfOrNull { it.logoUrl.takeIf(String::isNotBlank) }.orEmpty()
            val quality = sorted.firstNotNullOfOrNull { it.qualityTag.takeIf(String::isNotBlank) } ?: "1080P"
            val eps = sorted.maxOf { it.episodesCount }.coerceAtLeast(1)
            val year = sorted.firstOrNull { it.year > 1900 }?.year ?: 2024
            val rating = sorted.firstOrNull { it.rating > 0.0 }?.rating ?: 8.0
            val enTitle = sorted.firstNotNullOfOrNull { it.en.takeIf(String::isNotBlank) }.orEmpty()
            val region = sorted.firstNotNullOfOrNull { it.region.takeIf(String::isNotBlank) } ?: "综合"
            val tags = sorted.firstNotNullOfOrNull { it.tags.takeIf { t -> t.isNotEmpty() } }.orEmpty()
            val duration = sorted.firstOrNull { it.duration > 60 }?.duration ?: 5400
            val item = V1MediaItem(
                id = itemId,
                title = primary.title,
                en = enTitle,
                category = primary.category,
                year = year,
                rating = rating,
                hot = (badges.size * 25 + eps).coerceAtLeast(50),
                region = region,
                qualityTag = quality,
                episodesCount = eps,
                duration = duration,
                tags = tags,
                posterUrl = poster,
                backdropUrl = backdrop,
                logoUrl = logo,
                sourceBadges = badges,
                routesCount = sorted.size,
            )
            AggregatedRecord(item = item, candidates = sorted)
        }
    }

    private fun toV1MediaSource(source: LocalEmbySource, health: LocalSourceHealth): V1MediaSource {
        return V1MediaSource(
            id = source.id,
            name = source.name,
            provider = "emby",
            protocol = "Emby · 直连",
            baseUrl = source.serverBaseUrl(),
            rootPath = "/",
            rootPaths = listOf("/"),
            section = "movie",
            anonymous = source.password.isBlank(),
            usernameConfigured = source.username.isNotBlank(),
            tokenConfigured = source.accessToken.isNotBlank(),
            quality = health.quality.ifBlank { source.quality },
            latencyMs = health.latencyMs,
            circuitState = health.circuitState,
            failCount = health.failCount,
            cooldownUntil = health.cooldownUntilMs?.div(1000L),
            health = deriveHealthBadge(health),
            enabled = source.enabled,
            videos = 0,
            bytes = 0L,
            scheme = source.scheme,
            host = source.host,
            port = source.port,
            username = source.username,
        )
    }

    private fun toV1MediaSource(source: LocalAlistSource, health: LocalSourceHealth): V1MediaSource {
        return V1MediaSource(
            id = source.id,
            name = source.name,
            provider = "alist",
            protocol = "AList · 直连",
            baseUrl = source.baseUrl,
            rootPath = source.rootPath,
            rootPaths = listOf(source.rootPath),
            section = "movie",
            anonymous = source.anonymous,
            usernameConfigured = source.username.isNotBlank(),
            tokenConfigured = source.token.isNotBlank(),
            quality = health.quality.ifBlank { source.quality },
            latencyMs = health.latencyMs,
            circuitState = health.circuitState,
            failCount = health.failCount,
            cooldownUntil = health.cooldownUntilMs?.div(1000L),
            health = deriveHealthBadge(health),
            enabled = source.enabled,
            videos = 0,
            bytes = 0L,
        )
    }

    private fun toV1MediaSource(site: TvBoxSite, health: LocalSourceHealth): V1MediaSource {
        return V1MediaSource(
            id = site.id,
            name = site.name,
            provider = "tvbox",
            protocol = if (site.type == 3) "TVBox · Type3 爬虫" else "TVBox · CMS",
            baseUrl = site.api,
            rootPath = "/",
            rootPaths = listOf("/"),
            section = "movie",
            anonymous = true,
            usernameConfigured = false,
            tokenConfigured = false,
            quality = health.quality,
            latencyMs = health.latencyMs,
            circuitState = health.circuitState,
            failCount = health.failCount,
            cooldownUntil = health.cooldownUntilMs?.div(1000L),
            health = deriveHealthBadge(health),
            enabled = site.enabled,
            videos = 0,
            bytes = 0L,
            layout = site.layout,
        )
    }

    private fun applyProbeResult(
        prev: LocalSourceHealth,
        ok: Boolean,
        latencyMs: Int,
        nowMs: Long,
    ): LocalSourceHealth {
        return if (ok) {
            prev.copy(
                latencyMs = latencyMs.coerceAtLeast(1),
                circuitState = "CLOSED",
                failCount = 0,
                cooldownUntilMs = null,
            )
        } else {
            val fails = prev.failCount + 1
            val open = fails >= CIRCUIT_FAIL_THRESHOLD
            prev.copy(
                latencyMs = if (latencyMs > 0) latencyMs else prev.latencyMs,
                circuitState = if (open) "OPEN" else prev.circuitState,
                failCount = fails,
                cooldownUntilMs = if (open) nowMs + CIRCUIT_COOLDOWN_MS else prev.cooldownUntilMs,
            )
        }
    }

    private fun resolveEffectiveHealth(raw: LocalSourceHealth?, nowMs: Long): LocalSourceHealth {
        val h = raw ?: return LocalSourceHealth()
        if (h.circuitState == "OPEN" && h.cooldownUntilMs != null && nowMs >= h.cooldownUntilMs) {
            return h.copy(circuitState = "HALF-OPEN")
        }
        return h
    }

    private fun isCircuitOpen(raw: LocalSourceHealth?, nowMs: Long): Boolean {
        val h = resolveEffectiveHealth(raw, nowMs)
        return h.circuitState == "OPEN"
    }

    private fun deriveHealthBadge(health: LocalSourceHealth): String = when {
        health.circuitState == "OPEN" -> "error"
        health.circuitState == "HALF-OPEN" || health.failCount > 0 -> "warn"
        (health.latencyMs ?: 0) > 1500 -> "warn"
        else -> "good"
    }

    private fun recoverSourceCircuitOnBrowseSuccess(sourceId: String, raw: LocalSourceHealth?, nowMs: Long) {
        if (raw == null || (raw.circuitState == "CLOSED" && raw.failCount == 0)) return
        store.updateHealth(sourceId) { prev ->
            applyProbeResult(prev, ok = true, latencyMs = prev.latencyMs ?: 60, nowMs = nowMs)
        }
    }

    private fun normalizePlayFormat(raw: String?): String? {
        val clean = raw?.trim()?.trimStart('.')?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotBlank() && it != "null" && it != "unknown" }
            ?: return null
        return when {
            clean in setOf("m3u8", "m3u", "hls") || "mpegurl" in clean -> "hls"
            clean == "mpd" || "dash+xml" in clean -> "mpd"
            clean in setOf("mp4", "m4v", "mov", "video/mp4") -> "mp4"
            clean == "mkv" || "matroska" in clean -> "mkv"
            clean == "webm" || "video/webm" in clean -> "webm"
            clean in setOf("ts", "m2ts", "video/mp2t") -> "ts"
            else -> clean
        }
    }

    private fun inferFormatFromUrl(url: String): String {
        val clean = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return when {
            clean.endsWith(".m3u8") || clean.endsWith(".m3u") -> "hls"
            clean.endsWith(".mpd") -> "mpd"
            clean.endsWith(".mp4") || clean.endsWith(".m4v") || clean.endsWith(".mov") -> "mp4"
            clean.endsWith(".mkv") -> "mkv"
            clean.endsWith(".webm") -> "webm"
            clean.endsWith(".ts") -> "ts"
            "m3u8" in url.lowercase(Locale.ROOT) -> "hls"
            else -> "unknown"
        }
    }

    private fun probeStreamFormat(url: String, headers: Map<String, String>): String {
        val parsed = url.toHttpUrlOrNull() ?: return "unknown"
        val reqBuilder = Request.Builder()
            .url(parsed)
            .header("Range", "bytes=0-511")
            .get()
        var hasUa = false
        headers.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank() && !k.equals("Range", ignoreCase = true)) {
                if (k.equals("User-Agent", ignoreCase = true)) hasUa = true
                reqBuilder.header(k, v)
            }
        }
        if (!hasUa) {
            reqBuilder.header("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
        }
        return runCatching {
            pingClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use "unknown"
                val ct = resp.header("Content-Type")?.lowercase(Locale.ROOT).orEmpty()
                when {
                    "mpegurl" in ct -> return@use "hls"
                    "dash+xml" in ct -> return@use "mpd"
                    "video/mp4" in ct -> return@use "mp4"
                    "matroska" in ct -> return@use "mkv"
                    "video/webm" in ct -> return@use "webm"
                    "video/mp2t" in ct -> return@use "ts"
                }
                val source = resp.body?.source() ?: return@use "unknown"
                source.request(512L)
                val peekLen = minOf(source.buffer.size, 512L).toInt()
                if (peekLen <= 0) return@use "unknown"
                val head = source.buffer.clone().readByteArray(peekLen.toLong())
                    .toString(Charsets.UTF_8)
                    .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
                if (head.startsWith("#EXTM3U")) "hls" else "unknown"
            }
        }.getOrDefault("unknown")
    }

    private sealed class SourceCandidate {
        abstract val title: String
        abstract val category: String
        abstract val year: Int
        abstract val qualityTag: String
        abstract val posterUrl: String
        abstract val episodesCount: Int
        open val en: String = ""
        open val rating: Double = 0.0
        open val region: String = ""
        open val duration: Int = 5400
        open val tags: List<String> = emptyList()
        open val backdropUrl: String = ""
        open val logoUrl: String = ""
        open val synopsis: String = ""
        open val director: String = ""
        open val cast: String = ""

        data class Emby(
            val source: LocalEmbySource,
            val media: EmbyMediaCandidate,
        ) : SourceCandidate() {
            override val title: String get() = media.title
            override val en: String get() = media.originalTitle
            override val category: String get() = media.category
            override val year: Int get() = media.year
            override val rating: Double get() = media.rating
            override val region: String get() = media.region
            override val qualityTag: String get() = media.qualityTag
            override val episodesCount: Int get() = media.episodesCount
            override val duration: Int get() = media.durationSec
            override val tags: List<String> get() = media.tags
            override val posterUrl: String get() = media.posterUrl
            override val backdropUrl: String get() = media.backdropUrl
            override val logoUrl: String get() = media.logoUrl
            override val synopsis: String get() = media.synopsis
            override val director: String get() = media.director
            override val cast: String get() = media.cast
        }

        data class Alist(
            val source: LocalAlistSource,
            val group: LocalAlistMediaGroup,
        ) : SourceCandidate() {
            override val title: String get() = group.title
            override val category: String get() = group.category
            override val year: Int get() = group.year
            override val qualityTag: String get() = group.qualityTag
            override val posterUrl: String get() = group.posterUrl
            override val episodesCount: Int get() = group.episodes.size
        }

        data class TvBox(
            val site: TvBoxSite,
            val movie: MovieItem,
            val sourceQuality: String,
            val overrideCategory: String? = null,
        ) : SourceCandidate() {
            override val title: String get() = LocalAlistClient.cleanMediaTitle(movie.title)
            override val category: String
                get() = overrideCategory?.takeIf { it.isNotBlank() }
                    ?: movie.genreEntities.firstOrNull()?.name?.takeIf { it.isNotBlank() }
                    ?: inferTvBoxCategory(movie.genreEntities.joinToString(" ") { it.name }, movie.title)
            override val year: Int get() = movie.year ?: LocalAlistClient.extractYear(movie.title)
            override val qualityTag: String
                get() = LocalAlistClient.extractQuality("${movie.overview} ${movie.title}", sourceQuality)
            override val posterUrl: String get() = movie.posterUrl.orEmpty()
            override val episodesCount: Int get() = 1
        }
    }

    private data class AggregatedRecord(
        val item: V1MediaItem,
        val candidates: List<SourceCandidate>,
    )

    private data class CachedAlistGroups(
        val groups: List<LocalAlistMediaGroup>,
        val savedAtMs: Long,
    )

    private data class CachedAlistCategories(
        val categories: List<V1CatalogCategory>,
        val savedAtMs: Long,
    )

    private data class CachedTvBoxCategories(
        val categories: List<TvBoxCategory>,
        val savedAtMs: Long,
    )

    private data class CachedPlayInfo(
        val info: V1PlayInfo,
        val fetchedAtMs: Long,
    )

    private data class TvBoxRouteBinding(
        val detail: TvBoxDetail,
        val lineId: String,
    )

    private data class EmbyRouteBinding(
        val sourceId: String,
        val episodeTargets: Map<Int, EmbyPlayableTarget>,
    )

    private data class ResolvedCandidateRoutes(
        val routes: List<V1MediaRoute>,
        val director: String,
        val cast: String,
        val synopsis: String,
        val people: List<V1PersonItem> = emptyList(),
        val genres: List<String> = emptyList(),
        val tags: List<String> = emptyList(),
        val studios: List<V1StudioItem> = emptyList(),
        val logoUrl: String = "",
        val similarItems: List<V1MediaItem> = emptyList(),
        val mediaSpecs: List<String> = emptyList(),
        val officialRating: String = "",
        val embyResumeEpisode: Int? = null,
        val embyResumePositionSec: Double = 0.0,
        val embyResumeRouteId: String? = null,
        val tvBoxDetail: TvBoxDetail? = null,
        val routeBindings: Map<String, TvBoxRouteBinding> = emptyMap(),
        val embyBindings: Map<String, EmbyRouteBinding> = emptyMap(),
    )

    private fun pickRandomHeroItems(items: List<V1MediaItem>, count: Int = 6): List<V1MediaItem> {
        if (items.isEmpty()) return emptyList()
        val withBackdrop = items.filter { it.backdropUrl.isNotBlank() && it.backdropUrl != it.posterUrl }
        val pool = when {
            withBackdrop.size >= count -> withBackdrop.take(24)
            else -> items.filter { it.backdropUrl.isNotBlank() || it.posterUrl.isNotBlank() }.take(24)
        }.ifEmpty { items.take(24) }
        return pool.shuffled().take(count)
    }

    companion object {
        private const val CIRCUIT_FAIL_THRESHOLD = 3
        private const val CIRCUIT_COOLDOWN_MS = 300_000L
        private const val TVBOX_CATEGORIES_CACHE_MS = 15L * 60_000L
private const val ALIST_EXPLORE_CACHE_MS = 60_000L
        private const val PLAY_INFO_CACHE_TTL_MS = 120_000L
        private const val PING_BATCH_TIMEOUT_SECONDS = 12L
        private const val EXPLORE_TIMEOUT_SECONDS = 7L
        private const val SEARCH_TIMEOUT_SECONDS = 7L

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        private val SEARCH_NOISE_REGEX = Regex(
            "(?i)(?<![a-z0-9])(4k|2160p|1080p|720p|hd|bd|ts|tc|cam|remux|bluray|uhd|web-dl)(?![a-z0-9])|中字|国语|粤语|未删减|完整版|高清|蓝光|抢先版",
        )

        fun normalizeTitle(raw: String): String =
            raw.lowercase(Locale.ROOT)
                .replace(Regex("[\\s\\p{Punct}·：:（）()\\[\\]【】《》]+"), "")
                .trim()

        internal fun cleanForSearchMatch(raw: String): String =
            normalizeTitle(raw.replace(SEARCH_NOISE_REGEX, " "))

        internal fun searchRelevanceScore(item: V1MediaItem, rawQuery: String): Int {
            val normQuery = normalizeTitle(rawQuery)
            if (normQuery.isEmpty()) return 0

            val tokens = rawQuery.trim()
                .split(Regex("\\s+"))
                .map(::normalizeTitle)
                .filter { it.isNotEmpty() }
            val normTitle = cleanForSearchMatch(item.title)
            val rawNormTitle = normalizeTitle(item.title)
            val normEn = cleanForSearchMatch(item.en)
            val tagsBlob = item.tags.joinToString(" ") { normalizeTitle(it) }
            val titleCombined = "$normTitle $normEn"

            val tierScore = when {
                normTitle == normQuery ||
                    rawNormTitle == normQuery ||
                    (normEn.isNotEmpty() && normEn == normQuery) -> 10_000

                normTitle.startsWith(normQuery) ||
                    rawNormTitle.startsWith(normQuery) ||
                    (normEn.isNotEmpty() && normEn.startsWith(normQuery)) -> {
                    val extra = when {
                        normTitle.startsWith(normQuery) -> (normTitle.length - normQuery.length).coerceAtLeast(0)
                        rawNormTitle.startsWith(normQuery) -> (rawNormTitle.length - normQuery.length).coerceAtLeast(0)
                        else -> (normEn.length - normQuery.length).coerceAtLeast(0)
                    }
                    7_000 - (extra * 12).coerceAtMost(900)
                }

                normTitle.contains(normQuery) ||
                    rawNormTitle.contains(normQuery) ||
                    (normEn.isNotEmpty() && normEn.contains(normQuery)) -> {
                    val pos = when {
                        normTitle.contains(normQuery) -> normTitle.indexOf(normQuery)
                        rawNormTitle.contains(normQuery) -> rawNormTitle.indexOf(normQuery)
                        else -> normEn.indexOf(normQuery)
                    }.coerceAtLeast(0)
                    val extra = when {
                        normTitle.contains(normQuery) -> (normTitle.length - normQuery.length).coerceAtLeast(0)
                        rawNormTitle.contains(normQuery) -> (rawNormTitle.length - normQuery.length).coerceAtLeast(0)
                        else -> (normEn.length - normQuery.length).coerceAtLeast(0)
                    }
                    4_500 - (pos * 15).coerceAtMost(600) - (extra * 8).coerceAtMost(700)
                }

                tokens.size >= 2 && tokens.all { token ->
                    normTitle.contains(token) || normEn.contains(token) || tagsBlob.contains(token)
                } -> {
                    val extra = (normTitle.length - tokens.sumOf { it.length }).coerceAtLeast(0)
                    3_000 - (extra * 6).coerceAtMost(500)
                }

                else -> {
                    val queryChars = normQuery.toSet()
                    val matchedChars = queryChars.count { ch -> titleCombined.contains(ch) }
                    val ratio = if (queryChars.isEmpty()) 0.0 else matchedChars.toDouble() / queryChars.size.toDouble()
                    when {
                        ratio >= 0.5 -> (600.0 + ratio * 1_200.0).toInt()
                        tagsBlob.contains(normQuery) || tokens.any { it.isNotEmpty() && tagsBlob.contains(it) } -> 400
                        else -> 0
                    }
                }
            }

            if (tierScore == 0) return 0

            val routeBonus = item.routesCount.coerceIn(0, 6) * 25
            val directSourceBonus = if (item.sourceBadges.any {
                    it.provider.equals("emby", ignoreCase = true) ||
                        it.provider.equals("alist", ignoreCase = true) ||
                        it.provider.equals("openlist", ignoreCase = true)
                }
            ) 60 else 0
            val qualityBonus = if (
                item.qualityTag.contains("4K", ignoreCase = true) ||
                item.qualityTag.contains("2160", ignoreCase = true)
            ) 30 else 0
            val ratingBonus = (item.rating.coerceIn(0.0, 10.0) * 5.0).toInt()
            return tierScore + routeBonus + directSourceBonus + qualityBonus + ratingBonus
        }

        internal fun rankSearchItems(items: List<V1MediaItem>, query: String): List<V1MediaItem> {
            if (items.size <= 1 || normalizeTitle(query).isEmpty()) return items
            return items.sortedWith(
                compareByDescending<V1MediaItem> { searchRelevanceScore(it, query) }
                    .thenByDescending { it.routesCount }
                    .thenByDescending { it.year }
                    .thenByDescending { it.rating },
            )
        }

        private fun inferTvBoxCategory(rawCategory: String?, title: String): String {
            val text = "${rawCategory.orEmpty()} $title"
            return when {
                "动漫" in text || "动画" in text || "番剧" in text -> "动漫"
                "纪录" in text -> "纪录片"
                "综艺" in text || "真人秀" in text -> "综艺"
                "剧" in text || "连续剧" in text || "美剧" in text || "韩剧" in text || "日剧" in text -> "剧集"
                else -> "电影"
            }
        }

        private fun encodeKey(raw: String): String =
            java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray(Charsets.UTF_8))
    }
}
