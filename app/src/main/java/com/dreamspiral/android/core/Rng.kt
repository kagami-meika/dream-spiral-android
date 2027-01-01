package com.dreamspiral.android.core

data class RngState(val x: UInt, val y: UInt, val z: UInt, val w: UInt) {
    fun fwd(): RngState {
        val t = x xor (x shl 11)
        val nw = w xor (w shr 19) xor t xor (t shr 8)
        return RngState(y, z, w, nw)
    }

    override fun toString(): String = "($x, $y, $z, $w)"

    companion object {
        private val STEP_10000: UInt = (0xFFFFFFFEu / 10000u) + 1u
        private val STEP_23: UInt = (0xFFFFFFFEu / 23u) + 1u
        private val STEP_32: UInt = (0xFFFFFFFEu / 32u) + 1u

        fun range(wi: UInt, min: Int, max: Int): Int {
            val r = (max - min).toUInt()
            if (r <= 1u) return min
            val step = (0xFFFFFFFEu / r) + 1u
            return min + minOf(((wi - 1u) / step).toInt(), r.toInt() - 1)
        }

        fun range10000(wi: UInt): Int = ((wi - 1u) / STEP_10000).toInt()
        fun range23(wi: UInt): Int = ((wi - 1u) / STEP_23).toInt()
        fun range32(wi: UInt): Int = ((wi - 1u) / STEP_32).toInt()
    }
}
