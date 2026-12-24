package cc.iccmc.epassnext.wireless

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BleSecurityTest {
    @Test fun bondWriteFailureRestoresThePreviousInMemoryValue() {
        for (old in listOf(null, "original")) for (throws in listOf(false, true)) {
            var cached = old
            assertThrows(Exception::class.java) {
                commitBond({
                    cached = "replacement"
                    if (throws) throw IOException("write failed")
                    false
                }, { cached = old })
            }
            assertEquals(old, cached)
        }
    }

    @Test fun confirmedBondIsNotRestored() {
        var rollback = false
        commitBond({ true }, { rollback = true })
        assertFalse(rollback)
    }

    @Test fun pickerRequiresConnectableAndAnAuthenticationPath() {
        assertFalse(canSelectDevice(false, true, true, true))
        assertFalse(canSelectDevice(true, false, false, false))
        assertTrue(canSelectDevice(true, true, false, false))
        assertTrue(canSelectDevice(true, false, true, false))
        assertTrue(canSelectDevice(true, false, false, true))
    }

    @Test fun pickerChecksManagementAddressAndAdvertisedSuffix() {
        val bond = BleBondRecord("02000000abcd", ByteArray(0), ByteArray(0), lastAddress = "AA:BB:CC:DD:EE:FF")
        assertTrue(bond.matchesScan("aa:bb:cc:dd:ee:ff", "ABCD"))
        assertTrue(bond.matchesScan(bond.lastAddress, null))
        assertFalse(bond.matchesScan(bond.lastAddress, "1234"))
        assertFalse(bond.matchesScan("AA:BB:CC:DD:EE:01", "abcd"))
    }

    private class MockBmc(
        val devId: String = "020000001234",
        val ticket: ByteArray = ByteArray(16) { (it + 1).toByte() },
        var tamperCommit: Boolean = false,
    ) {
        val devMac = BleCrypto.fromHex(devId)
        val bonds = mutableMapOf<String, ByteArray>()
        var serverCipher: BleSessionCipher? = null
        var kC2s: ByteArray = byteArrayOf()
        var kS2c: ByteArray = byteArrayOf()
        var connSalt: ByteArray = byteArrayOf()
        var mode = 0
        var pkC = byteArrayOf()
        var skS = BleCrypto.p256Keygen().first
        var pkS = byteArrayOf()
        var nc = byteArrayOf()
        var ns = byteArrayOf()
        var pendingStatus: ByteArray? = null
        var kConf = byteArrayOf()

        fun hello(pairable: Boolean = true, rescue: Boolean = true): BleHello =
            BleHello(1, devId, "EPASS-1234", "测试通行证", pairable, rescue, !rescue, 247)

        fun handleAuth(req: ByteArray): ByteArray {
            return when (req[0].toInt() and 0xFF) {
                BleAuthOp.PAIR_INIT -> {
                    mode = req[2].toInt() and 0xFF
                    pkC = req.copyOfRange(3, 68)
                    val kp = BleCrypto.p256Keygen()
                    skS = kp.first
                    pkS = kp.second
                    ns = ByteArray(16) { (it + 10).toByte() }
                    val commit = BleCrypto.computePairCommit(pkS, pkC, ns)
                    if (tamperCommit) commit[0] = (commit[0].toInt() xor 0xFF).toByte()
                    byteArrayOf(BleAuthOp.PAIR_COMMIT.toByte(), mode.toByte()) + pkS + commit
                }
                BleAuthOp.PAIR_NONCE -> {
                    nc = req.copyOfRange(1, 17)
                    byteArrayOf(BleAuthOp.PAIR_REVEAL.toByte()) + ns
                }
                BleAuthOp.PAIR_CONFIRM -> {
                    val z = BleCrypto.p256Ecdh(skS, pkC)
                    val keys = BleCrypto.derivePairKeys(mode, devMac, pkC, pkS, nc, ns, z, if (mode == BlePairMode.QR) ticket else null)
                    val expC = BleCrypto.hmacSha256(keys.kConf, "PAIR-C2S".encodeToByteArray(), nc, ns).copyOf(16)
                    if (!expC.contentEquals(req.copyOfRange(9, 25)))
                        return byteArrayOf(BleAuthOp.ERROR.toByte(), BleAuthErr.AUTH_FAILED.toByte())
                    val bid = BleCrypto.fromHex("a1b2c3d4e5f60708")
                    bonds[BleCrypto.toHex(bid)] = keys.ltk
                    kC2s = keys.kC2s; kS2c = keys.kS2c; connSalt = keys.connSalt; kConf = keys.kConf
                    val tagS = BleCrypto.hmacSha256(keys.kConf, "PAIR-S2C".encodeToByteArray(), bid, nc, ns).copyOf(16)
                    val done = byteArrayOf(BleAuthOp.PAIR_STATUS.toByte(), 0) + bid + tagS
                    if (mode == BlePairMode.QR) done else {
                        pendingStatus = done
                        byteArrayOf(BleAuthOp.PAIR_STATUS.toByte(), 1)
                    }
                }
                BleAuthOp.RESUME_INIT -> {
                    val bid = req.copyOfRange(2, 10)
                    nc = req.copyOfRange(10, 26)
                    pkC = req.copyOfRange(26, 91)
                    val ltk = bonds[BleCrypto.toHex(bid)]
                        ?: return byteArrayOf(BleAuthOp.ERROR.toByte(), BleAuthErr.UNKNOWN_BOND.toByte())
                    val kp = BleCrypto.p256Keygen()
                    skS = kp.first; pkS = kp.second
                    ns = ByteArray(16) { (it + 30).toByte() }
                    connSalt = byteArrayOf(1, 2, 3, 4)
                    val z = BleCrypto.p256Ecdh(skS, pkC)
                    val keys = BleCrypto.deriveResumeKeys(devMac, bid, pkC, pkS, connSalt, nc, ns, z, ltk)
                    kC2s = keys.kC2s; kS2c = keys.kS2c; kConf = keys.kConf
                    val tagS = BleCrypto.hmacSha256(kConf, "S2C".encodeToByteArray(), nc, ns).copyOf(16)
                    byteArrayOf(BleAuthOp.RESUME_ACK.toByte(), 0) + connSalt + ns + pkS + tagS
                }
                BleAuthOp.RESUME_FIN -> {
                    val expC = BleCrypto.hmacSha256(kConf, "C2S".encodeToByteArray(), nc, ns).copyOf(16)
                    if (!expC.contentEquals(req.copyOfRange(1, 17)))
                        return byteArrayOf(BleAuthOp.ERROR.toByte(), BleAuthErr.AUTH_FAILED.toByte())
                    byteArrayOf(BleAuthOp.AUTH_OK.toByte(), 0)
                }
                else -> byteArrayOf(BleAuthOp.ERROR.toByte(), BleAuthErr.BAD_PACKET.toByte())
            }
        }

        fun sealServerS2c(chrId: Int, seq: Int, plain: ByteArray): ByteArray {
            val seqLe = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(seq).array()
            val nonce = byteArrayOf(1, chrId.toByte(), 0, 0) + connSalt + seqLe
            val aad = byteArrayOf(1, chrId.toByte()) + seqLe
            return seqLe + BleCrypto.aes128GcmSeal(kS2c, nonce, aad, plain)
        }

        fun openServerC2s(chrId: Int, pkt: ByteArray): Pair<Int, ByteArray> {
            val seq = ByteBuffer.wrap(pkt, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val seqLe = pkt.copyOfRange(0, 4)
            val nonce = byteArrayOf(0, chrId.toByte(), 0, 0) + connSalt + seqLe
            val aad = byteArrayOf(0, chrId.toByte()) + seqLe
            return seq to BleCrypto.aes128GcmOpen(kC2s, nonce, aad, pkt.copyOfRange(4, pkt.size))
        }
    }

    @Test fun manufacturerDataAndQrPairResumeAndAead() = runBlocking {
        val adv = BleCrypto.parseManufacturerData(byteArrayOf(1, 0x0B, 0x12, 0x34))!!
        assertEquals("1234", adv.idTail)
        assertTrue(adv.pairable && adv.rescue && adv.hasAlias && !adv.appReady)
        val parsedHello = BleHello.parse("""{"v":1,"id":"020000001234","model":"ePass NEXT","name":"莫斯提马的通行证","pairable":true,"rescue":false,"app_ready":true}""".encodeToByteArray())
        assertEquals("020000001234", parsedHello.id)
        assertEquals("莫斯提马的通行证", parsedHello.displayName)
        assertEquals("EPASS-1234", parsedHello.defaultName)

        val mock = MockBmc()
        val store = InMemoryBleBondStore()
        val (cipher, rec) = BleHandshake.pair(
            mock.hello(), BlePairMode.QR, ticket = mock.ticket, clientName = "Pixel",
            exchange = { mock.handleAuth(it) }, awaitStatus = { mock.pendingStatus!! }
        )
        store.put(rec)
        assertEquals("020000001234", store.get("020000001234")?.deviceId)

        val wireReq = cipher.sealC2s(4, "ble-name-set 莫斯提马的通行证".encodeToByteArray())
        val (seq, plainReq) = mock.openServerC2s(4, wireReq)
        assertEquals(1, seq)
        assertEquals("ble-name-set 莫斯提马的通行证", plainReq.decodeToString())

        val wireReply = mock.sealServerS2c(4, 1, "OK updated".encodeToByteArray())
        assertEquals("OK updated", cipher.openS2c(4, wireReply, allowCachedRepeat = true).decodeToString())
        assertEquals("OK updated", cipher.openS2c(4, wireReply, allowCachedRepeat = true).decodeToString())

        val tampered = wireReply.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
        assertThrows(IOException::class.java) { cipher.openS2c(4, tampered, allowCachedRepeat = true) }
        assertThrows(IOException::class.java) { cipher.openS2c(4, wireReply, allowCachedRepeat = false) }

        val resumed = BleHandshake.resume(mock.hello(), rec) { mock.handleAuth(it) }
        val (rSeq, rPlain) = mock.openServerC2s(4, resumed.sealC2s(4, "status".encodeToByteArray()))
        assertEquals(1, rSeq)
        assertEquals("status", rPlain.decodeToString())
    }

    @Test fun ncRescueAndCommitTamperRejection() = runBlocking {
        val mock = MockBmc()
        var ncCode = ""
        BleHandshake.pair(
            mock.hello(), BlePairMode.NC, exchange = { mock.handleAuth(it) },
            awaitStatus = { mock.pendingStatus!! }, onNcCode = { ncCode = it }
        )
        assertTrue(ncCode.matches(Regex("\\d{6}")))

        var rescueCalled = false
        BleHandshake.pair(
            mock.hello(), BlePairMode.RESCUE, exchange = { mock.handleAuth(it) },
            awaitStatus = { mock.pendingStatus!! }, onRescueWait = { rescueCalled = true }
        )
        assertTrue(rescueCalled)

        mock.tamperCommit = true
        val err = runCatching {
            BleHandshake.pair(mock.hello(), BlePairMode.NC, exchange = { mock.handleAuth(it) }, awaitStatus = { mock.pendingStatus!! })
        }.exceptionOrNull()
        assertTrue(err is BleAuthException && err.code == BleAuthErr.AUTH_FAILED)
    }
}
