package io.github.jpzh.audio

/** 一段会增长的 ShortArray 缓冲。 */
internal class ShortBuf(initial: Int = 8192) {
    private var data = ShortArray(initial)
    var size = 0
        private set

    fun clear() {
        size = 0
    }

    fun append(src: ShortArray) = append(src, 0, src.size)

    fun append(src: ShortArray, from: Int, len: Int) {
        if (len <= 0) return
        if (size + len > data.size) {
            var cap = data.size
            while (cap < size + len) cap *= 2
            data = data.copyOf(cap)
        }
        System.arraycopy(src, from, data, size, len)
        size += len
    }

    fun toArray(): ShortArray = data.copyOf(size)

    /** 只保留最后 n 个采样，用于 VAD 预录。 */
    fun keepLast(n: Int) {
        if (size <= n) return
        System.arraycopy(data, size - n, data, 0, n)
        size = n
    }

    fun tail(n: Int): ShortArray {
        val k = minOf(n, size)
        return data.copyOfRange(size - k, size)
    }
}
