package cc.iccmc.epassnext.wireless

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.EOFException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.MessageDigest

class HotspotRecoveryTest {
    private val denied = IOException("管理连接失败", SocketException("Binding socket to network 102 failed: EPERM"))

    @Test fun onlyTheCurrentOpenActivityCanRequestHotspotApproval() {
        requireHotspotOwner(current = true, closing = false)
        for ((current, closing) in listOf(false to false, true to true, false to true)) {
            assertThrows(kotlinx.coroutines.CancellationException::class.java) {
                requireHotspotOwner(current, closing)
            }
        }
    }

    @Test fun capabilityProbeRecoversFromSuccessiveResetsOnTheSameRoute() = runBlocking {
        var reads = 0
        var checks = 0
        val caps = probeCapabilities(false, { checks++ }) {
            when (++reads) {
                1 -> throw SocketException("Connection reset")
                2 -> throw IOException("response interrupted", EOFException())
                else -> JSONObject().put("protocol", 1)
            }
        }
        assertEquals(1, caps.getInt("protocol"))
        assertEquals(3, reads)
        assertEquals(reads, checks)
    }

    @Test fun capabilityProbeRecoversFromConnectAndReadTimeouts() = runBlocking {
        var reads = 0
        val caps = probeCapabilities(false, {}) {
            when (++reads) {
                1 -> throw ConnectException("connect failed: ETIMEDOUT")
                2 -> throw IOException("response interrupted", SocketTimeoutException("read timed out"))
                else -> JSONObject().put("protocol", 1)
            }
        }
        assertEquals(1, caps.getInt("protocol"))
        assertEquals(3, reads)
    }

    @Test fun capabilityProbeDoesNotRetryUnrelatedErrorsOrSystemRouteDenial() = runBlocking {
        for (failure in listOf(IOException("HTTP 403"), IOException("无效的管理能力数据"),
                ConnectException("Failed to connect to /192.168.4.1:80"), ConnectException("Connection refused"),
                SocketException("Network is unreachable"), SocketException("EACCES (Permission denied)"),
                IOException("unexpected end of stream", denied), denied)) {
            var reads = 0
            val error = runCatching { probeCapabilities(true, {}) { reads++; throw failure } }.exceptionOrNull()
            assertSame(failure, error)
            assertEquals(1, reads)
        }
    }

    @Test fun lostPeerAndCancellationStopTheCapabilityProbe() = runBlocking {
        var reads = 0
        val error = runCatching {
            probeCapabilities(false, { check(reads == 0) }) { reads++; throw SocketException("Connection reset") }
        }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertEquals(1, reads)
        val job = launch {
            probeCapabilities(false, {}) {
                reads++
                cancel()
                throw SocketException("Connection reset")
            }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(2, reads)
    }

    @Test fun bindingDenialSkipsRetriesAndPreservesTheVerifiedRouteFallback() = runBlocking {
        val calls = mutableListOf<String>()
        val verified = JSONObject()
        val http = probeHotspotRoutes(preferSystem = false, systemSupported = true, checkPeer = {},
            boundProbe = { probeCapabilities(false, {}) { calls += "bound-capabilities"; throw denied } },
            provenSystemProbe = { calls += "proof-and-capabilities"; verified })
        assertSame(verified, http)
        assertEquals(listOf("bound-capabilities", "proof-and-capabilities"), calls)
    }

    @Test fun bindingDenialWithoutFallbackShowsThePolicyHintImmediately() = runBlocking {
        var reads = 0
        val failure = runCatching { probeCapabilities(false, {}) { reads++; throw denied } }.exceptionOrNull()
        assertEquals(1, reads)
        assertSame(denied, failure?.cause)
        assertTrue(failure!!.message.orEmpty().contains("EPERM"))
        assertTrue(failure.message.orEmpty().contains("VPN"))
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
