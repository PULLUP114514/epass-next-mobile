package cc.iccmc.epassnext.wireless

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ManagementRouteTest {
    @Test fun originOnlyAcceptsPrivateIpv4AndRedactsMalformedInput() {
        assertEquals("http://10.0.0.2:8080", managementOrigin("10.0.0.2:8080/").toString())
        assertEquals("http://172.31.0.2", managementOrigin("http://172.31.0.2").toString())
        for (raw in listOf("http://192.168.1.2/?token=secret", "http://secret@10.0.0.2",
            "192.168.1.1:65536", "192.168.1.1:0", "192.168.1.1:", "127.0.0.1",
            "1.2.3.4", "172.32.0.1", "https://10.0.0.1", "http://10.0.0.1/secret", "secret @%")) {
            val error = assertThrows(IllegalArgumentException::class.java) { managementOrigin(raw) }
            assertFalse(error.message.orEmpty().contains("secret"))
        }
    }

    @Test fun explicitlySelectedSystemRouteAuthenticatesAndRefusesRedirects() {
        val address = NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
        assumeTrue("本机需有一个局域网 IPv4 地址", address != null)
        val server = HttpServer.create(InetSocketAddress(address, 0), 0)
        val token = "0123456789abcdef".repeat(2)
        val hits = AtomicInteger()
        val redirects = AtomicInteger()
        server.createContext("/v1/capabilities") { req ->
            if (req.requestHeaders.getFirst("Authorization") == "Bearer $token") hits.incrementAndGet()
            val body = """{"protocol":1,"files":true}""".encodeToByteArray()
            req.sendResponseHeaders(200, body.size.toLong())
            req.responseBody.use { it.write(body) }
        }
        server.createContext("/v1/boot-logo") { req ->
            req.responseHeaders.set("Location", "/other")
            req.sendResponseHeaders(302, -1)
            req.close()
        }
        server.createContext("/other") { req ->
            redirects.incrementAndGet()
            req.sendResponseHeaders(204, -1)
            req.close()
        }
        server.start()
        val lost = CompletableDeferred<Unit>()
        try {
            val route = WifiRoute(null, lost) {}
            val origin = "http://${address!!.hostAddress}:${server.address.port}"
            assertThrows(IllegalArgumentException::class.java) { ManagementHttp(origin, "wrong-secret", route) }
            ManagementHttp(origin, token, route).use { http ->
                assertEquals(1, http.capabilities().getInt("protocol"))
                assertEquals(1, hits.get())
                assertThrows(IOException::class.java) { http.getLogo() }
                assertEquals(0, redirects.get())
                lost.complete(Unit)
                assertThrows(IllegalStateException::class.java) { http.capabilities() }
                assertEquals(1, hits.get())
            }
        } finally { server.stop(0) }
    }
}
