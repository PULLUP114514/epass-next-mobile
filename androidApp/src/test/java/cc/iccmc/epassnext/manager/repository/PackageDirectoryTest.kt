package cc.iccmc.epassnext.manager.repository

import cc.iccmc.epassnext.manager.app.AppFileBytes
import cc.iccmc.epassnext.manager.app.AppZip
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class PackageDirectoryTest {
    @Test fun nestedAppResourcesSurviveRootAndWrappedArchives() {
        val config = """{"version":2,"uuid":"demo","name":"演示","type":"fg","executable":{"file":"bin/player"}}"""
        val files = mapOf("appconfig.json" to config, "bin/player" to "exec",
            "assets/front/image" to "front", "assets/back/image" to "back")
        for (prefix in listOf("", "demo/")) {
            val zip = ByteArrayOutputStream()
            AppZip.writeZip(files.map { AppFileBytes(prefix + it.key, it.value.encodeToByteArray()) }, zip)
            val decoded = AppZip.extract(zip.toByteArray().inputStream())
            assertEquals(files, decoded.files.associate { it.name to it.bytes.decodeToString() })
        }
    }

    @Test fun failedPublishPreservesOldDirectory() = runBlocking {
        val device = FakeDirectory()
        val result = runCatching { device.installDirectory("assets", "nand", "demo", true) {
            device.labels[it] = "new"
            device.dropRename = true
        } }
        assertTrue(result.isFailure)
        assertEquals("old", device.labels["assets/demo"])
        assertFalse(device.labels.values.contains("new"))
    }

    @Test fun interruptedUploadAndSuccessfulReplacement() = runBlocking {
        val device = FakeDirectory()
        assertTrue(runCatching {
            device.installDirectory("assets", "nand", "demo", true) { error("传输中断") }
        }.isFailure)
        assertEquals("old", device.labels["assets/demo"])
        device.installDirectory("assets", "nand", "demo", true) { device.labels[it] = "new" }
        assertEquals(mapOf("assets/demo" to "new", "assets" to ""), device.labels)
    }

    @Test fun cancellationWhileUploadingCleansStageOnOriginalDevice() = runBlocking {
        val device = FakeDirectory()
        val staging = CompletableDeferred<String>()
        val job = launch {
            device.installDirectory("assets", "nand", "demo", true) { path ->
                staging.complete(path)
                awaitCancellation()
            }
        }
        val path = staging.await()
        job.cancelAndJoin()
        assertFalse(device.labels.containsKey(path))
        assertEquals("old", device.labels["assets/demo"])
    }

    private class FakeDirectory : LibraryDevice {
        override suspend fun operatorArtifact(query: cc.iccmc.epassnext.operators.OperatorQuery, path: String): String =
            error("unexpected catalog operation")
        val labels = mutableMapOf("assets/demo" to "old")
        var dropRename = false
        override suspend fun mkdir(path: String, parents: Boolean, desireStorage: String?) { labels.putIfAbsent(path, "") }
        override suspend fun listDirs(path: String) = labels.keys.filter { it.startsWith("$path/") }.map { it.removePrefix("$path/") }
        override suspend fun renameFile(from: String, to: String, desireStorage: String?) {
            if (dropRename && from.startsWith(".epass-import-")) {
                dropRename = false
                error("设备拒绝改名")
            }
            labels[to] = checkNotNull(labels.remove(from))
        }
        override suspend fun deleteFile(remotePath: String, desireStorage: String?) {
            currentCoroutineContext().ensureActive()
            labels.remove(remotePath)
        }
        override suspend fun listFiles(path: String) = error("未使用")
        override suspend fun stat(path: String) = error("未使用")
        override suspend fun uploadBytes(bytes: ByteArray, remotePath: String, onProgress: (Long, Long) -> Unit,
                                         desireStorage: String?, permission: String?) = error("未使用")
        override suspend fun downloadFileBytes(remotePath: String) = error("未使用")
        override suspend fun refreshAssets() = error("未使用")
    }
}
