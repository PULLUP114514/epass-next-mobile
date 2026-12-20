package cc.iccmc.epassnext.wireless

import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class BadgeLibraryTest {
    private var data: String? = null
    private fun load() = BadgeLibrary({ data }) { data = it }
    private fun names() = load().badges.map { it.name }

    @Test fun customAndPresetBadgesSurviveReopening() {
        val lib = load()
        val first = blankBadge().badgeLine(0, 1023, 2)
        val original = first.copyOf()
        lib.add(" 草稿 ", first)
        first.fill(0)
        lib.add("热水壶", byteArrayOf(14, 0))
        assertArrayEquals(original, lib.badges.first().image)
        assertEquals("热水壶", lib.find(presetBadge(14))?.name)
        assertFalse(lib.add("另存", presetBadge(14)))
        assertFalse(lib.rename(lib.badges.first(), " 热水壶 "))
        assertFalse(lib.rename(lib.badges.first(), " "))
        assertTrue(lib.move(lib.badges.last(), -1))
        assertTrue(lib.rename(lib.badges.last(), "新名字"))
        val loaded = load()
        assertEquals(listOf("热水壶", "新名字"), loaded.badges.map { it.name })
        assertArrayEquals(presetBadge(14), loaded.badges.first().image)
        assertTrue(loaded.delete(loaded.badges.first()))
        assertArrayEquals(original, load().badges.single().image)
    }

    @Test fun legacyDrawingIsKeptAndBadDataCannotBeOverwritten() {
        val legacy = Base64.getEncoder().encodeToString(blankBadge())
        val lib = BadgeLibrary({ data }, { legacy }) { data = it }
        assertArrayEquals(blankBadge(), lib.badges.single().image)
        data = "broken"
        assertFalse(lib.add("画稿", presetBadge(1)))
        assertFalse(lib.readable)
        assertFalse(load().readable)
        assertEquals("broken", data)
    }

    @Test fun staleWindowMergesBothNewDrawingsAndInboxCollections() {
        val image = Base64.getEncoder().encodeToString(presetBadge(3))
        for (icon in listOf(blankBadge(), byteArrayOf(2, 0))) {
            data = """[{"name":"旧徽章","image":"$image"}]"""
            val first = load()
            val second = load()
            val original = first.badges.single()
            assertTrue(second.add("新增", icon))
            assertTrue(first.rename(original, "改名"))
            assertEquals(listOf("改名", "新增"), names())
            assertEquals(original.id, load().badges.first().id)
            second.refresh()
            assertEquals("改名", second.badges.first().name)
            assertArrayEquals(expandBadge(icon), second.badges.last().image)
        }
    }

    @Test fun movingAndDeletingUseTheOriginalBadgeAndRejectChangedNeighbors() {
        val a = load()
        repeat(3) { assertTrue(a.add("徽章$it", presetBadge(it))) }
        val b = load()
        val original = a.badges.first()
        assertTrue(b.move(b.badges[1], 1))
        assertFalse(a.move(original, 1))
        assertEquals(listOf("徽章0", "徽章2", "徽章1"), names())
        assertTrue(b.move(b.badges.first(), 1))
        assertTrue(a.rename(original, "改名"))
        assertEquals(listOf("徽章2", "改名", "徽章1"), names())
        assertTrue(b.delete(b.badges.first()))
        assertTrue(a.delete(a.badges[1]))
        assertEquals(listOf("徽章1"), names())
    }

    @Test fun conflictingEditsCannotOverwriteOrResurrectABadge() {
        val a = load()
        assertTrue(a.add("初始", presetBadge(3)))
        val stale = a.badges.single()
        val b = load()
        assertTrue(b.rename(b.badges.single(), "新名"))
        assertFalse(a.rename(stale, "旧窗口"))
        assertFalse(a.delete(stale))
        assertEquals(listOf("新名"), names())
        assertTrue(b.delete(b.badges.single()))
        assertFalse(a.rename(stale, "恢复"))
        assertTrue(b.add("初始", presetBadge(3)))
        assertFalse(a.delete(stale))
        assertEquals(listOf("初始"), names())
        assertNotEquals(stale.id, load().badges.single().id)
    }

    @Test fun staleAddRejectsDuplicateNameOrImageAndMergesAnotherBadge() {
        val a = load()
        val b = load()
        assertTrue(b.add("先保存", presetBadge(2)))
        assertFalse(a.add("先保存", presetBadge(3)))
        assertFalse(a.add("重复图案", byteArrayOf(2, 0)))
        assertTrue(a.add("后保存", presetBadge(3)))
        assertEquals(listOf("先保存", "后保存"), names())
    }
}
