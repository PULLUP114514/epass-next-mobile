package cc.iccmc.epassnext.manager.material

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MaterialZipShareTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun sameNameShareAndFailedExportCannotReplaceExistingArchive() {
        val directory = temporary.root.resolve("share")
        fun share(content: String) = MaterialZipShare.exportShare(directory, "a.zip") { it.writeText(content) }

        val first = share("old")
        val second = share("new")
        assertNotEquals(first, second)
        assertThrows(IllegalStateException::class.java) {
            MaterialZipShare.exportShare(directory, "a.zip") {
                it.writeText("partial")
                error("failed")
            }
        }
        assertEquals(setOf(first.parentFile, second.parentFile), directory.listFiles()!!.toSet())

        val retry = share("retry")
        assertEquals("a.zip", retry.name)
        assertEquals("old", first.readText())
        assertEquals("new", second.readText())
        assertEquals("retry", retry.readText())
    }
}
