package cc.iccmc.epassnext.manager.material

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MaterialLifecycleTest {
    @get:Rule val tmp = TemporaryFolder()
    private val uuid = "a0000000-0000-4000-8000-000000000001"

    @Test fun preflightChecksDeviceLimitsBeforeSending() {
        for ((id, depth, size) in listOf(Triple(uuid, 32, 131072), Triple(uuid, 33, 131072),
            Triple(uuid, 32, 131073), Triple(uuid.replace("-", ""), 32, 131072))) {
            val dir = tmp.newFolder()
            val loop = "a/".repeat(depth) + "loop"
            val config = """{"uuid":"$id","version":2,"loop":{"file":"$loop"}}"""
            File(dir, "epconfig.json").writeText(config.padEnd(size))
            File(dir, loop).apply { parentFile!!.mkdirs(); writeText("a") }
            val result = runCatching { materialPayload(dir, id).requireUploadable(operatorRequestId()) }
            assertEquals(result.exceptionOrNull()?.message, id == uuid && depth <= 32 && size <= 131072, result.isSuccess)
        }
    }

    @Test fun sameNameShareAndFailedExportCannotReplaceExistingArchive() {
        fun share(content: String) = MaterialZipShare.exportShare(tmp.root, "a.zip") { it.writeText(content) }
        val first = share("old")
        val second = share("new")
        assertThrows(IllegalStateException::class.java) {
            MaterialZipShare.exportShare(tmp.root, "a.zip") { it.writeText("partial"); error("failed") }
        }
        assertEquals("old", first.readText())
        assertEquals("new", second.readText())
        assertEquals(2, tmp.root.list()!!.size)
    }

    @Test fun generationCleansOrphansAndCancelledOutputButKeepsLiveBuild() = runBlocking {
        val store = LocalMaterialStore(tmp.root)
        val orphan = tmp.root.resolve("operator-imports/build-orphan")
        orphan.mkdirs()
        orphan.resolve("partial").writeText("x")
        store.listMaterials()
        assertFalse(orphan.exists())
        val building = CompletableDeferred<File>()
        val job = launch { store.generate(uuid) { building.complete(it); awaitCancellation() } }
        val stage = building.await()
        store.listMaterials()
        assertTrue(stage.exists())
        job.cancelAndJoin()
        assertFalse(stage.exists())
        assertFalse(store.materialDir(uuid).exists())
        store.generate(uuid) { it.resolve("ok").writeText("ok") }
        assertTrue(store.materialDir(uuid).resolve("ok").exists())
    }

    @Test fun downloadAloneCannotCompleteImport() {
        assertEquals(0f, OnlineCatalog.downloadProgress(0, 300), 0f)
        assertEquals(0.9f, OnlineCatalog.downloadProgress(300, 300), 0f)
    }
}
