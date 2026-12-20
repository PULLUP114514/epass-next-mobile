package cc.iccmc.epassnext.wireless

import cc.iccmc.epassnext.manager.repository.LibraryDevice
import cc.iccmc.epassnext.operators.OperatorQuery
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PackageInstallTest {
    private companion object {
        const val BOOT = "af926371-be0f-40be-9c61-d10d0b71d952\n"
        const val JOB = "11111111111111111111111111111111"
        const val SD = "/sd/.epass/packages/.jobs/$JOB"
        const val DIR = "/overlay/persist/packages/jobs/$JOB"
    }

    private class Device : LibraryDevice {
        val actions = mutableListOf<String>()
        var boot: String? = BOOT
        var mounted = 41L
        var prepareError = 0
        var prepared: JSONObject? = null
        var readPrepared: (JSONObject) -> String = { it.toString() }
        var selected: Long? = null
        var stageOverride: String? = null
        var uploadError: Exception? = null
        var submitError = 0
        var failDiscard = false

        override suspend fun packageCommand(json: String): String {
            val req = JSONObject(json)
            val action = req.getString("action")
            actions += action
            if (action == "catalog") return JSONObject().put("path", PACKAGE_CATALOG).toString()
            assertEquals(JOB, req.getString("job"))
            if (action == "prepare") {
                if (prepareError != 0) return JSONObject().put("error", prepareError).toString()
                selected = req.packageMount("mount")
                // install.c records the live mount, even when the caller sent another one.
                prepared = req.put("mount", mounted).put("boot", boot)
                val stage = if (selected != null) SD else DIR
                return JSONObject().put("stage", stageOverride ?: "$stage/image.eppk").toString()
            }
            assertEquals(if (selected == null) "nand" else "sd", req.getString("storage"))
            assertEquals(selected, req.packageMount("mount"))
            if (action == "discard" && failDiscard) throw IOException("offline")
            if (action == "install" && submitError != 0) return JSONObject().put("error", submitError).toString()
            return "{}"
        }

        override suspend fun readPackageFile(path: String, size: Long, sink: (ByteArray) -> Unit) {
            actions += "boot"
            assertEquals("/proc/sys/kernel/random/boot_id", path)
            assertEquals(37L, size)
            sink((boot ?: throw IOException()).encodeToByteArray())
        }

        override suspend fun downloadFileBytes(remotePath: String): ByteArray {
            if (remotePath == PACKAGE_CATALOG) {
                return """{"schema":3,"abi":1,"sdMount":$mounted,"items":[],
                    "firmware":{"platform":"srgncity","arch":"riscv64"}}""".encodeToByteArray()
            }
            actions += "verify"
            assertEquals("$DIR/request.json", remotePath)
            return readPrepared(requireNotNull(prepared)).encodeToByteArray()
        }

        override suspend fun uploadStagedFile(file: File, path: String, storage: String, progress: (Long, Long) -> Unit) {
            actions += "upload"
            val stage = if (selected != null) SD else DIR
            assertEquals("$stage/image.eppk", path)
            assertEquals(if (selected != null) "sd" else "nand", storage)
            assertEquals(file.length(), requireNotNull(prepared).getLong("bytes"))
            uploadError?.let { throw it }
        }

        override suspend fun uploadBytes(bytes: ByteArray, remotePath: String, onProgress: (Long, Long) -> Unit,
                                         desireStorage: String?, permission: String?) = error(remotePath)
        override suspend fun mkdir(path: String, parents: Boolean, desireStorage: String?) = error(path)
        override suspend fun operatorArtifact(query: OperatorQuery, path: String) = error(path)
        override suspend fun listFiles(path: String) = error(path)
        override suspend fun listDirs(path: String) = error(path)
        override suspend fun stat(path: String) = error(path)
        override suspend fun deleteFile(remotePath: String, desireStorage: String?) = error(remotePath)
        override suspend fun renameFile(from: String, to: String, desireStorage: String?) = error(from)
        override suspend fun refreshAssets() = error("unexpected refresh")
    }

    private val app = Eppk("demo", "epass-demo", "1-r0",
        PackageCompatibility(setOf("srgncity"), "riscv64", setOf(1)), "演示", "",
        "5794ae54-c5b6-4d78-8cdd-6cb5fa4f48d2", true)
    private val install = InstallState(InstallPhase.CONFIRM, app, File("demo.eppk"), card = PackageCard(41, BOOT))
    private val remove = InstallState(InstallPhase.CONFIRM, removal = JSONObject("""{"id":"demo","source":"sd"}"""),
        card = install.card)

    private suspend fun Device.submit(state: InstallState) =
        Packages(this, false).submit(JOB, state, null, { actions += "submit" }) { _, _ -> }

    @Test fun cardSwapDuringPrepareStopsInstallAndRemovalBeforeTransfer() = runBlocking {
        for (state in listOf(install, remove, install.copy(deviceVersion = "2-r0"))) {
            val dev = Device().apply { mounted = 52 }
            val failure = runCatching { dev.submit(state) }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("SD 卡"))
            assertEquals(41L, dev.selected)
            assertEquals(listOf("prepare", "verify", "discard"), dev.actions)
        }
    }

    @Test fun rejectsRebootMissingOrInvalidJobRecord() = runBlocking {
        val records = listOf<(JSONObject) -> String>(
            { it.put("boot", BOOT.replaceFirst("a", "b")).toString() },
            { it.put("job", "other").toString() },
            { it.put("scope", "system").toString() },
            { it.put("storage", "nand").toString() },
            { it.put("mount", 41.25).toString() },
            { it.put("mount", "41").toString() },
            { it.remove("boot"); it.toString() },
            { "{" },
            { throw IOException("lost readback") },
        )
        for (record in records) {
            val dev = Device().apply { readPrepared = record }
            assertTrue(runCatching { dev.submit(install) }.isFailure)
            assertEquals(listOf("prepare", "verify", "discard"), dev.actions)
        }
    }

    @Test fun sameCardUsesFullMountIdAndStagesOnSd() = runBlocking {
        val dev = Device().apply { mounted = 2147483680L }
        val catalog = Packages(dev, false).catalog()
        val card = requireNotNull(catalog.card)
        assertEquals(PackageCard(dev.mounted, BOOT), card)
        catalog.data.put("sdMount", 52)
        dev.submit(install.copy(card = card))
        assertEquals(2147483680L, dev.selected)
        assertEquals(listOf("boot", "catalog", "prepare", "verify", "upload", "submit", "install"), dev.actions)
        val removal = Device()
        removal.submit(remove)
        assertEquals(listOf("prepare", "verify", "submit", "remove"), removal.actions)
    }

    @Test fun oldFirmwareAndOtherJobsCannotRedirectUploads() = runBlocking {
        for (path in listOf("$DIR/image.eppk", "$SD/other", "$SD/../image.eppk", "$SD-extra/image.eppk")) {
            val dev = Device().apply { stageOverride = path }
            val failure = runCatching { dev.submit(install) }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("更新设备固件"))
            assertEquals(listOf("prepare", "verify", "discard"), dev.actions)
        }
    }

    @Test fun interruptedTransferDiscardsOnlyBeforeSubmission() = runBlocking {
        for (cause in listOf(IOException("offline"), kotlinx.coroutines.CancellationException("cancel"))) {
            val dev = Device().apply { uploadError = cause; failDiscard = true }
            assertSame(cause, runCatching { dev.submit(install) }.exceptionOrNull())
            assertEquals(listOf("prepare", "verify", "upload", "discard"), dev.actions)
        }
        val dev = Device().apply { submitError = 28 }
        val failure = runCatching { dev.submit(install) }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("SD 卡空间不足"))
        assertEquals(listOf("prepare", "verify", "upload", "submit", "install"), dev.actions)
    }

    @Test fun noCardOrMissingSelectionNeverCommits() = runBlocking {
        val missing = Device().apply { prepareError = 19 }
        assertTrue(runCatching { missing.submit(install) }.isFailure)
        assertEquals(listOf("prepare"), missing.actions)
        val dev = Device()
        assertTrue(runCatching { dev.submit(remove.copy(card = null)) }.isFailure)
        assertTrue(dev.actions.isEmpty())
        for (bad in listOf(0, -1, 1.25, "41")) {
            assertNull(InstallCatalog(JSONObject().put("sdMount", bad), BOOT).card)
        }
    }

    @Test fun unavailableBootIdentityDisablesOnlySd() = runBlocking {
        for (bootId in listOf(null, "", "broken\n")) {
            val dev = Device().apply { boot = bootId }
            assertNull(Packages(dev, false).catalog().card)
            dev.submit(install.copy(card = null))
            assertNull(dev.selected)
            assertEquals(listOf("boot", "catalog", "prepare", "upload", "submit", "install"), dev.actions)
        }
    }
}
