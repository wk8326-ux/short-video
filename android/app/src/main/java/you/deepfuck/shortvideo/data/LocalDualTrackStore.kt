package you.deepfuck.shortvideo.data

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class LocalAlistSource(
    val id: String,
    val name: String,
    val baseUrl: String,
    val rootPath: String = "/",
    val quality: String = "自动",
    val token: String = "",
    val username: String = "",
    val password: String = "",
    val anonymous: Boolean = true,
    val enabled: Boolean = true,
    val createdAtMs: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("baseUrl", baseUrl)
        .put("rootPath", rootPath)
        .put("quality", quality)
        .put("token", token)
        .put("username", username)
        .put("password", password)
        .put("anonymous", anonymous)
        .put("enabled", enabled)
        .put("createdAtMs", createdAtMs)

    companion object {
        fun fromJson(obj: JSONObject): LocalAlistSource = LocalAlistSource(
            id = obj.optString("id"),
            name = obj.optString("name", "AList 网盘").ifBlank { "AList 网盘" },
            baseUrl = obj.optString("baseUrl").trim().trimEnd('/'),
            rootPath = LocalDualTrackStore.normalizeAlistPath(obj.optString("rootPath", "/")),
            quality = obj.optString("quality", "自动").ifBlank { "自动" },
            token = obj.optString("token", ""),
            username = obj.optString("username", ""),
            password = obj.optString("password", ""),
            anonymous = obj.optBoolean("anonymous", true),
            enabled = obj.optBoolean("enabled", true),
            createdAtMs = obj.optLong("createdAtMs", 0L),
        )
    }
}

data class LocalEmbySource(
    val id: String,
    val name: String,
    val scheme: String = "http",
    val host: String,
    val port: Int? = 8096,
    val username: String,
    val password: String = "",
    val accessToken: String = "",
    val userId: String = "",
    val serverName: String = "",
    val apiPrefix: String = "/emby",
    val quality: String = "自动",
    val enabled: Boolean = true,
    val createdAtMs: Long = 0L,
) {
    fun serverBaseUrl(): String {
        val cleanScheme = if (scheme.equals("https", ignoreCase = true)) "https" else "http"
        val trimmedHost = host.trim().trim('/')
        val hostPart = trimmedHost.substringBefore('/')
        val pathPart = if ('/' in trimmedHost) "/" + trimmedHost.substringAfter('/') else ""
        val portSuffix = if (port != null && port in 1..65535) ":$port" else ""
        return "$cleanScheme://$hostPart$portSuffix$pathPart"
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("scheme", scheme)
        .put("host", host)
        .put("port", port ?: JSONObject.NULL)
        .put("username", username)
        .put("password", password)
        .put("accessToken", accessToken)
        .put("userId", userId)
        .put("serverName", serverName)
        .put("apiPrefix", apiPrefix)
        .put("quality", quality)
        .put("enabled", enabled)
        .put("createdAtMs", createdAtMs)

    companion object {
        fun fromJson(obj: JSONObject): LocalEmbySource {
            val portVal = if (obj.isNull("port") || !obj.has("port")) null else obj.optInt("port").takeIf { it in 1..65535 }
            return LocalEmbySource(
                id = obj.optString("id"),
                name = obj.optString("name", "Emby 服务器").ifBlank { "Emby 服务器" },
                scheme = if (obj.optString("scheme", "http").equals("https", ignoreCase = true)) "https" else "http",
                host = obj.optString("host").trim(),
                port = portVal,
                username = obj.optString("username", "").trim(),
                password = obj.optString("password", ""),
                accessToken = obj.optString("accessToken", ""),
                userId = obj.optString("userId", ""),
                serverName = obj.optString("serverName", ""),
                apiPrefix = obj.optString("apiPrefix", "/emby").let { p ->
                    if (p == "null") "/emby" else p
                },
                quality = obj.optString("quality", "自动").ifBlank { "自动" },
                enabled = obj.optBoolean("enabled", true),
                createdAtMs = obj.optLong("createdAtMs", 0L),
            )
        }
    }
}

data class LocalSourceHealth(
    val quality: String = "自动",
    val latencyMs: Int? = null,
    val circuitState: String = "CLOSED",
    val failCount: Int = 0,
    val cooldownUntilMs: Long? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("quality", quality)
        .put("latencyMs", latencyMs ?: JSONObject.NULL)
        .put("circuitState", circuitState)
        .put("failCount", failCount)
        .put("cooldownUntilMs", cooldownUntilMs ?: JSONObject.NULL)

    companion object {
        fun fromJson(obj: JSONObject): LocalSourceHealth = LocalSourceHealth(
            quality = obj.optString("quality", "自动").ifBlank { "自动" },
            latencyMs = if (obj.isNull("latencyMs") || !obj.has("latencyMs")) null else obj.optInt("latencyMs"),
            circuitState = obj.optString("circuitState", "CLOSED").ifBlank { "CLOSED" },
            failCount = obj.optInt("failCount", 0).coerceAtLeast(0),
            cooldownUntilMs = if (obj.isNull("cooldownUntilMs") || !obj.has("cooldownUntilMs")) {
                null
            } else {
                obj.optLong("cooldownUntilMs")
            },
        )
    }
}

/**
 * Atomic file-backed persistence for standalone Dual-Track mode (AList sources, health, favorites, history).
 */
class LocalDualTrackStore(
    context: Context,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val root = File(context.applicationContext.filesDir, "dualtrack-local-v1")
    private val alistFile = File(root, "alist_sources.json")
    private val embyFile = File(root, "emby_sources.json")
    private val deviceMetaFile = File(root, "device_meta.json")
    private val healthFile = File(root, "source_health.json")
    private val favoritesFile = File(root, "favorites.json")
    private val historyFile = File(root, "history.json")
    private val routePrefsFile = File(root, "preferred_routes.json")

    // ===== Permanent Route Preferences (independent of evictable caches) =====

    fun preferredRouteName(prefKey: String): String? = synchronized(lock) {
        val cleanKey = prefKey.trim()
        if (cleanKey.isEmpty()) return@synchronized null
        readObject(routePrefsFile)?.optString(cleanKey)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun savePreferredRouteName(prefKey: String, routeName: String) = synchronized(lock) {
        val cleanKey = prefKey.trim()
        val cleanName = routeName.trim()
        if (cleanKey.isEmpty() || cleanName.isEmpty()) return@synchronized
        val current = readObject(routePrefsFile) ?: JSONObject()
        if (current.optString(cleanKey).trim() == cleanName) return@synchronized
        current.put(cleanKey, cleanName)
        writeObject(routePrefsFile, current)
    }

    fun allPreferredRoutes(): Map<String, String> = synchronized(lock) {
        val obj = readObject(routePrefsFile) ?: return@synchronized emptyMap()
        buildMap {
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k).trim()
                if (k.isNotBlank() && v.isNotEmpty()) put(k, v)
            }
        }
    }

    fun embyDeviceId(): String = synchronized(lock) {
        val existing = readObject(deviceMetaFile)?.optString("embyDeviceId")?.takeIf { it.isNotBlank() }
        if (existing != null) return@synchronized existing
        val generated = UUID.randomUUID().toString()
        val obj = (readObject(deviceMetaFile) ?: JSONObject()).put("embyDeviceId", generated)
        writeObject(deviceMetaFile, obj)
        generated
    }

    // ===== Emby Sources =====

    fun listEmbySources(): List<LocalEmbySource> = synchronized(lock) {
        readEmbySourcesLocked()
    }

    fun getEmbySource(id: String): LocalEmbySource? = synchronized(lock) {
        readEmbySourcesLocked().firstOrNull { it.id == id }
    }

    fun upsertEmbySource(
        sourceId: String?,
        name: String,
        scheme: String,
        host: String,
        port: Int?,
        username: String,
        password: String,
        quality: String,
        enabled: Boolean,
    ): LocalEmbySource = synchronized(lock) {
        val current = readEmbySourcesLocked().toMutableList()
        val cleanScheme = if (scheme.equals("https", ignoreCase = true)) "https" else "http"
        val cleanHost = host.trim().trim('/')
        val cleanPort = port?.takeIf { it in 1..65535 }
        val cleanUser = username.trim()
        val cleanName = name.trim().ifBlank { cleanHost.substringBefore('/') }
        val cleanQuality = quality.trim().ifBlank { "自动" }
        val existingIdx = sourceId?.let { id -> current.indexOfFirst { it.id == id } } ?: -1

        val saved = if (existingIdx >= 0) {
            val prev = current[existingIdx]
            val mergedPass = password.ifEmpty { prev.password }
            val endpointChanged = !prev.scheme.equals(cleanScheme, true) ||
                !prev.host.equals(cleanHost, true) ||
                prev.port != cleanPort ||
                prev.username != cleanUser ||
                (password.isNotEmpty() && password != prev.password)
            val updated = prev.copy(
                name = cleanName,
                scheme = cleanScheme,
                host = cleanHost,
                port = cleanPort,
                username = cleanUser,
                password = mergedPass,
                accessToken = if (endpointChanged) "" else prev.accessToken,
                userId = if (endpointChanged) "" else prev.userId,
                quality = cleanQuality,
                enabled = enabled,
            )
            current[existingIdx] = updated
            updated
        } else {
            val generatedId = "emby:${sha256Short("$cleanScheme\n$cleanHost\n${cleanPort ?: ""}\n$cleanUser\n${nowMs()}")}"
            val dupIdx = current.indexOfFirst {
                it.scheme.equals(cleanScheme, true) &&
                    it.host.equals(cleanHost, true) &&
                    it.port == cleanPort &&
                    it.username == cleanUser
            }
            if (dupIdx >= 0) {
                val prev = current[dupIdx]
                val updated = prev.copy(
                    name = cleanName,
                    password = password.ifEmpty { prev.password },
                    accessToken = if (password.isNotEmpty() && password != prev.password) "" else prev.accessToken,
                    userId = if (password.isNotEmpty() && password != prev.password) "" else prev.userId,
                    quality = cleanQuality,
                    enabled = enabled,
                )
                current[dupIdx] = updated
                updated
            } else {
                val created = LocalEmbySource(
                    id = generatedId,
                    name = cleanName,
                    scheme = cleanScheme,
                    host = cleanHost,
                    port = cleanPort,
                    username = cleanUser,
                    password = password,
                    quality = cleanQuality,
                    enabled = enabled,
                    createdAtMs = nowMs(),
                )
                current += created
                created
            }
        }
        writeEmbySourcesLocked(current)
        saved
    }

    fun updateEmbySession(
        sourceId: String,
        userId: String,
        accessToken: String,
        apiPrefix: String,
        serverName: String,
    ): LocalEmbySource? = synchronized(lock) {
        val current = readEmbySourcesLocked().toMutableList()
        val idx = current.indexOfFirst { it.id == sourceId }
        if (idx < 0) return@synchronized null
        val prev = current[idx]
        val updated = prev.copy(
            userId = userId,
            accessToken = accessToken,
            apiPrefix = apiPrefix,
            serverName = serverName.ifBlank { prev.serverName },
        )
        current[idx] = updated
        writeEmbySourcesLocked(current)
        updated
    }

    fun setEmbySourceEnabled(sourceId: String, enabled: Boolean): LocalEmbySource? = synchronized(lock) {
        val current = readEmbySourcesLocked().toMutableList()
        val idx = current.indexOfFirst { it.id == sourceId }
        if (idx < 0) return@synchronized null
        val updated = current[idx].copy(enabled = enabled)
        current[idx] = updated
        writeEmbySourcesLocked(current)
        updated
    }

    fun deleteEmbySource(sourceId: String): Boolean = synchronized(lock) {
        val current = readEmbySourcesLocked()
        val filtered = current.filterNot { it.id == sourceId }
        if (filtered.size == current.size) return@synchronized false
        writeEmbySourcesLocked(filtered)
        true
    }

    // ===== AList Sources =====

    fun listAlistSources(): List<LocalAlistSource> = synchronized(lock) {
        readAlistSourcesLocked()
    }

    fun getAlistSource(id: String): LocalAlistSource? = synchronized(lock) {
        readAlistSourcesLocked().firstOrNull { it.id == id }
    }

    fun upsertAlistSource(
        sourceId: String?,
        name: String,
        baseUrl: String,
        rootPath: String,
        quality: String,
        token: String,
        username: String,
        password: String,
        anonymous: Boolean,
        enabled: Boolean,
    ): LocalAlistSource = synchronized(lock) {
        val current = readAlistSourcesLocked().toMutableList()
        val cleanBase = baseUrl.trim().trimEnd('/')
        val cleanRoot = normalizeAlistPath(rootPath)
        val cleanName = name.trim().ifBlank { "AList 网盘" }
        val cleanQuality = quality.trim().ifBlank { "自动" }
        val existingIdx = sourceId?.let { id -> current.indexOfFirst { it.id == id } } ?: -1

        val saved = if (existingIdx >= 0) {
            val prev = current[existingIdx]
            val mergedToken = token.trim().ifEmpty { prev.token }
            val mergedUser = username.trim().ifEmpty { prev.username }
            val mergedPass = password.ifEmpty { prev.password }
            val isAnon = anonymous && mergedToken.isBlank() && mergedUser.isBlank()
            val updated = prev.copy(
                name = cleanName,
                baseUrl = cleanBase,
                rootPath = cleanRoot,
                quality = cleanQuality,
                token = if (anonymous && token.isBlank() && username.isBlank() && password.isBlank()) "" else mergedToken,
                username = if (anonymous && token.isBlank() && username.isBlank() && password.isBlank()) "" else mergedUser,
                password = if (anonymous && token.isBlank() && username.isBlank() && password.isBlank()) "" else mergedPass,
                anonymous = isAnon,
                enabled = enabled,
            )
            current[existingIdx] = updated
            updated
        } else {
            val generatedId = "alist:${sha256Short("$cleanBase\n$cleanRoot\n${nowMs()}")}"
            val hasCreds = token.isNotBlank() || username.isNotBlank()
            val created = LocalAlistSource(
                id = generatedId,
                name = cleanName,
                baseUrl = cleanBase,
                rootPath = cleanRoot,
                quality = cleanQuality,
                token = token.trim(),
                username = username.trim(),
                password = password,
                anonymous = if (hasCreds) false else anonymous,
                enabled = enabled,
                createdAtMs = nowMs(),
            )
            // Deduplicate matching baseUrl + rootPath if adding an identical config
            val dupIdx = current.indexOfFirst {
                it.baseUrl.equals(cleanBase, ignoreCase = true) && it.rootPath == cleanRoot
            }
            if (dupIdx >= 0) {
                val prev = current[dupIdx]
                val updated = prev.copy(
                    name = cleanName,
                    quality = cleanQuality,
                    token = token.trim().ifEmpty { prev.token },
                    username = username.trim().ifEmpty { prev.username },
                    password = password.ifEmpty { prev.password },
                    anonymous = if (hasCreds) false else anonymous,
                    enabled = enabled,
                )
                current[dupIdx] = updated
                updated
            } else {
                current += created
                created
            }
        }
        writeAlistSourcesLocked(current)
        saved
    }

    fun setAlistSourceEnabled(sourceId: String, enabled: Boolean): LocalAlistSource? = synchronized(lock) {
        val current = readAlistSourcesLocked().toMutableList()
        val idx = current.indexOfFirst { it.id == sourceId }
        if (idx < 0) return@synchronized null
        val updated = current[idx].copy(enabled = enabled)
        current[idx] = updated
        writeAlistSourcesLocked(current)
        updated
    }

    fun deleteAlistSource(sourceId: String): Boolean = synchronized(lock) {
        val current = readAlistSourcesLocked()
        val filtered = current.filterNot { it.id == sourceId }
        if (filtered.size == current.size) return@synchronized false
        writeAlistSourcesLocked(filtered)
        true
    }

    // ===== Source Health =====

    fun allHealth(): Map<String, LocalSourceHealth> = synchronized(lock) {
        readHealthMapLocked()
    }

    fun getHealth(sourceId: String): LocalSourceHealth = synchronized(lock) {
        readHealthMapLocked()[sourceId] ?: LocalSourceHealth()
    }

    fun updateHealth(sourceId: String, transform: (LocalSourceHealth) -> LocalSourceHealth): LocalSourceHealth =
        synchronized(lock) {
            val map = readHealthMapLocked().toMutableMap()
            val updated = transform(map[sourceId] ?: LocalSourceHealth())
            map[sourceId] = updated
            writeHealthMapLocked(map)
            updated
        }

    fun bulkUpdateHealth(updates: Map<String, LocalSourceHealth>) = synchronized(lock) {
        if (updates.isEmpty()) return@synchronized
        val map = readHealthMapLocked().toMutableMap()
        map.putAll(updates)
        writeHealthMapLocked(map)
    }

    fun deleteHealth(sourceId: String) = synchronized(lock) {
        val map = readHealthMapLocked().toMutableMap()
        if (map.remove(sourceId) != null) {
            writeHealthMapLocked(map)
        }
    }

    // ===== Favorites =====

    fun listFavorites(): List<V1FavoriteRecord> = synchronized(lock) {
        val arr = readObject(favoritesFile)?.optJSONArray("items") ?: return@synchronized emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { add(V1FavoriteRecord.fromJson(it)) }
            }
        }.sortedByDescending { it.createdAt }
    }

    fun putFavorite(item: V1MediaItem): V1FavoriteRecord = synchronized(lock) {
        val existing = listFavorites().filterNot { it.itemId == item.id }
        val now = nowMs()
        val obj = JSONObject()
            .put("item_id", item.id)
            .put("title", item.title)
            .put("poster_url", item.posterUrl)
            .put("category", item.category)
            .put("year", item.year)
            .put("rating", item.rating)
            .put("quality_tag", item.qualityTag)
            .put("meta", item.toJson())
            .put("created_at", now)
        val record = V1FavoriteRecord.fromJson(obj)
        val next = listOf(record) + existing
        writeObject(favoritesFile, JSONObject().put("items", JSONArray().apply {
            next.forEach { put(favoriteToJson(it)) }
        }))
        record
    }

    fun deleteFavorite(itemId: String): Boolean = synchronized(lock) {
        val existing = listFavorites()
        val filtered = existing.filterNot { it.itemId == itemId }
        if (filtered.size == existing.size) return@synchronized false
        writeObject(favoritesFile, JSONObject().put("items", JSONArray().apply {
            filtered.forEach { put(favoriteToJson(it)) }
        }))
        true
    }

    // ===== Watch History =====

    fun listHistory(): List<V1WatchHistoryRecord> = synchronized(lock) {
        val arr = readObject(historyFile)?.optJSONArray("items") ?: return@synchronized emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { add(V1WatchHistoryRecord.fromJson(it)) }
            }
        }.sortedByDescending { it.updatedAt }
    }

    fun saveHistory(
        item: V1MediaItem,
        episode: Int,
        episodesCount: Int,
        positionSec: Double,
        durationSec: Double,
        routeId: String?,
    ): V1WatchHistoryRecord = synchronized(lock) {
        val existing = listHistory().filterNot { it.itemId == item.id }
        val now = nowMs()
        val obj = JSONObject()
            .put("item_id", item.id)
            .put("title", item.title)
            .put("poster_url", item.posterUrl)
            .put("category", item.category)
            .put("episode", episode.coerceAtLeast(1))
            .put("episodes_count", episodesCount.coerceAtLeast(1))
            .put("position_sec", positionSec.coerceAtLeast(0.0))
            .put("duration_sec", durationSec.coerceAtLeast(1.0))
            .put("route_id", routeId ?: JSONObject.NULL)
            .put("meta", item.toJson())
            .put("updated_at", now)
        val record = V1WatchHistoryRecord.fromJson(obj)
        val next = (listOf(record) + existing).take(MAX_HISTORY_RECORDS)
        writeObject(historyFile, JSONObject().put("items", JSONArray().apply {
            next.forEach { put(historyToJson(it)) }
        }))
        record
    }

    fun deleteHistoryItem(itemId: String): Boolean = synchronized(lock) {
        val existing = listHistory()
        val filtered = existing.filterNot { it.itemId == itemId }
        if (filtered.size == existing.size) return@synchronized false
        writeObject(historyFile, JSONObject().put("items", JSONArray().apply {
            filtered.forEach { put(historyToJson(it)) }
        }))
        true
    }

    fun clearHistory() = synchronized(lock) {
        writeObject(historyFile, JSONObject().put("items", JSONArray()))
    }

    fun exportBackupObject(tvBoxConfigJson: JSONObject?): JSONObject = synchronized(lock) {
        JSONObject()
            .put("schema", "mediavault-backup-v1")
            .put("exported_at", System.currentTimeMillis())
            .put("emby_sources", JSONArray().apply { readEmbySourcesLocked().forEach { put(it.toJson()) } })
            .put("alist_sources", JSONArray().apply { readAlistSourcesLocked().forEach { put(it.toJson()) } })
            .put("tvbox_config", tvBoxConfigJson ?: JSONObject.NULL)
            .put("favorites", JSONArray().apply { listFavorites().forEach { put(favoriteToJson(it)) } })
            .put("history", JSONArray().apply { listHistory().forEach { put(historyToJson(it)) } })
    }

    data class BackupImportCounts(
        val embyCount: Int,
        val alistCount: Int,
        val favoritesCount: Int,
        val historyCount: Int,
    )

    fun importBackupObject(rootObj: JSONObject): BackupImportCounts = synchronized(lock) {
        var embyAdded = 0
        rootObj.optJSONArray("emby_sources")?.let { arr ->
            val current = readEmbySourcesLocked().toMutableList()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val parsed = runCatching { LocalEmbySource.fromJson(obj) }.getOrNull() ?: continue
                val idx = current.indexOfFirst { it.id == parsed.id }
                if (idx >= 0) current[idx] = parsed else current.add(parsed)
                embyAdded += 1
            }
            writeEmbySourcesLocked(current)
        }

        var alistAdded = 0
        rootObj.optJSONArray("alist_sources")?.let { arr ->
            val current = readAlistSourcesLocked().toMutableList()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val parsed = runCatching { LocalAlistSource.fromJson(obj) }.getOrNull() ?: continue
                val idx = current.indexOfFirst { it.id == parsed.id }
                if (idx >= 0) current[idx] = parsed else current.add(parsed)
                alistAdded += 1
            }
            writeAlistSourcesLocked(current)
        }

        var favAdded = 0
        rootObj.optJSONArray("favorites")?.let { arr ->
            val current = listFavorites().associateBy { it.itemId }.toMutableMap()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val fav = runCatching { V1FavoriteRecord.fromJson(obj) }.getOrNull() ?: continue
                current[fav.itemId] = fav
                favAdded += 1
            }
            val merged = current.values.sortedByDescending { it.createdAt }
            writeObject(
                favoritesFile,
                JSONObject().put("items", JSONArray().apply { merged.forEach { put(favoriteToJson(it)) } }),
            )
        }

        var histAdded = 0
        rootObj.optJSONArray("history")?.let { arr ->
            val current = listHistory().associateBy { it.itemId }.toMutableMap()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val rec = runCatching { V1WatchHistoryRecord.fromJson(obj) }.getOrNull() ?: continue
                val existing = current[rec.itemId]
                if (existing == null || rec.updatedAt >= existing.updatedAt) {
                    current[rec.itemId] = rec
                }
                histAdded += 1
            }
            val merged = current.values.sortedByDescending { it.updatedAt }.take(MAX_HISTORY_RECORDS)
            writeObject(
                historyFile,
                JSONObject().put("items", JSONArray().apply { merged.forEach { put(historyToJson(it)) } }),
            )
        }

        BackupImportCounts(
            embyCount = embyAdded,
            alistCount = alistAdded,
            favoritesCount = favAdded,
            historyCount = histAdded,
        )
    }

    // ===== Internal Helpers =====

    private fun readAlistSourcesLocked(): List<LocalAlistSource> {
        val arr = readObject(alistFile)?.optJSONArray("items") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let {
                    val src = LocalAlistSource.fromJson(it)
                    if (src.id.isNotBlank() && src.baseUrl.isNotBlank()) add(src)
                }
            }
        }
    }

    private fun writeAlistSourcesLocked(sources: List<LocalAlistSource>) {
        writeObject(alistFile, JSONObject().put("items", JSONArray().apply {
            sources.forEach { put(it.toJson()) }
        }))
    }

    private fun readEmbySourcesLocked(): List<LocalEmbySource> {
        val arr = readObject(embyFile)?.optJSONArray("items") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let {
                    val src = LocalEmbySource.fromJson(it)
                    if (src.id.isNotBlank() && src.host.isNotBlank()) add(src)
                }
            }
        }
    }

    private fun writeEmbySourcesLocked(sources: List<LocalEmbySource>) {
        writeObject(embyFile, JSONObject().put("items", JSONArray().apply {
            sources.forEach { put(it.toJson()) }
        }))
    }

    private fun readHealthMapLocked(): Map<String, LocalSourceHealth> {
        val obj = readObject(healthFile) ?: return emptyMap()
        return buildMap {
            val keys = obj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                obj.optJSONObject(id)?.let { put(id, LocalSourceHealth.fromJson(it)) }
            }
        }
    }

    private fun writeHealthMapLocked(map: Map<String, LocalSourceHealth>) {
        val obj = JSONObject()
        map.forEach { (id, health) -> obj.put(id, health.toJson()) }
        writeObject(healthFile, obj)
    }

    private fun favoriteToJson(fav: V1FavoriteRecord): JSONObject = JSONObject()
        .put("item_id", fav.itemId)
        .put("title", fav.title)
        .put("poster_url", fav.posterUrl)
        .put("category", fav.category)
        .put("year", fav.year)
        .put("rating", fav.rating)
        .put("quality_tag", fav.qualityTag)
        .put("meta", fav.toMediaItem().toJson())
        .put("created_at", fav.createdAt)

    private fun historyToJson(rec: V1WatchHistoryRecord): JSONObject = JSONObject()
        .put("item_id", rec.itemId)
        .put("title", rec.title)
        .put("poster_url", rec.posterUrl)
        .put("category", rec.category)
        .put("episode", rec.episode)
        .put("episodes_count", rec.episodesCount)
        .put("position_sec", rec.positionSec)
        .put("duration_sec", rec.durationSec)
        .put("route_id", rec.routeId ?: JSONObject.NULL)
        .put("meta", rec.toMediaItem().toJson())
        .put("updated_at", rec.updatedAt)

    private fun readObject(file: File): JSONObject? = try {
        AtomicFile(file).openRead().bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
    } catch (_: FileNotFoundException) {
        null
    }

    private fun writeObject(file: File, value: JSONObject) {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs()) {
            "Cannot create local dual-track storage directory"
        }
        val temp = Files.createTempFile(file.parentFile!!.toPath(), file.name, ".tmp")
        try {
            FileOutputStream(temp.toFile()).use { stream ->
                stream.write(value.toString().toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            try {
                Files.move(temp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    companion object {
        private val lock = Any()
        private const val MAX_HISTORY_RECORDS = 100

        fun normalizeAlistPath(raw: String): String {
            val cleaned = raw.trim().replace('\\', '/')
            if (cleaned.isEmpty() || cleaned == "/") return "/"
            val compact = "/" + cleaned.trim('/')
            return compact
        }

        fun sha256Short(text: String): String = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            .take(16)
    }
}
