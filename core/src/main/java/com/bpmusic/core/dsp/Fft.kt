package com.bpmusic.core.dsp

/** Minimal in-place iterative radix-2 FFT. Size must be a power of two. */
object Fft {
    fun magnitudes(input: FloatArray, window: FloatArray): FloatArray {
        val n = input.size
        val re = FloatArray(n)
        val im = FloatArray(n)
        for (i in 0 until n) re[i] = input[i] * window[i]

        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val ang = -2.0 * Math.PI / len
            val wr = Math.cos(ang).toFloat()
            val wi = Math.sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var curR = 1f
                var curI = 0f
                for (k in 0 until len / 2) {
                    val uR = re[i + k]
                    val uI = im[i + k]
                    val vR = re[i + k + len / 2] * curR - im[i + k + len / 2] * curI
                    val vI = re[i + k + len / 2] * curI + im[i + k + len / 2] * curR
                    re[i + k] = uR + vR
                    im[i + k] = uI + vI
                    re[i + k + len / 2] = uR - vR
                    im[i + k + len / 2] = uI - vI
                    val nextR = curR * wr - curI * wi
                    curI = curR * wi + curI * wr
                    curR = nextR
                }
                i += len
            }
            len = len shl 1
        }

        val bins = n / 2
        val out = FloatArray(bins)
        for (k in 0 until bins) {
            out[k] = Math.sqrt((re[k] * re[k] + im[k] * im[k]).toDouble()).toFloat()
        }
        return out
    }

    fun hann(n: Int): FloatArray = FloatArray(n) { i ->
        (0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / (n - 1))).toFloat()
    }
}
