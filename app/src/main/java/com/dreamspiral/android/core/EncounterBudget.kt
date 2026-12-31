package com.dreamspiral.android.core

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

data class PartBudgetInfo(
    val dMin: Double = 0.0,
    val dFree: Double = 0.0,
    val dGeo: Double = 0.0,
    val nGates: Int = 0,
    val nLayers: Int = 0,
    val nEntryLayers: Int = 0,
    val a: Double = 100.0,
    val b: Double = 150.0,
    val pMin: Int = 0,
    val pFree: Int = 0,
    val forcedSymbols: Int = 0,
    val supplyMax: Int? = null
)

data class SegmentBudgetResult(
    val pre: PartBudgetInfo = PartBudgetInfo(),
    val post: PartBudgetInfo? = null,
    val forkFloors: List<Int> = emptyList(),
    val modelConfidence: String = "placeholder"
) {
    fun detourHint(p: Int?, q: Int?): Double {
        var extra = 0.0
        if (p != null && p > pre.pMin) extra += (p - pre.pMin) * (pre.a + pre.b) / 2.0
        if (post != null && q != null && q > post.pMin) extra += (q - post.pMin) * (post.a + post.b) / 2.0
        return round(extra * 10.0) / 10.0
    }
}

class EncounterBudget(private val data: GameData) {
    companion object {
        val DARK_TYPES = setOf("Normal", "Enchant", "Treasure", "RareEnemy", "Gold")

        fun rangeParams(model: EncounterModel, types: Iterable<String>): Pair<Double, Double> {
            val rng = model.ranges
            if (model.uniformRange || !rng.containsKey("Normal")) {
                return rng["Normal"] ?: (100.0 to 150.0)
            }
            var aEff: Double? = null
            var bEff: Double? = null
            for (t in types) {
                val ab = rng[t] ?: continue
                aEff = if (aEff != null) min(aEff, ab.first) else ab.first
                bEff = if (bEff != null) max(bEff, ab.second) else ab.second
            }
            return (aEff ?: 100.0) to (bEff ?: 150.0)
        }

        fun splitParts(chain: SegmentChain): Pair<List<FloorInfo>, List<FloorInfo>> {
            if (chain.kind == "exit_only") return chain.floors.toList() to emptyList()
            val idx = chain.floors.indexOfFirst { it.type == "Boss" }
            return if (idx >= 0) {
                chain.floors.subList(0, idx).toList() to chain.floors.subList(idx + 1, chain.floors.size).toList()
            } else {
                chain.floors.toList() to emptyList()
            }
        }
    }

    fun computePartBudget(floors: List<FloorInfo>, model: EncounterModel): PartBudgetInfo {
        var dGeo = 0.0
        val seen = HashSet<String>()
        var gates = 0
        var nLayers = 0
        var nEntry = 0
        for (f in floors) {
            if (f.type in DARK_TYPES) {
                dGeo += f.l
                gates += f.nGates
                seen.add(f.type)
                nLayers++
                if (f.isEntry) nEntry++
            }
        }
        val dSum = dGeo + gates * model.overshootPerGate + nLayers * model.overshootEntry + nEntry * model.overshootEntryLayer
        val (aEff, bEff) = rangeParams(model, seen)
        val pMin = if (aEff > 0.0) floor(dSum / aEff).toInt() else 0
        val pFree = if (bEff > 0.0) floor(dSum / bEff).toInt() else 0

        var hasUnlimited = false
        var supSum = 0
        for (f in floors) {
            val s = if (f.type == "MonsterHouse") data.walkData[f.map]?.nSymbols else data.floorSupply(f.type, model)
            if (s == null) {
                hasUnlimited = true
                break
            }
            supSum += s
        }
        val supplyMax = if (hasUnlimited) null else supSum
        val rSum = round(dSum * 10.0) / 10.0
        return PartBudgetInfo(
            dMin = rSum,
            dFree = rSum,
            dGeo = round(dGeo * 10.0) / 10.0,
            nGates = gates,
            nLayers = nLayers,
            nEntryLayers = nEntry,
            a = aEff,
            b = bEff,
            pMin = max(0, pMin),
            pFree = pFree,
            forcedSymbols = 0,
            supplyMax = supplyMax
        )
    }

    fun computeSegmentBudget(chain: SegmentChain, model: EncounterModel = data.model): SegmentBudgetResult {
        val (pre, post) = splitParts(chain)
        val forks = (pre + post).filter { it.isFork }.map { it.floor }
        val pb = computePartBudget(pre, model)
        val qb = if (post.isNotEmpty()) computePartBudget(post, model) else null
        return SegmentBudgetResult(pb, qb, forks, model.confidence)
    }
}
