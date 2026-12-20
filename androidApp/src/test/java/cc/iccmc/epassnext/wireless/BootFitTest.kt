package cc.iccmc.epassnext.wireless

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertThrows
import org.junit.Test

private const val SLOT = 1 shl 20

/** Small, self-contained FIT fixtures for the protocol and release tests. */
private class TestTree {
    private val strings = ByteArrayOutputStream()
    private val structure = ByteArrayOutputStream()
    private val out = DataOutputStream(structure)

    private fun aligned(data: ByteArray) {
        out.write(data)
        while (out.size() % 4 != 0) out.write(0)
    }

    fun node(name: String, body: TestTree.() -> Unit) {
        out.writeInt(1)
        aligned((name + "\u0000").encodeToByteArray())
        body()
        out.writeInt(2)
    }

    fun prop(name: String, data: ByteArray) {
        out.writeInt(3)
        out.writeInt(data.size)
        out.writeInt(strings.size())
        strings.write((name + "\u0000").encodeToByteArray())
        aligned(data)
    }

    fun prop(name: String, value: String) = prop(name, (value + "\u0000").encodeToByteArray())
    fun prop(name: String, value: Int) = prop(name, ByteBuffer.allocate(4).putInt(value).array())

    fun build(body: TestTree.() -> Unit): ByteArray {
        node("", body)
        out.writeInt(9)
        val total = 56 + structure.size() + strings.size()
        return ByteBuffer.allocate(total).putInt(0xd00dfeed.toInt()).putInt(total)
            .putInt(56).putInt(56 + structure.size()).putInt(40).putInt(17).putInt(16).putInt(0)
            .putInt(strings.size()).putInt(structure.size()).putLong(0).putLong(0)
            .put(structure.toByteArray()).put(strings.toByteArray()).array()
    }
}

private fun fit(name: String, data: ByteArray, type: String, os: String? = null, address: Int = 0,
                badCrc: Boolean = false) = TestTree().build {
    if (name == "opensbi") prop("description", "ePass Next OpenSBI")
    node("images") {
        node(name) {
            prop("data", data)
            prop("type", type)
            prop("compression", if (os == "linux") "gzip" else "none")
            prop("arch", "riscv")
            if (os != null) {
                prop("os", os)
                prop("load", address)
                prop("entry", address)
            }
            node("hash") {
                prop("algo", "crc32")
                val crc = CRC32().apply { update(data) }.value.toInt()
                prop("value", if (badCrc) crc.inv() else crc)
            }
        }
    }
    if (name == "opensbi") node("configurations") { node("normal") { prop("firmware", "opensbi") } }
}

private fun dtFit(platform: String = "srgncity", chosen: Boolean = true, badCrc: Boolean = false): ByteArray {
    val board = TestTree().build {
        prop("srgn,platform", platform)
        if (chosen) node("chosen") { prop("bootargs", "init=/preinit") }
    }
    return fit("fdt-srgncity", board, "flat_dt", badCrc = badCrc)
}

private fun kernelFit(address: Int = 0x40200000, badCrc: Boolean = false): ByteArray {
    val linux = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).putLong(16, 64).putInt(56, 0x05435352)
    val gzip = ByteArrayOutputStream()
    GZIPOutputStream(gzip).use { it.write(linux.array()) }
    return fit("kernel", gzip.toByteArray(), "kernel", "linux", address, badCrc)
}

private fun combine(dt: ByteArray = dtFit(), kernel: ByteArray = kernelFit()) =
    ByteArray(SLOT + kernel.size) { -1 }.also { dt.copyInto(it); kernel.copyInto(it, SLOT) }

internal fun testBootFit() = combine()
internal fun testOpenSbiFit() = fit("opensbi", ByteArray(64), "firmware", "opensbi", 0x40000000)

class BootFitTest {
    private fun reject(data: ByteArray) {
        assertThrows(IllegalArgumentException::class.java) { OtaImage(OtaTarget.BOOT, data, ByteArray(32)) }
    }

    @Test fun completeBootAndStandaloneOpenSbiAreAcceptedOnlyForTheirTargets() {
        val boot = testBootFit()
        OtaImage(OtaTarget.BOOT, boot, ByteArray(32))
        OtaImage(OtaTarget.OPENSBI, testOpenSbiFit(), ByteArray(32))
        assertThrows(IllegalArgumentException::class.java) { OtaImage(OtaTarget.OPENSBI, boot, ByteArray(32)) }
        reject(testOpenSbiFit())
        reject(dtFit())
        reject(kernelFit())
        for (length in listOf(39, 40, SLOT, SLOT + 40, boot.size - 1)) reject(boot.copyOf(length))
    }

    @Test fun bothSlotsNeedTheirOwnImageNodesAndValidPayloads() {
        reject(combine(dt = testOpenSbiFit()))
        reject(combine(kernel = testOpenSbiFit()))
        reject(combine(dt = dtFit(platform = "testcity")))
        reject(combine(dt = dtFit(chosen = false)))
        reject(combine(dt = dtFit(badCrc = true)))
        reject(combine(kernel = kernelFit(address = 0x40000000)))
        reject(combine(kernel = kernelFit(badCrc = true)))
        reject(combine(kernel = fit("kernel", ByteArray(64), "kernel", "linux", 0x40200000)))
    }

    @Test fun malformedHeaderOrStructureCannotEscapeItsSlot() {
        val boot = testBootFit()
        fun corrupt(offset: Int, value: Int) = reject(boot.copyOf().also { ByteBuffer.wrap(it).putInt(offset, value) })
        corrupt(4, SLOT + 1)
        corrupt(SLOT + 4, boot.size - SLOT - 1)
        for (base in listOf(0, SLOT)) {
            for (field in listOf(0, 4, 8, 12, 16, 32, 36)) corrupt(base + field, Int.MAX_VALUE)
            corrupt(base + 56, 9) // FDT_END instead of the root node
            val data = base + if (base == 0) 96 else 88 // First FDT_PROP in the synthetic image
            corrupt(data + 4, Int.MAX_VALUE)
            corrupt(data + 8, -1)
            val strings = ByteBuffer.wrap(boot).getInt(base + 12)
            corrupt(base + strings - 4, 1) // Missing FDT_END
        }
    }
}
