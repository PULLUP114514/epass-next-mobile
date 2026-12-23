package cc.iccmc.epassnext.wireless

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater
import org.json.JSONObject
import org.json.JSONTokener

private fun hex(data: ByteArray) = data.joinToString("") { "%02x".format(it) }
private fun unhex(value: String, count: Int): ByteArray {
    require(value.length == count * 2 && value.all { it.digitToIntOrNull(16) != null })
    return ByteArray(count) { value.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

internal fun newPassId(): String {
    val bytes = ByteArray(8)
    val random = SecureRandom()
    do { random.nextBytes(bytes) } while (bytes.all { it == 0.toByte() })
    return hex(bytes)
}

private fun cardCrc(frame: ByteArray): Int {
    var crc = 0xffff
    for (i in 0 until frame.size - 2) {
        crc = crc xor ((frame[i].toInt() and 255) shl 8)
        repeat(8) {
            crc = ((crc shl 1) xor if (crc and 0x8000 != 0) 0x1021 else 0) and 0xffff
        }
    }
    return crc
}

internal data class PassCard(val id: String, val name: String, val bio: String, val icon: ByteArray) {
    val maxBio get() = if (icon.size == 264) 153 else 240

    fun encode(): ByteArray {
        val peer = unhex(id, 8)
        val nickname = name.encodeToByteArray()
        val signature = bio.encodeToByteArray()
        require(peer.any { it != 0.toByte() } && icon.size in setOf(2, 264))
        require(name.isNotBlank() && nickname.size <= 48 && signature.size <= maxBio) { "请检查昵称和签名的长度" }
        require((name + bio).none { it.isISOControl() }) { "名片不能包含控制字符" }
        val raw = byteArrayOf(if (icon.size == 264) 1 else 0, nickname.size.toByte(), signature.size.toByte()) +
            nickname + signature + icon
        val output = ByteArray(raw.size)
        val codec = Deflater(Deflater.BEST_COMPRESSION, true)
        val length = try {
            codec.setInput(raw)
            codec.finish()
            codec.deflate(output).takeIf { codec.finished() && it < raw.size }
        } finally { codec.end() }
        val body = if (length == null) raw else output.copyOf(length)
        val frame = byteArrayOf(2, if (length == null) 0 else 2) + peer + body + ByteArray(2)
        require(frame.size <= 480)
        val crc = cardCrc(frame)
        frame[frame.lastIndex - 1] = crc.toByte()
        frame[frame.lastIndex] = (crc ushr 8).toByte()
        return frame
    }

    companion object {
        fun decode(frame: ByteArray): PassCard {
            require(frame.size in 14..480 && frame[0].toInt() == 2 && frame[1].toInt() in 0..3)
            require(cardCrc(frame) == ((frame.last().toInt() and 255) shl 8 or
                (frame[frame.lastIndex - 1].toInt() and 255))) { "名片校验失败，请重新读取" }
            val id = hex(frame.copyOfRange(2, 10))
            require(id != "0000000000000000")
            val raw = if (frame[1].toInt() and 2 == 0) frame.copyOfRange(10, frame.size - 2) else {
                val inflater = Inflater(true)
                try {
                    inflater.setInput(frame, 10, frame.size - 12)
                    val buffer = ByteArray(469)
                    val count = inflater.inflate(buffer)
                    require(count <= 468 && inflater.finished() && inflater.remaining == 0)
                    buffer.copyOf(count)
                } finally { inflater.end() }
            }
            require(raw.size >= 5)
            val custom = raw[0].toInt() == 1
            val n = raw[1].toInt() and 255
            val b = raw[2].toInt() and 255
            require(raw[0].toInt() in 0..1 && n in 1..48 && b <= (if (custom) 153 else 240))
            require(raw.size == 3 + n + b + if (custom) 264 else 2)
            return PassCard(id, raw.decodeToString(3, 3 + n, true), raw.decodeToString(3 + n, 3 + n + b, true),
                raw.copyOfRange(3 + n + b, raw.size))
        }
    }
}

internal data class Encounter(val card: PassCard, val time: Long, val count: Int, val signal: Int)

internal data class EncounterInbox(
    val entries: List<Encounter> = emptyList(),
    val failedLines: Int = 0,
    val incompleteTail: Boolean = false,
    val limited: Boolean = false,
)

private fun parseEncounter(line: String): Encounter {
    val json = JSONTokener(line)
    val item = json.nextValue() as JSONObject
    require(json.nextClean() == '\u0000')
    // Android's getString coerces JSON null to "null". Validate the stored
    // types before de-duplication so a corrupt update cannot hide a valid card.
    val peer = unhex(item.get("peer_id") as String, 8)
    require(peer.any { it != 0.toByte() })
    val name = item.get("name") as String
    val bio = if (item.has("bio")) item.get("bio") as String else ""
    val kind = if (item.has("icon_kind")) item.get("icon_kind") as Int else 0
    require(kind in 0..1 && name.isNotBlank() && name.encodeToByteArray().size <= 48)
    require(bio.encodeToByteArray().size <= if (kind == 1) 153 else 240)
    val badge = if (kind == 1) {
        val palette = item.getJSONArray("palette")
        val output = ByteBuffer.allocate(264).order(ByteOrder.LITTLE_ENDIAN)
        repeat(4) { output.putShort(palette.getInt(it).toShort()) }
        output.put(unhex(item.getString("pixels"), 256)).array()
    } else {
        val id = item.optInt("preset_id")
        byteArrayOf(id.toByte(), (id ushr 8).toByte())
    }
    val card = PassCard(hex(peer), name, bio, badge)
    return Encounter(card, item.optLong("ts"), item.optInt("count", 1), item.optInt("rssi"))
}

internal fun parseEncounters(data: ByteArray): EncounterInbox {
    val records = mutableListOf<Encounter>()
    var failed = 0
    var incompleteTail = false
    var start = 0
    // Decode each line separately so a broken UTF-8 sequence only invalidates its own record.
    for (end in 0..data.size) {
        if (end < data.size && data[end] != '\n'.code.toByte() && data[end] != '\r'.code.toByte()) continue
        try {
            val line = data.decodeToString(start, end, throwOnInvalidSequence = true)
            if (line.isNotBlank()) records += parseEncounter(line)
        } catch (_: Exception) {
            failed++
            incompleteTail = end == data.size && data.decodeToString(start).trimEnd().lastOrNull() != '}'
        }
        start = end + 1
    }
    val unique = records.sortedByDescending { it.time }.distinctBy { it.card.id }
    return EncounterInbox(unique.take(64), failed, incompleteTail, unique.size > 64)
}

internal data class PassStatus(val mode: String, val configured: Boolean, val enabled: Boolean,
                               val confirmed: Boolean, val id: String, val radio: String, val unread: Int) {
    companion object {
        fun parse(text: String): PassStatus {
            val item = JSONObject(text)
            return PassStatus(item.getString("mode"), item.getBoolean("configured"),
                item.getBoolean("enabled"), item.getBoolean("confirmed"), item.getString("peer_id"),
                item.getString("rf"), item.getInt("unread"))
        }
    }
}

internal class StreetPass(private val command: suspend (String) -> String) {
    suspend fun status() = PassStatus.parse(command("ble-pass-status"))

    suspend fun setEnabled(enabled: Boolean, confirm: Boolean = false): PassStatus {
        val value = if (!enabled) "off" else if (confirm) "on confirm" else "on"
        return PassStatus.parse(command("ble-pass-enable $value")).also { check(it.enabled == enabled) }
    }

    suspend fun mode(mode: String): PassStatus {
        require(mode in setOf("awake", "auto"))
        return PassStatus.parse(command("ble-pass-mode $mode")).also { check(it.mode == mode) }
    }

    suspend fun readCard(): ByteArray {
        val bytes = ByteArray(480)
        var pos = 0
        var total = 0
        do {
            val reply = command("ble-pass-read $pos")
            val size = reply.substringBefore(' ').toInt()
            require(size in 14..480 && (total == 0 || total == size))
            total = size
            val chunk = Base64.getDecoder().decode(reply.substringAfter(' '))
            require(chunk.size in 1..minOf(108, total - pos))
            chunk.copyInto(bytes, pos)
            pos += chunk.size
        } while (pos < total)
        return bytes.copyOf(total)
    }

    suspend fun writeCard(card: PassCard): PassStatus {
        val frame = card.encode()
        for (offset in frame.indices step 108) {
            val end = minOf(offset + 108, frame.size)
            val data = Base64.getEncoder().encodeToString(frame.copyOfRange(offset, end))
            check(JSONObject(command("ble-pass-put $offset b64:$data")).getInt("staged") == end)
        }
        val status = PassStatus.parse(command("ble-pass-commit ${frame.size}"))
        check(status.configured && status.id == card.id && readCard().contentEquals(frame)) { "名片回读不一致，请刷新" }
        return status
    }
}
