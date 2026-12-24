package cc.iccmc.epassnext.wireless

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.*
import java.security.interfaces.ECPublicKey
import java.security.spec.*
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal const val BLE_AEAD_OVERHEAD = 20
internal const val BLE_MAX_PLAINTEXT = 224
internal const val BLE_ADV_COMPANY_ID = 0xE9A5
internal const val BLE_ADV_FLAG_PAIRABLE = 0x01
internal const val BLE_ADV_FLAG_RESCUE = 0x02
internal const val BLE_ADV_FLAG_APP_READY = 0x04
internal const val BLE_ADV_FLAG_HAS_ALIAS = 0x08

internal object BleAuthOp {
    const val HELLO = 0x01
    const val RESUME_INIT = 0x10
    const val RESUME_ACK = 0x11
    const val RESUME_FIN = 0x12
    const val AUTH_OK = 0x13
    const val PAIR_INIT = 0x20
    const val PAIR_COMMIT = 0x21
    const val PAIR_NONCE = 0x22
    const val PAIR_REVEAL = 0x23
    const val PAIR_CONFIRM = 0x24
    const val PAIR_STATUS = 0x25
    const val ERROR = 0x7F
}

internal object BlePairMode {
    const val QR = 0x01
    const val NC = 0x02
    const val RESCUE = 0x03
}

internal object BleAuthErr {
    const val PAIRING_CLOSED = 0x01
    const val RESCUE_INACTIVE = 0x02
    const val AUTH_FAILED = 0x03
    const val UNKNOWN_BOND = 0x04
    const val USER_REJECTED = 0x05
    const val TIMEOUT = 0x06
    const val RATE_LIMITED = 0x07
    const val BAD_PACKET = 0x08

    fun describe(code: Int): String = when (code) {
        PAIRING_CLOSED -> "设备未开启配对窗口"
        RESCUE_INACTIVE -> "通行证尚未进入齿轮救援"
        AUTH_FAILED -> "身份认证失败"
        UNKNOWN_BOND -> "设备不认识本地绑定"
        USER_REJECTED -> "设备端已拒绝配对"
        TIMEOUT -> "等待设备端确认超时"
        RATE_LIMITED -> "认证失败次数过多，请稍后再试"
        BAD_PACKET -> "配对报文或 MTU 无效"
        else -> "未知认证错误 (0x${code.toString(16)})"
    }
}

internal class BleAuthException(val code: Int, message: String = BleAuthErr.describe(code)) : IOException(message)

internal data class BleAdvInfo(
    val idTail: String,
    val flags: Int,
) {
    val pairable get() = (flags and BLE_ADV_FLAG_PAIRABLE) != 0
    val rescue get() = (flags and BLE_ADV_FLAG_RESCUE) != 0
    val appReady get() = (flags and BLE_ADV_FLAG_APP_READY) != 0
    val hasAlias get() = (flags and BLE_ADV_FLAG_HAS_ALIAS) != 0
}

internal data class BleHello(
    val ver: Int,
    val id: String,
    val defaultName: String,
    val alias: String,
    val pairable: Boolean,
    val rescue: Boolean,
    val appReady: Boolean,
    val mtu: Int,
) {
    val displayName: String get() = alias.ifBlank { defaultName.ifBlank { "EPASS" } }

    companion object {
        fun parse(bytes: ByteArray): BleHello {
            val obj = JSONObject(bytes.decodeToString())
            val ver = obj.optInt("v", obj.optInt("ver", 0))
            val id = obj.optString("id", "").lowercase()
            require(ver == 1 && id.matches(Regex("[0-9a-f]{12}"))) { "无效的设备 HELLO 响应" }
            val defaultName = obj.optString("default_name", "").ifBlank { "EPASS-${id.takeLast(4).uppercase()}" }
            val alias = if (obj.has("name")) obj.optString("name", "") else obj.optString("alias", "")
            return BleHello(
                ver = ver,
                id = id,
                defaultName = defaultName,
                alias = alias,
                pairable = obj.optBoolean("pairable", false),
                rescue = obj.optBoolean("rescue", false),
                appReady = obj.optBoolean("app_ready", false),
                mtu = obj.optInt("mtu", 23),
            )
        }
    }
}

internal data class BleBondRecord(
    val deviceId: String,
    val bondId: ByteArray,
    val ltk: ByteArray,
    val alias: String = "",
    val defaultName: String = "",
    val lastAddress: String = "",
)

internal interface BleBondStore {
    fun get(deviceId: String): BleBondRecord?
    fun put(record: BleBondRecord)
    fun delete(deviceId: String)
    fun clear()
}

internal class InMemoryBleBondStore : BleBondStore {
    private val map = LinkedHashMap<String, BleBondRecord>()
    @Synchronized override fun get(deviceId: String): BleBondRecord? = map[deviceId.lowercase()]
    @Synchronized override fun put(record: BleBondRecord) { map[record.deviceId.lowercase()] = record }
    @Synchronized override fun delete(deviceId: String) { map.remove(deviceId.lowercase()) }
    @Synchronized override fun clear() { map.clear() }
}

internal class BondReadException(cause: Exception) :
    IOException("手机上的蓝牙绑定无法读取，请解锁手机后重试或扫码重新配对", cause)

internal fun commitBond(write: () -> Boolean, restore: () -> Unit) {
    try {
        check(write())
    } catch (e: Exception) {
        // SharedPreferences updates its memory map even when the disk write fails.
        try { restore() } catch (failure: Exception) { e.addSuppressed(failure) }
        throw e
    }
}

internal class AndroidKeyStoreBleBondStore(context: Context) : BleBondStore {
    private val prefs = context.applicationContext.getSharedPreferences("epass_ble_bonds_v1", Context.MODE_PRIVATE)
    private val keyAlias = "epass_ble_bonds_master_v1"

    fun knownDevices(): List<BleBondRecord> = prefs.all.keys
        .filter { it.startsWith("bond_") }
        .mapNotNull { try { get(it.removePrefix("bond_")) } catch (_: BondReadException) { null } }

    private fun masterKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    @Synchronized
    override fun get(deviceId: String): BleBondRecord? {
        return try {
            val encoded = prefs.getString("bond_${deviceId.lowercase()}", null) ?: return null
            val raw = Base64.getDecoder().decode(encoded)
            require(raw.size > 12 + 16)
            val iv = raw.copyOfRange(0, 12)
            val ct = raw.copyOfRange(12, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, masterKey(), GCMParameterSpec(128, iv))
            val obj = JSONObject(cipher.doFinal(ct).decodeToString())
            BleBondRecord(
                deviceId = deviceId.lowercase(),
                bondId = BleCrypto.fromHex(obj.getString("bond_id")),
                ltk = BleCrypto.fromHex(obj.getString("ltk")),
                alias = obj.optString("alias", ""),
                defaultName = obj.optString("default_name", ""),
                lastAddress = obj.optString("last_address", ""),
            )
        } catch (e: Exception) { throw BondReadException(e) }
    }

    @Synchronized
    override fun put(record: BleBondRecord) {
        val obj = JSONObject()
            .put("bond_id", BleCrypto.toHex(record.bondId))
            .put("ltk", BleCrypto.toHex(record.ltk))
            .put("alias", record.alias)
            .put("default_name", record.defaultName)
            .put("last_address", record.lastAddress)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(obj.toString().encodeToByteArray())
        val packed = ByteArray(iv.size + ct.size)
        iv.copyInto(packed, 0)
        ct.copyInto(packed, iv.size)
        val key = "bond_${record.deviceId.lowercase()}"
        val old = prefs.getString(key, null)
        commitBond(
            { prefs.edit().putString(key, Base64.getEncoder().encodeToString(packed)).commit() },
            { prefs.edit().putString(key, old).commit() },
        )
    }

    @Synchronized
    override fun delete(deviceId: String) {
        prefs.edit().remove("bond_${deviceId.lowercase()}").apply()
    }

    @Synchronized
    override fun clear() {
        prefs.edit().clear().apply()
    }
}

internal object BleCrypto {
    private val rng = SecureRandom()

    fun parseManufacturerData(raw: ByteArray?): BleAdvInfo? {
        if (raw == null || raw.size < 4 || (raw[0].toInt() and 0xFF) != 1) return null
        val flags = raw[1].toInt() and 0xFF
        val idTail = toHex(raw.copyOfRange(2, 4))
        return BleAdvInfo(idTail, flags)
    }

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { rng.nextBytes(it) }

    fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    fun fromHex(hex: String): ByteArray {
        require(hex.length % 2 == 0)
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    fun decodeBase64UrlTicket(ticket: String): ByteArray {
        val raw = Base64.getUrlDecoder().decode(ticket)
        require(raw.size == 16) { "无效的 16 字节 ticket" }
        return raw
    }

    fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        for (p in parts) md.update(p)
        return md.digest()
    }

    fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        for (p in parts) mac.update(p)
        return mac.doFinal()
    }

    fun hkdfSha256(salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmacSha256(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = ByteArray(length)
        var prev = ByteArray(0)
        var pos = 0
        var counter = 1
        while (pos < length) {
            prev = hmacSha256(prk, prev, info, byteArrayOf(counter.toByte()))
            val n = minOf(prev.size, length - pos)
            prev.copyInto(out, pos, 0, n)
            pos += n
            counter++
        }
        return out
    }

    private fun p256Params(): ECParameterSpec {
        val params = AlgorithmParameters.getInstance("EC")
        params.init(ECGenParameterSpec("secp256r1"))
        return params.getParameterSpec(ECParameterSpec::class.java)
    }

    private fun toFixed32(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        val out = ByteArray(32)
        if (raw.size >= 32) raw.copyInto(out, 0, raw.size - 32, raw.size)
        else raw.copyInto(out, 32 - raw.size, 0, raw.size)
        return out
    }

    fun p256Keygen(): Pair<PrivateKey, ByteArray> {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"), rng)
        val kp = gen.generateKeyPair()
        val pub = kp.public as ECPublicKey
        val point = pub.w
        val encoded = ByteArray(65)
        encoded[0] = 0x04
        toFixed32(point.affineX).copyInto(encoded, 1)
        toFixed32(point.affineY).copyInto(encoded, 33)
        return kp.private to encoded
    }

    fun p256Ecdh(priv: PrivateKey, peerPub65: ByteArray): ByteArray {
        require(peerPub65.size == 65 && peerPub65[0] == 0x04.toByte()) { "无效的 P-256 公钥" }
        val x = BigInteger(1, peerPub65.copyOfRange(1, 33))
        val y = BigInteger(1, peerPub65.copyOfRange(33, 65))
        val pubSpec = ECPublicKeySpec(ECPoint(x, y), p256Params())
        val peer = KeyFactory.getInstance("EC").generatePublic(pubSpec)
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(priv)
        ka.doPhase(peer, true)
        val z = ka.generateSecret()
        require(z.size == 32) { "ECDH 共享密钥长度无效" }
        return z
    }

    fun aes128GcmSeal(key16: ByteArray, nonce12: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key16, "AES"), GCMParameterSpec(128, nonce12))
        cipher.updateAAD(aad)
        return cipher.doFinal(plain)
    }

    fun aes128GcmOpen(key16: ByteArray, nonce12: ByteArray, aad: ByteArray, ctAndTag: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key16, "AES"), GCMParameterSpec(128, nonce12))
        cipher.updateAAD(aad)
        return cipher.doFinal(ctAndTag)
    }

    fun computePairCommit(pkS: ByteArray, pkC: ByteArray, ns: ByteArray): ByteArray =
        sha256("epass-ble-commit-v1".encodeToByteArray(), pkS, pkC, ns)

    fun computeNcCode(devMac: ByteArray, pkC: ByteArray, pkS: ByteArray, nc: ByteArray, ns: ByteArray): String {
        val h = sha256("epass-ble-nc-v1".encodeToByteArray(), devMac, pkC, pkS, nc, ns)
        val value = ByteBuffer.wrap(h, 0, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
        return "%06d".format(value % 1_000_000L)
    }

    data class PairKeys(
        val ltk: ByteArray,
        val kC2s: ByteArray,
        val kS2c: ByteArray,
        val kConf: ByteArray,
        val connSalt: ByteArray,
    )

    fun derivePairKeys(
        mode: Int, devMac: ByteArray, pkC: ByteArray, pkS: ByteArray,
        nc: ByteArray, ns: ByteArray, z: ByteArray, ticket: ByteArray?,
    ): PairKeys {
        val salt = nc + ns
        val ikm = if (mode == BlePairMode.QR) z + requireNotNull(ticket) else z
        val info = "epass-ble-pair-v1".encodeToByteArray() + byteArrayOf(mode.toByte()) + devMac + pkC + pkS
        val okm = hkdfSha256(salt, ikm, info, 100)
        return PairKeys(
            ltk = okm.copyOfRange(0, 32),
            kC2s = okm.copyOfRange(32, 48),
            kS2c = okm.copyOfRange(48, 64),
            kConf = okm.copyOfRange(64, 96),
            connSalt = okm.copyOfRange(96, 100),
        )
    }

    data class ResumeKeys(
        val kC2s: ByteArray,
        val kS2c: ByteArray,
        val kConf: ByteArray,
    )

    fun deriveResumeKeys(
        devMac: ByteArray, bondId: ByteArray, pkC: ByteArray, pkS: ByteArray,
        connSalt: ByteArray, nc: ByteArray, ns: ByteArray, z: ByteArray, ltk: ByteArray,
    ): ResumeKeys {
        val salt = nc + ns
        val ikm = z + ltk
        val info = "epass-ble-resume-v1".encodeToByteArray() + devMac + bondId + pkC + pkS + connSalt
        val okm = hkdfSha256(salt, ikm, info, 64)
        return ResumeKeys(
            kC2s = okm.copyOfRange(0, 16),
            kS2c = okm.copyOfRange(16, 32),
            kConf = okm.copyOfRange(32, 64),
        )
    }

    fun sanitizeClientName(name: String): ByteArray {
        val clean = name.filter { it.code >= 0x20 && it.code != 0x7F }.ifBlank { "Android" }
        val utf8 = clean.encodeToByteArray()
        if (utf8.size <= 24) return utf8
        var cut = 24
        while (cut > 0 && (utf8[cut].toInt() and 0xC0) == 0x80) cut--
        return if (cut > 0) utf8.copyOf(cut) else "Android".encodeToByteArray()
    }
}

internal class BleSessionCipher(
    private val kC2s: ByteArray,
    private val kS2c: ByteArray,
    private val connSalt: ByteArray,
) {
    private val c2sSeq = IntArray(10)
    private val s2cSeq = IntArray(10)
    private val s2cCacheSeq = IntArray(10)
    private val s2cCacheRaw = arrayOfNulls<ByteArray>(10)
    private val s2cCachePlain = arrayOfNulls<ByteArray>(10)

    private fun le32(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
    private fun readLe32(b: ByteArray): Int = ByteBuffer.wrap(b, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int

    private fun nonceAad(dir: Int, chrId: Int, seq: Int): Pair<ByteArray, ByteArray> {
        val seqLe = le32(seq)
        val nonce = byteArrayOf(dir.toByte(), chrId.toByte(), 0, 0) + connSalt + seqLe
        val aad = byteArrayOf(dir.toByte(), chrId.toByte()) + seqLe
        return nonce to aad
    }

    @Synchronized
    fun sealC2s(chrId: Int, plain: ByteArray): ByteArray {
        require(chrId in 2..9)
        val seq = c2sSeq[chrId] + 1
        check(seq != 0 && seq != -1) { "AEAD 序号耗尽" }
        val (nonce, aad) = nonceAad(0, chrId, seq)
        val ctTag = BleCrypto.aes128GcmSeal(kC2s, nonce, aad, plain)
        c2sSeq[chrId] = seq
        return le32(seq) + ctTag
    }

    @Synchronized
    fun openS2c(chrId: Int, pkt: ByteArray, allowCachedRepeat: Boolean = false): ByteArray {
        require(chrId in 2..9)
        if (pkt.size < BLE_AEAD_OVERHEAD) throw IOException("AEAD 报文过短")
        val seq = readLe32(pkt)
        val seqU = seq.toLong() and 0xFFFFFFFFL
        if (seqU == 0L || seqU == 0xFFFFFFFFL) throw IOException("AEAD 序号无效")
        if (allowCachedRepeat && s2cCacheSeq[chrId] == seq && s2cCacheRaw[chrId] != null) {
            if (pkt.contentEquals(s2cCacheRaw[chrId])) return s2cCachePlain[chrId]!!.copyOf()
            throw IOException("AEAD 重放报文被篡改")
        }
        val prevU = s2cSeq[chrId].toLong() and 0xFFFFFFFFL
        if (seqU <= prevU) throw IOException("AEAD 序号回退 ($seqU <= $prevU)")
        val (nonce, aad) = nonceAad(1, chrId, seq)
        val plain = try {
            BleCrypto.aes128GcmOpen(kS2c, nonce, aad, pkt.copyOfRange(4, pkt.size))
        } catch (e: GeneralSecurityException) {
            throw IOException("AEAD 认证校验失败", e)
        }
        s2cSeq[chrId] = seq
        if (allowCachedRepeat) {
            s2cCacheSeq[chrId] = seq
            s2cCacheRaw[chrId] = pkt.copyOf()
            s2cCachePlain[chrId] = plain.copyOf()
        }
        return plain
    }
}

internal object BleHandshake {
    private fun checkError(pkt: ByteArray) {
        if (pkt.size >= 2 && (pkt[0].toInt() and 0xFF) == BleAuthOp.ERROR) {
            throw BleAuthException(pkt[1].toInt() and 0xFF)
        }
    }

    suspend fun resume(
        hello: BleHello,
        bond: BleBondRecord,
        exchange: suspend (ByteArray) -> ByteArray,
    ): BleSessionCipher {
        val devMac = BleCrypto.fromHex(hello.id)
        val (priv, pkC) = BleCrypto.p256Keygen()
        val nc = BleCrypto.randomBytes(16)
        val init = byteArrayOf(BleAuthOp.RESUME_INIT.toByte(), 1) + bond.bondId + nc + pkC
        val ack = exchange(init)
        checkError(ack)
        if (ack.size != 103 || (ack[0].toInt() and 0xFF) != BleAuthOp.RESUME_ACK || ack[1].toInt() != 0)
            throw IOException("无效的 RESUME_ACK")
        val connSalt = ack.copyOfRange(2, 6)
        val ns = ack.copyOfRange(6, 22)
        val pkS = ack.copyOfRange(22, 87)
        val tagS = ack.copyOfRange(87, 103)
        val z = BleCrypto.p256Ecdh(priv, pkS)
        val keys = BleCrypto.deriveResumeKeys(devMac, bond.bondId, pkC, pkS, connSalt, nc, ns, z, bond.ltk)
        val expS = BleCrypto.hmacSha256(keys.kConf, "S2C".encodeToByteArray(), nc, ns).copyOf(16)
        if (!MessageDigest.isEqual(expS, tagS)) throw BleAuthException(BleAuthErr.AUTH_FAILED)
        val tagC = BleCrypto.hmacSha256(keys.kConf, "C2S".encodeToByteArray(), nc, ns).copyOf(16)
        val okPkt = exchange(byteArrayOf(BleAuthOp.RESUME_FIN.toByte()) + tagC)
        checkError(okPkt)
        if (okPkt.size != 2 || (okPkt[0].toInt() and 0xFF) != BleAuthOp.AUTH_OK || okPkt[1].toInt() != 0)
            throw IOException("无效的 AUTH_OK")
        return BleSessionCipher(keys.kC2s, keys.kS2c, connSalt)
    }

    suspend fun pair(
        hello: BleHello,
        mode: Int,
        ticket: ByteArray? = null,
        prevBondId: ByteArray? = null,
        clientName: String = "Android",
        address: String = "",
        exchange: suspend (ByteArray) -> ByteArray,
        awaitStatus: suspend () -> ByteArray,
        onNcCode: (String) -> Unit = {},
        onRescueWait: () -> Unit = {},
    ): Pair<BleSessionCipher, BleBondRecord> {
        val devMac = BleCrypto.fromHex(hello.id)
        val nameBytes = BleCrypto.sanitizeClientName(clientName)
        val (priv, pkC) = BleCrypto.p256Keygen()
        val init = byteArrayOf(BleAuthOp.PAIR_INIT.toByte(), 1, mode.toByte()) + pkC + byteArrayOf(nameBytes.size.toByte()) + nameBytes
        val commitPkt = exchange(init)
        checkError(commitPkt)
        if (commitPkt.size != 99 || (commitPkt[0].toInt() and 0xFF) != BleAuthOp.PAIR_COMMIT || (commitPkt[1].toInt() and 0xFF) != mode)
            throw IOException("无效的 PAIR_COMMIT")
        val pkS = commitPkt.copyOfRange(2, 67)
        val commit = commitPkt.copyOfRange(67, 99)

        val nc = BleCrypto.randomBytes(16)
        val revealPkt = exchange(byteArrayOf(BleAuthOp.PAIR_NONCE.toByte()) + nc)
        checkError(revealPkt)
        if (revealPkt.size != 17 || (revealPkt[0].toInt() and 0xFF) != BleAuthOp.PAIR_REVEAL)
            throw IOException("无效的 PAIR_REVEAL")
        val ns = revealPkt.copyOfRange(1, 17)

        val expCommit = BleCrypto.computePairCommit(pkS, pkC, ns)
        if (!MessageDigest.isEqual(expCommit, commit)) throw BleAuthException(BleAuthErr.AUTH_FAILED, "配对承诺校验失败")

        val z = BleCrypto.p256Ecdh(priv, pkS)
        val keys = BleCrypto.derivePairKeys(mode, devMac, pkC, pkS, nc, ns, z, ticket)
        if (mode == BlePairMode.NC) {
            onNcCode(BleCrypto.computeNcCode(devMac, pkC, pkS, nc, ns))
        } else if (mode == BlePairMode.RESCUE) {
            onRescueWait()
        }

        val prev = if (prevBondId != null && prevBondId.size == 8) prevBondId else ByteArray(8)
        val tagC = BleCrypto.hmacSha256(keys.kConf, "PAIR-C2S".encodeToByteArray(), nc, ns).copyOf(16)
        var status = exchange(byteArrayOf(BleAuthOp.PAIR_CONFIRM.toByte()) + prev + tagC)
        checkError(status)
        while (status.size == 2 && (status[0].toInt() and 0xFF) == BleAuthOp.PAIR_STATUS && status[1].toInt() == 1) {
            status = awaitStatus()
            checkError(status)
        }
        if (status.size != 26 || (status[0].toInt() and 0xFF) != BleAuthOp.PAIR_STATUS || status[1].toInt() != 0)
            throw IOException("无效的 PAIR_STATUS")
        val bondId = status.copyOfRange(2, 10)
        val tagS = status.copyOfRange(10, 26)
        val expS = BleCrypto.hmacSha256(keys.kConf, "PAIR-S2C".encodeToByteArray(), bondId, nc, ns).copyOf(16)
        if (!MessageDigest.isEqual(expS, tagS)) throw BleAuthException(BleAuthErr.AUTH_FAILED, "设备配对标签校验失败")

        val record = BleBondRecord(
            deviceId = hello.id,
            bondId = bondId,
            ltk = keys.ltk,
            alias = hello.alias,
            defaultName = hello.defaultName,
            lastAddress = address,
        )
        return BleSessionCipher(keys.kC2s, keys.kS2c, keys.connSalt) to record
    }
}
