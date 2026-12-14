package cc.iccmc.epassnext.wireless

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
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

    private fun frame(op: Int) = ByteBuffer.allocate(33).order(ByteOrder.LITTLE_ENDIAN).apply {
        putInt(0, 0x31534645)
        putShort(4, 1)
        putShort(6, op.toShort())
        putInt(28, 1)
        put(32, '/'.code.toByte())
    }.array()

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
