package cc.iccmc.epassnext.wireless

import org.junit.Assert.*
import org.junit.Test

internal fun bmcImage(size: Int = 512) = ByteArray(size).apply {
    this[0] = 0xe9.toByte()
    this[1] = 1
    this[12] = 5
    byteArrayOf(0x32, 0x54, 0xcd.toByte(), 0xab.toByte()).copyInto(this, 32)
    "epass_bmc".encodeToByteArray().copyInto(this, 80)
}

class FirmwareOwnershipTest {
    @Test fun bootloaderWrongChipAndWrongProjectAreRejectedBeforeMaintenance() {
        OtaTarget.BMC.validate(bmcImage())
        for (offset in listOf(0, 12, 32, 80, 111)) {
            val bytes = bmcImage().apply { this[offset] = 9 }
            val error = assertThrows(IllegalArgumentException::class.java) { OtaTarget.BMC.validate(bytes) }
            assertTrue(error.message!!.contains("epass_bmc.bin"))
        }
    }

    @Test fun onlySameDeviceSessionAndCompletedTransactionCanRestoreBoot() {
        for (bmc in listOf(false, true)) {
            val pending = PendingBoot("A", 42, if (bmc) "ota-reboot" else "boot")
            val status = "session=42 state=4 requested=0 pending=0 finished=1 error=0 bmc_committed=${if (bmc) 1 else 0}"
            assertTrue(pending.confirmed("A", status))
            assertFalse(pending.confirmed("B", status))
            for (field in status.split(' ')) {
                assertFalse(pending.confirmed("A", status.replace(field, "")))
                assertFalse(pending.confirmed("A", status.replace(field, field + "9")))
                assertFalse(pending.confirmed("A", "$status $field"))
            }
        }
    }
}
