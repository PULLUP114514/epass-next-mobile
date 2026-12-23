package cc.iccmc.epassnext.wireless

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class BootCaptureOwnershipTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun stopDuringCreationFinishesTheFileBeforeAnotherCapture() = runBlocking {
        val root = temp.newFolder()
        for (stop in listOf(false, true, false)) {
            var output: BootDiagnosticFile? = null
            var started = false
            val job = launch {
                try {
                    val log = createCaptureOutput({
                        BootDiagnosticFile.createIn(root, "test").also { if (stop) cancel() }
                    }) { output = it }
                    ensureActive()
                    started = true
                    assertSame(output, log)
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) {
                        output?.finish(if (started) "完成" else "中断")
                    }
                }
            }
            job.join()
            assertEquals(stop, job.isCancelled)
            assertEquals(!stop, started)
            val file = checkNotNull(output).file
            assertEquals(if (stop) "[会话结束] 中断" else "[会话结束] 完成", file.readLines().last())
            assertTrue(File(root, "boot-diagnostic-state").listFiles()!!.isEmpty())
        }
    }

    @Test fun failedCreationDoesNotHandOffAnOutput() = runBlocking {
        var ownsFile = false
        val failure = runCatching {
            createCaptureOutput<BootDiagnosticFile>({ throw IOException("create") }) { ownsFile = true }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertFalse(ownsFile)
    }
}
