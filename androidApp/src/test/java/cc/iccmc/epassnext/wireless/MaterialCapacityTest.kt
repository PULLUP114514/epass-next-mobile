package cc.iccmc.epassnext.wireless

import org.junit.Assert.*
import org.junit.Test

class MaterialCapacityTest {
    @Test fun fullNandIsDistinctFromMissingSd() {
        val reading = MaterialCapacity.parse("board", """{"nand":{"availableBytes":0,"blockBytes":4096},"sd":null}""")
        assertEquals("board", reading.deviceId)
        assertEquals(StorageSpace(0, 4096), reading.nand)
        assertNull(reading.sd)
    }

    @Test fun largeSdUsesLongAndActualAllocationUnit() {
        val reading = MaterialCapacity.parse(null, """{"nand":{"availableBytes":4096,"blockBytes":4096},"sd":{"availableBytes":549755813888,"blockBytes":32768}}""")
        assertEquals(StorageSpace(549755813888L, 32768), reading.sd)
    }

    @Test fun unknownOrInvalidCapacityDoesNotBecomeZero() {
        for (bad in listOf(
            """{"nand":{"availableBytes":0,"blockBytes":4096}}""",
            """{"nand":{"availableBytes":0,"blockBytes":0},"sd":null}""",
            """{"nand":{"availableBytes":-1,"blockBytes":1},"sd":null}""",
            """{"nand":{"availableBytes":1,"blockBytes":4096},"sd":null}""",
            """{"nand":{"availableBytes":0.5,"blockBytes":1},"sd":null}"""
        )) assertThrows(Exception::class.java) { MaterialCapacity.parse(null, bad) }
    }
}
