package cc.iccmc.epassnext.wireless

import org.junit.Assert.*
import org.junit.Test

internal fun bmcImage(size: Int = 512) = ByteArray(size).apply {
    this[0] = 0xe9.toByte()
    this[1] = 1
    this[12] = 5
    byteArrayOf(0x32, 0x54, 0xcd.toByte(), 0xab.toByte()).copyInto(this, 32)
    "epass_bmc".encodeToByteArray().copyInto(this, 80)
    // Keep successive OTA frames distinct so a duplicated frame cannot match the expected payload.
    for (i in 288 until size) this[i] = (i % 251).toByte()
}

class BmcImageValidationTest {
    @Test fun bootloaderWrongChipAndWrongProjectAreRejectedBeforeMaintenance() {
        OtaTarget.BMC.validate(bmcImage())
        for (offset in listOf(0, 12, 32, 80, 111)) {
            val bytes = bmcImage().apply { this[offset] = 9 }
            val error = assertThrows(IllegalArgumentException::class.java) { OtaTarget.BMC.validate(bytes) }
            assertTrue(error.message!!.contains("epass_bmc.bin"))
        }
    }
}
