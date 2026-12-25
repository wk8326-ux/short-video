package you.deepfuck.shortvideo.data

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Decodes CMS sites and the JAR/JavaScript spider protocol without executing imports. */
object TvBoxConfigCodec {
    fun decode(input: String, origin: String? = null): TvBoxConfig {
        if (input.length > MAX_CONFIG_CHARS) throw TvBoxConfigException("TVBox 配置不能超过 4 MB")
        var text = input.trim().removePrefix("\uFEFF").trim()
        repeat(4) {
            val cleaned = stripJsonCommentsAndTrailingCommas(text)
            if (cleaned.startsWith("{")) return parse(cleaned, origin)
            text = decodeEnvelope(text)
        }
        throw TvBoxConfigException("请输入 JSON、Base64 或十六进制 TVBox 配置")
    }

    private fun parse(text: String, origin: String?): TvBoxConfig {
        val root = try {
            JSONObject(text)
        } catch (error: Exception) {
            throw TvBoxConfigException("TVBox JSON 格式无效：${error.message}", error)
        }
        val sites = root.optJSONArray("sites")
            ?: throw TvBoxConfigException("TVBox 配置缺少 sites 数组")
        if (sites.length() == 0) throw TvBoxConfigException("TVBox 配置没有可用站点")
        val seenIds = mutableSetOf<String>()
        val unsupported = mutableListOf<String>()
        val parsed = (0 until sites.length()).mapNotNull { index ->
            val site = sites.optJSONObject(index)
                ?: throw TvBoxConfigException("第 ${index + 1} 个站点必须是 JSON 对象")
            val key = site.optString("key").trim()
            val name = site.optString("name").trim().ifEmpty { key }
            val type = site.optInt("type", -1)
            if (type !in setOf(0, 1, 3, 4)) {
                unsupported += "${name.ifBlank { "第 ${index + 1} 个站点" }}（type ${site.opt("type") ?: "未填写"}）"
                return@mapNotNull null
            }
            if (key.isBlank()) throw TvBoxConfigException("第 ${index + 1} 个站点缺少 key")
            val siteOrigin = if (site.has("siteOrigin")) site.optString("siteOrigin").takeUnless { it.isBlank() || it == "null" } else origin
            val rawApi = site.optString("api").trim()
            if (type == 3 && rawApi.substringBefore('?').substringBefore('#').endsWith(".py", ignoreCase = true)) {
                unsupported += "$name（Python 爬虫 .py 端侧暂不支持）"
                return@mapNotNull null
            }
            val canonicalApi = if (type == 3 && rawApi.startsWith("csp_")) rawApi
                else resolveHttp(rawApi, siteOrigin, "站点「$name」的 API")
            val rawSpider = site.optString("jar").ifBlank { site.optString("spider") }
                .ifBlank { root.optString("spider") }
            val spider = rawSpider.takeIf { it.isNotBlank() && it != "null" }?.let {
                val parts = it.split(";md5;", limit = 2)
                resolveHttp(parts[0].trim(), siteOrigin, "站点「$name」的爬虫 JAR") +
                    if (parts.size == 2) ";md5;${parts[1].trim()}" else ""
            }
            if (type == 3 && canonicalApi.startsWith("csp_") && spider == null) {
                unsupported += "$name（type 3 缺少 spider / jar 地址）"
                return@mapNotNull null
            }
            val rawExt = site.opt("ext")?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty()
            val ext = if (type == 3 && (rawExt.startsWith("./") || rawExt.startsWith("../")))
                resolveHttp(rawExt, siteOrigin, "站点「$name」的规则") else rawExt
            val id = when (type) {
                1 -> "tvbox:${tvBoxDigest("cms1\n$key\n$canonicalApi")}"
                0 -> "tvbox:${tvBoxDigest("cms0\n$key\n$canonicalApi")}"
                4 -> "tvbox:${tvBoxDigest("t4\n$key\n$canonicalApi\n${canonicalJson(ext)}")}"
                else -> "tvbox:${tvBoxDigest("spider3\n$key\n$canonicalApi\n${spider?.substringBefore(";md5;")}\n${canonicalJson(ext)}")}"
            }
            if (!seenIds.add(id)) return@mapNotNull null
            TvBoxSite(
                id = id,
                key = key,
                name = name,
                api = canonicalApi,
                searchable = site.optString("searchable", "1") !in setOf("0", "false"),
                enabled = site.optBoolean("enabled", true),
                type = type, spider = spider, ext = ext, origin = siteOrigin,
                layout = normalizeLayout(site.optString("layout", "grid")),
            )
        }
        if (parsed.isEmpty()) {
            throw TvBoxConfigException(
                "TVBox 配置没有支持的站点：${unsupported.joinToString("、")}。" +
                    "支持标准 JSON CMS type 1 和 JAR / JavaScript type 3，暂不支持 AList。",
            )
        }
        val origins = root.optJSONArray("origins")?.let { values ->
            (0 until values.length()).mapNotNull { values.optString(it).takeIf(String::isNotBlank) }
        } ?: listOfNotNull(origin)
        val distinctOrigins = origins.distinct()
        return TvBoxConfig(
            sites = parsed,
            origin = origin,
            unsupportedSites = (savedUnsupportedSites(root) + unsupported).distinct(),
            origins = distinctOrigins,
            removedSites = root.optJSONArray("removedSites")?.let { entries ->
                (0 until entries.length()).map { entries.getString(it) }
            }.orEmpty(),
            subscriptions = savedSubscriptions(root, parsed, distinctOrigins),
        )
    }

    internal fun savedUnsupportedSites(root: JSONObject): List<String> {
        val entries = root.optJSONArray("unsupportedSites") ?: return emptyList()
        return (0 until entries.length()).mapNotNull { index ->
            (entries.opt(index) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        }.distinct()
    }

    internal fun isHttpSubscriptionOrigin(origin: String?): Boolean {
        val clean = origin?.trim().orEmpty()
        return clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)
    }

    internal fun deriveSubscriptionName(url: String): String {
        val parsed = url.trim().toHttpUrlOrNull() ?: return url.trim()
        val hostPart = if ((parsed.scheme == "http" && parsed.port != 80) || (parsed.scheme == "https" && parsed.port != 443)) {
            "${parsed.host}:${parsed.port}"
        } else {
            parsed.host
        }
        val lastSeg = parsed.pathSegments.lastOrNull { it.isNotBlank() }.orEmpty()
        return if (lastSeg.isNotBlank() && !lastSeg.equals("config.json", true) && !lastSeg.equals("tvbox.json", true)) {
            "$hostPart/$lastSeg"
        } else {
            hostPart
        }
    }

    internal fun savedSubscriptions(
        root: JSONObject,
        sites: List<TvBoxSite>,
        origins: List<String>,
    ): List<TvBoxSubscription> {
        val byUrl = linkedMapOf<String, TvBoxSubscription>()
        val arr = root.optJSONArray("subscriptions")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val url = obj.optString("url").trim()
                if (!isHttpSubscriptionOrigin(url)) continue
                val liveCount = sites.count { it.origin == url }
                val storedCount = obj.optInt("siteCount", liveCount).coerceAtLeast(0)
                byUrl[url] = TvBoxSubscription(
                    url = url,
                    name = obj.optString("name").trim().ifBlank { deriveSubscriptionName(url) },
                    lastSyncedAtMs = obj.optLong("lastSyncedAtMs", 0L).coerceAtLeast(0L),
                    siteCount = if (liveCount > 0) liveCount else storedCount,
                )
            }
        }
        (origins + sites.mapNotNull { it.origin }).distinct().filter(::isHttpSubscriptionOrigin).forEach { url ->
            val liveCount = sites.count { it.origin == url }
            val existing = byUrl[url]
            if (existing == null) {
                byUrl[url] = TvBoxSubscription(
                    url = url,
                    name = deriveSubscriptionName(url),
                    lastSyncedAtMs = 0L,
                    siteCount = liveCount,
                )
            } else {
                byUrl[url] = existing.copy(siteCount = liveCount)
            }
        }
        return byUrl.values.toList()
    }

    /** Extract sub-repository URLs if a subscription is a multi-route (urls) or multi-repo (storeHouse) index. */
    fun extractSubRepoUrls(input: String, origin: String? = null): List<String> {
        var text = input.trim().removePrefix("\uFEFF").trim()
        repeat(4) {
            val cleaned = stripJsonCommentsAndTrailingCommas(text)
            if (cleaned.startsWith("{")) {
                val root = runCatching { JSONObject(cleaned) }.getOrNull() ?: return emptyList()
                if (root.optJSONArray("sites")?.length()?.let { it > 0 } == true) return emptyList()
                val out = mutableListOf<String>()
                fun collectFrom(arrayName: String, urlKey: String) {
                    val arr = root.optJSONArray(arrayName) ?: return
                    for (i in 0 until arr.length()) {
                        val rawUrl = arr.optJSONObject(i)?.optString(urlKey)?.trim().orEmpty()
                        if (rawUrl.isBlank()) continue
                        val resolved = rawUrl.toHttpUrlOrNull()?.toString()
                            ?: origin?.toHttpUrlOrNull()?.resolve(rawUrl)?.toString()
                        if (!resolved.isNullOrBlank()) out += resolved
                    }
                }
                collectFrom("urls", "url")
                collectFrom("storeHouse", "sourceUrl")
                return out.distinct()
            }
            text = runCatching { decodeEnvelope(text) }.getOrElse { return emptyList() }
        }
        return emptyList()
    }

    internal fun stripJsonCommentsAndTrailingCommas(raw: String): String {
        val text = raw.trim().removePrefix("\uFEFF").trim()
        if (!text.startsWith("{") && !text.startsWith("/") && !text.startsWith("[")) return text
        val sb = StringBuilder(text.length)
        var i = 0
        var inString = false
        var escaped = false
        while (i < text.length) {
            val c = text[i]
            if (inString) {
                sb.append(c)
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
                i++
                continue
            }
            if (c == '"') {
                inString = true
                sb.append(c)
                i++
                continue
            }
            if (c == '/' && i + 1 < text.length && text[i + 1] == '/') {
                i += 2
                while (i < text.length && text[i] != '\n') i++
                continue
            }
            if (c == '/' && i + 1 < text.length && text[i + 1] == '*') {
                i += 2
                while (i + 1 < text.length && !(text[i] == '*' && text[i + 1] == '/')) i++
                i = (i + 2).coerceAtMost(text.length)
                continue
            }
            sb.append(c)
            i++
        }
        return sb.toString().replace(Regex(",\\s*([}\\]])"), "$1").trim()
    }

    internal fun decryptTvBox2423IfMatched(compactHex: String): String? {
        val lower = compactHex.lowercase()
        val keyStart = lower.indexOf("2423")
        if (keyStart < 0) return null
        val keyEnd = lower.indexOf("2324", keyStart + 4)
        if (keyEnd <= keyStart + 4 || lower.length < keyEnd + 4 + 26) return null
        val cipherHex = lower.substring(keyEnd + 4, lower.length - 26)
        if (cipherHex.isEmpty() || cipherHex.length % 2 != 0) return null
        if (!lower.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return runCatching {
            fun hexToBytes(h: String): ByteArray =
                ByteArray(h.length / 2) { idx -> h.substring(idx * 2, idx * 2 + 2).toInt(16).toByte() }
            val keyRaw = String(hexToBytes(lower.substring(keyStart + 4, keyEnd)), Charsets.UTF_8)
            val ivRaw = String(hexToBytes(lower.substring(lower.length - 26)), Charsets.UTF_8)
            val keyBytes = keyRaw.padEnd(16, '0').substring(0, 16).toByteArray(Charsets.UTF_8)
            val ivBytes = ivRaw.padEnd(16, '0').substring(0, 16).toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
            val plain = cipher.doFinal(hexToBytes(cipherHex))
            String(plain, Charsets.UTF_8).trim().removePrefix("\uFEFF").trim()
        }.getOrNull()
    }

    private fun decodeEnvelope(input: String): String {
        val trimmed = input.trim()
        // Double-star (**) steganography used by mainstream TVBox configs (e.g. FTY/Moyu)
        val starIdx = trimmed.indexOf("**")
        if (starIdx >= 0 && starIdx + 2 < trimmed.length) {
            val candidate = trimmed.substring(starIdx + 2).replace(Regex("\\s"), "")
            val decodedStar = runCatching {
                val bytes = runCatching { Base64.getDecoder().decode(candidate) }
                    .getOrElse { Base64.getUrlDecoder().decode(candidate) }
                String(bytes, Charsets.UTF_8).trim().removePrefix("\uFEFF").trim()
            }.getOrNull()
            if (!decodedStar.isNullOrBlank() && stripJsonCommentsAndTrailingCommas(decodedStar).startsWith("{")) {
                return decodedStar
            }
        }
        val text = trimmed.removePrefix("base64://").removePrefix("b64://")
            .removePrefix("data:application/json;base64,").trim()
        val hex = text.removePrefix("hex://").removePrefix("0x").replace(Regex("\\s"), "")
        decryptTvBox2423IfMatched(hex)?.let { return it }
        val bytes = try {
            if (hex.isNotEmpty() && hex.length % 2 == 0 && hex.all { it.digitToIntOrNull(16) != null }) {
                ByteArray(hex.length / 2) { index -> hex.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
            } else {
                val compact = text.replace(Regex("\\s"), "")
                runCatching { Base64.getDecoder().decode(compact) }
                    .getOrElse { Base64.getUrlDecoder().decode(compact) }
            }
        } catch (error: IllegalArgumentException) {
            throw TvBoxConfigException("请输入 JSON、Base64 或十六进制 TVBox 配置", error)
        }
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes))
                .toString().trim().removePrefix("\uFEFF").trim()
        } catch (error: Exception) {
            throw TvBoxConfigException("TVBox 配置不是有效的 UTF-8 文本", error)
        }
    }

    internal fun normalizeLayout(raw: String?): String = when (raw?.trim()?.lowercase()) {
        "feed" -> "feed"
        "live" -> "live"
        else -> "grid"
    }

    internal fun encode(config: TvBoxConfig): JSONObject = JSONObject()
        .put("origin", config.origin ?: JSONObject.NULL)
        .put("origins", JSONArray(config.origins))
        .put("removedSites", JSONArray(config.removedSites))
        .put("unsupportedSites", JSONArray(config.unsupportedSites))
        .put("subscriptions", JSONArray().apply {
            config.subscriptions.forEach { sub ->
                put(JSONObject()
                    .put("url", sub.url)
                    .put("name", sub.name.ifBlank { deriveSubscriptionName(sub.url) })
                    .put("lastSyncedAtMs", sub.lastSyncedAtMs)
                    .put("siteCount", config.sites.count { it.origin == sub.url }))
            }
        })
        .put("sites", JSONArray().apply {
            config.sites.forEach { site ->
                put(JSONObject().put("key", site.key).put("name", site.name).put("type", site.type)
                    .put("api", site.api).put("searchable", if (site.searchable) 1 else 0).put("enabled", site.enabled)
                    .put("spider", site.spider ?: JSONObject.NULL).put("ext", site.ext)
                    .put("siteOrigin", site.origin ?: JSONObject.NULL)
                    .put("layout", normalizeLayout(site.layout)))
            }
        })

    /** Existing identities, order and user switches survive imports from any subscription. */
    internal fun merge(previous: TvBoxConfig, incoming: TvBoxConfig, restoreRemoved: Boolean = true): TvBoxConfig {
        val sites = previous.sites.toMutableList()
        val positions = sites.mapIndexed { index, site -> fingerprint(site) to index }.toMap().toMutableMap()
        incoming.sites.forEach { site ->
            val identity = fingerprint(site)
            if (!restoreRemoved && identity in previous.removedSites) return@forEach
            val index = positions[identity]
            if (index == null) {
                positions[identity] = sites.size
                sites += site
            } else {
                val old = sites[index]
                sites[index] = site.copy(id = old.id, key = old.key, enabled = old.enabled, origin = old.origin)
            }
        }
        val mergedOrigins = (previous.origins + incoming.origins).distinct()
        val mergedSubs = mergeSubscriptions(previous.subscriptions, incoming.subscriptions, mergedOrigins, sites)
        return TvBoxConfig(
            sites = sites,
            origin = incoming.origin ?: previous.origin,
            unsupportedSites = (previous.unsupportedSites + incoming.unsupportedSites).distinct(),
            origins = mergedOrigins,
            removedSites = if (restoreRemoved) previous.removedSites - incoming.sites.map(::fingerprint).toSet() else previous.removedSites,
            subscriptions = mergedSubs,
        )
    }

    /**
     * 3-way diff sync scoped strictly to [subscriptionUrl]:
     * - Matches existing sites in this subscription by key first (handles API URL updates in place),
     *   then by fingerprint, then claims unowned legacy sites with the same key.
     * - Preserves user enabled state, order, manual standalone sites, and other subscriptions.
     * - Removes sites previously owned by [subscriptionUrl] that were removed remotely.
     */
    internal fun syncSubscription(
        previous: TvBoxConfig,
        incoming: TvBoxConfig,
        subscriptionUrl: String,
        syncedAtMs: Long,
        restoreRemoved: Boolean = false,
    ): Pair<TvBoxConfig, TvBoxSubscriptionSyncSummary> {
        val canonicalSubUrl = subscriptionUrl.trim()
        val incomingSites = incoming.sites.map { it.copy(origin = canonicalSubUrl) }
        val removedSet = previous.removedSites.toSet()
        val sites = previous.sites.toMutableList()
        val matchedIds = mutableSetOf<String>()
        var added = 0
        var updated = 0

        incomingSites.forEach { inc ->
            val fp = fingerprint(inc)
            if (!restoreRemoved && fp in removedSet) return@forEach

            var idx = sites.indexOfFirst { it.origin == canonicalSubUrl && it.key == inc.key && it.id !in matchedIds }
            if (idx < 0) {
                idx = sites.indexOfFirst { fingerprint(it) == fp && it.id !in matchedIds }
            }
            if (idx < 0) {
                idx = sites.indexOfFirst { it.origin == null && it.key == inc.key && it.id !in matchedIds }
            }

            if (idx >= 0) {
                val old = sites[idx]
                sites[idx] = inc.copy(
                    id = old.id,
                    enabled = old.enabled,
                    origin = canonicalSubUrl,
                )
                matchedIds += old.id
                updated += 1
            } else {
                sites += inc
                matchedIds += inc.id
                added += 1
            }
        }

        var removed = 0
        val iter = sites.iterator()
        while (iter.hasNext()) {
            val site = iter.next()
            if (site.origin == canonicalSubUrl && site.id !in matchedIds) {
                iter.remove()
                removed += 1
            }
        }

        val mergedOrigins = (previous.origins + canonicalSubUrl).distinct()
        val subMap = linkedMapOf<String, TvBoxSubscription>()
        previous.subscriptions.forEach { subMap[it.url] = it }
        val existingSub = subMap[canonicalSubUrl]
        subMap[canonicalSubUrl] = TvBoxSubscription(
            url = canonicalSubUrl,
            name = existingSub?.name?.takeIf { it.isNotBlank() } ?: deriveSubscriptionName(canonicalSubUrl),
            lastSyncedAtMs = syncedAtMs,
            siteCount = sites.count { it.origin == canonicalSubUrl },
        )
        val mergedSubs = mergeSubscriptions(subMap.values.toList(), emptyList(), mergedOrigins, sites)
        val nextRemovedSites = if (restoreRemoved) {
            previous.removedSites - incomingSites.map(::fingerprint).toSet()
        } else {
            previous.removedSites
        }
        val nextConfig = TvBoxConfig(
            sites = sites,
            origin = canonicalSubUrl,
            unsupportedSites = (previous.unsupportedSites + incoming.unsupportedSites).distinct(),
            origins = mergedOrigins,
            removedSites = nextRemovedSites,
            subscriptions = mergedSubs,
        )
        return nextConfig to TvBoxSubscriptionSyncSummary(
            subscriptionCount = 1,
            added = added,
            updated = updated,
            removed = removed,
        )
    }

    internal fun mergeSubscriptions(
        previous: List<TvBoxSubscription>,
        incoming: List<TvBoxSubscription>,
        origins: List<String>,
        sites: List<TvBoxSite>,
    ): List<TvBoxSubscription> {
        val byUrl = linkedMapOf<String, TvBoxSubscription>()
        previous.filter { isHttpSubscriptionOrigin(it.url) }.forEach { byUrl[it.url] = it }
        incoming.filter { isHttpSubscriptionOrigin(it.url) }.forEach { inc ->
            val old = byUrl[inc.url]
            byUrl[inc.url] = TvBoxSubscription(
                url = inc.url,
                name = inc.name.ifBlank { old?.name.orEmpty().ifBlank { deriveSubscriptionName(inc.url) } },
                lastSyncedAtMs = maxOf(old?.lastSyncedAtMs ?: 0L, inc.lastSyncedAtMs),
                siteCount = sites.count { it.origin == inc.url },
            )
        }
        origins.filter(::isHttpSubscriptionOrigin).forEach { url ->
            val old = byUrl[url]
            if (old == null) {
                byUrl[url] = TvBoxSubscription(
                    url = url,
                    name = deriveSubscriptionName(url),
                    lastSyncedAtMs = 0L,
                    siteCount = sites.count { it.origin == url },
                )
            } else {
                byUrl[url] = old.copy(siteCount = sites.count { it.origin == url })
            }
        }
        return byUrl.values.map { sub -> sub.copy(siteCount = sites.count { it.origin == sub.url }) }
    }

    internal fun fingerprint(site: TvBoxSite): String = when (site.type) {
        1 -> "1\n${site.api}"
        0 -> "0\n${site.api}"
        4 -> "4\n${site.api}\n${canonicalJson(site.ext)}"
        else -> "3\n${site.api}\n${site.spider?.substringBefore(";md5;")}\n${canonicalJson(site.ext)}"
    }

    private fun canonicalJson(text: String): String = runCatching {
        fun canonical(value: Any?): String = when (value) {
            is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") {
                JSONObject.quote(it) + ":" + canonical(value.opt(it))
            }
            is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.opt(it)) }
            is String -> JSONObject.quote(value)
            else -> value?.toString() ?: "null"
        }
        canonical(org.json.JSONTokener(text).nextValue())
    }.getOrDefault(text)

    private fun resolveHttp(value: String, origin: String?, description: String): String {
        if (value.isBlank()) throw TvBoxConfigException("$description 不能为空")
        val url = value.toHttpUrlOrNull() ?: origin?.toHttpUrlOrNull()?.resolve(value)
            ?: throw TvBoxConfigException("$description 需要 HTTP(S) 地址；相对路径需要配置 URL")
        if (url.username.isNotEmpty() || url.password.isNotEmpty())
            throw TvBoxConfigException("$description 不能包含账号密码")
        return url.newBuilder().fragment(null).build().toString()
    }

    internal const val MAX_CONFIG_CHARS = 4 * 1024 * 1024
}

internal fun tvBoxDigest(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

internal fun tvBoxId(sourceId: String, kind: String, remoteId: String): Long {
    val bytes = MessageDigest.getInstance("SHA-256")
        .digest("$sourceId\n$kind\n$remoteId".toByteArray(Charsets.UTF_8))
    val magnitude = ByteBuffer.wrap(bytes).long and Long.MAX_VALUE
    return -magnitude.coerceAtLeast(1L)
}
