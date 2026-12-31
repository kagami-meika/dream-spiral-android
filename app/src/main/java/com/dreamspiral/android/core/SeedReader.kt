package com.dreamspiral.android.core

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

object SeedReader {
    const val FILENAME_MAGIC = 492
    val FILE_DATA_MAGICS = intArrayOf(235, 142)

    fun lcgDecrypt(data: ByteArray, init: Int): ByteArray {
        var last = 0
        var t = init.toUInt()
        val res = ByteArray(data.size)
        for (i in data.indices) {
            val b = data[i].toInt() and 0xFF
            res[i] = ((t.toInt() xor last xor b) and 0xFF).toByte()
            last = b
            t = 22695477u * t + 1u
        }
        return res
    }

    fun decryptJson(raw: ByteArray): Any {
        if (raw.isEmpty()) throw IllegalArgumentException("存档文件为空")
        val firstGuess = ('['.code xor (raw[0].toInt() and 0xFF)) and 0xFF
        val magics = intArrayOf(firstGuess, FILE_DATA_MAGICS[0], FILE_DATA_MAGICS[1])
        for (magic in magics) {
            try {
                val dec = lcgDecrypt(raw, magic).toString(Charsets.UTF_8).trim()
                if (dec.startsWith("[") || dec.startsWith("{")) {
                    return JSONTokener(dec).nextValue()
                }
            } catch (_: Throwable) {
            }
        }
        throw IllegalArgumentException("全部 magic 解密失败，文件可能损坏或正在写入")
    }

    fun extractStream(root: Any, lotteryType: Int): JSONObject? {
        val arr = root as? JSONArray ?: return null
        for (i in 0 until arr.length()) {
            val it = arr.optJSONObject(i) ?: continue
            if (it.has("_lotteryType") && it.optInt("_lotteryType", -1) == lotteryType) {
                return it
            }
        }
        return null
    }

    fun readUInt(obj: JSONObject, prop: String): UInt {
        if (!obj.has(prop) || obj.isNull(prop)) return 0u
        val v = obj.optLong(prop, 0L)
        return v.toUInt()
    }
}
