package you.deepfuck.shortvideo.data

import java.io.ByteArrayInputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TvBoxProxyCompatibilityTest {
    private val localUrl = "http://127.0.0.1:18765/token/source/proxy"
    private val encodedQuery = "do=nm&type=m3u8&url=https%3a%2f%2fvideo.test%2Fwatch%3Fa%3D1%26b%3D2" +
        "&token=a%2Bb+c%252F%3D&empty=&dup=1&dup=2&flag"

    @Test
    fun proxySchemePreservesSignedUrlsAndOriginalQueryEncoding() {
        assertEquals("$localUrl?$encodedQuery", rewriteTvBoxProxyUrl("proxy://$encodedQuery", localUrl))
        assertEquals("$localUrl?$encodedQuery", rewriteTvBoxProxyUrl("PROXY://?$encodedQuery", localUrl))
        assertEquals(localUrl, rewriteTvBoxProxyUrl("proxy://", localUrl))
    }

    @Test
    fun legacyLoopbackProxyAddressesPreserveTheQueryAndDropFragments() {
        listOf("http://127.0.0.1:9978/proxy", "http://localhost:9978/proxy", "https://LOCALHOST/proxy").forEach { url ->
            assertEquals("$localUrl?$encodedQuery", rewriteTvBoxProxyUrl("$url?$encodedQuery#fragment", localUrl))
            assertEquals(localUrl, rewriteTvBoxProxyUrl(url, localUrl))
        }
    }

    @Test
    fun directMediaRemoteProxiesAndOtherLocalRoutesAreUnchanged() {
        listOf(
            "https://video.test/watch.m3u8?$encodedQuery",
            "http://video.test/proxy?$encodedQuery",
            "http://127.0.0.1:9978/other?$encodedQuery",
            "http://localhost:9978/proxy/other?$encodedQuery",
            "$localUrl?$encodedQuery",
            "opaque-token",
        ).forEach { url -> assertEquals(url, rewriteTvBoxProxyUrl(url, localUrl)) }
    }

    @Test
    fun instanceProxyTakesPriorityWithoutLoadingTheStaticDispatcher() {
        val loader = ProxyClassLoader(null)
        val instance = InstanceProxy(arrayOf(200, "text/plain", "instance", mapOf("X-Proxy" to "instance")))
        val params = mapOf("do" to "playlist", "url" to "signed-url")

        val response = TvBoxJarProxy(instance, loader).proxy(params)

        assertSame(params, instance.received)
        assertEquals("instance", response.body.use { it.readBytes().toString(Charsets.UTF_8) })
        assertEquals(mapOf("X-Proxy" to "instance"), response.headers)
        assertTrue(loader.requested.isEmpty())
    }

    @Test
    fun inheritedNullProxyLocalFallsBackToTheJarsStaticDispatcher() {
        val loader = ProxyClassLoader(StaticProxy::class.java)
        val url = "https://video.test/watch.m3u8?token=a%2Bb&part=1"

        val response = TvBoxJarProxy(InheritedNullProxy(), loader).proxy(mapOf("url" to url))

        assertEquals(listOf("com.github.catvod.spider.Proxy"), loader.requested)
        assertEquals(206, response.status)
        assertEquals("text/plain", response.mime)
        assertEquals(url, response.body.use { it.readBytes().toString(Charsets.UTF_8) })
        assertEquals(mapOf("X-Proxy" to "static"), response.headers)
    }

    @Test
    fun missingInstanceMethodAlsoUsesTheJarsStaticDispatcher() {
        val response = TvBoxJarProxy(Any(), ProxyClassLoader(StaticProxy::class.java)).proxy(mapOf("url" to "media"))
        assertEquals("media", response.body.use { it.readBytes().toString(Charsets.UTF_8) })
    }

    @Test
    fun staticDispatchUsesEachJarsOwnClassLoader() {
        val first = TvBoxJarProxy(InheritedNullProxy(), ProxyClassLoader(StaticProxy::class.java))
        val second = TvBoxJarProxy(InheritedNullProxy(), ProxyClassLoader(OtherStaticProxy::class.java))

        assertEquals("first", first.proxy(mapOf("url" to "first")).body.use { it.readBytes().toString(Charsets.UTF_8) })
        assertEquals("other jar", second.proxy(emptyMap()).body.use { it.readBytes().toString(Charsets.UTF_8) })
    }

    @Test
    fun instanceFailuresAndCancellationPropagateWithoutStaticFallback() {
        listOf(IllegalStateException("instance failure"), CancellationException("instance cancelled")).forEach { failure ->
            val loader = ProxyClassLoader(StaticProxy::class.java)
            val proxy = TvBoxJarProxy(ThrowingInstanceProxy(failure), loader)

            val error = assertThrows(RuntimeException::class.java) { proxy.proxy(emptyMap()) }

            assertSame(failure, error)
            assertTrue(loader.requested.isEmpty())
        }
    }

    @Test
    fun staticDispatcherCancellationIsUnwrapped() {
        val proxy = TvBoxJarProxy(InheritedNullProxy(), ProxyClassLoader(CancelledStaticProxy::class.java))

        val error = assertThrows(CancellationException::class.java) { proxy.proxy(emptyMap()) }

        assertSame(CancelledStaticProxy.failure, error)
    }

    @Test
    fun unavailableOrNonStaticDispatchersFailWithProtocolErrors() {
        listOf(null, String::class.java, NonStaticProxy::class.java, NullStaticProxy::class.java).forEach { type ->
            val proxy = TvBoxJarProxy(InheritedNullProxy(), ProxyClassLoader(type))
            assertThrows(TvBoxProtocolException::class.java) { proxy.proxy(emptyMap()) }
        }
    }

    @Test
    fun malformedInstanceResponsesFailInsteadOfFallingBackOrStringifyingThem() {
        val malformed = listOf(
            "not an array",
            emptyArray<Any>(),
            arrayOf("200", "text/plain", "body"),
            arrayOf(99, "text/plain", "body"),
            arrayOf(600, "text/plain", "body"),
            arrayOf(200.5, "text/plain", "body"),
            arrayOf(Double.NaN, "text/plain", "body"),
            arrayOf(200, " ", "body"),
            arrayOf(200, 123, "body"),
            arrayOf(200, "text/plain", Any()),
            arrayOf(200, "text/plain", "body", "not a map"),
            arrayOf(200, "text/plain", "body", mapOf("X-Test" to 123)),
            arrayOf(200, "text/plain", "body", mapOf("" to "empty name")),
        )
        malformed.forEach { raw ->
            val loader = ProxyClassLoader(StaticProxy::class.java)
            val proxy = TvBoxJarProxy(InstanceProxy(raw), loader)

            val error = assertThrows(TvBoxProtocolException::class.java) { proxy.proxy(emptyMap()) }

            assertTrue(error.message.orEmpty().startsWith("JAR 代理响应"))
            assertTrue(loader.requested.isEmpty())
        }
    }

    @Test
    fun binaryBodiesRetainTheirBytesAndTextUsesUtf8() {
        val bytes = byteArrayOf(0, 1, -1, 13, 10)
        listOf(bytes, ByteArrayInputStream(bytes)).forEach { body ->
            val response = TvBoxJarProxy(InstanceProxy(arrayOf(200, "application/octet-stream", body)), ProxyClassLoader(null))
                .proxy(emptyMap())
            response.body.use { assertArrayEquals(bytes, it.readBytes()) }
            assertTrue(response.headers.isEmpty())
        }
        val response = TvBoxJarProxy(InstanceProxy(arrayOf(200, "text/plain", "糯米")), ProxyClassLoader(null)).proxy(emptyMap())
        response.body.use { assertArrayEquals("糯米".toByteArray(Charsets.UTF_8), it.readBytes()) }
    }

    @Test
    fun nullBodyAndHeadersAllowEmptyRedirectResponses() {
        val response = TvBoxJarProxy(InstanceProxy(arrayOf(302, "text/plain", null, null)), ProxyClassLoader(null))
            .proxy(emptyMap())

        assertEquals(302, response.status)
        response.body.use { assertEquals(-1, it.read()) }
        assertTrue(response.headers.isEmpty())
    }

    @Test
    fun validationFailureClosesThePluginStream() {
        val stream = TrackingStream()
        val proxy = TvBoxJarProxy(InstanceProxy(arrayOf(200, "text/plain", stream, mapOf("X-Test" to 123))), ProxyClassLoader(null))

        assertThrows(TvBoxProtocolException::class.java) { proxy.proxy(emptyMap()) }

        assertTrue(stream.closed)
    }

    @Test
    fun validPluginStreamRemainsOpenUntilItsConsumerClosesIt() {
        val stream = TrackingStream()
        val response = TvBoxJarProxy(InstanceProxy(arrayOf(200, "text/plain", stream)), ProxyClassLoader(null)).proxy(emptyMap())

        assertSame(stream, response.body)
        assertFalse(stream.closed)
        response.body.close()
        assertTrue(stream.closed)
    }

    @Test
    fun rewrittenProxyUrlReachesStaticDispatcherWithExactlyOnceDecodedParameters() {
        val adapter = TvBoxJarProxy(InheritedNullProxy(), ProxyClassLoader(StaticProxy::class.java))
        TvBoxLocalProxy().use { server ->
            val endpoint = server.register("source", adapter::proxy)
            val query = "do=nm&url=https%3A%2F%2Fvideo.test%2Fwatch.m3u8%3Ftoken%3Da%252Bb%252Fc%253D%26part%3D1"
            val url = rewriteTvBoxProxyUrl("proxy://$query", endpoint)
            val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()

            client.newCall(Request.Builder().url(url).head().build()).execute().use { response ->
                assertEquals(206, response.code)
                assertEquals("static", response.header("X-Proxy"))
            }
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                assertEquals(206, response.code)
                assertEquals("https://video.test/watch.m3u8?token=a%2Bb%2Fc%3D&part=1", response.body?.string())
            }
        }
    }

    class InstanceProxy(private val response: Any?) {
        var received: Map<String, String>? = null
        fun proxyLocal(params: Map<String, String>): Any? {
            received = params
            return response
        }
    }

    open class EmptyProxy {
        @Suppress("UNUSED_PARAMETER")
        fun proxyLocal(params: Map<String, String>): Any? = null
    }

    class InheritedNullProxy : EmptyProxy()

    class ThrowingInstanceProxy(private val failure: RuntimeException) {
        @Suppress("UNUSED_PARAMETER")
        fun proxyLocal(params: Map<String, String>): Any = throw failure
    }

    class StaticProxy {
        companion object {
            @JvmStatic
            fun proxy(params: Map<String, String>): Array<Any> =
                arrayOf(206, "text/plain", params.getValue("url").toByteArray(Charsets.UTF_8), mapOf("X-Proxy" to "static"))
        }
    }

    class OtherStaticProxy {
        companion object {
            @JvmStatic
            @Suppress("UNUSED_PARAMETER")
            fun proxy(params: Map<String, String>): Array<Any> = arrayOf(200, "text/plain", "other jar")
        }
    }

    class CancelledStaticProxy {
        companion object {
            val failure = CancellationException("static dispatcher cancelled")
            @JvmStatic
            @Suppress("UNUSED_PARAMETER")
            fun proxy(params: Map<String, String>): Any = throw failure
        }
    }

    class NonStaticProxy {
        @Suppress("UNUSED_PARAMETER")
        fun proxy(params: Map<String, String>): Array<Any> = arrayOf(200, "text/plain", "not static")
    }

    class NullStaticProxy {
        companion object {
            @JvmStatic
            @Suppress("UNUSED_PARAMETER")
            fun proxy(params: Map<String, String>): Any? = null
        }
    }

    private class ProxyClassLoader(private val proxyClass: Class<*>?) : ClassLoader(TvBoxProxyCompatibilityTest::class.java.classLoader) {
        val requested = mutableListOf<String>()
        override fun loadClass(name: String): Class<*> {
            if (name != "com.github.catvod.spider.Proxy") return super.loadClass(name)
            requested += name
            return proxyClass ?: throw ClassNotFoundException(name)
        }
    }

    private class TrackingStream : ByteArrayInputStream(byteArrayOf(1, 2, 3)) {
        var closed = false
        override fun close() {
            closed = true
            super.close()
        }
    }
}
