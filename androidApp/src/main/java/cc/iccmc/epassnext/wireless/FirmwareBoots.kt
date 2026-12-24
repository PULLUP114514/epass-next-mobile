package cc.iccmc.epassnext.wireless

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

// A combined update ends with the last NAND receipt, but starts by rebooting the BMC.
internal data class PendingBoot(val owner: String, val ack: OtaAck, val command: String) {
    private fun matches(status: String, expected: Map<String, String>, finished: String): Boolean {
        val fields = mutableMapOf<String, String>()
        for (item in status.trim().split(' ')) {
            val key = item.substringBefore('=')
            val value = item.substringAfter('=', "")
            if (key.isEmpty() || value.isEmpty() || fields.put(key, value) != null) return false
        }
        // Legacy devices report exactly eleven fields. A partial new reply is not a legacy reply.
        return fields == expected || (fields.entries.containsAll(expected.entries) &&
            fields["finished"] == finished && fields["repair"] == "0" &&
            fields.getOrDefault("guard_error", "0") == "0")
    }

    private fun fields(receipt: OtaAck, bmc: String) = mapOf(
        "pending" to "0", "requested" to "0", "error" to "0",
        "stage" to receipt.stage.toString(), "state" to receipt.state.toString(),
        "session" to receipt.session.toString(), "ack" to receipt.sequence.toString(),
        "consumed" to receipt.received.toString(), "durable" to receipt.durable.toString(),
        "bmc_staged" to bmc, "bmc_committed" to bmc,
    )

    fun confirmed(device: String, status: String): Boolean {
        if (device != owner || owner.isBlank() || ack.session !in 1..0xffffffffL || ack.sequence <= 0 ||
            ack.state != 4 || ack.stage !in 2..3 || ack.received <= 0 || ack.received != ack.durable) return false
        val bmc = when {
            command == "ota-reboot" -> "1"
            command == "boot" && ack.stage == 2 -> "0"
            else -> return false
        }
        return matches(status, fields(ack, bmc), "1")
    }

    // finished=0 alone can also mean an interrupted transfer, not a fresh boot.
    fun cleared(status: String) = matches(status, fields(OtaAck(0, 0, 0, 0, 0, 0), "0"), "0")
}

internal class FirmwareBoots {
    private val pending = mutableStateMapOf<String, PendingBoot>()
    private var verified by mutableStateOf<PendingBoot?>(null)

    fun waiting(owner: String?) = owner != null && owner in pending
    fun requireWritable(owner: String) {
        check(!waiting(owner)) { "已有待启动的固件，请先核对并启动新固件" }
    }

    fun command(owner: String?) = verified?.takeIf { it.owner == owner }?.command
    fun disconnect() { verified = null }

    fun committed(boot: PendingBoot, connected: Boolean) {
        pending[boot.owner] = boot
        if (connected) verified = boot
    }

    suspend fun refresh(owner: String, selected: () -> Boolean, send: suspend (String) -> String): Boolean {
        val boot = pending[owner] ?: return false
        check(selected()) { "蓝牙设备已改变" }
        verified = null
        val status = send("ota-status")
        check(selected() && pending[owner] === boot) { "蓝牙设备或提交状态已改变" }
        if (boot.cleared(status)) {
            pending.remove(owner)
            return false
        }
        check(boot.confirmed(owner, status)) { "无法确认上次提交，请重连核对设备状态" }
        verified = boot
        return true
    }

    suspend fun start(owner: String, selected: () -> Boolean, send: suspend (String) -> String): Boolean {
        val cmd = checkNotNull(command(owner)) { "请重新连接完成更新的设备" }
        check(refresh(owner, selected, send)) { "上次提交状态已改变，请检查固件版本" }
        // If the restart reply is lost, require a fresh check before offering another start.
        verified = null
        try {
            send(cmd)
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            return false
        }
        pending.remove(owner)
        return true
    }
}
