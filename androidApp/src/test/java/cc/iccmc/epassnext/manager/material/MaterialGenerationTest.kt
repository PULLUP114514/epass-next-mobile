package cc.iccmc.epassnext.manager.material

import kotlinx.coroutines.*
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MaterialGenerationTest {
    @get:Rule val tmp = TemporaryFolder()
    private val uuid = "a0000000-0000-4000-8000-000000000001"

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
}
