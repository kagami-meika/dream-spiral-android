package com.dreamspiral.android.core

import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

data class FilterItem(val kind: String, val word: String, val ptIdx: Int?, val displayText: String)
data class SegSpec(val p: Int, val q: Int, val m: Int)
data class RawHit(val segIdx: Int, val tag: String, val battle: Int, val pos: Int, val jpos: Int, val v: Int, val gv: Int, val fv: Int?)
data class CandidatePoint(val jpos: Int, val v: Int, val gv: Int, val nameJa: String, val lid: Int?, val isSsr: Boolean)
data class SwallowedPoint(val jpos: Int, val nameJa: String, val lid: Int?)

data class SegmentMapMeta(
    val kind: String = "boss",
    val p: Int = 0,
    val q: Int = 0,
    val m: Int = 1,
    val exitFloor: Int? = null,
    val pMin: Int = 0,
    val pFree: Int = 0,
    val pMinQ: Int? = null,
    val pFreeQ: Int? = null,
    val detour: Double = 0.0,
    val sSym: Int = 0,
    val sSymPre: Int = 0,
    val sSymPost: Int = 0,
    val forkChoices: Map<Int, Int> = emptyMap(),
    val floors: List<FloorInfo> = emptyList()
)

data class AutoPlanRecord(
    val cost: Int,
    val fields: Int,
    val segs: List<SegSpec>,
    val endIdx: Int,
    val hits: List<RawHit>,
    val mapMeta: List<SegmentMapMeta> = emptyList(),
    val swallowed: Boolean = false,
    val swallowedPts: List<SwallowedPoint> = emptyList(),
    val fmatch: Int = 0,
    val fwOk: List<Pair<String, Boolean>> = emptyList()
)

data class AutoRouteResult(
    val ok: Boolean,
    val msg: String? = null,
    val cost: Int = 0,
    val fields: Int = 0,
    val segs: List<SegSpec> = emptyList(),
    val endIdx: Int = 0,
    val hits: List<RawHit> = emptyList(),
    val mapMeta: List<SegmentMapMeta> = emptyList(),
    val plans: List<AutoPlanRecord> = emptyList(),
    val optimal: Boolean = false,
    val pops: Int = 0,
    val modelConfidence: String = "placeholder",
    val gated: Boolean = false,
    val anchorIdx18: Int = 0,
    val anchorIdx14: Int = 0,
    val anchorFloor: Int = 0,
    val anchorMap: String? = null,
    val elapsedSeconds: Double = 0.0,
    val cancelled: Boolean = false
)

data class FloorBattleRow(
    val floor: Int, val map: String, val type: String,
    val kLo: Int, val kExp: Int, val kHi: Int,
    val preLo: Int, val preExp: Int, val preHi: Int,
    val cumLo: Int, val cumExp: Int, val cumHi: Int
)

data class FloorBattlePlan(
    val rows: List<FloorBattleRow>,
    val cLo: Int, val cExp: Int, val cHi: Int,
    val topupFloor: Int?, val topupN: Int
)

class RouteEngine(private val data: GameData) {
    companion object {
        private val DARK_TYPES = setOf("Normal", "Treasure", "RareEnemy", "Enchant")

        fun famRange(gv: Int): Int = if (gv >= 9500) 32 else 23

        fun parseFilterItems(filterWords: String?): List<FilterItem> {
            val items = ArrayList<FilterItem>()
            if (filterWords.isNullOrBlank()) return items
            val raw = filterWords.replace('，', ',').split(',').map { it.trim() }.filter { it.isNotEmpty() }
            for (it in raw) {
                val at = it.lastIndexOf('@')
                if (at >= 0) {
                    val word = it.substring(0, at).trim()
                    val pt = it.substring(at + 1).trim().toIntOrNull()
                    if (pt != null) {
                        val kind = if (word.isEmpty()) "pt" else "both"
                        val disp = if (kind == "both") "$word@$pt" else pt.toString()
                        items.add(FilterItem(kind, word, pt, disp))
                        continue
                    }
                }
                val onlyPt = it.toIntOrNull()
                if (onlyPt != null) {
                    items.add(FilterItem("pt", "", onlyPt, onlyPt.toString()))
                    continue
                }
                items.add(FilterItem("name", it, null, it))
            }
            return items
        }

        fun parseQuotaItems(quotaSpec: String?): List<Pair<FilterItem, Int>> {
            val res = ArrayList<Pair<FilterItem, Int>>()
            if (quotaSpec.isNullOrBlank()) return res
            val parts = quotaSpec.replace('，', ',').replace('；', ';').split(',', ';')
            for (raw in parts) {
                if (res.size >= 16) break
                val s = raw.trim()
                if (s.isEmpty()) continue
                var wordPart = s
                var req = 1
                val sep = s.lastIndexOfAny(charArrayOf(':', '：', '=', '*', '×'))
                if (sep > 0 && sep < s.length - 1) {
                    val parsed = s.substring(sep + 1).trim().toIntOrNull()
                    if (parsed != null && parsed > 0) {
                        wordPart = s.substring(0, sep).trim()
                        req = parsed.coerceIn(1, 15)
                    }
                }
                val parsedItems = parseFilterItems(wordPart)
                if (parsedItems.isNotEmpty()) res.add(parsedItems[0] to req)
            }
            return res
        }

        private fun packQuotaTarget(reqs: IntArray): Long {
            var t = 0L
            for (k in reqs.indices) t = t or ((reqs[k].toLong() and 0xFL) shl (k * 4))
            return t
        }

        private fun addQuotaMask(cur0: Long, mk: Int, reqs: IntArray): Long {
            var cur = cur0
            var m = mk
            while (m != 0) {
                val k = Integer.numberOfTrailingZeros(m)
                m = m and (m - 1)
                val shift = k * 4
                val c = ((cur ushr shift) and 0xFL).toInt()
                if (c < reqs[k]) cur += (1L shl shift)
            }
            return cur
        }

        private fun mergeQuota(a: Long, b: Long, reqs: IntArray): Long {
            var res = 0L
            for (k in reqs.indices) {
                val shift = k * 4
                var sum = (((a ushr shift) and 0xFL) + ((b ushr shift) and 0xFL)).toInt()
                if (sum > reqs[k]) sum = reqs[k]
                res = res or (sum.toLong() shl shift)
            }
            return res
        }

        private fun quotaDominates(a: Long, b: Long, qCount: Int): Boolean {
            for (k in 0 until qCount) {
                val shift = k * 4
                if (((a ushr shift) and 0xFL) < ((b ushr shift) and 0xFL)) return false
            }
            return true
        }

        private fun bisectRight(sorted: IntArray, value: Int): Int {
            var lo = 0
            var hi = sorted.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (sorted[mid] <= value) lo = mid + 1 else hi = mid
            }
            return lo
        }
    }

    private val mp = MapPredictor(data)
    private val eb = EncounterBudget(data)
    private val ownThreshold: Int = run {
        val gen = data.genTotal
        val own = data.ownTotal
        var thr = 10001
        for (g in 0..10000) {
            if ((g / 10000.0) * (gen + own) >= gen) {
                thr = g
                break
            }
        }
        thr
    }

    fun isOwn(gv: Int): Boolean = gv >= ownThreshold

    data class ResolvedDrop(val lid: Int?, val name: String, val rank: String, val rk2: String)

    fun resolve(gv: Int, fv: Int?, lang: String): ResolvedDrop {
        if (fv == null) return ResolvedDrop(null, "专属", "SSR专属", "SSR专属")
        val lid: Int?
        val rank: String
        when {
            gv < 8800 -> { lid = 331000000 + fv + 1; rank = "R" }
            gv < 9500 -> { lid = 331000100 + fv + 1; rank = "SR" }
            gv < 9750 -> { lid = 331000200 + fv + 1; rank = "SSR通用" }
            else -> { lid = null; rank = "SSR专属" }
        }
        val info = lid?.let { data.abilities[it] }
        if (info != null) {
            val disp = data.nameDisp(info.id, lang) ?: info.nameJa
            return ResolvedDrop(info.id, disp, info.rank, rank)
        }
        if (rank == "SSR专属") return ResolvedDrop(lid, "专属", rank, rank)
        return ResolvedDrop(lid, "id${lid ?: 0}", rank, rank)
    }

    private fun fwMaskOf(jpos: Int, nmJa: String, lid: Int?, fw: List<FilterItem>): Int {
        if (fw.isEmpty()) return 0
        val nms = if (lid != null) {
            data.namesAll(lid).ifEmpty { listOf(nmJa) }
        } else {
            val list = ArrayList<String>(3)
            list.add("专属")
            list.add("SSR专属")
            if (nmJa.isNotEmpty() && nmJa !in list) list.add(nmJa)
            list
        }
        var mask = 0
        for (k in fw.indices) {
            val it = fw[k]
            val hit = when (it.kind) {
                "pt" -> jpos == it.ptIdx
                "name" -> nms.any { x -> x.contains(it.word) }
                "both" -> jpos == it.ptIdx && nms.any { x -> x.contains(it.word) }
                else -> false
            }
            if (hit) mask = mask or (1 shl k)
        }
        return mask
    }

    fun dropFilterOk(hit: RawHit, items: List<FilterItem>): Boolean {
        if (items.isEmpty()) return false
        val r = resolve(hit.gv, hit.fv, "ja")
        return fwMaskOf(hit.jpos, r.name, r.lid, items) != 0
    }

    private data class StreamPrecomp(val ws: IntArray, val vv: IntArray, val pts: List<CandidatePoint>)

    private fun precomputeStream(s18: RngState, idx0: Int, scan: Int): StreamPrecomp {
        val ws = IntArray(scan)
        val vv = IntArray(scan)
        var s = s18
        for (i in 0 until scan) {
            s = s.fwd()
            ws[i] = s.w.toInt()
            vv[i] = RngState.range10000(s.w)
        }
        val pts = ArrayList<CandidatePoint>(scan / 20)
        for (i in 0 until scan - 2) {
            val v = vv[i]
            if (v >= 500) continue
            val gv = vv[i + 1]
            val lid: Int?
            val nm: String
            val isSsr: Boolean
            when {
                gv >= 9500 -> {
                    if (gv >= ownThreshold) {
                        lid = null
                        nm = "SSR专属"
                    } else {
                        val fv = RngState.range32(ws[i + 2].toUInt())
                        lid = 331000200 + fv + 1
                        nm = data.nameJp(lid) ?: "id$lid"
                    }
                    isSsr = true
                }
                gv >= 8800 -> {
                    val fv = RngState.range23(ws[i + 2].toUInt())
                    lid = 331000100 + fv + 1
                    nm = data.nameJp(lid) ?: "id$lid"
                    isSsr = false
                }
                else -> {
                    val fv = RngState.range23(ws[i + 2].toUInt())
                    lid = 331000000 + fv + 1
                    nm = data.nameJp(lid) ?: "id$lid"
                    isSsr = false
                }
            }
            pts.add(CandidatePoint(idx0 + i + 1, v, gv, nm, lid, isSsr))
        }
        return StreamPrecomp(ws, vv, pts)
    }

    private data class SimState(val idx: Int, val got: Int, val flt: Int, val fmk: Long, val hitEnd: Boolean)

    private fun stepRound(
        st: SimState, drawsPerRound: Int, rate: Int,
        vv: IntArray, maskA: IntArray, n1: Int, baseIdx: Int,
        useWhitelist: Boolean, quotaReqs: IntArray?
    ): SimState {
        if (st.hitEnd) return st
        var i = st.idx
        var got = st.got
        var flt = st.flt
        var fmk = st.fmk
        for (k in 0 until drawsPerRound) {
            i += 1
            val o = i - baseIdx
            if (o >= n1) return SimState(i, got, flt, fmk, true)
            if (vv[o] < rate) {
                if (o + 1 >= n1) return SimState(i, got, flt, fmk, true)
                val g = vv[o + 1]
                i += 1
                if (g < ownThreshold) {
                    if (o + 2 >= n1) return SimState(i, got, flt, fmk, true)
                    i += 1
                }
                val mk = maskA[o]
                when {
                    quotaReqs != null -> if (mk != 0) { flt += 1; fmk = addQuotaMask(fmk, mk, quotaReqs) }
                    useWhitelist -> if (mk != 0) { got += 1; flt += 1 }
                    else -> if (g >= 9500) got += 1
                }
            }
        }
        return SimState(i, got, flt, fmk, false)
    }

    private inner class RoundStepCache(
        private val idx0: Int,
        private val baseIdx: Int,
        private val n1: Int,
        private val vv: IntArray,
        private val maskA: IntArray,
        private val useWhitelist: Boolean,
        private val quotaReqs: IntArray?
    ) {
        private val nextIdxArr = arrayOfNulls<IntArray>(10)
        private val gotArr = arrayOfNulls<ByteArray>(10)
        private val fltArr = arrayOfNulls<ByteArray>(10)
        private val flagsArr = arrayOfNulls<ByteArray>(10)
        private val fmkArr = arrayOfNulls<LongArray>(10)

        fun advance(prev: SimState, mult: Int, isBoss: Boolean): SimState {
            if (prev.hitEnd) return prev
            val off = prev.idx - idx0
            if (off < 0 || off > n1) {
                return stepRound(prev, 6 * mult, if (isBoss) 500 else 100, vv, maskA, n1, baseIdx, useWhitelist, quotaReqs)
            }
            val slot = (mult - 1) * 2 + if (isBoss) 1 else 0
            var fl = flagsArr[slot]
            if (fl == null) {
                nextIdxArr[slot] = IntArray(n1 + 1)
                gotArr[slot] = ByteArray(n1 + 1)
                fltArr[slot] = ByteArray(n1 + 1)
                fl = ByteArray(n1 + 1)
                flagsArr[slot] = fl
                if (quotaReqs != null) fmkArr[slot] = LongArray(n1 + 1)
            }
            val ni = nextIdxArr[slot]!!
            val ga = gotArr[slot]!!
            val fa = fltArr[slot]!!
            val fm = fmkArr[slot]
            if ((fl[off].toInt() and 1) == 0) {
                val delta = stepRound(SimState(prev.idx, 0, 0, 0L, false), 6 * mult, if (isBoss) 500 else 100, vv, maskA, n1, baseIdx, useWhitelist, quotaReqs)
                ni[off] = delta.idx
                ga[off] = min(delta.got, 255).toByte()
                fa[off] = min(delta.flt, 255).toByte()
                if (fm != null) fm[off] = delta.fmk
                fl[off] = (1 or if (delta.hitEnd) 2 else 0).toByte()
            }
            val fmk2 = if (quotaReqs != null && fm != null) mergeQuota(prev.fmk, fm[off], quotaReqs) else 0L
            return SimState(
                ni[off],
                prev.got + (ga[off].toInt() and 0xFF),
                prev.flt + (fa[off].toInt() and 0xFF),
                fmk2,
                (fl[off].toInt() and 2) != 0
            )
        }
    }

    private data class ParetoEntry(val got: Int, val fpts: Int, val fmk: Long, val cost: Int, val idx: Int) {
        fun dominates(v: ParetoEntry, qCount: Int): Boolean =
            got >= v.got &&
                (if (qCount > 0) quotaDominates(fmk, v.fmk, qCount) else fpts >= v.fpts) &&
                cost <= v.cost && idx >= v.idx
    }

    private class SegLink(val seg: SegSpec, val prev: SegLink?, val count: Int) {
        fun materialize(): List<SegSpec> {
            val arr = arrayOfNulls<SegSpec>(count)
            var cur: SegLink? = this
            for (i in count - 1 downTo 0) {
                arr[i] = cur!!.seg
                cur = cur.prev
            }
            return arr.map { it!! }
        }
    }

    private data class BossPreTemplate(
        val chainOk: Boolean, val bossIdx14: Int, val bossS14: RngState, val bossFloor: Int,
        val prePMin: Int, val prePFree: Int, val preSupMax: Int?, val sSymPre: Int
    )

    private data class BossPostTemplate(
        val postOk: Boolean, val idx14: Int, val s14: RngState, val exitFloor: Int?,
        val postPMin: Int, val postPFree: Int, val postSupMax: Int?, val sSymPost: Int
    )

    private data class MapCheckResult(
        val ok: Boolean, val idx14: Int, val pMin: Int, val pFree: Int, val pMinQ: Int, val pFreeQ: Int,
        val exitFloor: Int?, val sSymPre: Int, val sSymPost: Int, val s14: RngState
    )

    private class ArNode(
        val f2: Int, val flb2: Int, val cost: Int, val fields: Int,
        val curIdx: Int, val curI14: Int, val curFloor: Int,
        val got: Int, val fpts: Int, val fmk: Long,
        val segs: SegLink?, val curS: RngState, val cnt: Int
    ) : Comparable<ArNode> {
        override fun compareTo(other: ArNode): Int {
            var c = f2.compareTo(other.f2); if (c != 0) return c
            c = flb2.compareTo(other.flb2); if (c != 0) return c
            c = cost.compareTo(other.cost); if (c != 0) return c
            c = fields.compareTo(other.fields); if (c != 0) return c
            c = curIdx.compareTo(other.curIdx); if (c != 0) return c
            c = curI14.compareTo(other.curI14); if (c != 0) return c
            return cnt.compareTo(other.cnt)
        }
    }

    fun autoRoutePlan(
        anchorCtx: FullAnchor,
        targetN: Int = 1,
        filterWords: String? = null,
        maxFields: Int = 200,
        segMax: Int = 20,
        multSet: List<Int> = listOf(1, 2, 3, 4, 5),
        nodeBudget: Int = 20000,
        collectPlans: Int = 5,
        quotaSpec: String? = null,
        cancelFlag: AtomicBoolean? = null,
        onProgress: ((pops: Int, bestCost: Int?) -> Unit)? = null
    ): AutoRouteResult {
        val t0 = System.nanoTime()
        val model = data.model
        val gated = model.confidence != "final"

        val s18Stream = anchorCtx.s18
            ?: return AutoRouteResult(false, "未找到 stream18，请先读档", modelConfidence = model.confidence, gated = gated)
        val s14Stream = anchorCtx.s14
            ?: return AutoRouteResult(false, "未找到 stream14，无法做地图推演", modelConfidence = model.confidence, gated = gated)

        val s18 = s18Stream.state
        val idx0 = s18Stream.idx
        val s14_0 = s14Stream.state
        val idx14_0 = s14Stream.idx
        val floor0 = anchorCtx.fieldNum
        val map0 = anchorCtx.mapId

        if (floor0 > 0 && map0.isNullOrEmpty()) {
            return AutoRouteResult(false, "迷宫内起点但未识别当前地图，请出迷宫后重试", modelConfidence = model.confidence, gated = gated)
        }

        val quotaItems = parseQuotaItems(quotaSpec)
        val quotaMode = quotaItems.isNotEmpty()
        val fw = if (quotaMode) quotaItems.map { it.first } else parseFilterItems(filterWords)
        val fwN = fw.size
        val quotaReqs = if (quotaMode) IntArray(fwN) { quotaItems[it].second } else null
        val quotaTarget = if (quotaMode) packQuotaTarget(quotaReqs!!) else 0L
        val qCount = if (quotaMode) fwN else 0
        val useWhitelist = !quotaMode && fwN > 0
        if (!quotaMode && targetN <= 0) {
            return AutoRouteResult(false, "目标数量必须 ≥ 1", modelConfidence = model.confidence, gated = gated)
        }

        val mset = multSet.filter { it in 1..5 }.distinct().sorted().toIntArray()
        if (mset.isEmpty()) return AutoRouteResult(false, "倍率集合为空", modelConfidence = model.confidence, gated = gated)

        fun segCap(p: Int): Int = segMax + if (p >= 14) 1 else 0

        val segOpts = ArrayList<SegSpec>()
        for (p in 1..segMax) {
            val qMax = max(0, segCap(p) - p)
            for (q in 0 until qMax) for (m in mset) segOpts.add(SegSpec(p, q, m))
        }
        for (p in 1..segMax) for (m in mset) segOpts.add(SegSpec(p, -1, m))
        segOpts.sortWith(compareBy<SegSpec> { it.m }.thenBy { it.p }.thenBy { it.q })

        val firstOpts: List<SegSpec>? = if (floor0 > 0 && floor0 % 5 == 0) {
            val opts = ArrayList<SegSpec>()
            for (q in 0 until segMax) for (m in mset) opts.add(SegSpec(0, q, m))
            opts.sortWith(compareBy<SegSpec> { it.m }.thenBy { it.p }.thenBy { it.q })
            opts
        } else null

        fun okSeq(prevQ: Int, curQ: Int): Boolean = !(prevQ == -1 && curQ == -1)

        val scan = maxFields * (segMax + 1) * 18 + 200
        val (ws, vvAll, pts) = precomputeStream(s18, idx0, scan)
        val baseIdx = idx0 + 1
        val n1 = vvAll.size

        val maskA = IntArray(n1)
        val fwIdxLists = Array(fwN) { ArrayList<Int>() }
        val pidxWhitelistList = ArrayList<Int>()
        for (pt in pts) {
            val mk = fwMaskOf(pt.jpos, pt.nameJa, pt.lid, fw)
            if (mk == 0) continue
            val o = pt.jpos - baseIdx
            if (o in 0 until n1) maskA[o] = mk
            pidxWhitelistList.add(pt.jpos)
            for (k in 0 until fwN) if (((mk ushr k) and 1) != 0) fwIdxLists[k].add(pt.jpos)
        }
        val fwIdx = Array(fwN) { fwIdxLists[it].toIntArray() }
        val pidxTarget = if (useWhitelist) pidxWhitelistList.toIntArray() else pts.filter { it.isSsr }.map { it.jpos }.toIntArray()
        val hiIdx = if (pts.isNotEmpty()) pts.last().jpos + 40 else idx0

        if (quotaMode) {
            val miss = ArrayList<String>()
            for (k in 0 until fwN) {
                if (fwIdx[k].size < quotaReqs!![k]) miss.add("${fw[k].displayText}:${quotaReqs[k]}(仅${fwIdx[k].size}个)")
            }
            if (miss.isNotEmpty()) {
                return AutoRouteResult(false, "当前生命石上限内配额不足: ${miss.joinToString(", ")}", modelConfidence = model.confidence, gated = gated)
            }
        } else if (pidxTarget.size < targetN) {
            return AutoRouteResult(false, "当前生命石上限内仅找到 ${pidxTarget.size} 个目标，不足 $targetN 个", modelConfidence = model.confidence, gated = gated)
        }

        val bossPreMemo = HashMap<Pair<Int, Int>, BossPreTemplate>()
        val bossPostMemo = HashMap<Triple<Int, Int, Int>, BossPostTemplate>()
        val exitMemo = HashMap<Triple<Int, Int, Int>, MapCheckResult>()

        fun symOfFloors(fls: List<FloorInfo>): Int {
            var sum = 0
            for (f in fls) data.walkData[f.map]?.let { sum += it.nSymbolsOnPath }
            return sum
        }

        fun getBossPreTemplate(i14: Int, curFloor: Int, curS: RngState): BossPreTemplate {
            val key = i14 to curFloor
            bossPreMemo[key]?.let { return it }
            val chain = mp.advanceSegment(curS, i14, curFloor, "boss", 0, 0, model, "min", if (curFloor > 0) map0 else null)
            val tmpl = if (chain.infeasible != null) {
                BossPreTemplate(false, i14, curS, 55, 0, 0, null, 0)
            } else {
                val bud = eb.computeSegmentBudget(chain, model)
                val pb = bud.pre
                var sSymPre = 0
                var bossFloor = chain.exitFloor ?: 55
                for (f in chain.floors) {
                    if (f.type == "Boss") { bossFloor = f.floor; break }
                    data.walkData[f.map]?.let { sSymPre += it.nSymbolsOnPath }
                }
                BossPreTemplate(true, chain.idx14, chain.s14, bossFloor, pb.pMin, pb.pFree, pb.supplyMax, sSymPre)
            }
            bossPreMemo[key] = tmpl
            return tmpl
        }

        fun getBossPostTemplate(pre: BossPreTemplate, q: Int): BossPostTemplate {
            val qClamped = max(0, q)
            if (qClamped == 0) {
                return BossPostTemplate(true, pre.bossIdx14, pre.bossS14, pre.bossFloor, 0, 0, null, 0)
            }
            val key = Triple(pre.bossIdx14, pre.bossFloor, qClamped)
            bossPostMemo[key]?.let { return it }
            val postChain = mp.advancePostBoss(pre.bossS14, pre.bossIdx14, pre.bossFloor, qClamped, model, "min")
            val tmpl = if (postChain.infeasible != null) {
                BossPostTemplate(false, pre.bossIdx14, pre.bossS14, null, 0, 0, null, 0)
            } else {
                val qb = eb.computePartBudget(postChain.floors, model)
                val sSymPost = symOfFloors(postChain.floors)
                val postOk = (qClamped - sSymPost) >= qb.pMin && (qb.supplyMax == null || qClamped <= qb.supplyMax)
                BossPostTemplate(postOk, postChain.idx14, postChain.s14, postChain.exitFloor, qb.pMin, qb.pFree, qb.supplyMax, sSymPost)
            }
            bossPostMemo[key] = tmpl
            return tmpl
        }

        fun checkExit(i14: Int, p: Int, curFloor: Int, curS: RngState): MapCheckResult {
            val ekey = Triple(i14, p, curFloor)
            exitMemo[ekey]?.let { return it }
            val chain = mp.advanceSegment(curS, i14, curFloor, "exit_only", p, 0, model, "min", if (curFloor > 0) map0 else null)
            val res = if (chain.infeasible != null) {
                MapCheckResult(false, i14, 0, 0, 0, 0, null, 0, 0, curS)
            } else {
                val bud = eb.computeSegmentBudget(chain, model)
                val pb = bud.pre
                val sSymPre = symOfFloors(chain.floors)
                val okp = (p - sSymPre) >= pb.pMin && (pb.supplyMax == null || p <= pb.supplyMax)
                MapCheckResult(okp, chain.idx14, pb.pMin, pb.pFree, 0, 0, chain.exitFloor, sSymPre, 0, chain.s14)
            }
            exitMemo[ekey] = res
            return res
        }

        val segCapMax = segMax + 1
        val minMult = mset[0]
        var maxRate = 1
        var bestRateNum = 1L
        var bestRateDen = 1L
        for (m in mset) {
            val dpr = 6 * m
            val winLen = min(n1, dpr * 3)
            var mHit = 0
            var cHit = 0
            for (i in 0 until n1) {
                if (vvAll[i] < 500) cHit++
                if (i >= winLen && vvAll[i - winLen] < 500) cHit--
                if (cHit > mHit) mHit = cHit
            }
            val rM = min(18 * m, dpr + 2 * mHit)
            if (rM > maxRate) maxRate = rM
            if (m == mset[0] || rM.toLong() * bestRateDen > bestRateNum * m.toLong()) {
                bestRateNum = rM.toLong()
                bestRateDen = m.toLong()
            }
        }
        val maxDrawsPerCostNum = segCapMax.toLong() * bestRateNum

        fun needDraws(curIdx: Int, fmk: Long, tgt: Int): Int {
            var need = 0
            if (quotaMode) {
                for (k in 0 until fwN) {
                    val cur = ((fmk ushr (k * 4)) and 0xFL).toInt()
                    val rem = quotaReqs!![k] - cur
                    if (rem <= 0) continue
                    val lst = fwIdx[k]
                    val b = bisectRight(lst, curIdx) + rem - 1
                    if (b < lst.size) need = max(need, lst[b] - curIdx)
                }
            } else if (targetN > tgt) {
                val b2 = bisectRight(pidxTarget, curIdx) + (targetN - tgt) - 1
                if (b2 < pidxTarget.size) need = max(need, pidxTarget[b2] - curIdx)
            }
            return need
        }
        fun hfFromNeed(need: Int): Int = if (need <= 0) 0 else (need + maxRate - 1) / maxRate
        fun hcFromNeed(need: Int): Int = if (need <= 0) 0 else max(minMult, ((need.toLong() * bestRateDen + maxDrawsPerCostNum - 1L) / maxDrawsPerCostNum).toInt())

        val startF = if (floor0 > 0) floor0 else 0

        fun buildPlanRecord(cost: Int, segs: List<SegSpec>): AutoPlanRecord {
            var s14c = s14_0
            var i14c = idx14_0
            var fl = startF
            var cm = map0
            val metas = ArrayList<SegmentMapMeta>(segs.size)
            for (sg in segs) {
                val kind = if (sg.q == -1) "exit_only" else "boss"
                val chain = mp.advanceSegment(s14c, i14c, fl, kind, sg.p, max(0, sg.q), model, "min", if (fl > 0) cm else null)
                val buds = eb.computeSegmentBudget(chain, model)
                val fk = HashMap<Int, Int>()
                val preFl = ArrayList<FloorInfo>()
                val postFl = ArrayList<FloorInfo>()
                var seenBoss = false
                for (f in chain.floors) {
                    if (f.isFork) fk[f.floor] = f.selIdx
                    if (f.type == "Boss") { seenBoss = true; continue }
                    if (seenBoss) postFl.add(f) else preFl.add(f)
                }
                val sSymPreM = symOfFloors(preFl)
                val sSymPostM = symOfFloors(postFl)
                metas.add(
                    SegmentMapMeta(
                        kind = kind, p = sg.p, q = sg.q, m = sg.m,
                        exitFloor = chain.exitFloor,
                        pMin = buds.pre.pMin, pFree = buds.pre.pFree,
                        pMinQ = buds.post?.pMin, pFreeQ = buds.post?.pFree,
                        detour = buds.detourHint(sg.p, max(0, sg.q)),
                        sSym = sSymPreM + sSymPostM,
                        sSymPre = sSymPreM,
                        sSymPost = sSymPostM,
                        forkChoices = fk,
                        floors = chain.floors
                    )
                )
                s14c = chain.s14
                i14c = chain.idx14
                fl = 0
                cm = null
            }

            var i2 = idx0
            val hits = ArrayList<RawHit>()
            for (si in segs.indices) {
                val sg = segs[si]
                val rounds = sg.p + 1 + sg.q
                for (rnd in 0 until rounds) {
                    val tag: String
                    val bat: Int
                    val rate: Int
                    when {
                        rnd < sg.p -> { tag = "s"; bat = rnd + 1; rate = 100 }
                        rnd == sg.p -> { tag = "b"; bat = 1; rate = 500 }
                        else -> { tag = "q"; bat = rnd - sg.p; rate = 100 }
                    }
                    val draws = 6 * sg.m
                    for (k in 0 until draws) {
                        i2 += 1
                        val o = i2 - baseIdx
                        if (o >= n1) break
                        val v = vvAll[o]
                        if (v >= rate) continue
                        val ii = i2
                        i2 += 1
                        val gv = vvAll[min(o + 1, n1 - 1)]
                        var fv: Int? = null
                        if (!isOwn(gv)) {
                            i2 += 1
                            fv = RngState.range(ws[min(o + 2, n1 - 1)].toUInt(), 0, famRange(gv))
                        }
                        hits.add(RawHit(si + 1, tag, bat, k / sg.m, ii, v, gv, fv))
                    }
                }
            }
            val hitSet = hits.map { it.jpos }.toHashSet()
            val spts = pts.filter { it.isSsr && it.jpos <= i2 && it.jpos !in hitSet }
                .map { SwallowedPoint(it.jpos, it.nameJa, it.lid) }
            val hitCounts = IntArray(fwN)
            var totalMatched = 0
            for (h in hits) {
                val r = resolve(h.gv, h.fv, "ja")
                val mk = fwMaskOf(h.jpos, r.name, r.lid, fw)
                if (mk != 0) totalMatched++
                for (k in 0 until fwN) if (((mk ushr k) and 1) != 0) hitCounts[k]++
            }
            val fwOk = (0 until fwN).map { k ->
                if (quotaMode) "${fw[k].displayText}:${quotaReqs!![k]}" to (hitCounts[k] >= quotaReqs[k])
                else fw[k].displayText to (hitCounts[k] > 0)
            }
            return AutoPlanRecord(
                cost = cost,
                fields = metas.sumOf { it.p + 1 + it.q },
                segs = segs,
                endIdx = i2,
                hits = hits,
                mapMeta = metas,
                swallowed = spts.isNotEmpty(),
                swallowedPts = spts,
                fmatch = totalMatched,
                fwOk = fwOk
            )
        }

        val heap = PriorityQueue<ArNode>()
        var cnt = 0
        val initNeed = needDraws(idx0, 0L, 0)
        val initHf = hfFromNeed(initNeed)
        val initHc = hcFromNeed(initNeed)
        heap.add(ArNode(initHc, initHf, 0, 0, idx0, idx14_0, startF, 0, 0, 0L, null, s14_0, cnt++))

        val useFastDom = !quotaMode && targetN <= 32
        val visitedFast = if (useFastDom) HashMap<Long, IntArray>(4096) else null
        fun packKey(i2: Int, i14: Int, lastWasExit: Boolean): Long =
            (i2.toLong() shl 32) or ((i14.toLong() and 0x7FFFFFFFL) shl 1) or (if (lastWasExit) 1L else 0L)
        if (useFastDom) {
            val arr = IntArray(targetN + 1) { Int.MAX_VALUE }
            arr[0] = 0
            visitedFast!![packKey(idx0, idx14_0, false)] = arr
        }
        val visited = if (useFastDom) null else HashMap<Long, MutableList<ParetoEntry>>().apply {
            put(packKey(idx0, idx14_0, false), mutableListOf(ParetoEntry(0, 0, 0L, 0, idx0)))
        }

        val stepCache = RoundStepCache(idx0, baseIdx, n1, vvAll, maskA, useWhitelist, quotaReqs)
        val preState = arrayOfNulls<SimState>(segMax + 2)
        val postState = arrayOfNulls<SimState>(segMax + 2)
        val postQ = IntArray(segMax + 2)
        val bossQCache = arrayOfNulls<BossPostTemplate>(segMax + 2)
        val exitPCache = arrayOfNulls<MapCheckResult>(segMax + 2)
        val scanEndIdx = idx0 + scan

        val foundPlans = ArrayList<AutoPlanRecord>()
        val emittedKeys = HashSet<String>()
        var bestCost: Int? = null
        var bestEndIdx = -1
        var pops = 0
        var exact = false
        var budgetExceeded = false
        var cancelled = false
        val margin = if (collectPlans == 1) 0 else 2

        while (heap.isNotEmpty()) {
            if (cancelFlag?.get() == true) { cancelled = true; break }
            val node = heap.poll()!!
            if (bestCost != null && node.f2 > bestCost + margin) { exact = true; break }

            val isGoal = if (quotaMode) node.fmk == quotaTarget else node.got >= targetN
            if (isGoal) {
                val matSegs = node.segs?.materialize().orEmpty()
                val skey = matSegs.joinToString("|") { "${it.p},${it.q},${it.m}" }
                if (emittedKeys.add(skey)) {
                    val rec = buildPlanRecord(node.cost, matSegs)
                    foundPlans.add(rec)
                    if (bestCost == null || node.cost < bestCost || (node.cost == bestCost && node.curIdx > bestEndIdx)) {
                        bestCost = node.cost
                        bestEndIdx = node.curIdx
                    }
                }
                continue
            }
            if (node.cost >= maxFields || node.curIdx > hiIdx) continue
            pops++
            if (pops > nodeBudget) { budgetExceeded = true; break }
            if (pops % 3000 == 0) onProgress?.invoke(pops, bestCost)

            if (quotaMode) {
                var feasible = true
                for (k in 0 until fwN) {
                    val cur = ((node.fmk ushr (k * 4)) and 0xFL).toInt()
                    val rem = quotaReqs!![k] - cur
                    if (rem > 0 && fwIdx[k].size - bisectRight(fwIdx[k], node.curIdx) < rem) {
                        feasible = false
                        break
                    }
                }
                if (!feasible) continue
            } else {
                if (pidxTarget.size - bisectRight(pidxTarget, node.curIdx) < targetN - node.got) continue
            }

            val prevQ = node.segs?.seg?.q ?: Int.MIN_VALUE
            val bossPre = getBossPreTemplate(node.curI14, node.curFloor, node.curS)
            val minBossP = if (bossPre.chainOk) bossPre.prePMin + bossPre.sSymPre else Int.MAX_VALUE
            val maxBossP = if (bossPre.chainOk) (bossPre.preSupMax ?: segMax) else -1
            bossQCache.fill(null)
            exitPCache.fill(null)
            var lastM = -1
            var preComputed = 0
            val curOpts = if (node.segs == null && firstOpts != null) firstOpts else segOpts

            for (op in curOpts) {
                if (prevQ != Int.MIN_VALUE && !okSeq(prevQ, op.q)) continue
                val ncost = node.cost + op.m
                if (ncost > maxFields) break
                if (bestCost != null && ncost > bestCost + margin) break
                if (op.q >= 0 && (op.p < minBossP || op.p > maxBossP)) continue

                val nextI14: Int
                val nextS14: RngState
                if (op.q == -1) {
                    var mc = exitPCache[op.p]
                    if (mc == null) {
                        mc = checkExit(node.curI14, op.p, node.curFloor, node.curS)
                        exitPCache[op.p] = mc
                    }
                    if (!mc.ok) continue
                    nextI14 = mc.idx14
                    nextS14 = mc.s14
                } else {
                    var bp = bossQCache[op.q]
                    if (bp == null) {
                        bp = getBossPostTemplate(bossPre, op.q)
                        bossQCache[op.q] = bp
                    }
                    if (!bp.postOk) continue
                    nextI14 = bp.idx14
                    nextS14 = bp.s14
                }

                if (op.m != lastM) {
                    lastM = op.m
                    preComputed = 0
                    preState[0] = SimState(node.curIdx, 0, 0, 0L, false)
                    postQ.fill(-1)
                }
                while (preComputed < op.p) {
                    preState[preComputed + 1] = stepCache.advance(preState[preComputed]!!, op.m, false)
                    preComputed++
                }
                val simRes = if (op.q == -1) {
                    preState[op.p]!!
                } else {
                    if (postQ[op.p] == -1) {
                        postState[op.p] = stepCache.advance(preState[op.p]!!, op.m, true)
                        postQ[op.p] = 0
                    }
                    var curQ = postQ[op.p]
                    if (op.q >= curQ) {
                        var st = postState[op.p]!!
                        while (curQ < op.q) {
                            st = stepCache.advance(st, op.m, false)
                            curQ++
                        }
                        postState[op.p] = st
                        postQ[op.p] = curQ
                        st
                    } else {
                        var st = stepCache.advance(preState[op.p]!!, op.m, true)
                        for (qq in 0 until op.q) st = stepCache.advance(st, op.m, false)
                        st
                    }
                }

                if (simRes.hitEnd) continue
                val i2 = simRes.idx
                if (i2 >= scanEndIdx) continue

                val got2 = node.got + simRes.got
                val fpts2 = node.fpts + simRes.flt
                val fmk2 = if (quotaMode) mergeQuota(node.fmk, simRes.fmk, quotaReqs!!) else 0L
                val need2 = needDraws(i2, fmk2, got2)
                val hf2 = hfFromNeed(need2)
                val hc2 = hcFromNeed(need2)
                val f2Next = ncost + hc2
                if (f2Next > maxFields) continue
                if (bestCost != null && f2Next > bestCost + margin) continue

                val nfields = node.fields + op.p + 1 + op.q
                val key2 = packKey(i2, nextI14, op.q == -1)
                if (useFastDom) {
                    val gCap = min(got2, targetN)
                    val bestCosts = visitedFast!![key2]
                    if (bestCosts != null) {
                        if (ncost >= bestCosts[gCap]) continue
                        var g = gCap
                        while (g >= 0 && ncost < bestCosts[g]) {
                            bestCosts[g] = ncost
                            g--
                        }
                    } else {
                        val arr = IntArray(targetN + 1) { if (it <= gCap) ncost else Int.MAX_VALUE }
                        visitedFast[key2] = arr
                    }
                } else {
                    val cand = ParetoEntry(got2, fpts2, fmk2, ncost, i2)
                    val paras = visited!![key2]
                    if (paras != null) {
                        if (paras.any { it.dominates(cand, qCount) }) continue
                        paras.removeAll { cand.dominates(it, qCount) }
                        paras.add(cand)
                    } else {
                        visited[key2] = mutableListOf(cand)
                    }
                }

                val nextSegs = SegLink(op, node.segs, (node.segs?.count ?: 0) + 1)
                heap.add(ArNode(f2Next, nfields + hf2, ncost, nfields, i2, nextI14, 0, got2, fpts2, fmk2, nextSegs, nextS14, cnt++))
            }
        }
        if (!cancelled && nodeBudget > 0 && !budgetExceeded && foundPlans.isNotEmpty()) {
            exact = true
        }

        val elapsed = (System.nanoTime() - t0) / 1e9
        if (foundPlans.isEmpty()) {
            return AutoRouteResult(
                ok = false,
                msg = if (cancelled) "已取消演算" else "生命石上限 $maxFields 内未找到路线",
                pops = pops,
                modelConfidence = model.confidence,
                gated = gated,
                elapsedSeconds = elapsed,
                cancelled = cancelled
            )
        }

        val ordered = foundPlans.sortedWith(
            compareBy<AutoPlanRecord> { it.cost }.thenByDescending { it.endIdx }.thenBy { it.fields }
        )
        val plans = if (collectPlans > 0) ordered.take(collectPlans) else ordered
        val top = plans[0]
        return AutoRouteResult(
            ok = true,
            cost = top.cost,
            fields = top.fields,
            segs = top.segs,
            endIdx = top.endIdx,
            hits = top.hits,
            mapMeta = top.mapMeta,
            plans = plans,
            optimal = exact && !cancelled,
            pops = pops,
            modelConfidence = model.confidence,
            gated = gated,
            anchorIdx18 = idx0,
            anchorIdx14 = idx14_0,
            anchorFloor = floor0,
            anchorMap = map0,
            elapsedSeconds = elapsed,
            cancelled = cancelled
        )
    }

    fun floorCap(fl: FloorInfo): Pair<Int?, String?> {
        if (fl.type == "MonsterHouse") {
            val tot = data.symbolsOf(fl.map).second
            return (if (tot > 0) tot else null) to "怪屋图"
        }
        if (GameData.normType(fl.type) == "RareEnemy") return 5 to "金怪图"
        return null to null
    }

    fun computeFloorBattlePlan(floors: List<FloorInfo>, p: Int, a: Double, b: Double, enc0: Double? = null): FloorBattlePlan {
        fun sim(t: Double): List<Int> {
            var carry = if (enc0 != null && enc0 > 0.0) enc0 else t
            val ks = ArrayList<Int>()
            for (f in floors) {
                if (GameData.normType(f.type) in DARK_TYPES) {
                    var w = max(0.0, f.l)
                    var k = 0
                    while (w >= carry && carry > 0.0) {
                        w -= carry
                        k++
                        carry = t
                    }
                    carry = max(0.0, carry - w)
                    ks.add(k)
                } else {
                    if (data.symbolsOf(f.map).first > 0) carry = t
                }
            }
            return ks
        }

        val ksLo = sim(b)
        val ksEx = sim((a + b) / 2.0)
        val ksHi = sim(a)
        val rows = ArrayList<FloorBattleRow>()
        var cLo = 0; var cEx = 0; var cHi = 0; var di = 0
        for (f in floors) {
            when {
                GameData.normType(f.type) in DARK_TYPES -> {
                    val kLo = ksLo[di]; val kEx = ksEx[di]; val kHi = ksHi[di]
                    rows.add(FloorBattleRow(f.floor, f.map, f.type, kLo, kEx, kHi, cLo, cEx, cHi, cLo + kLo, cEx + kEx, cHi + kHi))
                    cLo += kLo; cEx += kEx; cHi += kHi; di++
                }
                f.type == "MonsterHouse" -> {
                    val (sOn, sTot) = data.symbolsOf(f.map)
                    val sHi = if (sTot > 0) sTot else sOn
                    rows.add(FloorBattleRow(f.floor, f.map, f.type, sOn, sOn, sHi, cLo, cEx, cHi, cLo + sOn, cEx + sOn, cHi + sHi))
                    cLo += sOn; cEx += sOn; cHi += sHi
                }
                else -> rows.add(FloorBattleRow(f.floor, f.map, f.type, 0, 0, 0, cLo, cEx, cHi, cLo, cEx, cHi))
            }
        }
        val darkFloors = floors.filter { GameData.normType(it.type) in DARK_TYPES }
        val uncappedDark = darkFloors.filter { floorCap(it).first == null }
        val topupFloor = uncappedDark.lastOrNull()?.floor ?: darkFloors.lastOrNull()?.floor
        val topupN = if (darkFloors.isNotEmpty()) max(0, p - cLo) else 0
        return FloorBattlePlan(rows, cLo, cEx, cHi, topupFloor, topupN)
    }
}
