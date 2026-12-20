package cc.iccmc.epassnext.wireless

import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext

/** Keep peer checks on every frame, including rollback after the page has been closed. */
internal fun sessionFiles(
    owner: CoroutineContext,
    checkSession: () -> Unit,
    batch: (() -> WirelessFiles.Batch)? = null,
    exchange: (CoroutineContext, ByteArray) -> ByteArray,
): WirelessFiles {
    fun <T> checked(context: CoroutineContext, action: () -> T): T {
        context.ensureActive()
        checkSession()
        return action().also {
            checkSession()
            context.ensureActive()
        }
    }

    // Once exclusive create starts, consume its reply even if the caller leaves.
    // Only a successful create allows WirelessFiles to send a matching discard.
    val control = owner.minusKey(Job)
    fun controlFrame(frame: ByteArray) = checked(control) { exchange(control, frame) }
    val upload = WirelessFiles.UploadControl(
        create = { owner.ensureActive(); controlFrame(it) },
        discard = ::controlFrame,
    )
    val checkedBatch = batch?.let { open ->
        {
            val window = checked(owner, open)
            WirelessFiles.Batch(window.frameSize, window.count) { body, limit ->
                checked(owner) { window.exchange(body, limit) }
            }
        }
    }
    return WirelessFiles(checkedBatch, upload) { frame -> checked(owner) { exchange(owner, frame) } }
}
