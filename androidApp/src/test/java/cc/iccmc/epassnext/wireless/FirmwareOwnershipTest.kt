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
            val ack = OtaAck(42, 3, 2000, 2000, 4, if (bmc) 3 else 2)
            val pending = PendingBoot("A", ack, if (bmc) "ota-reboot" else "boot")
            val flag = if (bmc) 1 else 0
            val legacy = "pending=0 requested=0 stage=${ack.stage} state=4 session=42 ack=3 " +
                "consumed=2000 durable=2000 error=0 bmc_staged=$flag bmc_committed=$flag"
            for (status in listOf(legacy, "$legacy repair=0 finished=1")) {
                assertTrue(pending.confirmed("A", status))
                assertFalse(pending.confirmed("B", status))
                assertFalse(pending.cleared(status))
                for (field in status.split(' ')) {
                    assertFalse(pending.confirmed("A", status.replace(field, "")))
                    assertFalse(pending.confirmed("A", status.replace(field, field + "9")))
                    assertFalse(pending.confirmed("A", "$status $field"))
                }
            }
            assertFalse(pending.confirmed("A", "$legacy repair=1 finished=1"))
            assertFalse(pending.confirmed("A", "$legacy repair=0 finished=0"))
            assertFalse(pending.confirmed("A", "$legacy unexpected=1"))
        }
    }

    @Test fun resetAfterBootReleasesPriorTransactionWithEitherFirmware() {
        val pending = PendingBoot("A", OtaAck(42, 3, 2000, 2000, 4, 3), "ota-reboot")
        val idle = "pending=0 requested=0 stage=0 state=0 session=0 ack=0 consumed=0 durable=0 " +
            "error=0 bmc_staged=0 bmc_committed=0"
        assertTrue(pending.cleared(idle))
        assertTrue(pending.cleared("$idle repair=0 finished=0"))
        assertFalse(pending.cleared(idle.replace("pending=0", "pending=1")))
        assertFalse(pending.cleared("state=0 pending=0"))
        assertFalse(pending.cleared(""))
    }
}
