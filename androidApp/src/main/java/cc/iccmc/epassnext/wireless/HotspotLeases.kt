package cc.iccmc.epassnext.wireless

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class HotspotLeases<P : Any, S : Any>(
    private val available: (S) -> Boolean,
    private val selected: (P) -> Boolean = { true },
    private val close: suspend (P, S) -> Unit,
) {
    private class Session<P, S>(val peer: P, val resource: S, var users: Int = 1)
    private val gate = Mutex()
    private var current: Session<P, S>? = null

    private suspend fun retire(session: Session<P, S>) {
        current = null
        withContext(NonCancellable) { close(session.peer, session.resource) }
    }

    suspend fun <T> use(peer: P, open: suspend () -> S, block: suspend (S) -> T): T {
        val held = gate.withLock {
            check(selected(peer)) { "预定 Wi-Fi 时蓝牙设备已改变" }
            current?.let { existing ->
                if (existing.peer === peer && available(existing.resource)) {
                    existing.users++
                    return@withLock existing
                }
                retire(existing)
            }
            check(selected(peer)) { "蓝牙设备已改变" }
            Session(peer, open()).also { current = it }
        }
        try { return block(held.resource) }
        finally {
            withContext(NonCancellable) {
                gate.withLock { if (current === held && --held.users == 0) retire(held) }
            }
        }
    }

    suspend fun revoke(peer: P, resource: S? = null) {
        gate.withLock {
            current?.takeIf { it.peer === peer && (resource == null || it.resource === resource) }?.let { retire(it) }
        }
    }

    suspend fun <T> whileUnused(action: suspend () -> T): T = gate.withLock {
        check(current == null) { "其它操作正在使用设备 Wi-Fi，请在完成后重试" }
        action()
    }
}
