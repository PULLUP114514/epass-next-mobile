package cc.iccmc.epassnext.wireless

import androidx.lifecycle.SavedStateHandle
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeviceDownloadsTest {
    @get:Rule val cache = TemporaryFolder()

    private fun emptyCache() = assertTrue(cache.root.listFiles()!!.isEmpty())

    @Test fun cancellingAfterTheFirstBlockNeverOpensThePicker() = runBlocking {
        val received = CompletableDeferred<Unit>()
        val job = launch {
            stageDownload(cache.root, 65536, {
                it.write(ByteArray(1916))
                received.complete(Unit)
                awaitCancellation()
            }) { fail("opened picker for partial data") }
        }
        received.await()
        job.cancelAndJoin()
        emptyCache()
    }

    @Test fun failedReadOrWrongLengthIsDiscardedBeforeThePicker() = runBlocking {
        for (n in listOf(0, 1916, 65535, 65537, 65536)) {
            val result = runCatching {
                stageDownload(cache.root, 65536, {
                    it.write(ByteArray(n))
                    if (n == 65536) throw IOException("late read error")
                }) { fail("opened picker after failed read") }
            }
            val error = result.exceptionOrNull()
            if (n == 65536) assertTrue(error is IOException) else assertTrue(error is IllegalStateException)
            emptyCache()
        }
    }

    @Test fun cancellingThePickerOrFailingToLaunchItDiscardsTheFile() = runBlocking {
        val downloads = DeviceDownloads(SavedStateHandle())
        val result = runCatching {
            stageDownload(cache.root, 0, {}) { file ->
                downloads.choose(file, 0) { throw IllegalStateException("picker unavailable") }
            }
        }
        assertEquals("picker unavailable", result.exceptionOrNull()?.message)
        emptyCache()
        stageDownload(cache.root, 1, { it.write(42) }) { file ->
            downloads.choose(file, 1) {}
        }
        downloads.finish(null)
        assertFalse(downloads.saving)
        emptyCache()
    }

    @Test fun completeFilesReachTheDestinationUnchanged() = runBlocking {
        for (n in listOf(0, 1, 1916, 65536, 65537)) {
            val expected = ByteArray(n) { it.toByte() }
            val destination = ByteArrayOutputStream()
            lateinit var staged: File
            stageDownload(cache.root, n.toLong(), { it.write(expected) }) { staged = it }
            saveDownload(staged, n.toLong()) { destination }
            assertArrayEquals(expected, destination.toByteArray())
            emptyCache()
        }
    }

    @Test fun missingOrTruncatedCacheDoesNotOpenTheDestination() = runBlocking {
        for (missing in listOf(true, false)) {
            val file = cache.newFile()
            if (missing) file.delete()
            val result = runCatching {
                saveDownload(file, if (missing) 0L else 42L) { error("unexpected open") }
            }
            assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("缓存"))
            emptyCache()
        }
    }

    @Test fun writeFailureIsReportedAndCleansUp() = runBlocking {
        val file = cache.newFile().apply { writeBytes(byteArrayOf(1)) }
        val result = runCatching {
            saveDownload(file, 1) {
                object : OutputStream() {
                    override fun write(b: Int) = throw IOException("disk full")
                }
            }
        }
        assertEquals("disk full", result.exceptionOrNull()?.message)
        emptyCache()
    }

    @Test fun leavingThePageDuringTheFinalCopyFinishesTheDocument() = runBlocking {
        val data = ByteArray(65537) { it.toByte() }
        val file = cache.newFile().apply { writeBytes(data) }
        val started = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val destination = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                started.complete(Unit)
                check(resume.await(5, TimeUnit.SECONDS))
                super.write(b, off, len)
            }
        }
        val job = launch { saveDownload(file, data.size.toLong()) { destination } }
        started.await()
        job.cancel()
        resume.countDown()
        job.join()
        assertArrayEquals(data, destination.toByteArray())
        emptyCache()
    }
}
