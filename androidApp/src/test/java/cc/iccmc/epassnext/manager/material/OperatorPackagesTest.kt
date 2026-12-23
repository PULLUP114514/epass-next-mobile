package cc.iccmc.epassnext.manager.material

import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.model.MaterialStorage
import cc.iccmc.epassnext.manager.model.RemoteMaterialInfo
import cc.iccmc.epassnext.manager.repository.LibraryDevice
import cc.iccmc.epassnext.manager.repository.RemotePathStat
import cc.iccmc.epassnext.operators.OperatorQuery
import cc.iccmc.epassnext.wireless.WirelessFiles
import cc.iccmc.epassnext.wireless.sessionFiles
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.nio.file.Files
import java.security.MessageDigest

class OperatorPackagesTest {
    private val validUuid = "a0000000-0000-4000-8000-000000000001"
    private class Device : LibraryDevice {
        val actions = mutableListOf<String>()
        val files = mutableMapOf<String, ByteArray>()
        var onRequest: (JSONObject) -> JSONObject = { JSONObject() }
        var loseCommitAck = false
        val commits = mutableSetOf<String>()
        val keep = CompletableDeferred<Unit>()

        override suspend fun operatorCommand(json: String): String {
            val req = JSONObject(json)
            val cmd = req.getString("action")
            actions += cmd
            if (cmd == "keep") keep.complete(Unit)
            if (cmd == "commit") {
                commits += req.getString("job")
                if (loseCommitAck) { loseCommitAck = false; throw IOException("reply lost") }
            }
            return onRequest(req).toString()
        }
        override suspend fun readPackageFile(path: String, size: Long, sink: (ByteArray) -> Unit) {
            files.getValue(path).asList().chunked(7).forEach { sink(it.toByteArray()) }
        }
        override suspend fun stat(path: String) = RemotePathStat("", "", files.getValue(path).size.toLong(), "file")
        override suspend fun downloadFileBytes(remotePath: String): ByteArray = files.getValue(remotePath)
        override suspend fun uploadBytes(bytes: ByteArray, remotePath: String, onProgress: (Long, Long) -> Unit,
                                         desireStorage: String?, permission: String?) {
            files[remotePath] = bytes.copyOf()
            onProgress(bytes.size.toLong(), bytes.size.toLong())
        }
        override suspend fun mkdir(path: String, parents: Boolean, desireStorage: String?) {}
        override suspend fun operatorArtifact(query: OperatorQuery, path: String) = error("unused")
        override suspend fun listFiles(path: String) = error("unused")
        override suspend fun listDirs(path: String) = error("unused")
        override suspend fun deleteFile(remotePath: String, desireStorage: String?) = error("unused")
        override suspend fun renameFile(from: String, to: String, desireStorage: String?) = error("unused")
        override suspend fun refreshAssets() = error("unused")
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test fun rescanRetriesAnInterruptedResponseOnce() = runBlocking {
        val dev = Device()
        dev.onRequest = { req ->
            assertEquals("all", req.getString("storage"))
            if (dev.actions.size == 1) throw SocketException("Connection reset")
            JSONObject()
        }
        OperatorPackages(dev).rescan()
        assertEquals(listOf("rescan", "rescan"), dev.actions)
    }

    @Test fun rescanPropagatesTheSecondInterruption() = runBlocking {
        val dev = Device()
        val lost = SocketException("Connection reset")
        dev.onRequest = {
            if (dev.actions.size == 1) throw IOException("unexpected end of stream")
            throw lost
        }
        assertSame(lost, runCatching { OperatorPackages(dev).rescan() }.exceptionOrNull())
        assertEquals(listOf("rescan", "rescan"), dev.actions)
    }

    @Test fun rescanDoesNotReplayHttpOrDeviceErrors() = runBlocking {
        for (failure in listOf(IOException("设备 HTTP 504"), WirelessFiles.FileError(16))) {
            val dev = Device()
            dev.onRequest = { throw failure }
            assertSame(failure, runCatching { OperatorPackages(dev).rescan() }.exceptionOrNull())
            assertEquals(listOf("rescan"), dev.actions)
        }
    }

    @Test fun interruptedDeleteIsNeverReplayed() = runBlocking {
        val dev = Device()
        val lost = SocketException("Connection reset")
        dev.onRequest = { throw lost }
        val item = RemoteMaterialInfo(MaterialInfo("unit-a", "a", "", "", null), MaterialStorage.SD, "any-name")
        assertSame(lost, runCatching { OperatorPackages(dev).delete(item) }.exceptionOrNull())
        assertEquals(listOf("delete"), dev.actions)
    }

    @Test fun canceledRescanDoesNotRetryAfterReset() = runBlocking {
        val dev = Device()
        val runner = launch {
            dev.onRequest = { cancel(); throw SocketException("Connection reset") }
            OperatorPackages(dev).rescan()
        }
        runner.join()
        assertTrue(runner.isCancelled)
        assertEquals(listOf("rescan"), dev.actions)
    }

    @Test fun rescanRechecksTheSessionBeforeSendingAgain() = runBlocking {
        var selected = true
        var sent = 0
        val files = sessionFiles(coroutineContext, { check(selected) }) { _, _ ->
            sent++
            selected = false
            throw SocketException("Connection reset")
        }
        val dev = object : LibraryDevice by Device() {
            override suspend fun operatorCommand(json: String) = files.operatorCommand(json)
        }
        assertTrue(runCatching { OperatorPackages(dev).rescan() }.exceptionOrNull() is IllegalStateException)
        assertEquals(1, sent)
    }

    @Test fun canceledBatchKeepsLeaseAndEndsWithoutReloadOrRescan() = runBlocking {
        val dev = Device()
        val runner = launch {
            OperatorPackages(dev).inBatch(operatorRequestId()) { awaitCancellation() }
        }
        withTimeout(8000) { dev.keep.await() }
        runner.cancelAndJoin()
        assertEquals(listOf("begin", "keep", "end"), dev.actions)
    }

    @Test fun directStagingRejectsInvalidLegacyPathsOnBothDisksBeforeContactingTheBoard() = runBlocking {
        val dir = Files.createTempDirectory("operator-legacy").toFile()
        try {
            File(dir, "epconfig.json").writeText("""{"version":2,"uuid":"unit"}""")
            File(dir, "bad:name").writeText("legacy")
            val payload = MaterialPayload(validUuid, snapshotEntries(dir))
            val dev = Device()
            for (storage in MaterialStorage.entries) {
                val failure = runCatching {
                    OperatorPackages(dev).stage(operatorRequestId(), storage, payload, { fail("不应访问目标盘") }) { _, _, _, _ -> }
                }.exceptionOrNull()
                assertTrue(failure is IllegalArgumentException)
                assertTrue(failure?.message.orEmpty().contains("bad:name"))
            }
            assertTrue(dev.actions.isEmpty())
            assertTrue(dev.files.isEmpty())
            // 清单解析只校验格式，实际下载前还会检查可移植性。
            val rows = JSONArray()
            for (file in payload.files) {
                payload.requireCurrent(file)
                rows.put(JSONObject().put("path", file.path).put("size", file.bytes).put("sha256", sha(file.file.readBytes())))
            }
            val manifest = JSONObject().put("files", rows).toString().encodeToByteArray()
            assertEquals(payload.files.map { it.path }, OperatorPackages.parseManifest(manifest).map { it.path })
        } finally { dir.deleteRecursively() }
    }

    @Test fun boardNameCollisionsIdentifyFailedDirectoryOrFileAndOtherErrorsArePreserved() = runBlocking {
        val dir = Files.createTempDirectory("operator-conflict").toFile()
        try {
            File(dir, "epconfig.json").writeText("""{"loop":{"file":"folder/photo.png"}}""")
            File(dir, "folder").mkdir()
            File(dir, "folder/photo.png").writeText("image")
            val payload = MaterialPayload(validUuid, snapshotEntries(dir))
            val id = operatorRequestId()
            val base = "/sd/assets/.epass-operators-$id"
            val dev = Device()
            dev.onRequest = { JSONObject().put("stage", "$base/data").put("manifest", "$base/manifest.json") }
            for ((entry, errno) in listOf("folder" to 17L, "folder/photo.png" to 17L, "folder" to 28L)) {
                val error = WirelessFiles.FileError(errno)
                val device = object : LibraryDevice by dev {
                    override suspend fun mkdir(path: String, parents: Boolean, desireStorage: String?) {
                        if (path == "$base/data/$entry") throw error
                    }
                    override suspend fun uploadStagedFile(file: File, path: String, storage: String, progress: (Long, Long) -> Unit) {
                        if (path == "$base/data/$entry") throw error
                    }
                }
                val failure = runCatching {
                    OperatorPackages(device).stage(id, MaterialStorage.SD, payload, {}) { _, _, _, _ -> }
                }.exceptionOrNull()
                if (errno == 17L) {
                    assertTrue(failure?.message.orEmpty().contains(entry))
                    assertSame(error, failure?.cause)
                } else assertSame(error, failure)
            }
            assertTrue(dev.commits.isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun uploadUsesServerStagingAndVerifiableManifestWithIdempotentCommit() = runBlocking {
        val dir = Files.createTempDirectory("operator-src").toFile()
        try {
            val cfg = """{"version":2,"uuid":"$validUuid","name":"unit","loop":{"file":"icons/cover.png"}}""".encodeToByteArray()
            File(dir, "epconfig.json").writeBytes(cfg)
            val photo = File(dir, "icons/cover.png").also { it.parentFile!!.mkdirs(); it.writeBytes(byteArrayOf(29,5,2)) }
            val payload = MaterialPayload(validUuid, snapshotEntries(dir))
            val dev = Device()
            val id = operatorRequestId()
            val base = "/assets/.epass-operators-$id"
            dev.loseCommitAck = true
            dev.onRequest = { req ->
                when (req.getString("action")) {
                    "prepare" -> JSONObject().put("stage", "$base/data").put("manifest", "$base/manifest.json")
                    "commit" -> JSONObject().put("job", req.getString("job"))
                    "poll" -> JSONObject().put("pending", false).put("error", 0).put("result", JSONObject())
                    else -> JSONObject()
                }
            }
            val manager = OperatorPackages(dev)
            manager.inBatch(id) { manager.stage(id, MaterialStorage.NAND, payload, {}) { _, _, _, _ -> } }
            val rows = OperatorPackages.parseManifest(dev.files.getValue("$base/manifest.json"))
            assertEquals(sha(photo.readBytes()), rows.single { it.path == "icons/cover.png" }.sha256)
            assertArrayEquals(cfg, dev.files["$base/data/epconfig.json"])
            assertEquals(1, dev.commits.size)
            assertEquals(listOf("begin", "prepare", "commit", "commit", "poll", "end"), dev.actions)
        } finally { dir.deleteRecursively() }
    }

    @Test fun pauseStopsPendingJobAndReleasesBatchWithoutReplay() = runBlocking {
        val dir = Files.createTempDirectory("pause").toFile()
        try {
            File(dir, "epconfig.json").writeText("""{"uuid":"$validUuid","loop":{"file":"clip"}}""")
            File(dir, "clip").writeText("video")
            val id = operatorRequestId()
            val dev = Device()
            val base = "/assets/.epass-operators-$id"
            dev.onRequest = { req -> when (req.getString("action")) {
                "prepare" -> JSONObject().put("stage", "$base/data").put("manifest", "$base/manifest.json")
                "commit" -> JSONObject().put("job", req.getString("job"))
                "poll" -> JSONObject().put("pending", true)
                else -> JSONObject()
            } }
            val manager = OperatorPackages(dev)
            val failure = runCatching {
                withTimeout(5000) {
                    manager.inBatch(id) {
                        manager.stage(id, MaterialStorage.NAND, MaterialPayload(validUuid, snapshotEntries(dir)),
                            {}, pause = { dev.actions.count { it == "poll" } == 2 }) { _, _, _, _ -> }
                    }
                }
            }.exceptionOrNull()
            assertTrue(failure is UnconfirmedOperatorJob)
            assertEquals(listOf("begin", "prepare", "commit", "poll", "poll", "end"), dev.actions)
        } finally { dir.deleteRecursively() }
    }

    private fun Device.export(base: String, files: Map<String, ByteArray>): JSONArray {
        val rows = JSONArray()
        files.forEach { (name, bytes) ->
            rows.put(JSONObject().put("path", name).put("size", bytes.size).put("sha256", sha(bytes)))
            this.files["$base/$name"] = bytes
        }
        val manifest = JSONObject().put("files", rows).toString().encodeToByteArray()
        val path = "/run/epass-operators/pack-${sha(manifest)}.json"
        this.files[path] = manifest
        onRequest = { req ->
            if (req.getString("action") == "export") JSONObject().put("job", req.getString("job"))
            else JSONObject().put("pending", false).put("error", 0).put("result", JSONObject().put("manifest", path))
        }
        return rows
    }

    @Test fun downloadChecksAllNamesAndConfigBeforeTransferringMedia() = runBlocking {
        val dev = Device()
        val base = "/sd/assets/pack"
        val item = RemoteMaterialInfo(MaterialInfo("unit", "a", "", "", null), MaterialStorage.SD, "pack")
        val valid = """"loop":{"file":"photo.png"}"""
        for ((entry, fields, reason) in listOf(
            Triple("bad?.png", valid, "bad?.png"),
            Triple("Photo.png", valid, "冲突"),
            Triple("a.bin", """"loop":{"file":"missing.png"}""", "loop.file"),
            Triple("a.bin", """"loop":{"file":"bad\\x.png"}""", "loop.file"),
            Triple("a.bin", """$valid,"icon":"../x"""", "icon"),
            Triple("a.bin", """$valid,"overlay":{"options":{"elements":[{},{"image":"a:"}]}}""", "elements[1].image"),
            Triple("a.bin", """$valid,"overlay":{"options":{"asset":"*.spc8"}}""", "overlay.options.asset"),
        )) {
            val dir = Files.createTempDirectory("operator-invalid").toFile()
            try {
                val json = """{"version":3,"uuid":"unit",$fields}"""
                dev.export(base, mapOf("photo.png" to byteArrayOf(1), entry to byteArrayOf(2),
                    "epconfig.json" to json.encodeToByteArray()))
                var last = ""
                val failure = runCatching {
                    OperatorPackages(dev).download(item, dir, { last = it }) { _, _, _, _ -> }
                }.exceptionOrNull()
                assertTrue(failure.toString(), failure is IllegalArgumentException && reason in failure.message.orEmpty())
                val validNames = entry == "a.bin"
                assertEquals("$base/" + if (validNames) "epconfig.json" else entry, last)
                assertEquals(if (validNames) listOf("epconfig.json") else emptyList(), dir.list()!!.toList())
            } finally { dir.deleteRecursively() }
        }
    }

    @Test fun nestedExportChecksHashBeforeReturningAndRejectsUnsafeManifest(): Unit = runBlocking {
        val dev = Device()
        val dir = Files.createTempDirectory("operator-dst").toFile()
        try {
            val base = "/sd/assets/any-name"
            val files = mapOf("epconfig.json" to """{"version":2,"uuid":"unit-a","loop":{"file":"nested/video.mp4"}}""".encodeToByteArray(),
                "nested/video.mp4" to ByteArray(53) { it.toByte() })
            val rows = dev.export(base, files)
            val item = RemoteMaterialInfo(MaterialInfo("unit-a", "a", "", "", null), MaterialStorage.SD, "any-name")
            val manager = OperatorPackages(dev)
            manager.download(item, dir) { _, _, _, _ -> }
            assertArrayEquals(files["nested/video.mp4"], File(dir, "nested/video.mp4").readBytes())
            dev.files["$base/nested/video.mp4"] = ByteArray(53)
            assertThrows(IllegalStateException::class.java) {
                runBlocking { manager.download(item, dir) { _, _, _, _ -> } }
            }
            rows.getJSONObject(1).put("path", "../outside")
            assertThrows(IllegalArgumentException::class.java) {
                OperatorPackages.parseManifest(JSONObject().put("files", rows).toString().encodeToByteArray())
            }
        } finally { dir.deleteRecursively() }
    }
}
