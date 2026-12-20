package cc.iccmc.epassnext.wireless

// post-image.sh places the DT FIT in a fixed slot. srgnboot reads a second FIT at this offset.
private const val KERNEL_OFFSET = 1 shl 20
private const val KERNEL_ADDRESS = 0x40200000

private fun requireBoot(valid: Boolean) {
    require(valid) { "请选择完整的 boot.itb，需包含 srgncity 设备树和 Linux 内核" }
}

private fun ByteArray.be32(pos: Int): Int {
    var value = 0
    for (i in pos until pos + 4) value = (value shl 8) or (this[i].toInt() and 255)
    return value
}

private class FdtSlice(val bytes: ByteArray, val start: Int, val length: Int) {
    fun matches(text: String) = length == text.length + 1 && bytes[start + length - 1] == 0.toByte() &&
        bytes.decodeToString(start, start + length - 1) == text

    fun address(value: Int) = (length == 4 || (length == 8 && bytes.be32(start) == 0)) &&
        bytes.be32(start + length - 4) == value
}

/** Walk the FDT v17 structure, retaining only the requested inline properties, without copying payloads. */
private fun FdtSlice.readTree(wanted: Map<String, List<String>>, padded: Boolean = false): Map<String, FdtSlice> {
    requireBoot(length >= 40 && bytes.be32(start) == 0xd00dfeed.toInt())
    val total = bytes.be32(start + 4)
    val structure = bytes.be32(start + 8)
    val strings = bytes.be32(start + 12)
    var reserve = bytes.be32(start + 16)
    val stringsSize = bytes.be32(start + 32)
    val structureSize = bytes.be32(start + 36)
    requireBoot(total in 40..length && (padded || total == length))
    requireBoot(bytes.be32(start + 20) >= 17 && bytes.be32(start + 24) in 1..17)
    // Check relative offsets before adding them to the image base. Blocks must not overlap.
    requireBoot(reserve in 40..total && reserve % 8 == 0 && structure in reserve..total && structure % 4 == 0)
    requireBoot(strings in structure..total && structureSize in 0..strings - structure && stringsSize in 0..total - strings)
    while (true) {
        requireBoot(reserve <= structure - 16)
        if ((0 until 16).all { bytes[start + reserve + it] == 0.toByte() }) break
        reserve += 16
    }

    var pos = start + structure
    val end = pos + structureSize
    fun word(): Int {
        requireBoot(pos <= end - 4)
        val value = bytes.be32(pos)
        pos += 4
        return value
    }
    fun name(at: Int, limit: Int): String {
        var next = at
        while (next < limit && bytes[next] != 0.toByte()) {
            requireBoot(next - at < 255 && bytes[next].toInt() in 33..126)
            next++
        }
        requireBoot(next < limit)
        return bytes.decodeToString(at, next)
    }

    // A null path skips an unrelated subtree. Still check its bounds and nesting.
    val stack = mutableListOf<String?>()
    val seen = mutableSetOf<String>()
    val result = mutableMapOf<String, FdtSlice>()
    var propertiesAllowed = false
    while (true) {
        when (word()) {
            1 -> { // FDT_BEGIN_NODE
                val node = name(pos, end)
                requireBoot(stack.size < 64 && node.isEmpty() == stack.isEmpty() && '/' !in node)
                pos += (node.length + 4) and -4
                // libfdt matches a bare node name even if the node carries a unit address.
                val path = if (stack.isEmpty()) "" else stack.last()?.let { "$it/${node.substringBefore('@')}" }
                val selected = path?.takeIf { it in wanted }
                if (selected != null) requireBoot(seen.add(selected))
                stack.add(selected)
                propertiesAllowed = true
            }
            2 -> { // FDT_END_NODE
                requireBoot(stack.isNotEmpty())
                stack.removeAt(stack.lastIndex)
                propertiesAllowed = false
            }
            3 -> { // FDT_PROP
                val size = word()
                val offset = word()
                requireBoot(propertiesAllowed && size in 0..end - pos && offset in 0 until stringsSize)
                val key = name(start + strings + offset, start + strings + stringsSize)
                val path = stack.last()
                if (path != null && key in wanted.getValue(path)) {
                    requireBoot(result.put("$path/$key", FdtSlice(bytes, pos, size)) == null)
                }
                pos += (size + 3) and -4
            }
            4 -> requireBoot(stack.isNotEmpty()) // FDT_NOP
            9 -> { // FDT_END
                requireBoot(pos == end && stack.isEmpty() && seen.size == wanted.size &&
                    result.size == wanted.values.sumOf { it.size })
                return result
            }
            else -> requireBoot(false)
        }
    }
}

private fun FdtSlice.image(node: String, properties: Map<String, String>, kernel: Boolean): FdtSlice {
    val path = "/images/$node"
    val addresses = if (kernel) listOf("load", "entry") else emptyList()
    val fields = readTree(mapOf(
        "" to emptyList(), "/images" to emptyList(), path to properties.keys.toList() + addresses + "data",
        "$path/hash" to listOf("algo", "value"),
    ), padded = !kernel)
    for ((name, text) in properties) requireBoot(fields.getValue("$path/$name").matches(text))
    for (name in addresses) requireBoot(fields.getValue("$path/$name").address(KERNEL_ADDRESS))
    val data = fields.getValue("$path/data")
    val crc = fields.getValue("$path/hash/value")
    requireBoot(data.length > 0 && fields.getValue("$path/hash/algo").matches("crc32") &&
        crc.length == 4 && bytes.be32(crc.start) == bytes.otaCrc32(data.start, data.length))
    return data
}

internal fun validateBootFit(bytes: ByteArray) {
    requireBoot(bytes.size >= KERNEL_OFFSET + 40)
    val dtb = FdtSlice(bytes, 0, KERNEL_OFFSET).image("fdt-srgncity",
        mapOf("type" to "flat_dt", "compression" to "none"), kernel = false)
    val board = dtb.readTree(mapOf("" to listOf("srgn,platform"), "/chosen" to listOf("bootargs")))
    requireBoot(board.getValue("/srgn,platform").matches("srgncity"))
    val args = board.getValue("/chosen/bootargs")
    requireBoot(args.length >= 2 && bytes[args.start + args.length - 1] == 0.toByte())

    val linux = FdtSlice(bytes, KERNEL_OFFSET, bytes.size - KERNEL_OFFSET).image("kernel",
        mapOf("type" to "kernel", "arch" to "riscv", "os" to "linux", "compression" to "gzip"), kernel = true)
    requireBoot(linux.length >= 18 && bytes.le(linux.start, 3) == 0x088b1fL)
}
