package cc.iccmc.epassnext.wireless

import androidx.lifecycle.SavedStateHandle
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadJournalTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun recoveryOnlyRemovesTheInterruptedCacheEvenForTheSameSource() = runBlocking {
        val cache = temp.newFolder()
        val records = temp.newFolder()
        val journal = DownloadJournal(records, cache)
        val old = File.createTempFile("download-", ".tmp", cache)
        val other = File.createTempFile("download-", ".tmp", cache)
        val active = journal.start("/device", "content://phone/live", other)
        val orphan = File(records, "save-${old.name}.pending")
        orphan.writeText(downloadDetails("/device", "content://phone/new-name"))
        val state = SavedStateHandle()
        val vm = DeviceDownloads(state)
        vm.choose(other, 0, "/device") {}
        vm.recover(journal)
        assertEquals(downloadDetails("/device", "content://phone/new-name"), vm.failure!!.path)
        assertEquals(other, state.get<File>("file"))
        assertTrue(active.exists() && other.exists())
        assertFalse(orphan.exists() || old.exists())
        journal.finish(active)
        vm.finish(null)
        assertTrue(records.list()!!.isEmpty() && cache.list()!!.isEmpty())
    }

    @Test fun recoveryDoesNotFollowLinksOrUsePathsFromDetails() = runBlocking {
        val cache = temp.newFolder()
        val records = temp.newFolder()
        val journal = DownloadJournal(records, cache)
        val keep = temp.newFile("keep")
        val link = File(cache, "download-12.tmp")
        Files.createSymbolicLink(link.toPath(), keep.toPath())
        File(records, "save-download-12.tmp.pending").writeText(keep.path)
        File(records, "save-42.pending").writeText(downloadDetails("/device", "content://phone/name"))
        val unrelated = File(records, "save-unrelated.pending").apply { writeText("keep") }
        DeviceDownloads(SavedStateHandle()).recover(journal)
        assertTrue(Files.isSymbolicLink(link.toPath()) && keep.exists() && unrelated.exists())
        assertTrue(journal.interrupted().isEmpty())
    }
}
