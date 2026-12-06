package you.deepfuck.shortvideo.data

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** CatVod's proxy:// suffix is a query, not a URI authority. Keep its encoding intact. */
internal fun rewriteTvBoxProxyUrl(url: String, localProxyUrl: String): String {
    val query = if (url.startsWith("proxy://", ignoreCase = true)) {
        url.substring("proxy://".length).removePrefix("?").substringBefore('#')
    } else {
        val parsed = url.toHttpUrlOrNull() ?: return url
        if (parsed.host !in setOf("127.0.0.1", "localhost") || parsed.encodedPath != "/proxy") return url
        url.substringBefore('#').substringAfter('?', "")
    }
    return localProxyUrl + if (query.isEmpty()) "" else "?$query"
}

/** Some JARs inherit a null proxyLocal and expose their real proxy through a static dispatcher. */
internal class TvBoxJarProxy(private val instance: Any, private val loader: ClassLoader) {
    fun proxy(params: Map<String, String>): TvBoxLocalProxy.Response {
        val local = try {
            instance.javaClass.getMethod("proxyLocal", Map::class.java)
        } catch (_: NoSuchMethodException) {
            null
        }
        val response = local?.let { invoke(it, instance, params) } ?: staticProxy(params)
        return decodeResponse(response)
    }

    private fun staticProxy(params: Map<String, String>): Any? {
        val method = try {
            loader.loadClass("com.github.catvod.spider.Proxy").getMethod("proxy", Map::class.java)
        } catch (error: ReflectiveOperationException) {
            throw TvBoxProtocolException("JAR 未返回代理响应，且未提供静态 Proxy.proxy(Map)", error)
        }
        if (!Modifier.isStatic(method.modifiers)) throw TvBoxProtocolException("JAR 的 Proxy.proxy(Map) 必须是静态方法")
        return invoke(method, null, params)
    }

    private fun invoke(method: Method, receiver: Any?, params: Map<String, String>): Any? = try {
        method.invoke(receiver, params)
    } catch (error: InvocationTargetException) {
        throw error.targetException
    }

    private fun decodeResponse(raw: Any?): TvBoxLocalProxy.Response {
        val values = raw as? Array<*> ?: throw TvBoxProtocolException("JAR 代理响应必须是数组")
        try {
            if (values.size < 3) throw TvBoxProtocolException("JAR 代理响应必须包含状态码、MIME 类型和响应体")
            val status = values[0] as? Number ?: throw TvBoxProtocolException("JAR 代理响应状态码必须是数字")
            val code = status.toInt()
            if (code !in 100..599 || status.toDouble() != code.toDouble()) {
                throw TvBoxProtocolException("JAR 代理响应状态码无效")
            }
            val mime = (values[1] as? String)?.takeIf { it.isNotBlank() }
                ?: throw TvBoxProtocolException("JAR 代理响应缺少有效 MIME 类型")
            val headers = when (val rawHeaders = values.getOrNull(3)) {
                null -> emptyMap()
                is Map<*, *> -> rawHeaders.entries.associate { (key, value) ->
                    if (key !is String || value !is String || key.isBlank()) {
                        throw TvBoxProtocolException("JAR 代理响应头必须包含字符串名称和值")
                    }
                    key to value
                }
                else -> throw TvBoxProtocolException("JAR 代理响应头必须是 Map")
            }
            val body = when (val value = values[2]) {
                is InputStream -> value
                is ByteArray -> ByteArrayInputStream(value)
                is String -> ByteArrayInputStream(value.toByteArray(Charsets.UTF_8))
                null -> ByteArrayInputStream(byteArrayOf())
                else -> throw TvBoxProtocolException("JAR 代理响应体必须是 InputStream、字节数组或字符串")
            }
            return TvBoxLocalProxy.Response(code, mime, body, headers)
        } catch (error: Exception) {
            try {
                (values.getOrNull(2) as? InputStream)?.close()
            } catch (closeError: Exception) {
                error.addSuppressed(closeError)
            }
            throw error
        }
    }
}
