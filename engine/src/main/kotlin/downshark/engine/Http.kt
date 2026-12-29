package downshark.engine

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit

data class ProxySettings(val host: String, val port: Int, val socks: Boolean = false, val user: String = "", val password: String = "") {
    fun toProxy(): java.net.Proxy =
        if (socks) java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress(host, port))
        else java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress(host, port))
}

private class CredentialHost(val host: String)

class HostRefused(val host: String) : java.io.IOException("$host is not allowed")

class Guard(val allows: (String) -> Boolean)

private val java.net.InetAddress.isHome get() = isLoopbackAddress || isSiteLocalAddress || isLinkLocalAddress || isAnyLocalAddress || address.size == 16 && address[0].toInt() and 0xFE == 0xFC

class Http(
    base: OkHttpClient = OkHttpClient(),
    private val cookies: (String) -> String? = { null },
    private val login: (String) -> String? = { null },
) {
    @Volatile var proxy: ProxySettings? = null
        set(value) { field = value; client.connectionPool.evictAll() }

    @Volatile var resolver: okhttp3.Dns? = null
        set(value) { field = value; client.connectionPool.evictAll() }

    private val client: OkHttpClient = base.newBuilder()
        .dns(object : okhttp3.Dns { override fun lookup(hostname: String) = (resolver ?: okhttp3.Dns.SYSTEM).lookup(hostname) })
        .proxySelector(object : java.net.ProxySelector() {
            override fun select(uri: java.net.URI?) = listOf(proxy?.toProxy() ?: java.net.Proxy.NO_PROXY)
            override fun connectFailed(uri: java.net.URI?, address: java.net.SocketAddress?, e: java.io.IOException?) = Unit
        })
        .proxyAuthenticator { _, response ->
            val p = proxy
            if (p == null || p.user.isEmpty() || response.request.header("Proxy-Authorization") != null) null
            else response.request.newBuilder().header("Proxy-Authorization", okhttp3.Credentials.basic(p.user, p.password)).build()
        }
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .connectionPool(okhttp3.ConnectionPool(64, 1, TimeUnit.MINUTES))
        .dispatcher(okhttp3.Dispatcher().apply { maxRequests = 128; maxRequestsPerHost = 64 })
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            val owner = request.tag(CredentialHost::class.java)?.host
            request.tag(Guard::class.java)?.let { guard ->
                if (!guard.allows(request.url.host)) throw HostRefused(request.url.host)
                val route = chain.connection()?.route()
                if (route != null && route.proxy.type() == java.net.Proxy.Type.DIRECT && route.socketAddress.address?.isHome == true) throw java.io.IOException("Local address")
            }
            chain.proceed(
                if (owner != null && !owner.equals(request.url.host, true))
                    request.newBuilder().removeHeader("Cookie").removeHeader("Authorization").build()
                else request,
            )
        }
        .build()

    private val transfers: OkHttpClient = client.newBuilder().protocols(listOf(okhttp3.Protocol.HTTP_1_1)).readTimeout(15, TimeUnit.SECONDS).build()
    private val modernOnly: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    suspend fun <T> transfer(request: Request, block: suspend (Response) -> T): T {
        val host = request.url.host
        if (!request.isHttps || host in modernOnly) return execute(request, block)
        var refused = false
        val result = run(transfers, request) { r -> if (r.code in REFUSED) { refused = true; null } else block(r) }
        if (!refused) { @Suppress("UNCHECKED_CAST") return result as T }
        return execute(request) { r -> if (r.isSuccessful) modernOnly += host; block(r) }
    }

    fun request(url: String, headers: Map<String, String>, headersFrom: String, range: String? = null, ifRange: String? = null): Request {
        val builder = Request.Builder().url(url)
        val sameHost = Media.host(url) == Media.host(headersFrom)
        for ((name, value) in headers) {
            if (name.lowercase() in SKIP) continue
            if (value.isBlank()) continue
            if (!sameHost && name.lowercase() in PRIVATE) continue
            runCatching { builder.header(name, value) }
        }
        if (headers.keys.none { it.equals("Cookie", true) }) cookies(url)?.takeIf { it.isNotBlank() }?.let { builder.header("Cookie", it) }
        if (headers.keys.none { it.equals("Authorization", true) })
            login(Media.host(url))?.let { builder.header("Authorization", okhttp3.Credentials.basic(it.substringBefore(':'), it.substringAfter(':'))) }
        builder.header("Accept-Encoding", "identity")
        range?.let { builder.header("Range", it) }
        ifRange?.let { builder.header("If-Range", it) }
        return builder.tag(CredentialHost::class.java, CredentialHost(Media.host(url))).build()
    }

    suspend fun <T> execute(request: Request, block: suspend (Response) -> T): T = run(client, request, block)

    private suspend fun <T> run(client: OkHttpClient, request: Request, block: suspend (Response) -> T): T = coroutineScope {
        val call = client.newCall(request)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            withContext(io) { call.execute().use { block(it) } }
        } finally {
            watcher.cancel()
        }
    }

    suspend fun text(url: String, headers: Map<String, String>, headersFrom: String, maxBytes: Long = 8L shl 20): Pair<String, String> =
        execute(request(url, headers, headersFrom)) { r ->
            r.requireSuccess()
            val source = r.body!!.source()
            source.request(maxBytes)
            r.request.url.toString() to source.buffer.readUtf8(minOf(source.buffer.size, maxBytes))
        }

    suspend fun page(url: String, headers: Map<String, String>): Triple<String, String, String> = execute(request(url, headers, url)) { r ->
        r.requireSuccess()
        val source = r.body!!.source()
        source.request(8L shl 20)
        val set = generateSequence(r) { it.priorResponse }.toList().asReversed().flatMap { it.headers("Set-Cookie") }.map { it.substringBefore(';') }
        Triple(r.request.url.toString(), source.buffer.readUtf8(minOf(source.buffer.size, 8L shl 20)), set.associateBy { it.substringBefore('=') }.values.joinToString("; "))
    }

    private companion object {
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class) val io = Dispatchers.IO.limitedParallelism(256)
        val REFUSED = setOf(403, 421, 426, 505)
        val SKIP = setOf("range", "if-range", "accept-encoding", "host", "connection", "content-length", "if-none-match", "if-modified-since")
        val PRIVATE = setOf("cookie", "authorization")
    }
}

fun Response.requireSuccess() {
    if (!isSuccessful) throw HttpStatusException(code, header("Retry-After")?.trim()?.toLongOrNull()?.times(1000))
}
