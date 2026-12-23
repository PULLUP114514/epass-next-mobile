package cc.iccmc.epassnext.wireless

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ManagementConcurrencyTest {
    private fun localAddress(): Inet4Address {
        val ip = NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }
        assumeTrue(ip != null)
        return requireNotNull(ip)
    }

    private fun session(address: InetAddress, port: Int) = ManagementHttp(
        "http://${address.hostAddress}:$port", "0123456789abcdef".repeat(2), WifiRoute(null, CompletableDeferred()) {}
    )

    // 在响应头处注入故障，避免不同 JVM 的 HTTP 实现自行重连，干扰应用层尝试计数。
    private fun session(body: String = """{"protocol":1}""", respond: HttpURLConnection.() -> Int) =
        ManagementHttp("192.168.4.1", "0123456789abcdef".repeat(2), WifiRoute(null, CompletableDeferred()) {}) { url ->
            object : HttpURLConnection(url) {
                override fun connect() {}
                override fun disconnect() {}
                override fun usingProxy() = false
                override fun getOutputStream() = ByteArrayOutputStream()
                override fun getResponseCode() = respond()
                override fun getInputStream() = body.byteInputStream()
                override fun getContentLengthLong() = body.encodeToByteArray().size.toLong()
            }
        }

    private fun frame(op: Int) = ByteBuffer.allocate(33).order(ByteOrder.LITTLE_ENDIAN).apply {
        putInt(0, 0x31534645)
        putShort(4, 1)
        putShort(6, op.toShort())
        putInt(28, 1)
        put(32, '/'.code.toByte())
    }.array()

    @Test fun firstSuccessDoesNotRetryOrChangeLaterCapabilityReads() = runBlocking {
        var calls = 0
        session {
            assertEquals("GET", requestMethod)
            assertEquals("/v1/capabilities", url.path)
            if (++calls == 1) {
                assertEquals(3000, connectTimeout)
                assertEquals(3000, readTimeout)
                200
            } else {
                assertEquals(7000, connectTimeout)
                assertEquals(65000, readTimeout)
                throw SocketTimeoutException("read timed out")
            }
        }.use { http ->
            assertEquals(1, http.confirmAccess().getInt("protocol"))
            assertEquals(1, calls)
            assertThrows(SocketTimeoutException::class.java) { http.capabilities() }
            assertEquals(2, calls)
        }
    }

    @Test fun directFirstQueryRecoversFromResetAndTimeout() {
        var calls = 0
        session {
            when (++calls) {
                1 -> throw SocketException("Connection reset")
                2 -> throw SocketTimeoutException("connect timed out")
                else -> 200
            }
        }.use { assertEquals(1, it.capabilities().getInt("protocol")) }
        assertEquals(3, calls)
    }

    @Test fun bothCapabilityEntryPointsStopAtFourRequestsAndRetainEveryError() = runBlocking {
        for (direct in listOf(false, true)) {
            val errors = listOf(SocketException("Connection reset"), EOFException("short response"),
                SocketTimeoutException("read timed out"), SocketException("Connection reset by peer"))
            var calls = 0
            var checks = 0
            session { throw errors[calls++] }.use { http ->
                val failure = runCatching {
                    if (direct) http.capabilities() else http.confirmAccess { checks++ }
                }.exceptionOrNull()
                assertTrue(failure is IOException)
                assertEquals(4, calls)
                if (!direct) assertEquals(calls, checks)
                assertTrue(failure!!.message.orEmpty().contains("4 次"))
                assertTrue(failure.message.orEmpty().contains("Connection reset by peer"))
                assertEquals(errors.last().message, failure.cause?.message)
                assertEquals(errors.dropLast(1).map { it.message }, failure.suppressed.map { it.message })
            }
        }
    }

    @Test fun httpRejectionAndInvalidCapabilitiesStopEvenAfterAReset() = runBlocking {
        for (code in listOf(401, 403, 429, 500, 503, 200)) {
            var calls = 0
            session("not-json") { calls++; code }.use { http ->
                val failure = runCatching { http.confirmAccess() }.exceptionOrNull()
                assertTrue(failure is IOException)
                assertEquals(1, calls)
            }
        }
        for ((code, body, reason) in listOf(Triple(503, "", "HTTP 503"),
                Triple(200, "not-json", "无效的管理能力数据"), Triple(200, "x".repeat(8193), "管理数据过长"))) {
            var calls = 0
            session(body) { if (++calls == 1) throw SocketException("Connection reset") else code }.use { http ->
                val failure = runCatching { http.confirmAccess() }.exceptionOrNull()
                assertEquals(2, calls)
                assertTrue(failure!!.message.orEmpty().contains(reason))
                assertEquals("Connection reset", failure.suppressed.single().message)
            }
        }
    }

    @Test fun lostResponsesNeverReplayWritesUploadCommitControlOrOta() {
        var calls = 0
        session { calls++; throw SocketException("Connection reset") }.use { http ->
            fun once(method: String, path: String, data: ByteArray? = null) {
                val before = calls
                assertThrows(SocketException::class.java) { http.request(method, path, data) }
                assertEquals(before + 1, calls)
            }
            for (op in listOf(3, 7, 15, 17, 19, 20, 21, 22)) once("POST", "/v1/files", frame(op))
            once("POST", "/v1/control", "ota-commit".encodeToByteArray())
            once("POST", "/v1/channels/ota", ByteArray(2052))
            once("PUT", "/v1/boot-logo", byteArrayOf(1))
            once("DELETE", "/v1/boot-logo")
        }
    }

    @Test fun independentReadsCannotOccupyMultipleC3Sockets() {
        val ip = localAddress()
        val server = HttpServer.create(InetSocketAddress(ip, 0), 0)
        val workers = Executors.newCachedThreadPool()
        val clients = Executors.newFixedThreadPool(3)
        val ready = CountDownLatch(3)
        val current = AtomicInteger()
        val peak = AtomicInteger()
        server.executor = workers
        server.createContext("/v1/files") { req ->
            val n = current.incrementAndGet()
            peak.updateAndGet { maxOf(it, n) }
            try {
                req.requestBody.readBytes()
                Thread.sleep(60)
                req.sendResponseHeaders(200, 1)
                req.responseBody.use { it.write(42) }
            } finally { current.decrementAndGet(); req.close() }
        }
        server.start()
        try {
            session(ip, server.address.port).use { http ->
                val futures = listOf(4, 12, 14).map { op ->
                    clients.submit<ByteArray> {
                        ready.countDown()
                        check(ready.await(3, TimeUnit.SECONDS))
                        http.request("POST", "/v1/files", frame(op))
                    }
                }
                futures.forEach { assertArrayEquals(byteArrayOf(42), it.get(8, TimeUnit.SECONDS)) }
                assertEquals(1, peak.get())
            }
        } finally { server.stop(0); workers.shutdownNow(); clients.shutdownNow() }
    }

    @Test fun lostResponsesAreRetriedForCapacityButNeverForFileWrites() {
        val ip = localAddress()
        val executor = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 4, ip).use { server ->
                server.soTimeout = 4500
                val received = executor.submit<List<Int>> {
                    buildList {
                        repeat(3) { index ->
                            server.accept().use { sock ->
                                sock.soTimeout = 4500
                                val input = sock.getInputStream()
                                val headers = StringBuilder()
                                while (!headers.endsWith("\r\n\r\n")) {
                                    val c = input.read()
                                    check(c >= 0 && headers.length < 8192)
                                    headers.append(c.toChar())
                                }
                                val size = Regex("(?im)^content-length:\\s*(\\d+)").find(headers)!!.groupValues[1].toInt()
                                val data = ByteArray(size)
                                java.io.DataInputStream(input).readFully(data)
                                add(ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getShort(6).toInt())
                                if (index == 1) {
                                    sock.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK".encodeToByteArray())
                                } else sock.setSoLinger(true, 0)
                            }
                        }
                    }
                }
                session(ip, server.localPort).use { http ->
                    assertEquals("OK", http.request("POST", "/v1/files", frame(14)).decodeToString())
                    assertThrows(IOException::class.java) { http.request("POST", "/v1/files", frame(3)) }
                }
                assertEquals(listOf(14, 14, 3), received.get(8, TimeUnit.SECONDS))
            }
        } finally { executor.shutdownNow() }
    }

    @Test fun batchReplayRequiresEveryFrameToBeARead() {
        fun batch(vararg ops: Int): ByteArray {
            val frames = ops.map(::frame)
            return ByteBuffer.allocate(2 + 2 * ops.size + frames.sumOf { it.size }).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(ops.size.toShort()).apply {
                    frames.forEach { putShort(it.size.toShort()) }
                    frames.forEach { put(it) }
                }.array()
        }
        assertTrue(replayableRead("POST", "/v1/files/batch", batch(2, 2)))
        assertFalse(replayableRead("POST", "/v1/files/batch", batch(2, 3)))
        assertFalse(replayableRead("POST", "/v1/files/batch", batch(2).copyOf(10)))
        for (op in listOf(3, 5, 6, 7, 8, 10, 11)) assertFalse(replayableRead("POST", "/v1/files", frame(op)))
        assertFalse(replayableRead("POST", "/v1/control", "date 0 0".encodeToByteArray()))
        assertFalse(replayableRead("PUT", "/v1/boot-logo", byteArrayOf(1)))
    }
}
