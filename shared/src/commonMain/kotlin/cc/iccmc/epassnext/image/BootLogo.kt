package cc.iccmc.epassnext.image

class BootLogo(val palette: IntArray, val indices: ByteArray) {
    init {
        require(palette.size in 1..256 && indices.size == WIDTH * HEIGHT)
    }

    fun scanout(): ByteArray {
        val raw = ByteArray(1024 + indices.size)
        repeat(256) { i ->
            val argb = palette.getOrElse(i) { 0 }
            raw[i * 4] = argb.toByte()
            raw[i * 4 + 1] = (argb ushr 8).toByte()
            raw[i * 4 + 2] = (argb ushr 16).toByte()
            raw[i * 4 + 3] = 0xff.toByte()
        }
        indices.copyInto(raw, 1024)
        return raw
    }

    companion object {
        const val WIDTH = 480
        const val HEIGHT = 480
        const val LIMIT = 65536

        fun index(pixels: IntArray, colors: Int, block: Int = 1): BootLogo {
            require(block > 0 && WIDTH % block == 0 && HEIGHT % block == 0)
            val sampleWidth = WIDTH / block
            require(pixels.size == sampleWidth * (HEIGHT / block) && colors in 1..256)
            val exact = linkedMapOf<Int, Int>()
            val indices = ByteArray(pixels.size)
            fun scanout(palette: IntArray): BootLogo {
                val expanded = if (block == 1) indices else ByteArray(WIDTH * HEIGHT) { i ->
                    indices[(i / WIDTH / block) * sampleWidth + (i % WIDTH / block)]
                }
                return BootLogo(palette, expanded)
            }
            for (i in pixels.indices) {
                val index = exact.getOrPut(pixels[i]) { exact.size }
                if (index == colors) break
                indices[i] = index.toByte()
            }
            if (exact.size <= colors) return scanout(exact.keys.toIntArray())

            val counts = IntArray(32768)
            val red = IntArray(counts.size)
            val green = IntArray(counts.size)
            val blue = IntArray(counts.size)
            for (p in pixels) {
                val id = bin(p)
                counts[id]++
                red[id] += (p ushr 16) and 255
                green[id] += (p ushr 8) and 255
                blue[id] += p and 255
            }
            val boxes = mutableListOf(Box(counts.indices.filter { counts[it] > 0 }, counts))
            while (boxes.size < colors) {
                val candidate = boxes.indices.maxBy { boxes[it].priority }
                val box = boxes[candidate]
                if (box.bins.size == 1) break
                val sorted = box.bins.sortedBy { (it ushr box.shift) and 31 }
                var weight = 0
                var pivot = 0
                do { weight += counts[sorted[pivot++]] }
                while (weight < box.weight / 2 && pivot < sorted.lastIndex)
                boxes[candidate] = Box(sorted.subList(0, pivot), counts)
                boxes += Box(sorted.subList(pivot, sorted.size), counts)
            }
            val mapping = ByteArray(counts.size)
            val palette = IntArray(boxes.size)
            boxes.forEachIndexed { index, box ->
                box.bins.forEach { mapping[it] = index.toByte() }
                val r = box.bins.sumOf { red[it] } / box.weight
                val g = box.bins.sumOf { green[it] } / box.weight
                val b = box.bins.sumOf { blue[it] } / box.weight
                palette[index] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
            for (i in pixels.indices) indices[i] = mapping[bin(pixels[i])]
            return scanout(palette)
        }

        private fun bin(p: Int) =
            (((p ushr 19) and 31) shl 10) or (((p ushr 11) and 31) shl 5) or ((p ushr 3) and 31)
    }

    private class Box(val bins: List<Int>, counts: IntArray) {
        val weight = bins.sumOf { counts[it] }
        private val spans = listOf(10, 5, 0).map { channel ->
            val hi = bins.maxOf { (it ushr channel) and 31 }
            val lo = bins.minOf { (it ushr channel) and 31 }
            channel to hi - lo
        }
        private val widest = spans.maxBy { it.second }
        val shift = widest.first
        val priority = weight.toLong() * widest.second
    }
}
