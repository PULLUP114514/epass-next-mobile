package cc.iccmc.epassnext.manager.material

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalMaterialStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val uuid = "00000000-0000-4000-8000-000000000001"
    private val root get() = temporary.root
    private val imports get() = root.resolve("operator-imports")
    private val previous get() = imports.resolve("previous-$uuid")
    private val destination get() = root.resolve("materials/$uuid")

    private fun config(name: String, id: String = uuid) =
        """{"version":3,"uuid":"$id","name":"$name","loop":{"file":"loop.mp4"}}"""

    private fun material(dir: File, name: String, id: String = uuid) {
        dir.mkdirs()
        dir.resolve("epconfig.json").writeText(config(name, id))
        dir.resolve("loop.mp4").writeText(name)
    }

    private fun storeBeforePublish(action: (File, File) -> Unit) = LocalMaterialStore(root) { from, to ->
        if (from.name.startsWith("incoming-")) action(from, to)
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    private fun assertVisible(name: String) {
        val store = LocalMaterialStore(root)
        val info = store.listMaterials().single()
        assertEquals(uuid, info.uuid)
        assertEquals(name, info.name)
        assertEquals(name, store.getLoopFile(info)?.readText())
        assertFalse(previous.exists())
        assertFalse(imports.list().orEmpty().any { it.startsWith("incoming-") })
    }

    @Test fun failedPublishRollsBackImmediatelyAndSuccessfulRetryReplacesOldCopy() {
        material(destination, "old")
        val store = storeBeforePublish { stage, _ -> assertTrue(stage.deleteRecursively()) }
        assertThrows(IOException::class.java) {
            runBlocking { store.receive(uuid) { material(it, "new") } }
        }
        assertFalse(previous.exists())
        assertVisible("old")
        runBlocking { LocalMaterialStore(root).receive(uuid) { material(it, "new") } }
        assertVisible("new")
    }

    @Test fun refreshRetriesFailedRollbackWithAndWithoutNonEmptyPlaceholder() {
        for (keep in listOf(false, true)) {
            material(destination, "old")
            val store = storeBeforePublish { _, target ->
                assertTrue(target.mkdir())
                target.resolve("busy").writeText("occupied")
            }
            assertThrows(IOException::class.java) {
                runBlocking { store.receive(uuid) { material(it, "new") } }
            }
            assertEquals("old", previous.resolve("loop.mp4").readText())
            if (!keep) assertTrue(destination.deleteRecursively())
            assertVisible("old")
            assertVisible("old")
        }
        val conflict = imports.listFiles()!!.single { it.name.startsWith("conflict-") }
        assertEquals("occupied", conflict.resolve("busy").readText())
    }

    @Test fun recoveryChecksIdentityAndMandatoryFilesBeforeDiscardingPrevious() {
        material(previous, "old")
        material(destination, "wrong", id = "other")
        assertVisible("old")
        material(previous, "old")
        material(destination, "partial")
        destination.resolve("loop.mp4").writeText("")
        assertVisible("old")
        material(previous, "old")
        material(destination, "new")
        assertVisible("new")
    }

    @Test fun recoveryKeepsReadableLegacyFilesEvenIfTheyCannotBeUploaded() {
        material(previous, "old")
        previous.resolve("legacy?.txt").writeText("preserved")
        assertVisible("old")
        assertEquals("preserved", destination.resolve("legacy?.txt").readText())
        assertThrows(IllegalArgumentException::class.java) {
            LocalMaterialStore(root).payload(uuid).requireUploadable(operatorRequestId())
        }
    }

    @Test fun interruptedRecoveryKeepsTheBackupForAnotherRefresh() {
        material(previous, "old")
        destination.mkdirs()
        destination.resolve("busy").writeText("occupied")
        val store = LocalMaterialStore(root) { from, to ->
            if (from == previous) throw IOException("restore failed")
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
        assertThrows(IOException::class.java) { store.listMaterials() }
        assertEquals("old", previous.resolve("loop.mp4").readText())
        val other = "00000000-0000-4000-8000-000000000002"
        runBlocking { store.receive(other) { material(it, "other", other) } }
        assertEquals("other", store.materialDir(other).resolve("loop.mp4").readText())
        store.delete(other)
        assertVisible("old")
    }

    @Test fun refreshDuringDownloadKeepsLiveStageAndRejectsConflictingWrites() = runBlocking {
        material(destination, "old")
        val other = LocalMaterialStore(root)
        LocalMaterialStore(root).receive(uuid) { stage ->
            material(stage, "new")
            assertEquals("old", other.listMaterials().single().name)
            assertEquals("new", stage.resolve("loop.mp4").readText())
            assertThrows(IllegalStateException::class.java) { other.delete(uuid) }
            assertThrows(IllegalStateException::class.java) { other.importPackage(uuid, stage) }
        }
        assertVisible("new")
    }

    @Test fun zipAndDeleteRecoverFirstSoOldPackageIsNeitherOverwrittenNorResurrected() {
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { zip ->
            zip.putNextEntry(ZipEntry("epconfig.json"))
            zip.write(config("zip").encodeToByteArray())
            zip.putNextEntry(ZipEntry("loop.mp4"))
            zip.write(1)
        }
        material(previous, "old")
        assertThrows(IllegalArgumentException::class.java) {
            ZipImport.import(root, archive.toByteArray().inputStream())
        }
        assertVisible("old")
        assertTrue(destination.renameTo(previous))
        LocalMaterialStore(root).delete(uuid)
        assertTrue(LocalMaterialStore(root).listMaterials().isEmpty())
        assertFalse(previous.exists())
    }
}
