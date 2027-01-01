package com.dreamspiral.android.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class AbilityInfo(
    val id: Int,
    val nameJa: String,
    val nameCn: String,
    val rank: String,
    val pool: Int,
    val battleWeight: Double,
    val itemWeight: Double,
    val chara: String?,
    val isUnique: Boolean,
    val effect: String,
    val effectCn: String
) {
    val rankDisplay: String
        get() = if (isUnique) "专属" else if (rank == "SSR") "SSR通用" else rank
}

data class WalkMapInfo(
    val label: String,
    val type: String,
    val lMain: Double,
    val lMainFrom: String,
    val nGates: Int,
    val nSymbols: Int,
    val nSymbolsOnPath: Int,
    val mainPath: List<String>
)

data class FieldTypeText(
    val type: String,
    val forkEventTexts: List<String>,
    val transitionText: String?
)

data class EncounterModel(
    val version: Int = 0,
    val confidence: String = "placeholder",
    val source: String = "",
    val uniformRange: Boolean = true,
    val ranges: Map<String, Pair<Double, Double>> = mapOf(
        "Normal" to (100.0 to 150.0),
        "Enchant" to (100.0 to 150.0),
        "Treasure" to (100.0 to 150.0),
        "Gold" to (100.0 to 150.0)
    ),
    val floorMinSupply: Map<String, Int?> = mapOf(
        "Gold" to 5,
        "MonsterHouse" to 3,
        "Boss" to 0
    ),
    val mhExitRule: String = "reroll",
    val overshootPerGate: Double = 0.0,
    val overshootEntry: Double = 0.0,
    val overshootEntryLayer: Double = 0.0
)

class GameData(context: Context) {
    val abilities = HashMap<Int, AbilityInfo>()
    val generalWeights = ArrayList<Pair<Int, Double>>()
    var genTotal: Double = 0.0
        private set
    val ownTotal: Double = 2.5
    val walkData = HashMap<String, WalkMapInfo>()
    val typeLSpan = HashMap<String, MutableList<Double>>()
    val masterIdToLabel = HashMap<Int, String>()
    val fieldTextCn = HashMap<String, FieldTypeText>()
    val fieldTextJa = HashMap<String, FieldTypeText>()
    var model: EncounterModel = EncounterModel()
        private set
    var isLoaded: Boolean = false
        private set
    val warnings = ArrayList<String>()

    private val assets = context.applicationContext.assets

    init {
        load()
    }

    private fun readAsset(fileName: String): String? = try {
        assets.open("data/$fileName").bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (_: Throwable) {
        null
    }

    private fun load() {
        val cnMap = HashMap<String, String>()
        readAsset("latent_ability_cn.json")?.let { text ->
            try {
                val obj = JSONObject(text)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k, "")
                    if (v.isNotEmpty()) cnMap[k] = v
                }
            } catch (e: Throwable) {
                warnings.add("latent_ability_cn.json: ${e.message}")
            }
        }

        val effCnMap = HashMap<String, String>()
        readAsset("latent_ability_effect_cn.json")?.let { text ->
            try {
                val obj = JSONObject(text)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k, "")
                    if (v.isNotEmpty()) effCnMap[k] = v
                }
            } catch (e: Throwable) {
                warnings.add("latent_ability_effect_cn.json: ${e.message}")
            }
        }

        val mapText = readAsset("latent_ability_map.json")
        if (mapText != null) {
            try {
                val obj = JSONObject(mapText)
                var total = 0.0
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    try {
                        val el = obj.optJSONObject(k) ?: continue
                        val id = if (el.has("id")) el.getInt("id") else k.toInt()
                        val nameJa = el.optString("name", "id$id")
                        val rank = el.optString("rank", "R")
                        val pool = el.optInt("pool", 0)
                        val bw = el.optDouble("battle_w", 0.0)
                        val iw = el.optDouble("item_w", 0.0)
                        val charaRaw = if (el.has("chara") && !el.isNull("chara")) el.optString("chara", "") else ""
                        val chara = charaRaw.trim().trimEnd('—', ' ').ifEmpty { null }
                        val unique = el.optBoolean("unique", false)
                        val eff = el.optString("effect", "")
                        val nameCn = cnMap[k].orEmpty()
                        val effCn = effCnMap[k].orEmpty()

                        abilities[id] = AbilityInfo(
                            id = id,
                            nameJa = nameJa,
                            nameCn = nameCn,
                            rank = rank,
                            pool = pool,
                            battleWeight = bw,
                            itemWeight = iw,
                            chara = chara,
                            isUnique = unique,
                            effect = eff,
                            effectCn = effCn
                        )
                        if (!unique) {
                            generalWeights.add(id to bw)
                            total += bw
                        }
                    } catch (e: Throwable) {
                        warnings.add("latent_ability_map.json[$k]: ${e.message}")
                    }
                }
                generalWeights.sortBy { it.first }
                genTotal = total
            } catch (e: Throwable) {
                warnings.add("latent_ability_map.json: ${e.message}")
            }
        } else {
            warnings.add("缺少 assets/data/latent_ability_map.json")
        }

        val walkText = readAsset("ee_walk_length.json")
        if (walkText != null) {
            try {
                val obj = JSONObject(walkText)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val el = obj.getJSONObject(k)
                    val type = el.optString("type", "")
                    val lMain = el.optDouble("L_main", 0.0)
                    val lFrom = el.optString("L_main_from", "main")
                    val mp = ArrayList<String>()
                    val mpArr = el.optJSONArray("main_path")
                    if (mpArr != null) {
                        for (i in 0 until mpArr.length()) {
                            mpArr.optString(i)?.let { mp.add(it) }
                        }
                    }
                    val nGates = if (el.has("n_gates")) el.optInt("n_gates", 0) else maxOf(0, mp.size - 1)
                    val nSym = el.optInt("n_symbols", 0)
                    val nSymPath = el.optInt("n_symbols_on_path", 0)

                    walkData[k] = WalkMapInfo(k, type, lMain, lFrom, nGates, nSym, nSymPath, mp)
                    if (type.isNotEmpty()) {
                        typeLSpan.getOrPut(type) { ArrayList() }.add(lMain)
                    }
                }
            } catch (e: Throwable) {
                warnings.add("ee_walk_length.json: ${e.message}")
            }
        } else {
            warnings.add("缺少 assets/data/ee_walk_length.json")
        }

        readAsset("expeditionMaps.json")?.let { text ->
            try {
                val items: JSONArray = if (text.trimStart().startsWith("{")) {
                    JSONObject(text).optJSONArray("Items") ?: JSONArray()
                } else {
                    JSONArray(text)
                }
                for (i in 0 until items.length()) {
                    val el = items.optJSONObject(i) ?: continue
                    val lbl = el.optString("label", "")
                    if (el.has("id") && lbl.isNotEmpty()) {
                        masterIdToLabel[el.getInt("id")] = lbl
                    }
                }
            } catch (e: Throwable) {
                warnings.add("expeditionMaps.json: ${e.message}")
            }
        }

        readAsset("expedition_field_type_cn.json")?.let { text ->
            try {
                val obj = JSONObject(text)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    fieldTextCn[k] = parseFieldTypeText(k, obj.getJSONObject(k))
                }
            } catch (e: Throwable) {
                warnings.add("expedition_field_type_cn.json: ${e.message}")
            }
        }

        readAsset("expeditionFieldTypes.json")?.let { text ->
            try {
                val items: JSONArray = if (text.trimStart().startsWith("{")) {
                    JSONObject(text).optJSONArray("Items") ?: JSONArray()
                } else {
                    JSONArray(text)
                }
                for (i in 0 until items.length()) {
                    val el = items.optJSONObject(i) ?: continue
                    val t = el.optString("type", "")
                    if (t.isNotEmpty()) fieldTextJa[t] = parseFieldTypeText(t, el)
                }
            } catch (e: Throwable) {
                warnings.add("expeditionFieldTypes.json: ${e.message}")
            }
        }

        readAsset("encounter_model.json")?.let { text ->
            try {
                val root = JSONObject(text)
                val ranges = HashMap<String, Pair<Double, Double>>()
                var uniform = true
                root.optJSONObject("range")?.let { rEl ->
                    if (rEl.has("_uniform")) uniform = rEl.optBoolean("_uniform", true)
                    val keys = rEl.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k.startsWith("_")) continue
                        val arr = rEl.optJSONArray(k)
                        if (arr != null && arr.length() >= 2) {
                            ranges[k] = arr.getDouble(0) to arr.getDouble(1)
                        }
                    }
                }
                val sup = HashMap<String, Int?>()
                root.optJSONObject("floor_min_supply")?.let { sEl ->
                    val keys = sEl.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k.startsWith("_")) continue
                        sup[k] = if (sEl.isNull(k)) null else sEl.optInt(k)
                    }
                }
                val oEl = root.optJSONObject("overshoot")
                model = EncounterModel(
                    version = root.optInt("version", 0),
                    confidence = root.optString("confidence", "placeholder"),
                    source = "assets/data/encounter_model.json",
                    uniformRange = uniform,
                    ranges = ranges.ifEmpty { EncounterModel().ranges },
                    floorMinSupply = sup.ifEmpty { EncounterModel().floorMinSupply },
                    mhExitRule = root.optString("mh_exit_rule", "reroll"),
                    overshootPerGate = oEl?.optDouble("per_gate", 0.0) ?: 0.0,
                    overshootEntry = oEl?.optDouble("entry", 0.0) ?: 0.0,
                    overshootEntryLayer = oEl?.optDouble("entry_layer", 0.0) ?: 0.0
                )
            } catch (e: Throwable) {
                warnings.add("encounter_model.json: ${e.message}")
            }
        }

        isLoaded = abilities.isNotEmpty() && walkData.isNotEmpty()
    }

    private fun parseFieldTypeText(type: String, el: JSONObject): FieldTypeText {
        val texts = ArrayList<String>()
        el.optJSONArray("forkEventTexts")?.let { arr ->
            for (i in 0 until arr.length()) texts.add(arr.optString(i, ""))
        }
        val tr = if (el.has("transitionText") && !el.isNull("transitionText")) el.optString("transitionText") else null
        return FieldTypeText(type, texts, tr)
    }

    fun nameJp(lid: Int?): String? = lid?.let { abilities[it]?.nameJa }
    fun nameCn(lid: Int?): String? = lid?.let { abilities[it]?.nameCn?.ifEmpty { null } }
    fun nameDisp(lid: Int?, lang: String): String? =
        if (lid == null) null else if (lang == "cn") nameCn(lid) ?: nameJp(lid) else nameJp(lid)

    fun namesAll(lid: Int?): List<String> {
        val list = ArrayList<String>(2)
        nameJp(lid)?.takeIf { it.isNotEmpty() }?.let { list.add(it) }
        nameCn(lid)?.takeIf { it.isNotEmpty() && it !in list }?.let { list.add(it) }
        return list
    }

    fun getTypeLSpan(type: String): Pair<Double, Double> {
        val list = typeLSpan[type]
        return if (!list.isNullOrEmpty()) (list.min() to list.max()) else (0.0 to 0.0)
    }

    fun walkL(label: String): Double = walkData[label]?.lMain ?: 0.0
    fun walkGates(label: String): Int = walkData[label]?.nGates ?: 0
    fun symbolsOf(label: String?): Pair<Int, Int> {
        val info = label?.let { walkData[it] } ?: return 0 to 0
        return info.nSymbolsOnPath to info.nSymbols
    }

    fun fieldEventText(type: String?, branchIdx: Int?, lang: String): String? {
        if (type.isNullOrEmpty()) return null
        val tbl = if (lang == "cn") fieldTextCn else fieldTextJa
        val rec = tbl[type] ?: return null
        if (branchIdx == null) return rec.transitionText
        return rec.forkEventTexts.getOrNull(branchIdx)
    }

    fun floorSupply(ftype: String, m: EncounterModel = model): Int? {
        val nt = normType(ftype)
        if (m.floorMinSupply.containsKey(nt)) return m.floorMinSupply[nt]
        if (nt == "RareEnemy" && m.floorMinSupply.containsKey("Gold")) return m.floorMinSupply["Gold"]
        return null
    }

    fun floorSupply(ftype: String, mapLabel: String?, m: EncounterModel = model): Int? {
        if (normType(ftype) == "MonsterHouse") {
            return if (!mapLabel.isNullOrEmpty()) walkData[mapLabel]?.nSymbols else null
        }
        return floorSupply(ftype, m)
    }

    companion object {
        fun normType(t: String): String = if (t == "Gold") "RareEnemy" else t

        fun mapTypeCn(type: String?): String = when (type) {
            "Normal" -> "普通图"
            "Treasure" -> "宝物图"
            "RareEnemy", "Gold" -> "金怪图"
            "Enchant" -> "附魔图"
            "MonsterHouse" -> "怪屋"
            "Boss" -> "BOSS"
            else -> type ?: "?"
        }
    }
}
