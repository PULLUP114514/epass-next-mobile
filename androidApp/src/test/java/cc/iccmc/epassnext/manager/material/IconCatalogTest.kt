package cc.iccmc.epassnext.manager.material

import org.junit.Assert.*
import org.junit.Test

class IconCatalogTest {
    private val item = """{"category":"新增分类","name":"罗德岛","file":"rhodes.png","keywords":["RI"]}"""

    @Test fun searchesNewCategoriesAndAliases() {
        val icon = IconCatalog.parse("[$item]").single()
        assertTrue(icon.matches("", listOf("罗德", "ri", "rhodes", "新增")))
        assertTrue(icon.matches("新增分类", listOf("")))
        assertFalse(icon.matches("其他", listOf("ri")))
        assertFalse(icon.matches("", listOf("ri", "先锋")))
    }

    @Test fun rejectsInvalidPathsAndDuplicates() {
        assertThrows(IllegalArgumentException::class.java) { IconCatalog.parse("[$item,$item]") }
        assertThrows(IllegalArgumentException::class.java) { IconCatalog.parse("[${item.replace("rhodes", "../other")}]") }
    }
}
