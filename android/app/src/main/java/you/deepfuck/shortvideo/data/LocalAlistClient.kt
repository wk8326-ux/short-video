package you.deepfuck.shortvideo.data

import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.max
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class AlistFsEntry(
    val name: String,
    val parent: String,
    val isDir: Boolean,
    val size: Long,
    val thumb: String,
    val modified: String,
)

data class LocalAlistEpisodeFile(
    val num: Int,
    val name: String,
    val path: String,
    val size: Long,
)

data class LocalAlistMediaGroup(
    val sourceId: String,
    val groupKey: String,
    val title: String,
    val category: String,
    val year: Int,
    val qualityTag: String,
    val posterUrl: String,
    val episodes: List<LocalAlistEpisodeFile>,
)

data class AlistBrowseResult(
    val currentPath: String,
    val folders: List<V1AlistFolderTile>,
    val groups: List<LocalAlistMediaGroup>,
    val page: Int,
    val hasMore: Boolean,
    val total: Int,
)

/**
 * Direct AList / OpenList HTTP client running locally on the Android device.
 * Credentials are kept in device-private storage and never routed through an intermediary server.
 */
class LocalAlistClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build(),
) {
    private val runtimeTokens = ConcurrentHashMap<String, String>()
    private val shortTimeoutClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(3500, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .callTimeout(4000, TimeUnit.MILLISECONDS)
        .build()

    fun preflight(
        baseUrl: String,
        rootPath: String,
        token: String,
        username: String = "",
        password: String = "",
        anonymous: Boolean = true,
    ): V1PreflightResult {
        val startedNs = System.nanoTime()
        return try {
            val cleanBase = validateBaseUrl(baseUrl)
            val cleanRoot = LocalDualTrackStore.normalizeAlistPath(rootPath)
            val probeSource = LocalAlistSource(
                id = "preflight",
                name = "preflight",
                baseUrl = cleanBase,
                rootPath = cleanRoot,
                token = token.trim(),
                username = username.trim(),
                password = password,
                anonymous = anonymous && token.isBlank() && username.isBlank(),
            )
            val entries = listDirectory(probeSource, cleanRoot, perPage = 20, useShortTimeout = true)
            val latencyMs = ((System.nanoTime() - startedNs) / 1_000_000L).toInt().coerceAtLeast(1)
            V1PreflightResult(
                ok = true,
                statusCode = 200,
                latencyMs = latencyMs,
                protocol = "AList · 直连",
                detail = "目录可达，共检测到 ${entries.size} 项内容",
            )
        } catch (error: ApiException) {
            val latencyMs = ((System.nanoTime() - startedNs) / 1_000_000L).toInt().coerceAtLeast(1)
            V1PreflightResult(
                ok = false,
                statusCode = error.statusCode,
                latencyMs = latencyMs,
                protocol = "AList · 直连",
                detail = error.message ?: "HTTP ${error.statusCode}",
            )
        } catch (error: Throwable) {
            val latencyMs = ((System.nanoTime() - startedNs) / 1_000_000L).toInt().coerceAtLeast(1)
            V1PreflightResult(
                ok = false,
                statusCode = 0,
                latencyMs = latencyMs,
                protocol = "AList · 直连",
                detail = error.message ?: "连接失败",
            )
        }
    }

    fun listDirectory(
        source: LocalAlistSource,
        path: String,
        perPage: Int = 120,
        useShortTimeout: Boolean = false,
    ): List<AlistFsEntry> = listDirectoryPage(
        source = source,
        path = path,
        page = 1,
        perPage = perPage,
        useShortTimeout = useShortTimeout,
    ).first

    fun listDirectoryPage(
        source: LocalAlistSource,
        path: String,
        page: Int = 1,
        perPage: Int = 120,
        useShortTimeout: Boolean = false,
    ): Pair<List<AlistFsEntry>, Int> {
        val cleanPath = LocalDualTrackStore.normalizeAlistPath(path)
        val safePage = page.coerceAtLeast(1)
        val payload = postAlist(
            source = source,
            endpoint = "/api/fs/list",
            body = JSONObject()
                .put("path", cleanPath)
                .put("password", "")
                .put("page", safePage)
                .put("per_page", perPage)
                .put("refresh", false),
            useShortTimeout = useShortTimeout,
        )
        val data = payload.opt("data")
        val content: JSONArray? = when (data) {
            is JSONObject -> data.optJSONArray("content")
            is JSONArray -> data
            else -> null
        }
        if (content == null) return emptyList<AlistFsEntry>() to 0
        val entries = buildList {
            for (i in 0 until content.length()) {
                val item = content.optJSONObject(i) ?: continue
                val name = item.optString("name").trim()
                if (name.isEmpty() || "/" in name) continue
                add(
                    AlistFsEntry(
                        name = name,
                        parent = cleanPath,
                        isDir = item.optBoolean("is_dir", false),
                        size = item.optLong("size", 0L).coerceAtLeast(0L),
                        thumb = toAbsoluteUrl(source.baseUrl, item.optString("thumb")),
                        modified = item.optString("modified").ifBlank { item.optString("created") },
                    ),
                )
            }
        }
        val total = when (data) {
            is JSONObject -> data.optInt("total", entries.size).coerceAtLeast(entries.size)
            else -> entries.size
        }
        return entries to total
    }

    fun listRootCategories(source: LocalAlistSource): List<V1CatalogCategory> {
        val root = LocalDualTrackStore.normalizeAlistPath(source.rootPath)
        val dirs = listDirectory(source, root, perPage = 120)
            .filter { it.isDir }
        return buildList {
            add(V1CatalogCategory(id = "", name = "全部"))
            dirs.forEach { dir ->
                add(V1CatalogCategory(id = joinPosix(root, dir.name), name = dir.name))
            }
        }
    }

    fun browseDirectory(
        source: LocalAlistSource,
        targetPath: String,
        page: Int = 1,
        perPage: Int = 40,
    ): AlistBrowseResult {
        val cleanTarget = LocalDualTrackStore.normalizeAlistPath(targetPath)
        val rootPath = LocalDualTrackStore.normalizeAlistPath(source.rootPath)
        val safePage = page.coerceAtLeast(1)
        val (entries, total) = listDirectoryPage(source, cleanTarget, page = safePage, perPage = perPage)
        val dirs = entries.filter { it.isDir }
        val videos = entries.filter { !it.isDir && isPlayableVideo(it.name, it.size) }

        val folders = dirs.map { dir ->
            V1AlistFolderTile(
                path = joinPosix(cleanTarget, dir.name),
                name = dir.name,
                thumb = dir.thumb,
            )
        }

        val folderCategoryLabel = if (cleanTarget != rootPath) {
            cleanTarget.substringAfterLast('/').ifBlank { "" }
        } else {
            ""
        }

        val groups = if (safePage == 1 && dirs.isEmpty() && videos.size >= 2 && looksLikeSeriesEpisodeList(videos)) {
            val folderName = cleanTarget.substringAfterLast('/').ifBlank { source.name }
            val built = buildFolderGroup(
                source = source,
                folderPath = cleanTarget,
                folderName = folderName,
                folderThumb = "",
                videos = videos,
            )
            listOf(
                if (folderCategoryLabel.isNotBlank()) built.copy(category = folderCategoryLabel) else built,
            )
        } else {
            videos.map { file ->
                val filePath = joinPosix(cleanTarget, file.name)
                LocalAlistMediaGroup(
                    sourceId = source.id,
                    groupKey = filePath,
                    title = cleanMediaTitle(file.name.substringBeforeLast('.')),
                    category = folderCategoryLabel.ifBlank { inferCategory(file.name, cleanTarget, 1) },
                    year = extractYear(file.name),
                    qualityTag = extractQuality(file.name, source.quality),
                    posterUrl = file.thumb,
                    episodes = listOf(
                        LocalAlistEpisodeFile(
                            num = 1,
                            name = "正片",
                            path = filePath,
                            size = file.size,
                        ),
                    ),
                )
            }
        }

        val hasMore = (safePage * perPage) < total && entries.size >= perPage
        return AlistBrowseResult(
            currentPath = cleanTarget,
            folders = folders,
            groups = groups,
            page = safePage,
            hasMore = hasMore,
            total = total,
        )
    }

    private fun looksLikeSeriesEpisodeList(videos: List<AlistFsEntry>): Boolean {
        val matchedCount = videos.count { entry ->
            val stem = entry.name.substringBeforeLast('.')
            EPISODE_NUM_PATTERN.containsMatchIn(stem)
        }
        return matchedCount * 2 >= videos.size
    }

    fun exploreMedia(source: LocalAlistSource, maxItems: Int = 60): List<LocalAlistMediaGroup> {
        val rootPath = LocalDualTrackStore.normalizeAlistPath(source.rootPath)
        val rootEntries = listDirectory(source, rootPath, perPage = 160)
        val groups = mutableListOf<LocalAlistMediaGroup>()

        // Direct media files placed at rootPath
        rootEntries.filter { !it.isDir && isPlayableVideo(it.name, it.size) }
            .forEach { file ->
                if (groups.size >= maxItems) return@forEach
                val filePath = joinPosix(rootPath, file.name)
                val title = cleanMediaTitle(file.name.substringBeforeLast('.'))
                groups += LocalAlistMediaGroup(
                    sourceId = source.id,
                    groupKey = filePath,
                    title = title,
                    category = inferCategory(file.name, rootPath, 1),
                    year = extractYear(file.name),
                    qualityTag = extractQuality(file.name, source.quality),
                    posterUrl = file.thumb,
                    episodes = listOf(
                        LocalAlistEpisodeFile(
                            num = 1,
                            name = "正片",
                            path = filePath,
                            size = file.size,
                        ),
                    ),
                )
            }

        // First-level subdirectories (and shallow second-level probe if a folder only holds subfolders)
        val topDirs = rootEntries.filter { it.isDir }.take(MAX_EXPLORE_SUBDIRS)
        for (dir in topDirs) {
            if (groups.size >= maxItems) break
            val dirPath = joinPosix(rootPath, dir.name)
            val children = runCatching { listDirectory(source, dirPath, perPage = 160) }.getOrNull().orEmpty()
            val directVideos = children.filter { !it.isDir && isPlayableVideo(it.name, it.size) }
            if (directVideos.isNotEmpty()) {
                groups += buildFolderGroup(
                    source = source,
                    folderPath = dirPath,
                    folderName = dir.name,
                    folderThumb = dir.thumb,
                    videos = directVideos,
                )
            } else {
                val nestedDirs = children.filter { it.isDir }.take(MAX_NESTED_SUBDIRS)
                for (sub in nestedDirs) {
                    if (groups.size >= maxItems) break
                    val subPath = joinPosix(dirPath, sub.name)
                    val subChildren = runCatching { listDirectory(source, subPath, perPage = 160) }
                        .getOrNull().orEmpty()
                    val subVideos = subChildren.filter { !it.isDir && isPlayableVideo(it.name, it.size) }
                    if (subVideos.isNotEmpty()) {
                        groups += buildFolderGroup(
                            source = source,
                            folderPath = subPath,
                            folderName = sub.name,
                            folderThumb = sub.thumb.ifBlank { dir.thumb },
                            videos = subVideos,
                        )
                    }
                }
            }
        }

        return groups.take(maxItems)
    }

    fun searchMedia(source: LocalAlistSource, query: String): List<LocalAlistMediaGroup> {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return emptyList()
        val rootPath = LocalDualTrackStore.normalizeAlistPath(source.rootPath)

        val apiMatches = runCatching {
            val payload = postAlist(
                source = source,
                endpoint = "/api/fs/search",
                body = JSONObject()
                    .put("parent", rootPath)
                    .put("keywords", cleanQuery)
                    .put("scope", 0)
                    .put("page", 1)
                    .put("per_page", 80)
                    .put("password", ""),
                useShortTimeout = false,
            )
            val data = payload.optJSONObject("data")
            val content = data?.optJSONArray("content") ?: return@runCatching emptyList<AlistFsEntry>()
            buildList {
                for (i in 0 until content.length()) {
                    val item = content.optJSONObject(i) ?: continue
                    val name = item.optString("name").trim()
                    if (name.isEmpty() || "/" in name || item.optBoolean("is_dir", false)) continue
                    val size = item.optLong("size", 0L).coerceAtLeast(0L)
                    if (!isPlayableVideo(name, size)) continue
                    val rawParent = LocalDualTrackStore.normalizeAlistPath(item.optString("parent", rootPath))
                    if (rootPath != "/" && rawParent != rootPath && !rawParent.startsWith("$rootPath/")) continue
                    add(
                        AlistFsEntry(
                            name = name,
                            parent = rawParent,
                            isDir = false,
                            size = size,
                            thumb = toAbsoluteUrl(source.baseUrl, item.optString("thumb")),
                            modified = item.optString("modified").ifBlank { item.optString("created") },
                        ),
                    )
                }
            }
        }.getOrNull()

        if (apiMatches != null && apiMatches.isNotEmpty()) {
            return groupSearchEntries(source, rootPath, apiMatches)
        }

        // Fallback when AList search index is disabled or returned empty
        val needle = cleanQuery.lowercase(Locale.ROOT)
        return exploreMedia(source, maxItems = 60).filter { group ->
            group.title.lowercase(Locale.ROOT).contains(needle) ||
                group.groupKey.lowercase(Locale.ROOT).contains(needle) ||
                group.episodes.any { it.name.lowercase(Locale.ROOT).contains(needle) }
        }
    }

    fun resolvePlayUrl(source: LocalAlistSource, filePath: String): Pair<String, Map<String, String>> {
        val cleanPath = LocalDualTrackStore.normalizeAlistPath(filePath)
        val payload = postAlist(
            source = source,
            endpoint = "/api/fs/get",
            body = JSONObject()
                .put("path", cleanPath)
                .put("password", ""),
            useShortTimeout = false,
        )
        val data = payload.optJSONObject("data")
            ?: throw IOException("AList 未返回文件详情")
        val rawUrl = data.optString("raw_url").trim()
        val parsed = rawUrl.toHttpUrlOrNull()
            ?: throw IOException("AList 未返回有效的播放直链")
        val headers = parseHeaders(data.opt("header"))
        return parsed.toString() to headers
    }

    private fun groupSearchEntries(
        source: LocalAlistSource,
        rootPath: String,
        entries: List<AlistFsEntry>,
    ): List<LocalAlistMediaGroup> {
        val grouped = linkedMapOf<String, MutableList<AlistFsEntry>>()
        entries.forEach { entry ->
            grouped.getOrPut(entry.parent) { mutableListOf() }.add(entry)
        }
        return grouped.entries.map { (parent, files) ->
            if (parent == rootPath || files.size == 1 && parent == "/") {
                val first = files.first()
                val filePath = joinPosix(parent, first.name)
                LocalAlistMediaGroup(
                    sourceId = source.id,
                    groupKey = filePath,
                    title = cleanMediaTitle(first.name.substringBeforeLast('.')),
                    category = inferCategory(first.name, parent, 1),
                    year = extractYear(first.name),
                    qualityTag = extractQuality(first.name, source.quality),
                    posterUrl = first.thumb,
                    episodes = files.mapIndexed { idx, file ->
                        LocalAlistEpisodeFile(
                            num = idx + 1,
                            name = cleanMediaTitle(file.name.substringBeforeLast('.')),
                            path = joinPosix(parent, file.name),
                            size = file.size,
                        )
                    },
                )
            } else {
                val folderName = parent.substringAfterLast('/').ifBlank { files.first().name }
                buildFolderGroup(
                    source = source,
                    folderPath = parent,
                    folderName = folderName,
                    folderThumb = files.firstOrNull { it.thumb.isNotBlank() }?.thumb.orEmpty(),
                    videos = files,
                )
            }
        }
    }

    private fun buildFolderGroup(
        source: LocalAlistSource,
        folderPath: String,
        folderName: String,
        folderThumb: String,
        videos: List<AlistFsEntry>,
    ): LocalAlistMediaGroup {
        val sorted = videos.sortedWith(
            compareBy<AlistFsEntry> { extractEpisodeOrder(it.name) }.thenBy { it.name.lowercase(Locale.ROOT) },
        )
        val episodes = sorted.mapIndexed { idx, file ->
            LocalAlistEpisodeFile(
                num = idx + 1,
                name = if (sorted.size == 1) "正片" else "第 ${idx + 1} 集",
                path = joinPosix(folderPath, file.name),
                size = file.size,
            )
        }
        val titleSource = if (sorted.size == 1 && isGenericFolderName(folderName)) {
            sorted.first().name.substringBeforeLast('.')
        } else {
            folderName
        }
        val sampleName = "${folderName} ${sorted.first().name}"
        val poster = sorted.firstOrNull { it.thumb.isNotBlank() }?.thumb.orEmpty().ifBlank { folderThumb }
        return LocalAlistMediaGroup(
            sourceId = source.id,
            groupKey = folderPath,
            title = cleanMediaTitle(titleSource),
            category = inferCategory(sampleName, folderPath, episodes.size),
            year = extractYear(sampleName),
            qualityTag = extractQuality(sampleName, source.quality),
            posterUrl = poster,
            episodes = episodes,
        )
    }

    private fun postAlist(
        source: LocalAlistSource,
        endpoint: String,
        body: JSONObject,
        useShortTimeout: Boolean,
        allowRelogin: Boolean = true,
    ): JSONObject {
        val cleanBase = validateBaseUrl(source.baseUrl)
        val targetClient = if (useShortTimeout) shortTimeoutClient else httpClient
        val authToken = resolveAuthToken(source, targetClient)
        val reqBuilder = Request.Builder()
            .url("$cleanBase$endpoint")
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
        if (authToken.isNotBlank()) {
            reqBuilder.header("Authorization", authToken)
        }
        val payload = targetClient.newCall(reqBuilder.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            val json = runCatching { JSONObject(raw) }.getOrNull()
            if (!response.isSuccessful) {
                val msg = json?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: "AList HTTP ${response.code}"
                throw ApiException(response.code, msg)
            }
            json ?: throw IOException("AList 返回了非 JSON 响应")
        }
        val code = payload.optInt("code", 200)
        if (code == 401 && allowRelogin && !source.anonymous && source.username.isNotBlank()) {
            runtimeTokens.remove(source.id)
            loginForToken(source, targetClient)
            return postAlist(source, endpoint, body, useShortTimeout, allowRelogin = false)
        }
        if (code !in setOf(0, 200)) {
            val msg = payload.optString("message").takeIf { it.isNotBlank() } ?: "AList 错误 $code"
            throw ApiException(code, msg)
        }
        return payload
    }

    private fun resolveAuthToken(source: LocalAlistSource, client: OkHttpClient): String {
        if (source.anonymous) return ""
        if (source.token.isNotBlank()) return source.token.trim()
        runtimeTokens[source.id]?.takeIf { it.isNotBlank() }?.let { return it }
        if (source.username.isNotBlank()) {
            return loginForToken(source, client)
        }
        return ""
    }

    private fun loginForToken(source: LocalAlistSource, client: OkHttpClient): String {
        val cleanBase = validateBaseUrl(source.baseUrl)
        val body = JSONObject()
            .put("username", source.username)
            .put("password", source.password)
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url("$cleanBase/api/auth/login")
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .post(body)
            .build()
        val token = client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            val json = runCatching { JSONObject(raw) }.getOrNull()
            if (!response.isSuccessful) {
                val msg = json?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: "AList 登录失败 (HTTP ${response.code})"
                throw ApiException(response.code, msg)
            }
            val code = json?.optInt("code", 200) ?: 200
            if (code !in setOf(0, 200)) {
                throw ApiException(code, json?.optString("message")?.ifBlank { "AList 登录失败" } ?: "AList 登录失败")
            }
            json?.optJSONObject("data")?.optString("token").orEmpty()
        }
        if (token.isBlank()) throw IOException("AList 登录未返回 token")
        runtimeTokens[source.id] = token
        return token
    }

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val MAX_EXPLORE_SUBDIRS = 24
        private const val MAX_NESTED_SUBDIRS = 6
        private const val MIN_EXTENSIONLESS_MEDIA_BYTES = 20L * 1024L * 1024L

        private val VIDEO_EXTENSIONS = setOf(
            "mp4", "mkv", "mov", "webm", "m4v", "ts", "m2ts", "avi", "flv", "rmvb", "wmv",
            "mpg", "mpeg", "m2v", "m2t", "mts", "3gp", "3g2", "ogv", "vob", "dat", "f4v", "divx",
        )
        private val NON_MEDIA_EXTENSIONS = setOf(
            "7z", "ass", "apk", "bmp", "bat", "chm", "doc", "docx", "dmg", "epub", "exe",
            "gif", "gz", "htm", "html", "ipa", "idx", "iso", "jpeg", "jpg", "lnk", "log",
            "msi", "json", "mht", "mhtml", "nfo", "png", "pdf", "psd", "rar", "sh", "srt",
            "ssa", "sub", "tar", "torrent", "txt", "url", "vtt", "webp", "xml", "xlsx", "zip",
        )
        private val EXT_PATTERN = Regex("\\.([a-z0-9]{1,6})$")
        private val YEAR_PATTERN = Regex("(19\\d{2}|20\\d{2})")
        private val EPISODE_NUM_PATTERN = Regex("(?:S\\d+E|EP?|第)\\s*(\\d{1,4})", RegexOption.IGNORE_CASE)
        private val TRAILING_NUM_PATTERN = Regex("(\\d{1,4})(?!.*\\d)")

        fun validateBaseUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            val parsed = trimmed.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("请输入有效的 AList HTTP(S) 站点地址")
            if (parsed.scheme !in setOf("http", "https")) {
                throw IllegalArgumentException("AList 站点地址仅支持 http 或 https")
            }
            return "$trimmed".trimEnd('/')
        }

        fun isPlayableVideo(fileName: String, sizeBytes: Long): Boolean {
            val match = EXT_PATTERN.find(fileName.lowercase(Locale.ROOT))
            if (match != null) {
                val ext = match.groupValues[1]
                return ext in VIDEO_EXTENSIONS && ext !in NON_MEDIA_EXTENSIONS
            }
            return sizeBytes >= MIN_EXTENSIONLESS_MEDIA_BYTES
        }

        fun joinPosix(parent: String, child: String): String {
            val cleanParent = LocalDualTrackStore.normalizeAlistPath(parent)
            val cleanChild = child.trim().trim('/')
            return if (cleanParent == "/") "/$cleanChild" else "$cleanParent/$cleanChild"
        }

        fun toAbsoluteUrl(baseUrl: String, value: String?): String {
            val trimmed = value?.trim().orEmpty()
            if (trimmed.isEmpty()) return ""
            if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
                return trimmed
            }
            val cleanBase = baseUrl.trim().trimEnd('/')
            return if (trimmed.startsWith("/")) "$cleanBase$trimmed" else "$cleanBase/$trimmed"
        }

        fun parseHeaders(raw: Any?): Map<String, String> {
            val obj = raw as? JSONObject ?: return emptyMap()
            return buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val v = obj.opt(key)
                    val value = when (v) {
                        is JSONArray -> if (v.length() > 0) v.optString(0).trim() else ""
                        null, JSONObject.NULL -> ""
                        else -> v.toString().trim()
                    }
                    if (value.isNotEmpty()) put(key, value)
                }
            }
        }

        fun extractYear(text: String): Int {
            val match = YEAR_PATTERN.findAll(text).lastOrNull() ?: return 2024
            return match.groupValues[1].toIntOrNull()?.coerceIn(1900, 2035) ?: 2024
        }

        fun extractQuality(text: String, fallbackQuality: String): String {
            val upper = text.uppercase(Locale.ROOT)
            return when {
                "4K" in upper || "2160P" in upper -> "4K"
                "HDR" in upper || "杜比" in upper -> "HDR"
                "1080P" in upper || "FHD" in upper || "蓝光" in upper -> "1080P"
                "720P" in upper -> "720P"
                else -> fallbackQuality.takeIf { it.isNotBlank() && it != "自动" } ?: "1080P"
            }
        }

        fun inferCategory(text: String, path: String, episodeCount: Int): String {
            val merged = "$path $text"
            return when {
                "动漫" in merged || "番剧" in merged || "动画" in merged -> "动漫"
                "纪录" in merged -> "纪录片"
                "综艺" in merged || "真人秀" in merged -> "综艺"
                episodeCount > 1 || "剧集" in merged || "连续剧" in merged || "S0" in merged.uppercase(Locale.ROOT) -> "剧集"
                else -> "电影"
            }
        }

        fun cleanMediaTitle(raw: String): String {
            val normalized = raw.trim()
                .replace(Regex("[._]+"), " ")
                .replace(Regex("\\s{2,}"), " ")
                .trim()
            val stripped = normalized
                .replace(
                    Regex(
                        "\\s+(?:4k|2160p|1080p|720p|hdr10?|dv|remux|bluray|blu-ray|web-dl|webrip|hevc|h\\.?265|x265|h\\.?264|x264|aac|ddp[\\d.]*|(?:19|20)\\d{2})(?=\\s|\$)",
                        RegexOption.IGNORE_CASE,
                    ),
                    "",
                )
                .replace(Regex("\\s{2,}"), " ")
                .trim()
            return stripped.ifBlank { normalized.ifBlank { raw.trim().ifBlank { "未命名" } } }
        }

        private fun extractEpisodeOrder(fileName: String): Int {
            val stem = fileName.substringBeforeLast('.')
            EPISODE_NUM_PATTERN.find(stem)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
            TRAILING_NUM_PATTERN.find(stem)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
            return Int.MAX_VALUE
        }

        private fun isGenericFolderName(name: String): Boolean {
            val lower = name.trim().lowercase(Locale.ROOT)
            return lower in setOf("movie", "movies", "film", "films", "电影", "剧集", "video", "videos", "media")
        }
    }
}
