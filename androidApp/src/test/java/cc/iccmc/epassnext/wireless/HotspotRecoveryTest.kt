package cc.iccmc.epassnext.wireless

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.SocketException
import java.security.MessageDigest

class HotspotRecoveryTest {
    private val denied = IOException("管理连接失败", SocketException("Binding socket to network 102 failed: EPERM"))

    @Test fun retriesOnlyBoundHandshakeAfterPermissionDenial() = runBlocking {
        val calls = mutableListOf<String>()
        val http = probeHotspotRoutes(preferSystem = false, systemSupported = true, checkPeer = {},
            boundProbe = { calls += "bound-capabilities"; throw denied },
            provenSystemProbe = { calls += "proof-and-capabilities"; "verified" })
        assertEquals("verified", http)
        assertEquals(listOf("bound-capabilities", "proof-and-capabilities"), calls)
    }

    @Test fun policyDenialOnOlderSystemAndUnrelatedErrorsPreserveOriginalFailure() {
        for ((supported, error) in listOf(false to denied, true to IOException("HTTP 403"),
            true to SocketException("Connection reset"), true to IOException("设备配置无效"))) {
            val thrown = assertThrows(IOException::class.java) {
                runBlocking { probeHotspotRoutes(false, supported, {}, { throw error }, { fail("没有授权走新路径") }) }
            }
            assertSame(error, thrown)
        }
    }

    @Test fun switchingBleSelectionDuringBoundHandshakeCancelsTheFallback() {
        var selected = true
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                probeHotspotRoutes(false, true, { check(selected) }, {
                    selected = false
                    throw denied
                }, { fail("旧设备不得再弹 WLAN 授权") })
            }
        }
    }

    @Test fun defaultNetworkMustAnswerANewChallengeWithoutReceivingCredentials() {
        val token = "0123456789abcdef".repeat(2)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val challenges = mutableListOf<String>()
        server.createContext("/v1/hotspot-proof") { req ->
            val challenge = req.requestHeaders.getFirst("X-Epass-Challenge")
            val authorized = req.requestHeaders.getFirst("Authorization")
            val body = if (authorized == null && challenge?.matches(Regex("[0-9a-f]{32}")) == true) {
                synchronized(challenges) { challenges.add(challenge) }
                MessageDigest.getInstance("SHA-256").digest((token + challenge).encodeToByteArray())
                    .joinToString("") { "%02x".format(it) }.encodeToByteArray()
            } else byteArrayOf()
            req.sendResponseHeaders(200, body.size.toLong())
            req.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val origin = "http://127.0.0.1:${server.address.port}"
            assertTrue(provesHotspot(origin, token))
            assertFalse(provesHotspot(origin, "wrong-token"))
            assertEquals(2, synchronized(challenges) { challenges.toSet().size })
        } finally { server.stop(0) }
    }
}
