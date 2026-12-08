package you.deepfuck.shortvideo.data

import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import you.deepfuck.shortvideo.BuildConfig

data class ParsedEmbyEndpoint(
    val scheme: String,
    val host: String,
    val port: Int?,
)

data class EmbySession(
    val userId: String,
    val accessToken: String,
    val apiPrefix: String,
    val serverName: String,
)

data class EmbyMediaCandidate(
    val sourceId: String,
    val embyId: String,
    val itemType: String,
    val title: String,
    val originalTitle: String,
    val category: String,
    val year: Int,
    val rating: Double,
    val region: String,
    val qualityTag: String,
    val episodesCount: Int,
    val durationSec: Int,
    val tags: List<String>,
    val posterUrl: String,
    val backdropUrl: String,
    val logoUrl: String = "",
    val synopsis: String,
    val director: String,
    val cast: String,
)

data class EmbyBrowsePage(
    val items: List<EmbyMediaCandidate>,
    val page: Int,
    val hasMore: Boolean,
    val total: Int,
)

data class EmbyPlayableTarget(
    val playableItemId: String,
    val mediaSourceId: String?,
    val container: String = "",
    val supportsDirectPlay: Boolean = true,
    val directStreamUrl: String = "",
    val externalSubtitles: List<V1ExternalSubtitle> = emptyList(),
)

data class EmbyResolvedDetail(
    val routes: List<V1MediaRoute>,
    val episodeTargetsByRoute: Map<String, Map<Int, EmbyPlayableTarget>>,
    val director: String,
    val cast: String,
    val synopsis: String,
    val people: List<V1PersonItem> = emptyList(),
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val studios: List<V1StudioItem> = emptyList(),
    val logoUrl: String = "",
    val similarItems: List<EmbyMediaCandidate> = emptyList(),
    val mediaSpecs: List<String> = emptyList(),
    val officialRating: String = "",
    val resumeEpisode: Int? = null,
    val resumePositionSec: Double = 0.0,
    val resumeRouteId: String? = null,
)

data class EmbyResolvedStream(
    val mediaUrl: String,
    val format: String,
    val playMode: String,
    val headers: Map<String, String>,
    val mediaSourceId: String?,
    val externalSubtitles: List<V1ExternalSubtitle> = emptyList(),
)

/**
 * Direct Emby REST API client running locally on the Android device.
 * Supports HTTP/HTTPS, custom ports/reverse-proxy subpaths, /emby prefix detection,
 * scraped metadata/artwork passthrough, multi-season shows, Direct Play (including .strm 302) & HLS fallback.
 */
class LocalEmbyClient(
    private val store: LocalDualTrackStore? = null,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build(),
) {
    private val sessions = ConcurrentHashMap<String, EmbySession>()
    private val shortTimeoutClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(4000, TimeUnit.MILLISECONDS)
        .readTimeout(4500, TimeUnit.MILLISECONDS)
        .callTimeout(5000, TimeUnit.MILLISECONDS)
        .build()

    fun cachedTokenForHost(url: okhttp3.HttpUrl): String? {
        val sources = store?.listEmbySources().orEmpty()
        for (src in sources) {
            val base = src.serverBaseUrl().toHttpUrlOrNull() ?: continue
            if (base.scheme == url.scheme && base.host == url.host && base.port == url.port) {
                return sessions[src.id]?.accessToken?.takeIf { it.isNotBlank() }
                    ?: src.accessToken.takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    fun authHeaderValue(): String {
        val deviceId = store?.embyDeviceId() ?: "android-mediavault"
        val version = runCatching { BuildConfig.VERSION_NAME }.getOrDefault("2.2.0")
        return "MediaBrowser Client=\"MediaVault\", Device=\"Android\", DeviceId=\"$deviceId\", Version=\"$version\""
    }

    fun preflight(
        scheme: String,
        host: String,
        portText: String,
        username: String,
        password: String,
    ): V1PreflightResult {
        val startedNs = System.nanoTime()
        return try {
            val parsed = parseEndpointInput(scheme, host, portText)
            val cleanUser = username.trim()
            if (cleanUser.isEmpty()) {
                throw IllegalArgumentException("请输入 Emby 用户名")
            }
            val probeSource = LocalEmbySource(
                id = "preflight:${parsed.scheme}:${parsed.host}:${parsed.port ?: 0}:$cleanUser",
                name = "preflight",
                scheme = parsed.scheme,
                host = parsed.host,
                port = parsed.port,
                username = cleanUser,
                password = password,
            )
            val session = authenticate(probeSource, useShortTimeout = true, forceRefresh = true)
            val views = fetchViews(probeSource, session, useShortTimeout = true)
            val latencyMs = ((System.nanoTime() - startedNs) / 1_000_000L).toInt().coerceAtLeast(1)
            val serverLabel = session.serverName.ifBlank { "Emby 服务器" }
            V1PreflightResult(
                ok = true,
                statusCode = 200,
                latencyMs = latencyMs,
                protocol = "Emby · 直连",
                detail = "$serverLabel · 登录成功，检测到 ${views.size} 个媒体库",
            )
        } catch (error: ApiException) {
            val latencyMs = ((System.nanoTime() - startedNs) / 1_000_000L).toInt().coerceAtLeast(1)
            val msg = if (error.statusCode == 401) "用户名或密码错误 (401)" else (error.message ?: "HTTP ${error.statusCode}")
            V1PreflightResult(
                ok = false,
                statusCode = error.statusCode,
                latencyMs = latencyMs,
                protocol = "Emby · 直连",
                detail = msg,
            )
        } catch (error: Throwable) {
            val latencyMs = ((System.nanoTime() - startedNs) / 1_000_000L).toInt().coerceAtLeast(1)
            V1PreflightResult(
                ok = false,
                statusCode = 0,
                latencyMs = latencyMs,
                protocol = "Emby · 直连",
                detail = error.message ?: "连接失败",
            )
        }
    }

    fun listLibraryCategories(source: LocalEmbySource): List<V1CatalogCategory> {
        val session = authenticate(source)
        val views = fetchViews(source, session, useShortTimeout = false)
        return buildList {
            add(V1CatalogCategory("", "全部"))
            views.forEach { add(it) }
        }
    }

    fun browseItems(
        source: LocalEmbySource,
        parentViewId: String? = null,
        categoryLabel: String? = null,
        sort: V1SortMode = V1SortMode.HOT,
        quality: V1QualityFilter = V1QualityFilter.ALL,
        page: Int = 1,
        pageSize: Int = 42,
    ): EmbyBrowsePage {
        val safePage = page.coerceAtLeast(1)
        val startIndex = (safePage - 1) * pageSize
        val (sortBy, sortOrder) = when (sort) {
            V1SortMode.HOT -> "DateCreated,SortName" to "Descending"
            V1SortMode.RATING -> "CommunityRating,DateCreated" to "Descending"
            V1SortMode.YEAR -> "ProductionYear,PremiereDate,SortName" to "Descending"
            V1SortMode.TITLE -> "SortName" to "Ascending"
        }
        val queryParams = buildList {
            if (!parentViewId.isNullOrBlank()) add("ParentId=${encodeUrl(parentViewId)}")
            add("Recursive=true")
            add("IncludeItemTypes=Movie,Series,Video")
            add("StartIndex=$startIndex")
            add("Limit=$pageSize")
            add("SortBy=${encodeUrl(sortBy)}")
            add("SortOrder=$sortOrder")
            add("Fields=${encodeUrl(ITEM_FIELDS)}")
            add("ImageTypeLimit=1")
            add("EnableImageTypes=Primary,Backdrop,Thumb,Logo")
            if (quality == V1QualityFilter.UHD_4K) add("Is4K=true")
        }.joinToString("&")

        val payload = executeWithSession(source) { session ->
            "/Users/${session.userId}/Items?$queryParams"
        }
        val arr = payload.optJSONArray("Items") ?: JSONArray()
        val total = payload.optInt("TotalRecordCount", arr.length()).coerceAtLeast(arr.length())
        val activeSession = currentSession(source)
        val parsed = buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { obj ->
                    add(parseItemCandidate(source, activeSession, obj, categoryLabel))
                }
            }
        }
        val hasMore = (startIndex + parsed.size) < total && parsed.isNotEmpty()
        return EmbyBrowsePage(
            items = parsed,
            page = safePage,
            hasMore = hasMore,
            total = total,
        )
    }

    fun searchItems(source: LocalEmbySource, query: String): List<EmbyMediaCandidate> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        val queryParams = listOf(
            "SearchTerm=${encodeUrl(clean)}",
            "Recursive=true",
            "IncludeItemTypes=Movie,Series,Video",
            "Limit=48",
            "Fields=${encodeUrl(ITEM_FIELDS)}",
            "ImageTypeLimit=1",
            "EnableImageTypes=Primary,Backdrop,Thumb,Logo",
        ).joinToString("&")

        val payload = executeWithSession(source) { session ->
            "/Users/${session.userId}/Items?$queryParams"
        }
        val arr = payload.optJSONArray("Items") ?: return emptyList()
        val activeSession = currentSession(source)
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { obj ->
                    add(parseItemCandidate(source, activeSession, obj, null))
                }
            }
        }
    }

    fun queryByFacet(
        source: LocalEmbySource,
        personId: String? = null,
        genre: String? = null,
        tag: String? = null,
        studioId: String? = null,
        studio: String? = null,
        limit: Int = 48,
    ): List<EmbyMediaCandidate> {
        val params = mutableListOf(
            "Recursive=true",
            "IncludeItemTypes=Movie,Series",
            "SortBy=CommunityRating,DateCreated",
            "SortOrder=Descending",
            "Limit=${limit.coerceIn(1, 60)}",
            "Fields=${encodeUrl(ITEM_FIELDS)}",
            "ImageTypeLimit=1",
            "EnableImageTypes=Primary,Backdrop,Thumb,Logo",
        )
        personId?.trim()?.takeIf { it.isNotEmpty() }?.let { params += "PersonIds=${encodeUrl(it)}" }
        genre?.trim()?.takeIf { it.isNotEmpty() }?.let { params += "Genres=${encodeUrl(it)}" }
        tag?.trim()?.takeIf { it.isNotEmpty() }?.let { params += "Tags=${encodeUrl(it)}" }
        val cleanStudioId = studioId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanStudioName = studio?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanStudioId != null) {
            params += "StudioIds=${encodeUrl(cleanStudioId)}"
        } else if (cleanStudioName != null) {
            params += "Studios=${encodeUrl(cleanStudioName)}"
        }

        val payload = executeWithSession(source) { session ->
            "/Users/${session.userId}/Items?${params.joinToString("&")}"
        }
        val arr = payload.optJSONArray("Items") ?: return emptyList()
        val activeSession = currentSession(source)
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { obj ->
                    add(parseItemCandidate(source, activeSession, obj, null))
                }
            }
        }
    }

    fun fetchSimilarItems(
        source: LocalEmbySource,
        embyItemId: String,
        limit: Int = 12,
    ): List<EmbyMediaCandidate> {
        val params = listOf(
            "Limit=${limit.coerceIn(1, 24)}",
            "Fields=${encodeUrl(ITEM_FIELDS)}",
            "ImageTypeLimit=1",
            "EnableImageTypes=Primary,Backdrop,Thumb,Logo",
        ).joinToString("&")
        val payload = executeWithSession(source) { session ->
            "/Items/${encodeUrl(embyItemId)}/Similar?UserId=${session.userId}&$params"
        }
        val arr = payload.optJSONArray("Items") ?: return emptyList()
        val activeSession = currentSession(source)
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { obj ->
                    add(parseItemCandidate(source, activeSession, obj, null))
                }
            }
        }
    }

    fun fetchDetailRoutes(
        source: LocalEmbySource,
        embyItemId: String,
        latencyMs: Int,
        circuit: String,
        healthBadge: String,
    ): EmbyResolvedDetail {
        val itemObj = executeWithSession(source) { session ->
            "/Users/${session.userId}/Items/${encodeUrl(embyItemId)}?Fields=${encodeUrl(ITEM_FIELDS)}"
        }
        val activeSession = currentSession(source)
        val base = source.serverBaseUrl()
        val prefix = activeSession.apiPrefix
        val itemType = itemObj.optString("Type", "Movie")
        val synopsis = itemObj.optString("Overview", "").trim()
        val officialRating = itemObj.optString("OfficialRating", "").trim()
        val (director, cast) = extractPeople(itemObj.optJSONArray("People"))
        val peopleItems = extractPeopleItems(itemObj.optJSONArray("People"), base, prefix)
        val detailGenres = buildList {
            itemObj.optJSONArray("Genres")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let(::add)
                }
            }
            itemObj.optJSONArray("GenreItems")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.optString("Name")?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                }
            }
        }.distinctBy { it.lowercase(Locale.ROOT) }
        val detailTags = buildList {
            itemObj.optJSONArray("Tags")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let(::add)
                }
            }
            itemObj.optJSONArray("TagItems")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.optString("Name")?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                }
            }
        }.distinctBy { it.lowercase(Locale.ROOT) }
        val detailStudios = buildList {
            itemObj.optJSONArray("Studios")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val sName = obj.optString("Name", "").trim()
                    if (sName.isNotEmpty()) {
                        add(V1StudioItem(id = obj.optString("Id", "").trim(), name = sName))
                    }
                }
            }
        }.distinctBy { it.name.lowercase(Locale.ROOT) }
        val detailLogoTag = itemObj.optJSONObject("ImageTags")?.optString("Logo")?.takeIf { it.isNotBlank() }
        val detailLogoUrl = detailLogoTag?.let {
            "$base$prefix/Items/${encodeUrl(embyItemId)}/Images/Logo?maxWidth=480&quality=90&tag=${encodeUrl(it)}"
        }.orEmpty()
        val similarItems = runCatching { fetchSimilarItems(source, embyItemId, limit = 12) }.getOrDefault(emptyList())
        var mediaSpecs = extractMediaSpecs(
            itemObj.optJSONArray("MediaSources")?.optJSONObject(0),
            ticksToSeconds(itemObj.optLong("RunTimeTicks", 0L)),
        )
        var resumeEpisode: Int? = null
        var resumePositionSec = 0.0
        var resumeRouteId: String? = null
        var bestResumeDate = ""
        val routes = mutableListOf<V1MediaRoute>()
        val targetsByRoute = mutableMapOf<String, Map<Int, EmbyPlayableTarget>>()

        if (itemType.equals("Series", ignoreCase = true)) {
            val seasonsResp = runCatching {
                executeWithSession(source) { session ->
                    "/Shows/${encodeUrl(embyItemId)}/Seasons?UserId=${session.userId}"
                }
            }.getOrNull()
            val seasonNames = mutableMapOf<String, String>()
            seasonsResp?.optJSONArray("Items")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val s = arr.optJSONObject(i) ?: continue
                    val sid = s.optString("Id")
                    val sName = s.optString("Name").ifBlank {
                        val idx = s.optInt("IndexNumber", i + 1)
                        "第 $idx 季"
                    }
                    if (sid.isNotBlank()) seasonNames[sid] = sName
                }
            }

            val episodesResp = executeWithSession(source) { session ->
                "/Shows/${encodeUrl(embyItemId)}/Episodes?UserId=${session.userId}&Fields=${encodeUrl("Overview,MediaSources,RunTimeTicks,UserData,ImageTags")}"
            }
            val epArr = episodesResp.optJSONArray("Items") ?: JSONArray()
            val episodesBySeason = linkedMapOf<String, MutableList<JSONObject>>()
            for (i in 0 until epArr.length()) {
                val ep = epArr.optJSONObject(i) ?: continue
                val seasonKey = ep.optString("SeasonId").ifBlank {
                    "season_${ep.optInt("ParentIndexNumber", 1)}"
                }
                if (seasonKey !in seasonNames) {
                    val seasonName = ep.optString("SeasonName").ifBlank {
                        "第 ${ep.optInt("ParentIndexNumber", 1)} 季"
                    }
                    seasonNames[seasonKey] = seasonName
                }
                episodesBySeason.getOrPut(seasonKey) { mutableListOf() }.add(ep)
            }

            val multiSeason = episodesBySeason.size > 1
            episodesBySeason.entries.forEach { (seasonKey, epObjects) ->
                val seasonLabel = seasonNames[seasonKey] ?: "正片"
                val sortedEps = epObjects.sortedBy { it.optInt("IndexNumber", 0) }
                val targetMap = mutableMapOf<Int, EmbyPlayableTarget>()
                var firstQuality = source.quality.takeIf { it.isNotBlank() && it != "自动" } ?: "1080P"
                val v1Eps = sortedEps.mapIndexed { idx, ep ->
                    val epNum = idx + 1
                    val rawIndex = ep.optInt("IndexNumber", epNum).coerceAtLeast(1)
                    val epTitle = ep.optString("Name").trim()
                    val label = if (epTitle.isNotBlank() && !epTitle.startsWith("第") && !epTitle.equals("Episode $rawIndex", true)) {
                        "第${rawIndex}集 · $epTitle"
                    } else {
                        epTitle.ifBlank { "第${rawIndex}集" }
                    }
                    val msArr = ep.optJSONArray("MediaSources")
                    val firstMs = msArr?.optJSONObject(0)
                    if (idx == 0) {
                        firstQuality = extractQualityFromMediaSource(firstMs, firstQuality)
                    }
                    val epId = ep.optString("Id")
                    val durationSec = ticksToSeconds(ep.optLong("RunTimeTicks", 0L))
                    val epOverview = ep.optString("Overview", "").trim()
                    val epPrimaryTag = ep.optJSONObject("ImageTags")?.optString("Primary")?.takeIf { it.isNotBlank() }
                    val epThumbUrl = if (epPrimaryTag != null && epId.isNotBlank()) {
                        "$base$prefix/Items/${encodeUrl(epId)}/Images/Primary?maxWidth=480&quality=85&tag=${encodeUrl(epPrimaryTag)}"
                    } else {
                        ""
                    }
                    val epUserData = ep.optJSONObject("UserData")
                    val epResumeSec = (epUserData?.optLong("PlaybackPositionTicks", 0L) ?: 0L) / 10_000_000.0
                    val epLastPlayed = epUserData?.optString("LastPlayedDate", "").orEmpty()
                    val epExtSubs = extractExternalSubtitles(
                        base = base,
                        prefix = prefix,
                        token = activeSession.accessToken,
                        itemId = epId,
                        msObj = firstMs,
                    )
                    if (mediaSpecs.isEmpty() && firstMs != null) {
                        mediaSpecs = extractMediaSpecs(firstMs, durationSec)
                    }
                    targetMap[epNum] = EmbyPlayableTarget(
                        playableItemId = epId,
                        mediaSourceId = firstMs?.optString("Id")?.takeIf { it.isNotBlank() },
                        container = firstMs?.optString("Container").orEmpty().trim().lowercase(Locale.ROOT),
                        supportsDirectPlay = firstMs == null ||
                            firstMs.optBoolean("SupportsDirectPlay", true) ||
                            firstMs.optBoolean("SupportsDirectStream", true),
                        directStreamUrl = firstMs?.optString("DirectStreamUrl").orEmpty().trim(),
                        externalSubtitles = epExtSubs,
                    )
                    if (epResumeSec >= 10.0 && (resumeEpisode == null || epLastPlayed >= bestResumeDate)) {
                        bestResumeDate = epLastPlayed
                        resumeEpisode = epNum
                        resumePositionSec = epResumeSec
                        resumeRouteId = "emby:${source.id}:$embyItemId:${encodeKey(seasonKey)}"
                    }
                    V1EpisodeItem(
                        episodeId = epId,
                        num = epNum,
                        name = if (sortedEps.size <= 1) "正片" else "第${rawIndex}集",
                        title = label,
                        duration = durationSec,
                        overview = epOverview,
                        thumbUrl = epThumbUrl,
                        resumePositionSec = epResumeSec,
                    )
                }
                val routeId = "emby:${source.id}:$embyItemId:${encodeKey(seasonKey)}"
                targetsByRoute[routeId] = targetMap
                routes += V1MediaRoute(
                    routeId = routeId,
                    sourceId = source.id,
                    provider = "emby",
                    name = if (multiSeason) "${source.name} · $seasonLabel" else "${source.name} · 直连",
                    shortName = if (multiSeason) "${source.name}-$seasonLabel" else source.name,
                    protocol = "Emby · 直连",
                    quality = firstQuality,
                    latencyMs = latencyMs,
                    circuit = circuit,
                    health = healthBadge,
                    isDefault = false,
                    episodes = v1Eps,
                )
            }
        } else {
            val mediaSources = itemObj.optJSONArray("MediaSources")
            val durationSec = ticksToSeconds(itemObj.optLong("RunTimeTicks", 0L))
            val movieResumeSec = (itemObj.optJSONObject("UserData")?.optLong("PlaybackPositionTicks", 0L) ?: 0L) / 10_000_000.0
            val count = mediaSources?.length() ?: 0
            if (count <= 1) {
                val msObj = mediaSources?.optJSONObject(0)
                val msId = msObj?.optString("Id")?.takeIf { it.isNotBlank() }
                val qTag = extractQualityFromMediaSource(
                    msObj,
                    source.quality.takeIf { it.isNotBlank() && it != "自动" } ?: "1080P",
                )
                val extSubs = extractExternalSubtitles(base, prefix, activeSession.accessToken, embyItemId, msObj)
                val routeId = "emby:${source.id}:$embyItemId:${encodeKey(msId ?: "default")}"
                if (movieResumeSec >= 10.0) {
                    resumeEpisode = 1
                    resumePositionSec = movieResumeSec
                    resumeRouteId = routeId
                }
                targetsByRoute[routeId] = mapOf(
                    1 to EmbyPlayableTarget(
                        playableItemId = embyItemId,
                        mediaSourceId = msId,
                        container = msObj?.optString("Container").orEmpty().trim().lowercase(Locale.ROOT),
                        supportsDirectPlay = msObj == null ||
                            msObj.optBoolean("SupportsDirectPlay", true) ||
                            msObj.optBoolean("SupportsDirectStream", true),
                        directStreamUrl = msObj?.optString("DirectStreamUrl").orEmpty().trim(),
                        externalSubtitles = extSubs,
                    ),
                )
                routes += V1MediaRoute(
                    routeId = routeId,
                    sourceId = source.id,
                    provider = "emby",
                    name = "${source.name} · 直连",
                    shortName = source.name,
                    protocol = "Emby · 直连",
                    quality = qTag,
                    latencyMs = latencyMs,
                    circuit = circuit,
                    health = healthBadge,
                    isDefault = false,
                    episodes = listOf(
                        V1EpisodeItem(
                            episodeId = embyItemId,
                            num = 1,
                            name = "正片",
                            title = "正片",
                            duration = durationSec,
                            resumePositionSec = movieResumeSec,
                        ),
                    ),
                )
            } else {
                for (i in 0 until count) {
                    val msObj = mediaSources?.optJSONObject(i) ?: continue
                    val msId = msObj.optString("Id").ifBlank { "v_$i" }
                    val qTag = extractQualityFromMediaSource(msObj, "1080P")
                    val verLabel = msObj.optString("Name").trim().ifBlank { qTag }
                    val extSubs = extractExternalSubtitles(base, prefix, activeSession.accessToken, embyItemId, msObj)
                    val routeId = "emby:${source.id}:$embyItemId:${encodeKey(msId)}"
                    if (i == 0 && movieResumeSec >= 10.0) {
                        resumeEpisode = 1
                        resumePositionSec = movieResumeSec
                        resumeRouteId = routeId
                    }
                    targetsByRoute[routeId] = mapOf(
                        1 to EmbyPlayableTarget(
                            playableItemId = embyItemId,
                            mediaSourceId = msId,
                            container = msObj.optString("Container").trim().lowercase(Locale.ROOT),
                            supportsDirectPlay = msObj.optBoolean("SupportsDirectPlay", true) ||
                                msObj.optBoolean("SupportsDirectStream", true),
                            directStreamUrl = msObj.optString("DirectStreamUrl").trim(),
                            externalSubtitles = extSubs,
                        ),
                    )
                    routes += V1MediaRoute(
                        routeId = routeId,
                        sourceId = source.id,
                        provider = "emby",
                        name = "${source.name} · $verLabel",
                        shortName = "${source.name}-$qTag",
                        protocol = "Emby · 直连",
                        quality = qTag,
                        latencyMs = latencyMs,
                        circuit = circuit,
                        health = healthBadge,
                        isDefault = false,
                        episodes = listOf(V1EpisodeItem(embyItemId, 1, "正片", verLabel, durationSec)),
                    )
                }
            }
        }

        return EmbyResolvedDetail(
            routes = routes,
            episodeTargetsByRoute = targetsByRoute,
            director = director,
            cast = cast,
            synopsis = synopsis,
            people = peopleItems,
            genres = detailGenres,
            tags = detailTags,
            studios = detailStudios,
            logoUrl = detailLogoUrl,
            similarItems = similarItems,
            mediaSpecs = mediaSpecs,
            officialRating = officialRating,
            resumeEpisode = resumeEpisode,
            resumePositionSec = resumePositionSec,
            resumeRouteId = resumeRouteId,
        )
    }

    /**
     * Build direct-play stream URL immediately using cached MediaSourceId & active session,
     * avoiding the blocking synchronous POST /Items/{id}/PlaybackInfo round-trip on every start.
     */
    fun buildFastDirectStream(
        source: LocalEmbySource,
        target: EmbyPlayableTarget,
    ): EmbyResolvedStream? {
        if (!target.supportsDirectPlay) return null
        val msId = target.mediaSourceId?.takeIf { it.isNotBlank() }
        if (target.directStreamUrl.isBlank() && msId == null) return null

        val session = authenticate(source)
        val base = source.serverBaseUrl()
        val prefix = session.apiPrefix
        val container = target.container.trim().lowercase(Locale.ROOT)
        val headers = mapOf(
            "X-Emby-Token" to session.accessToken,
            "X-Emby-Authorization" to authHeaderValue(),
        )

        if (target.directStreamUrl.isNotBlank()) {
            val abs = toAbsoluteEmbyUrl(base, prefix, target.directStreamUrl, session.accessToken)
            val fmt = inferContainerFormat(container, abs)
            return EmbyResolvedStream(abs, fmt, "direct", headers, msId, target.externalSubtitles)
        }

        val extSuffix = if (container.isNotBlank() && container.all { it.isLetterOrDigit() }) ".$container" else ""
        val streamUrl = "$base$prefix/Videos/${encodeUrl(target.playableItemId)}/stream$extSuffix" +
            "?Static=true&MediaSourceId=${encodeUrl(msId!!)}&api_key=${encodeUrl(session.accessToken)}"
        val fmt = inferContainerFormat(container, streamUrl)
        return EmbyResolvedStream(streamUrl, fmt, "direct", headers, msId, target.externalSubtitles)
    }

    fun resolvePlayInfo(
        source: LocalEmbySource,
        playableItemId: String,
        preferredMediaSourceId: String? = null,
    ): EmbyResolvedStream {
        val session = authenticate(source)
        val body = JSONObject()
            .put("UserId", session.userId)
            .put("AutoOpenLiveStream", true)
            .apply {
                if (!preferredMediaSourceId.isNullOrBlank()) {
                    put("MediaSourceId", preferredMediaSourceId)
                }
            }
        val payload = executePostWithSession(
            source = source,
            pathBuilder = { s -> "/Items/${encodeUrl(playableItemId)}/PlaybackInfo?UserId=${s.userId}" },
            body = body,
        )
        val activeSession = currentSession(source)
        val mediaSources = payload.optJSONArray("MediaSources")
        val selected = selectMediaSource(mediaSources, preferredMediaSourceId)
            ?: throw IOException("Emby 未返回可用的播放媒体源")
        val msId = selected.optString("Id").ifBlank { preferredMediaSourceId.orEmpty() }
        val container = selected.optString("Container").trim().lowercase(Locale.ROOT)
        val supportsDirectPlay = selected.optBoolean("SupportsDirectPlay", true)
        val supportsDirectStream = selected.optBoolean("SupportsDirectStream", true)
        val directStreamUrl = selected.optString("DirectStreamUrl").trim()
        val transcodingUrl = selected.optString("TranscodingUrl").trim()

        val base = source.serverBaseUrl()
        val prefix = activeSession.apiPrefix
        val headers = mapOf(
            "X-Emby-Token" to activeSession.accessToken,
            "X-Emby-Authorization" to authHeaderValue(),
        )
        val extSubs = extractExternalSubtitles(base, prefix, activeSession.accessToken, playableItemId, selected)

        if (directStreamUrl.isNotBlank()) {
            val abs = toAbsoluteEmbyUrl(base, prefix, directStreamUrl, activeSession.accessToken)
            val fmt = inferContainerFormat(container, abs)
            return EmbyResolvedStream(abs, fmt, "direct", headers, msId.ifBlank { null }, extSubs)
        }

        if (supportsDirectPlay || supportsDirectStream || transcodingUrl.isBlank()) {
            val extSuffix = if (container.isNotBlank() && container.all { it.isLetterOrDigit() }) ".$container" else ""
            val msQuery = if (msId.isNotBlank()) "&MediaSourceId=${encodeUrl(msId)}" else ""
            val streamUrl = "$base$prefix/Videos/${encodeUrl(playableItemId)}/stream$extSuffix" +
                "?Static=true$msQuery&api_key=${encodeUrl(activeSession.accessToken)}"
            val fmt = inferContainerFormat(container, streamUrl)
            return EmbyResolvedStream(streamUrl, fmt, "direct", headers, msId.ifBlank { null }, extSubs)
        }

        val hlsUrl = toAbsoluteEmbyUrl(base, prefix, transcodingUrl, activeSession.accessToken)
        return EmbyResolvedStream(hlsUrl, "hls", "hls", headers, msId.ifBlank { null }, extSubs)
    }

    fun reportPlaybackProgress(
        source: LocalEmbySource,
        playableItemId: String,
        mediaSourceId: String?,
        positionMs: Long,
        isPaused: Boolean,
        stopped: Boolean,
    ) {
        val ticks = (positionMs.coerceAtLeast(0L)) * 10_000L
        val endpoint = if (stopped) "/Sessions/Playing/Stopped" else "/Sessions/Playing/Progress"
        val body = JSONObject()
            .put("ItemId", playableItemId)
            .put("PositionTicks", ticks)
            .apply {
                if (!mediaSourceId.isNullOrBlank()) put("MediaSourceId", mediaSourceId)
                if (!stopped) put("IsPaused", isPaused)
            }
        runCatching {
            executePostWithSession(source, { endpoint }, body)
        }
    }

    fun probeSession(source: LocalEmbySource): EmbySession =
        authenticate(source, useShortTimeout = true, forceRefresh = false)

    // ===== Authentication & Request Helpers =====

    private fun currentSession(source: LocalEmbySource): EmbySession {
        return sessions[source.id] ?: authenticate(source)
    }

    private fun authenticate(
        source: LocalEmbySource,
        useShortTimeout: Boolean = false,
        forceRefresh: Boolean = false,
    ): EmbySession {
        if (!forceRefresh) {
            sessions[source.id]?.let { return it }
            if (source.accessToken.isNotBlank() && source.userId.isNotBlank()) {
                val restored = EmbySession(
                    userId = source.userId,
                    accessToken = source.accessToken,
                    apiPrefix = source.apiPrefix,
                    serverName = source.serverName,
                )
                sessions[source.id] = restored
                return restored
            }
        }

        val base = source.serverBaseUrl()
        val client = if (useShortTimeout) shortTimeoutClient else httpClient
        val bodyJson = JSONObject()
            .put("Username", source.username)
            .put("Pw", source.password)
            .toString()

        val prefixesToTry = listOf(source.apiPrefix, "/emby", "").distinct()
        var lastError: Throwable? = null
        for (prefix in prefixesToTry) {
            val req = Request.Builder()
                .url("$base$prefix/Users/AuthenticateByName")
                .header("Accept", "application/json")
                .header("X-Emby-Authorization", authHeaderValue())
                .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            try {
                val payload = client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.code == 404) {
                        throw ApiException(404, "Endpoint not found")
                    }
                    if (!resp.isSuccessful) {
                        val msg = runCatching { JSONObject(raw).optString("message") }.getOrNull()
                            ?.takeIf { it.isNotBlank() }
                            ?: raw.take(120).takeIf { it.isNotBlank() }
                            ?: "Emby HTTP ${resp.code}"
                        throw ApiException(resp.code, msg)
                    }
                    runCatching { JSONObject(raw) }.getOrNull()
                        ?: throw IOException("Emby 登录未返回有效 JSON")
                }

                val token = payload.optString("AccessToken").trim()
                val userId = payload.optJSONObject("User")?.optString("Id")?.trim().orEmpty()
                if (token.isBlank() || userId.isBlank()) {
                    throw IOException("Emby 登录响应缺少 AccessToken 或 User.Id")
                }
                val serverName = payload.optString("ServerName").takeIf { it.isNotBlank() }
                    ?: fetchServerName(base, prefix, token, client)
                    ?: source.serverName
                val session = EmbySession(
                    userId = userId,
                    accessToken = token,
                    apiPrefix = prefix,
                    serverName = serverName,
                )
                sessions[source.id] = session
                store?.updateEmbySession(
                    sourceId = source.id,
                    userId = userId,
                    accessToken = token,
                    apiPrefix = prefix,
                    serverName = serverName,
                )
                return session
            } catch (err: ApiException) {
                lastError = err
                if (err.statusCode != 404) throw err
            } catch (err: Throwable) {
                lastError = err
                throw err
            }
        }
        throw lastError ?: IOException("无法连接 Emby 登录接口")
    }

    private fun fetchServerName(
        base: String,
        prefix: String,
        token: String,
        client: OkHttpClient,
    ): String? {
        val authValue = authHeaderValue()
        val paths = listOf("$prefix/System/Info/Public", "$prefix/System/Info")
        for (path in paths) {
            val found = runCatching {
                val req = Request.Builder()
                    .url("$base$path")
                    .header("Accept", "application/json")
                    .header("X-Emby-Token", token)
                    .header("X-Emby-Authorization", authValue)
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    JSONObject(resp.body?.string().orEmpty()).optString("ServerName").takeIf { it.isNotBlank() }
                }
            }.getOrNull()
            if (!found.isNullOrBlank()) return found
        }
        return null
    }

    private fun fetchViews(
        source: LocalEmbySource,
        session: EmbySession,
        useShortTimeout: Boolean,
    ): List<V1CatalogCategory> {
        val payload = executeWithSession(
            source = source,
            initialSession = session,
            useShortTimeout = useShortTimeout,
            pathBuilder = { s -> "/Users/${s.userId}/Views" },
        )
        val arr = payload.optJSONArray("Items") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val view = arr.optJSONObject(i) ?: continue
                val id = view.optString("Id").trim()
                val name = view.optString("Name").trim()
                val collectionType = view.optString("CollectionType").trim().lowercase(Locale.ROOT)
                if (id.isEmpty() || name.isEmpty()) continue
                if (collectionType in NON_VIDEO_COLLECTION_TYPES) continue
                add(V1CatalogCategory(id = id, name = name))
            }
        }
    }

    private fun executeWithSession(
        source: LocalEmbySource,
        initialSession: EmbySession? = null,
        useShortTimeout: Boolean = false,
        pathBuilder: (EmbySession) -> String,
    ): JSONObject {
        var session = initialSession ?: currentSession(source)
        val client = if (useShortTimeout) shortTimeoutClient else httpClient
        repeat(2) { attempt ->
            val url = "${source.serverBaseUrl()}${session.apiPrefix}${pathBuilder(session)}"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("X-Emby-Token", session.accessToken)
                .header("X-Emby-Authorization", authHeaderValue())
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.code == 401 && attempt == 0) {
                    sessions.remove(source.id)
                    session = authenticate(source, useShortTimeout = useShortTimeout, forceRefresh = true)
                    return@use
                }
                if (!resp.isSuccessful) {
                    val msg = runCatching { JSONObject(raw).optString("message") }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?: "Emby HTTP ${resp.code}"
                    throw ApiException(resp.code, msg)
                }
                return runCatching { JSONObject(raw) }.getOrNull()
                    ?: throw IOException("Emby 返回了非 JSON 响应")
            }
        }
        throw ApiException(401, "Emby 认证已过期，请检查账号密码")
    }

    private fun executePostWithSession(
        source: LocalEmbySource,
        pathBuilder: (EmbySession) -> String,
        body: JSONObject,
    ): JSONObject {
        var session = currentSession(source)
        repeat(2) { attempt ->
            val url = "${source.serverBaseUrl()}${session.apiPrefix}${pathBuilder(session)}"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("X-Emby-Token", session.accessToken)
                .header("X-Emby-Authorization", authHeaderValue())
                .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.code == 401 && attempt == 0) {
                    sessions.remove(source.id)
                    session = authenticate(source, forceRefresh = true)
                    return@use
                }
                if (!resp.isSuccessful) {
                    val msg = runCatching { JSONObject(raw).optString("message") }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?: "Emby HTTP ${resp.code}"
                    throw ApiException(resp.code, msg)
                }
                return if (raw.isBlank()) JSONObject() else runCatching { JSONObject(raw) }.getOrNull()
                    ?: JSONObject()
            }
        }
        throw ApiException(401, "Emby 认证已过期")
    }

    // ===== Metadata & Artwork Parsing =====

    private fun parseItemCandidate(
        source: LocalEmbySource,
        session: EmbySession,
        obj: JSONObject,
        categoryOverride: String?,
    ): EmbyMediaCandidate {
        val embyId = obj.optString("Id")
        val itemType = obj.optString("Type", "Movie")
        val title = obj.optString("Name", "未命名").ifBlank { "未命名" }
        val originalTitle = obj.optString("OriginalTitle", "").trim()
        val premiereYear = obj.optString("PremiereDate", "").take(4).toIntOrNull()
        val year = obj.optInt("ProductionYear", 0).let { y ->
            when {
                y in 1900..2035 -> y
                premiereYear != null && premiereYear in 1900..2035 -> premiereYear
                else -> 0
            }
        }
        val rating = obj.optDouble("CommunityRating", 0.0).let { r ->
            if (r.isNaN() || r <= 0.0) 0.0 else ((r * 10.0).toInt() / 10.0)
        }
        val genres = obj.optJSONArray("Genres")?.let { arr ->
            buildList {
                for (i in 0 until arr.length()) {
                    val g = arr.optString(i).trim()
                    if (g.isNotEmpty()) add(g)
                }
            }.take(4)
        }.orEmpty()
        val locations = obj.optJSONArray("ProductionLocations")
        val region = locations?.optString(0)?.takeIf { it.isNotBlank() }.orEmpty()
        val category = categoryOverride?.takeIf { it.isNotBlank() && it != "全部" }
            ?: genres.firstOrNull()
            ?: if (itemType.equals("Series", ignoreCase = true)) "剧集" else "电影"
        val (director, cast) = extractPeople(obj.optJSONArray("People"))
        val synopsis = obj.optString("Overview", "").trim()
        val durationSec = ticksToSeconds(obj.optLong("RunTimeTicks", 0L))
        val epsCount = if (itemType.equals("Series", ignoreCase = true)) {
            obj.optInt("RecursiveItemCount", obj.optInt("ChildCount", 1)).coerceAtLeast(1)
        } else {
            1
        }
        val qualityHolder = obj.optJSONArray("MediaSources")?.optJSONObject(0) ?: obj
        val qualityTag = extractQualityFromMediaSource(
            qualityHolder,
            source.quality.takeIf { it.isNotBlank() && it != "自动" } ?: "1080P",
        )

        val base = source.serverBaseUrl()
        val prefix = session.apiPrefix
        val imageTags = obj.optJSONObject("ImageTags")
        val primaryTag = imageTags?.optString("Primary")?.takeIf { it.isNotBlank() }
            ?: obj.optString("SeriesPrimaryImageTag").takeIf { it.isNotBlank() }
        val thumbTag = imageTags?.optString("Thumb")?.takeIf { it.isNotBlank() }
        val posterUrl = when {
            primaryTag != null -> "$base$prefix/Items/${encodeUrl(embyId)}/Images/Primary?maxWidth=540&quality=90&tag=${encodeUrl(primaryTag)}"
            thumbTag != null -> "$base$prefix/Items/${encodeUrl(embyId)}/Images/Thumb?maxWidth=640&quality=88&tag=${encodeUrl(thumbTag)}"
            else -> "$base$prefix/Items/${encodeUrl(embyId)}/Images/Primary?maxWidth=540&quality=90"
        }

        val backdropTags = obj.optJSONArray("BackdropImageTags")
        val firstBackdropTag = backdropTags?.optString(0)?.takeIf { it.isNotBlank() }
        val parentBackdropTags = obj.optJSONArray("ParentBackdropImageTags")
        val parentBackdropId = obj.optString("ParentBackdropItemId").takeIf { it.isNotBlank() }
        val backdropUrl = when {
            firstBackdropTag != null -> "$base$prefix/Items/${encodeUrl(embyId)}/Images/Backdrop/0?maxWidth=1280&quality=88&tag=${encodeUrl(firstBackdropTag)}"
            parentBackdropId != null && parentBackdropTags != null && parentBackdropTags.length() > 0 ->
                "$base$prefix/Items/${encodeUrl(parentBackdropId)}/Images/Backdrop/0?maxWidth=1280&quality=88&tag=${encodeUrl(parentBackdropTags.optString(0))}"
            thumbTag != null -> "$base$prefix/Items/${encodeUrl(embyId)}/Images/Thumb?maxWidth=1280&quality=88&tag=${encodeUrl(thumbTag)}"
            else -> posterUrl
        }
        val logoTag = imageTags?.optString("Logo")?.takeIf { it.isNotBlank() }
        val logoUrl = logoTag?.let {
            "$base$prefix/Items/${encodeUrl(embyId)}/Images/Logo?maxWidth=480&quality=90&tag=${encodeUrl(it)}"
        }.orEmpty()

        return EmbyMediaCandidate(
            sourceId = source.id,
            embyId = embyId,
            itemType = itemType,
            title = title,
            originalTitle = originalTitle,
            category = category,
            year = year,
            rating = rating,
            region = region,
            qualityTag = qualityTag,
            episodesCount = epsCount,
            durationSec = durationSec,
            tags = genres,
            posterUrl = posterUrl,
            backdropUrl = backdropUrl,
            logoUrl = logoUrl,
            synopsis = synopsis,
            director = director,
            cast = cast,
        )
    }

    private fun extractPeople(arr: JSONArray?): Pair<String, String> {
        if (arr == null) return "" to ""
        val directors = mutableListOf<String>()
        val actors = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val name = p.optString("Name").trim()
            if (name.isEmpty()) continue
            when (p.optString("Type")) {
                "Director" -> if (directors.size < 3) directors += name
                "Actor" -> if (actors.size < 6) actors += name
            }
        }
        return directors.joinToString(" / ") to actors.joinToString(" / ")
    }

    private fun extractPeopleItems(arr: JSONArray?, base: String, prefix: String): List<V1PersonItem> {
        if (arr == null) return emptyList()
        val directors = mutableListOf<V1PersonItem>()
        val actors = mutableListOf<V1PersonItem>()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val name = p.optString("Name").trim()
            if (name.isEmpty()) continue
            val id = p.optString("Id").trim()
            val role = p.optString("Role").trim()
            val type = p.optString("Type").trim()
            val imgTag = p.optString("PrimaryImageTag").trim()
            val avatarUrl = if (id.isNotBlank() && imgTag.isNotBlank()) {
                "$base$prefix/Items/${encodeUrl(id)}/Images/Primary?maxWidth=240&quality=88&tag=${encodeUrl(imgTag)}"
            } else {
                ""
            }
            when (type) {
                "Director" -> if (directors.size < 3) {
                    directors += V1PersonItem(id = id, name = name, role = role.ifBlank { "导演" }, type = type, avatarUrl = avatarUrl)
                }
                "Actor" -> if (actors.size < 10) {
                    actors += V1PersonItem(id = id, name = name, role = role, type = type, avatarUrl = avatarUrl)
                }
            }
        }
        return directors + actors
    }

    private fun extractMediaSpecs(msObj: JSONObject?, durationSec: Int): List<String> = buildList {
        if (msObj != null) {
            val streams = msObj.optJSONArray("MediaStreams")
            var videoAdded = false
            var audioAdded = false
            if (streams != null) {
                for (i in 0 until streams.length()) {
                    val st = streams.optJSONObject(i) ?: continue
                    val type = st.optString("Type")
                    if (!videoAdded && type.equals("Video", ignoreCase = true)) {
                        videoAdded = true
                        val codec = st.optString("Codec").trim().uppercase(Locale.ROOT)
                        val videoRange = st.optString("VideoRangeType").ifBlank { st.optString("VideoRange") }
                            .trim().uppercase(Locale.ROOT)
                        if (codec.isNotBlank()) {
                            add(
                                when (codec) {
                                    "H265" -> "HEVC"
                                    "H264" -> "AVC"
                                    else -> codec
                                },
                            )
                        }
                        when {
                            "DOVI" in videoRange || "DOLBY" in videoRange -> add("Dolby Vision")
                            "HDR" in videoRange || "HLG" in videoRange || "PQ" in videoRange -> add("HDR")
                        }
                    } else if (!audioAdded && type.equals("Audio", ignoreCase = true)) {
                        audioAdded = true
                        val codec = st.optString("Codec").trim().uppercase(Locale.ROOT)
                        val layout = st.optString("ChannelLayout").trim()
                        val display = st.optString("DisplayTitle").uppercase(Locale.ROOT)
                        val audioTag = when {
                            "ATMOS" in display -> "Atmos"
                            codec.isNotBlank() && layout.isNotBlank() -> "$codec $layout"
                            codec.isNotBlank() -> codec
                            else -> ""
                        }
                        if (audioTag.isNotBlank()) add(audioTag)
                    }
                }
            }
            val sizeBytes = msObj.optLong("Size", 0L)
            if (sizeBytes > 0L) {
                val gb = sizeBytes / (1024.0 * 1024.0 * 1024.0)
                if (gb >= 1.0) {
                    add(String.format(Locale.US, "%.1f GB", gb))
                } else {
                    val mb = sizeBytes / (1024.0 * 1024.0)
                    if (mb >= 1.0) add(String.format(Locale.US, "%.0f MB", mb))
                }
            }
        }
        if (durationSec >= 60) {
            val mins = durationSec / 60
            add("${mins} 分钟")
        }
    }.distinct()

    private fun extractExternalSubtitles(
        base: String,
        prefix: String,
        token: String,
        itemId: String,
        msObj: JSONObject?,
    ): List<V1ExternalSubtitle> {
        if (msObj == null || itemId.isBlank()) return emptyList()
        val msId = msObj.optString("Id").trim()
        val streams = msObj.optJSONArray("MediaStreams") ?: return emptyList()
        return buildList {
            for (i in 0 until streams.length()) {
                val st = streams.optJSONObject(i) ?: continue
                if (!st.optString("Type").equals("Subtitle", ignoreCase = true)) continue
                if (!st.optBoolean("IsExternal", false)) continue
                val codec = st.optString("Codec").trim().lowercase(Locale.ROOT)
                val mime = when (codec) {
                    "srt", "subrip" -> "application/x-subrip"
                    "ass", "ssa" -> "text/x-ssa"
                    "vtt", "webvtt" -> "text/vtt"
                    else -> continue
                }
                val deliveryUrl = st.optString("DeliveryUrl").trim()
                val subIdx = st.optInt("Index", -1)
                val rawUrl = when {
                    deliveryUrl.isNotBlank() -> toAbsoluteEmbyUrl(base, prefix, deliveryUrl, token)
                    msId.isNotBlank() && subIdx >= 0 ->
                        "$base$prefix/Videos/${encodeUrl(itemId)}/${encodeUrl(msId)}/Subtitles/$subIdx/0/Stream.$codec?api_key=${encodeUrl(token)}"
                    else -> continue
                }
                val lang = st.optString("Language").trim()
                val title = st.optString("DisplayTitle").ifBlank { st.optString("Title") }.trim()
                val label = buildString {
                    append(title.ifBlank { lang.ifBlank { "外挂字幕 ${size + 1}" } })
                    append(" (外挂)")
                }
                add(V1ExternalSubtitle(url = rawUrl, label = label, language = lang, mimeType = mime))
            }
        }
    }

    private fun extractQualityFromMediaSource(msObj: JSONObject?, fallback: String): String {
        if (msObj == null) return fallback
        val streams = msObj.optJSONArray("MediaStreams")
        if (streams != null) {
            for (i in 0 until streams.length()) {
                val stream = streams.optJSONObject(i) ?: continue
                if (!stream.optString("Type").equals("Video", ignoreCase = true)) continue
                val width = stream.optInt("Width", 0)
                val height = stream.optInt("Height", 0)
                val display = stream.optString("DisplayTitle").uppercase(Locale.ROOT)
                val videoRange = stream.optString("VideoRange").uppercase(Locale.ROOT)
                val rangeType = stream.optString("VideoRangeType").uppercase(Locale.ROOT)
                val combined = "$display $videoRange $rangeType"
                val isDoVi = "DOVI" in combined || "DOLBY" in combined || "DV" in display
                val isHdr = "HDR" in combined || "HLG" in combined || "PQ" in combined
                val is4k = width >= 3800 || height >= 2000 || "4K" in display || "2160" in display
                return when {
                    is4k && isDoVi -> "4K DoVi"
                    is4k && isHdr -> "4K HDR"
                    is4k -> "4K"
                    width >= 1900 || height >= 1000 || "1080" in display -> "1080P"
                    width >= 1200 || height >= 700 || "720" in display -> "720P"
                    else -> fallback
                }
            }
        }
        val nameUpper = msObj.optString("Name").uppercase(Locale.ROOT)
        return when {
            "4K" in nameUpper || "2160" in nameUpper -> "4K"
            "1080" in nameUpper -> "1080P"
            "720" in nameUpper -> "720P"
            else -> fallback
        }
    }

    private fun selectMediaSource(arr: JSONArray?, preferredId: String?): JSONObject? {
        if (arr == null || arr.length() == 0) return null
        if (!preferredId.isNullOrBlank()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                if (item.optString("Id") == preferredId) return item
            }
        }
        return arr.optJSONObject(0)
    }

    private fun toAbsoluteEmbyUrl(base: String, prefix: String, raw: String, token: String): String {
        val baseUrl = if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
            raw
        } else {
            val cleanRaw = if (raw.startsWith("/")) raw else "/$raw"
            if (prefix.isNotEmpty() && !cleanRaw.startsWith("$prefix/")) "$base$prefix$cleanRaw" else "$base$cleanRaw"
        }
        return if ("api_key=" in baseUrl || "X-Emby-Token=" in baseUrl) {
            baseUrl
        } else {
            val sep = if ('?' in baseUrl) '&' else '?'
            "$baseUrl${sep}api_key=${encodeUrl(token)}"
        }
    }

    private fun inferContainerFormat(container: String, url: String): String {
        if (container in setOf("mp4", "mkv", "mov", "webm", "ts", "flv", "avi")) return container
        val clean = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return when {
            clean.endsWith(".m3u8") -> "hls"
            clean.endsWith(".mp4") -> "mp4"
            clean.endsWith(".mkv") -> "mkv"
            clean.endsWith(".ts") -> "ts"
            else -> if ("m3u8" in url.lowercase(Locale.ROOT)) "hls" else "mp4"
        }
    }

    private fun ticksToSeconds(ticks: Long): Int =
        if (ticks <= 0L) 0 else (ticks / 10_000_000L).toInt()

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val ITEM_FIELDS =
            "PrimaryImageAspectRatio,Overview,ProductionYear,PremiereDate,CommunityRating,OfficialRating," +
                "Genres,GenreItems,Tags,TagItems,Studios,ProductionLocations,People,MediaSources,ChildCount,RecursiveItemCount,RunTimeTicks,OriginalTitle,UserData"
        private val NON_VIDEO_COLLECTION_TYPES = setOf("music", "books", "photos", "playlists", "livetv")

        fun parseEndpointInput(rawScheme: String, rawHost: String, rawPort: String): ParsedEmbyEndpoint {
            var hostText = rawHost.trim()
            if (hostText.isEmpty()) throw IllegalArgumentException("请输入 Emby 服务器地址")
            var scheme = if (rawScheme.equals("https", ignoreCase = true)) "https" else "http"
            val explicitPort = rawPort.trim().takeIf { it.isNotEmpty() }?.let { txt ->
                txt.toIntOrNull()?.takeIf { it in 1..65535 }
                    ?: throw IllegalArgumentException("端口必须在 1-65535 之间")
            }

            if (hostText.startsWith("http://", ignoreCase = true) || hostText.startsWith("https://", ignoreCase = true)) {
                val parsed = hostText.toHttpUrlOrNull()
                    ?: throw IllegalArgumentException("Emby 服务器地址格式无效")
                scheme = parsed.scheme
                val rawSubPath = parsed.encodedPath.trimEnd('/')
                    .removeSuffix("/web/index.html")
                    .removeSuffix("/emby")
                    .trim('/')
                val cleanHost = if (rawSubPath.isNotEmpty()) "${parsed.host}/$rawSubPath" else parsed.host
                val hasPortInUrl = Regex(":\\d{1,5}(?:/|\$)").containsMatchIn(hostText.substringAfter("://"))
                val finalPort = explicitPort ?: if (hasPortInUrl) parsed.port else null
                return ParsedEmbyEndpoint(scheme, cleanHost, finalPort)
            }

            // Handle host[:port][/subpath] without scheme
            val cleanNoScheme = hostText.trimEnd('/')
                .removeSuffix("/web/index.html")
                .removeSuffix("/emby")
                .trim('/')
            val probe = "$scheme://$cleanNoScheme".toHttpUrlOrNull()
                ?: throw IllegalArgumentException("请输入合法的服务器 IP 或域名")
            val subPath = probe.encodedPath.trim('/')
            val finalHost = if (subPath.isNotEmpty()) "${probe.host}/$subPath" else probe.host
            val hasPortInline = Regex(":\\d{1,5}(?:/|\$)").containsMatchIn(cleanNoScheme)
            val finalPort = explicitPort ?: if (hasPortInline) probe.port else null
            return ParsedEmbyEndpoint(scheme, finalHost, finalPort)
        }

        private fun encodeUrl(value: String): String =
            java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        private fun encodeKey(raw: String): String =
            java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray(Charsets.UTF_8))
    }
}
