package cc.iccmc.epassnext.wireless

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class FirmwareOwnershipTest {
    private val last = OtaAck(4_000_000_000L, 3, 2000, 2000, 4, 3)
    private val bmc = PendingBoot("A", last, "ota-reboot")
    private val idle = "pending=0 requested=0 stage=0 state=0 session=0 ack=0 consumed=0 durable=0 " +
        "error=0 bmc_staged=0 bmc_committed=0"
    private fun receipt(stage: Int = 3, flag: Int = 1) =
        "pending=0 requested=0 stage=$stage state=4 session=4000000000 ack=3 consumed=2000 " +
            "durable=2000 error=0 bmc_staged=$flag bmc_committed=$flag"

    @Test fun matchingLegacyAndCurrentReceiptsRequireTheEntireEndAck() {
        for ((stage, flag) in listOf(2 to 0, 2 to 1, 3 to 1)) {
            val boot = PendingBoot("A", last.copy(stage = stage), if (flag == 1) "ota-reboot" else "boot")
            val legacy = receipt(stage, flag)
            for (status in listOf(legacy, "$legacy repair=0 finished=1", "$legacy repair=0 finished=1 guard_error=0")) {
                assertTrue(boot.confirmed("A", status))
                assertFalse(boot.confirmed("B", status))
                assertFalse(boot.cleared(status))
                for (field in status.split(' ')) {
                    if (field != "guard_error=0") assertFalse(boot.confirmed("A", status.replace(field, "")))
                    assertFalse(boot.confirmed("A", status.replace(field, field + "9")))
                    assertFalse(boot.confirmed("A", "$status $field"))
                }
            }
            for (suffix in listOf("finished=0 repair=0", "finished=1 repair=1", "guard_error=0",
                "finished=1 repair=0 guard_error=1", "unexpected=1")) {
                assertFalse(boot.confirmed("A", "$legacy $suffix"))
            }
        }
    }

    @Test fun reconnectAndStartValidateCurrentPeerEachTime() = runBlocking {
        val boots = FirmwareBoots()
        boots.committed(bmc, connected = true)
        assertEquals("ota-reboot", boots.command("A"))
        boots.disconnect()
        assertNull(boots.command("A"))
        assertFalse(boots.refresh("B", { true }) { error("other device queried") })
        val sent = mutableListOf<String>()
        val send: suspend (String) -> String = { sent.add(it); receipt() }
        assertTrue(boots.refresh("A", { true }, send))
        assertNull(boots.command("B"))
        assertTrue(runCatching { boots.start("B", { true }, send) }.isFailure)
        assertTrue(boots.start("A", { true }, send))
        assertEquals(listOf("ota-status", "ota-status", "ota-reboot"), sent)
        assertFalse(boots.waiting("A"))
        assertTrue(runCatching { boots.start("A", { true }, send) }.isFailure)
    }

    @Test fun lostConnectionOrInvalidStateCannotSendBootOrDiscardTheRecord() = runBlocking {
        val boots = FirmwareBoots()
        boots.committed(bmc, connected = false)
        assertNull(boots.command("A"))
        for (status in listOf("", "finished=0", receipt().replace("ack=3", "ack=2"),
            "${receipt()} repair=0 finished=0", idle.replace("pending=0", "pending=1"))) {
            assertTrue(boots.refresh("A", { true }) { receipt() })
            val sent = mutableListOf<String>()
            assertTrue(runCatching { boots.start("A", { true }) { sent.add(it); status } }.isFailure)
            assertEquals(listOf("ota-status"), sent)
            assertNull(boots.command("A"))
            assertTrue(boots.waiting("A"))
        }
        var connected = true
        assertTrue(runCatching { boots.refresh("A", { connected }) { connected = false; receipt() } }.isFailure)
        assertNull(boots.command("A"))
        assertTrue(boots.waiting("A"))
    }

    @Test fun rejectedRetryLeavesBootIntactAndDoesNotBlockAnotherDevice() = runBlocking {
        val boots = FirmwareBoots()
        boots.committed(bmc, connected = true)
        repeat(3) {
            val e = assertThrows(IllegalStateException::class.java) { boots.requireWritable("A") }
            assertTrue(e.message!!.contains("已有待启动的固件"))
            assertEquals("ota-reboot", boots.command("A"))
            boots.requireWritable("B")
        }
        val sent = mutableListOf<String>()
        assertTrue(boots.start("A", { true }) { sent.add(it); receipt() })
        assertEquals(listOf("ota-status", "ota-reboot"), sent)
        boots.requireWritable("A")
    }

    @Test fun failedQueryBlocksRewritesUntilConfirmedOrFullyReset() = runBlocking {
        val boots = FirmwareBoots()
        boots.committed(bmc, connected = true)
        assertTrue(runCatching { boots.refresh("A", { true }) { throw IOException("unavailable") } }.isFailure)
        assertNull(boots.command("A"))
        assertThrows(IllegalStateException::class.java) { boots.requireWritable("A") }
        assertTrue(boots.refresh("A", { true }) { receipt() })
        assertEquals("ota-reboot", boots.command("A"))
        assertThrows(IllegalStateException::class.java) { boots.requireWritable("A") }
        assertFalse(boots.refresh("A", { true }) { "$idle repair=0 finished=0 guard_error=0" })
        assertNull(boots.command("A"))
        boots.requireWritable("A")
    }

    @Test fun lostStartReplyRequiresRecheckAndOnlyFullIdleReleasesRecord() = runBlocking {
        for (reset in listOf(idle, "$idle repair=0 finished=0", "$idle repair=0 finished=0 guard_error=0")) {
            val boots = FirmwareBoots()
            boots.committed(bmc, connected = true)
            assertFalse(boots.start("A", { true }) {
                if (it == "ota-status") receipt() else throw IOException("lost reply")
            })
            assertNull(boots.command("A"))
            assertTrue(boots.waiting("A"))
            assertFalse(boots.refresh("A", { true }) { reset })
            assertFalse(boots.waiting("A"))
        }
    }
}
