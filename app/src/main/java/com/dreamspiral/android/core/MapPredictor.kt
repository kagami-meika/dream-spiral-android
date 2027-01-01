package com.dreamspiral.android.core

import com.dreamspiral.android.adb.AdbManager
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class AnchorStream(val state: RngState, val idx: Int, val seed: Long?)

data class FullAnchor(
    val path: String = "",
    var mtime: String? = null,
    var s18: AnchorStream? = null,
    var s14: AnchorStream? = null,
    var fieldNum: Int = 0,
    var masterFieldId: Int = 0,
    var mapId: String? = null,
    var encDist: Double? = null,
    var nextEnc: Double? = null,
    var pos: Pair<Double, Double>? = null,
    var rc: Int? = null,
    var sc: Int? = null,
    var inMaze: Boolean = false,
    var curLabel: String? = null,
    var curArea: String? = null,
    var wsFile: String? = null,
    var mazeFile: String? = null
)

data class FloorCandidate(val type: String, val map: String, val v: Int?, val l: Double)

data class FloorInfo(
    val floor: Int,
    val type: String,
    val map: String,
    val isFork: Boolean,
    val candidates: List<FloorCandidate>,
    val l: Double,
    val selIdx: Int,
    val nGates: Int,
    val isEntry: Boolean,
    val consumed: Int,
    val detail: List<String> = emptyList()
)

data class SegmentChain(
    val kind: String,
    val p: Int,
    val q: Int,
    val floors: List<FloorInfo>,
    val exitFloor: Int?,
    val s14: RngState,
    val idx14: Int,
    val consumed: Int,
    val infeasible: String? = null
)

data class FloorPredictResult(
    val floor: Int,
    val type: String,
    val candidates: List<String>,
    val mapSingle: String,
    val mapsByCand: Map<String, String>?,
    val mapV: Int?,
    val selIdx: Int,
    val consumedHint: Int,
    val s: RngState,
    val idx: Int,
    val detail: List<String> = emptyList()
)

class MapPredictor(private val data: GameData) {
    companion object {
        const val FORK_RATE_DEFAULT = 1000
        const val BLOCK_GROUP_BUCKET = 30
        const val ANCHOR_SCAN_LIMIT = 48

        val MAPS: Map<String, Array<String>> = mapOf(
            "Normal" to Array(30) { i -> "JEE01_Normal_%03d".format(i + 1) },
            "Boss" to arrayOf("JEE02_Boss_001"),
            "Treasure" to Array(10) { i -> "JEE03_Treasure_%03d".format(i + 1) },
            "RareEnemy" to Array(5) { i -> "JEE04_Gold_%03d".format(i + 1) },
            "Enchant" to Array(5) { i -> "JEE05_Enchant_%03d".format(i + 1) },
            "MonsterHouse" to Array(5) { i -> "JEE06_Monster_%03d".format(i + 1) }
        )

        private val DRAW_WEIGHTS = arrayOf(
            "Normal" to 8600, "Treasure" to 300, "RareEnemy" to 300, "Enchant" to 500, "MonsterHouse" to 300
        )
        private val FORK_LOW_WEIGHTS = arrayOf(
            "Normal" to 100, "Treasure" to 100, "RareEnemy" to 100, "Enchant" to 200
        )
        private val FORK_HIGH_WEIGHTS = arrayOf(
            "Normal" to 100, "Treasure" to 100, "RareEnemy" to 100, "Enchant" to 200, "MonsterHouse" to 100
        )

        fun drawWeighted(s0: RngState, idx0: Int, floor: Int, key: String): Quad<String, Int, RngState, Int> {
            val pairs: Array<Pair<String, Int>>
            val total: Int
            when {
                key == "draw" -> { pairs = DRAW_WEIGHTS; total = 10000 }
                floor <= BLOCK_GROUP_BUCKET -> { pairs = FORK_LOW_WEIGHTS; total = 500 }
                else -> { pairs = FORK_HIGH_WEIGHTS; total = 600 }
            }
            val idx = idx0 + 1
            val s = s0.fwd()
            val v = RngState.range(s.w, 1, total + 1)
            var acc = 0
            for (p in pairs) {
                acc += p.second
                if (v <= acc) return Quad(p.first, v, s, idx)
            }
            return Quad(pairs.last().first, v, s, idx)
        }

        fun drawMap(s0: RngState, idx0: Int, ftype: String): Quad<String, Int, RngState, Int> {
            val maps = MAPS.getValue(ftype)
            val idx = idx0 + 1
            val s = s0.fwd()
            val v = RngState.range(s.w, 0, maps.size)
            return Quad(maps[v], v, s, idx)
        }

        fun predictEntry51(s: RngState, idx: Int): FloorPredictResult {
            val (t1, _, s1, idx1) = drawWeighted(s, idx, 51, "draw")
            val (label, v, s2, idx2) = drawMap(s1, idx1, t1)
            return FloorPredictResult(51, t1, listOf(t1), label, null, v, 0, 2, s2, idx2)
        }
    }

    data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    private fun pickByDrawnMaps(candMaps: List<String>, policy: String): Int {
        val isMax = policy == "max"
        var bestIdx = 0
        var bestVal = data.walkL(candMaps[0])
        for (i in 1 until candMaps.size) {
            val v = data.walkL(candMaps[i])
            if (if (isMax) v > bestVal else v < bestVal) {
                bestVal = v
                bestIdx = i
            }
        }
        return bestIdx
    }

    fun predictFloor(
        s0: RngState,
        idx0: Int,
        floor: Int,
        forkRate: Int = FORK_RATE_DEFAULT,
        curFloor: Int? = null,
        forkPolicy: String = "min"
    ): FloorPredictResult {
        val startIdx = idx0
        var s = s0
        var idx = idx0
        val isBoss = floor % 5 == 0
        val fromBoss = curFloor != null && curFloor > 0 && curFloor % 5 == 0

        if (isBoss) {
            val (label, v, s1, idx1) = drawMap(s, idx, "Boss")
            return FloorPredictResult(floor, "Boss", listOf("Boss"), label, null, v, 0, 1, s1, idx1)
        }

        var fork = false
        if (!fromBoss) {
            idx += 1
            s = s.fwd()
            fork = RngState.range10000(s.w) < forkRate
        }

        val cands = ArrayList<String>(2)
        var selIdx = 0

        if (fork) {
            val r1 = drawWeighted(s, idx, floor, "fork")
            val r2 = drawWeighted(r1.c, r1.d, floor, "fork")
            s = r2.c
            idx = r2.d
            val t1 = r1.a
            val t2 = r2.a
            cands.add(t1)
            cands.add(t2)
            if (t1 == t2) {
                val r3 = drawWeighted(s, idx, floor, "fork")
                s = r3.c
                idx = r3.d
                cands[1] = r3.a
            }
        } else {
            val r1 = drawWeighted(s, idx, floor, "draw")
            s = r1.c
            idx = r1.d
            cands.add(r1.a)
        }

        val mapLabel: String
        val mapV: Int
        var mapsByCand: LinkedHashMap<String, String>? = null
        if (cands.size > 1) {
            idx += 1
            s = s.fwd()
            val mapWord = s.w
            val candMaps = ArrayList<String>(cands.size)
            val candVs = IntArray(cands.size)
            mapsByCand = LinkedHashMap(cands.size)
            for (i in cands.indices) {
                val t = cands[i]
                val arr = MAPS.getValue(t)
                val v = RngState.range(mapWord, 0, arr.size)
                val mp = arr[v]
                candMaps.add(mp)
                candVs[i] = v
                mapsByCand[t] = mp
            }
            selIdx = pickByDrawnMaps(candMaps, forkPolicy)
            mapLabel = candMaps[selIdx]
            mapV = candVs[selIdx]
        } else {
            val (lbl, v, sEnd, idxEnd) = drawMap(s, idx, cands[0])
            s = sEnd
            idx = idxEnd
            mapLabel = lbl
            mapV = v
        }

        val consumedHint = idx - startIdx
        return FloorPredictResult(
            floor = floor,
            type = if (cands.size == 1) cands[0] else "FORK",
            candidates = cands,
            mapSingle = mapLabel,
            mapsByCand = mapsByCand,
            mapV = mapV,
            selIdx = selIdx,
            consumedHint = consumedHint,
            s = s,
            idx = idx
        )
    }

    fun advanceSegment(
        s14: RngState,
        idx14: Int,
        curFloor: Int,
        kind: String,
        p0: Int,
        q0: Int,
        model: EncounterModel = data.model,
        forkPolicy: String = "min",
        curMap: String? = null
    ): SegmentChain {
        var s = s14
        var idx = idx14
        val p = maxOf(0, p0)
        val q = maxOf(0, q0)
        val floors = ArrayList<FloorInfo>(8)
        var infeasible: String? = null

        fun emit(fl: Int, beforeIdx: Int, r: FloorPredictResult, isEntry: Boolean = false) {
            val isFork: Boolean
            val cands: List<FloorCandidate>
            val si: Int
            val sel: FloorCandidate
            if (r.type == "FORK" || r.mapsByCand != null) {
                isFork = true
                cands = r.candidates.map { t ->
                    val mp = r.mapsByCand?.get(t) ?: r.mapSingle
                    FloorCandidate(t, mp, r.mapV, data.walkL(mp))
                }
                si = if (r.selIdx in cands.indices) r.selIdx else 0
                sel = cands[si]
            } else {
                isFork = false
                si = 0
                sel = FloorCandidate(r.type, r.mapSingle, r.mapV, data.walkL(r.mapSingle))
                cands = listOf(sel)
            }
            floors.add(
                FloorInfo(
                    floor = fl,
                    type = sel.type,
                    map = sel.map,
                    isFork = isFork,
                    candidates = cands,
                    l = sel.l,
                    selIdx = si,
                    nGates = data.walkGates(sel.map),
                    isEntry = isEntry,
                    consumed = r.idx - beforeIdx
                )
            )
            s = r.s
            idx = r.idx
        }

        if (kind == "exit_only") {
            val hardCap = if (curFloor <= 0) 54 else (((curFloor - 1) / 5) + 1) * 5 - 1
            var exitFloor: Int? = null
            if (curFloor <= 0) {
                var fl = 51
                var total = 0
                while (true) {
                    val before = idx
                    val r = if (fl == 51) predictEntry51(s, idx) else predictFloor(s, idx, fl, FORK_RATE_DEFAULT, fl - 1, forkPolicy)
                    emit(fl, before, r, isEntry = fl == 51)
                    val sup = data.floorSupply(floors.last().type, floors.last().map, model)
                    if (sup == null) { exitFloor = fl; break }
                    total += sup
                    if (total >= p) { exitFloor = fl; break }
                    if (fl >= hardCap) {
                        infeasible = "P=$p 超出 51..${hardCap}F 供给上界"
                        break
                    }
                    fl++
                }
            } else {
                val cm = curMap?.takeIf { it.isNotEmpty() }
                    ?: return SegmentChain(kind, p, q, emptyList(), null, s, idx, 0, "迷宫内起点需当前地图")
                val cmInfo = data.walkData[cm]
                    ?: return SegmentChain(kind, p, q, emptyList(), null, s, idx, 0, "未知当前地图 $cm")
                floors.add(
                    FloorInfo(
                        floor = curFloor,
                        type = cmInfo.type,
                        map = cm,
                        isFork = false,
                        candidates = listOf(FloorCandidate(cmInfo.type, cm, null, cmInfo.lMain)),
                        l = cmInfo.lMain,
                        selIdx = 0,
                        nGates = cmInfo.nGates,
                        isEntry = false,
                        consumed = 0
                    )
                )
                var fl = curFloor
                var total = 0
                val sup0 = data.floorSupply(cmInfo.type, cm, model)
                if (sup0 == null) {
                    exitFloor = fl
                } else {
                    total += sup0
                    if (total >= p) exitFloor = fl
                    while (exitFloor == null && fl < hardCap) {
                        fl++
                        val before = idx
                        val r = predictFloor(s, idx, fl, FORK_RATE_DEFAULT, fl - 1, forkPolicy)
                        emit(fl, before, r)
                        val sup = data.floorSupply(floors.last().type, floors.last().map, model)
                        if (sup == null) { exitFloor = fl; break }
                        total += sup
                        if (total >= p) { exitFloor = fl; break }
                    }
                    if (exitFloor == null) infeasible = "P=$p 超出 $curFloor..${hardCap}F 供给上界"
                }
            }
            return SegmentChain(kind, p, q, floors, exitFloor, s, idx, idx - idx14, infeasible)
        } else {
            val start = if (curFloor > 0) curFloor else 0
            val last: Int
            if (start == 0) {
                val before = idx
                val r = predictEntry51(s, idx)
                emit(51, before, r, isEntry = true)
                last = 51
            } else {
                val cm = curMap?.takeIf { it.isNotEmpty() }
                    ?: return SegmentChain(kind, p, q, emptyList(), null, s, idx, 0, "迷宫内起点需当前地图")
                val cmInfo = data.walkData[cm]
                    ?: return SegmentChain(kind, p, q, emptyList(), null, s, idx, 0, "未知当前地图 $cm")
                floors.add(
                    FloorInfo(
                        floor = start,
                        type = cmInfo.type,
                        map = cm,
                        isFork = false,
                        candidates = listOf(FloorCandidate(cmInfo.type, cm, null, cmInfo.lMain)),
                        l = cmInfo.lMain,
                        selIdx = 0,
                        nGates = cmInfo.nGates,
                        isEntry = false,
                        consumed = 0
                    )
                )
                last = start
            }

            val bossFloor = if (last % 5 == 0) last else ((last / 5) + 1) * 5
            var preTotal = 0
            var preInf = false
            for (f in floors) {
                val sup = data.floorSupply(f.type, f.map, model)
                if (sup == null) { preInf = true; break }
                preTotal += sup
            }
            for (fl in (last + 1) until bossFloor) {
                val before = idx
                val r = predictFloor(s, idx, fl, FORK_RATE_DEFAULT, fl - 1, forkPolicy)
                emit(fl, before, r)
                if (!preInf) {
                    val sup = data.floorSupply(floors.last().type, floors.last().map, model)
                    if (sup == null) preInf = true else preTotal += sup
                }
            }
            if (!preInf && p > preTotal) {
                return SegmentChain(kind, p, q, floors, null, s, idx, idx - idx14, "P=$p 超出前置层供给 $preTotal")
            }

            if (last != bossFloor) {
                val before = idx
                val r = predictFloor(s, idx, bossFloor, FORK_RATE_DEFAULT, bossFloor - 1, forkPolicy)
                emit(bossFloor, before, r)
            }

            var exitFloor: Int? = bossFloor
            if (q > 0) {
                var acc = 0
                var fl = bossFloor + 1
                val hardCap = bossFloor + 4
                while (fl <= hardCap) {
                    val before = idx
                    val r = predictFloor(s, idx, fl, FORK_RATE_DEFAULT, fl - 1, forkPolicy)
                    emit(fl, before, r)
                    val sup = data.floorSupply(floors.last().type, floors.last().map, model)
                    if (sup == null) { exitFloor = fl; break }
                    acc += sup
                    exitFloor = fl
                    if (acc >= q) break
                    if (fl >= hardCap) {
                        infeasible = "Q=$q 超出后置层供给上界"
                        break
                    }
                    fl++
                }
            }
            return SegmentChain(kind, p, q, floors, exitFloor, s, idx, idx - idx14, infeasible)
        }
    }

    fun advancePostBoss(
        s14AfterBoss: RngState,
        idx14AfterBoss: Int,
        bossFloor: Int,
        q: Int,
        model: EncounterModel = data.model,
        forkPolicy: String = "min"
    ): SegmentChain {
        if (q <= 0) {
            return SegmentChain("boss", 0, 0, emptyList(), bossFloor, s14AfterBoss, idx14AfterBoss, 0, null)
        }
        var s = s14AfterBoss
        var idx = idx14AfterBoss
        val floors = ArrayList<FloorInfo>()
        var infeasible: String? = null
        var acc = 0
        var fl = bossFloor + 1
        val hardCap = bossFloor + 4
        var exitFloor: Int? = bossFloor
        while (fl <= hardCap) {
            val before = idx
            val r = predictFloor(s, idx, fl, FORK_RATE_DEFAULT, fl - 1, forkPolicy)
            val isFork: Boolean
            val cands: List<FloorCandidate>
            val si: Int
            val sel: FloorCandidate
            if (r.type == "FORK" || r.mapsByCand != null) {
                isFork = true
                cands = r.candidates.map { t ->
                    val mp = r.mapsByCand?.get(t) ?: r.mapSingle
                    FloorCandidate(t, mp, r.mapV, data.walkL(mp))
                }
                si = if (r.selIdx in cands.indices) r.selIdx else 0
                sel = cands[si]
            } else {
                isFork = false
                si = 0
                sel = FloorCandidate(r.type, r.mapSingle, r.mapV, data.walkL(r.mapSingle))
                cands = listOf(sel)
            }
            floors.add(
                FloorInfo(
                    floor = fl,
                    type = sel.type,
                    map = sel.map,
                    isFork = isFork,
                    candidates = cands,
                    l = sel.l,
                    selIdx = si,
                    nGates = data.walkGates(sel.map),
                    isEntry = false,
                    consumed = r.idx - before
                )
            )
            s = r.s
            idx = r.idx
            val sup = data.floorSupply(sel.type, sel.map, model)
            if (sup == null) { exitFloor = fl; break }
            acc += sup
            exitFloor = fl
            if (acc >= q) break
            if (fl >= hardCap) {
                infeasible = "Q=$q 超出后置层供给上界"
                break
            }
            fl++
        }
        return SegmentChain("boss", 0, q, floors, exitFloor, s, idx, idx - idx14AfterBoss, infeasible)
    }

    private fun entryScore(d: JSONObject): Int {
        var s = 0
        if (d.optString("_currentFieldLabel", "").startsWith("JEE")) s += 1000
        if (d.optDouble("_depth", 0.0) > 0.0) s += 500
        if (d.optDouble("_resumeType", 0.0) != 0.0) s += 100
        if (d.optString("_currentAreaName", "").isNotEmpty()) s += 50
        if (d.optDouble("_encountDistance", 0.0) > 0.0) s += 30
        if (d.optDouble("_fieldNum", 0.0) > 0.0) s += 30
        return s
    }

    suspend fun readFullAnchorViaAdb(adb: AdbManager, savePath: String): FullAnchor {
        val anchor = FullAnchor(path = savePath)
        val raw = adb.readFileBytes(savePath)
        val root = SeedReader.decryptJson(raw)

        for ((lt, isS18) in listOf(18 to true, 14 to false)) {
            val st = SeedReader.extractStream(root, lt) ?: continue
            val stream = AnchorStream(
                state = RngState(
                    SeedReader.readUInt(st, "_x"),
                    SeedReader.readUInt(st, "_y"),
                    SeedReader.readUInt(st, "_z"),
                    SeedReader.readUInt(st, "_w")
                ),
                idx = st.optInt("_index", 0),
                seed = if (st.has("_seed") && !st.isNull("_seed")) st.optLong("_seed") else null
            )
            if (isS18) anchor.s18 = stream else anchor.s14 = stream
        }

        val mtimeMap = adb.statMtimes(listOf(savePath))
        mtimeMap[savePath]?.let { ts ->
            anchor.mtime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ts * 1000L))
        }

        val dir = savePath.substringBeforeLast('/', "")
        if (dir.isNotEmpty()) {
            data class FoundEntry(val score: Int, val mtime: Long, val obj: JSONObject, val fullPath: String)
            val worldEntries = ArrayList<FoundEntry>()
            val mazeEntries = ArrayList<FoundEntry>()

            fun walk(o: Any?, fmtime: Long, fpath: String, depth: Int = 0) {
                if (o == null || depth > 8) return
                when (o) {
                    is JSONObject -> {
                        if (o.has("_encountDistance") || o.has("_currentFieldLabel")) {
                            worldEntries.add(FoundEntry(entryScore(o), fmtime, o, fpath))
                        }
                        if (o.has("_fieldNum")) {
                            mazeEntries.add(FoundEntry(entryScore(o), fmtime, o, fpath))
                        }
                        val keys = o.keys()
                        while (keys.hasNext()) {
                            walk(o.opt(keys.next()), fmtime, fpath, depth + 1)
                        }
                    }
                    is JSONArray -> {
                        val lim = minOf(o.length(), 2000)
                        for (i in 0 until lim) walk(o.opt(i), fmtime, fpath, depth + 1)
                    }
                }
            }

            val files = adb.listDirFilesWithMtime(dir, ANCHOR_SCAN_LIMIT)
            for ((fpath, mt) in files) {
                if (fpath == savePath) continue
                try {
                    val bytes = adb.readFileBytes(fpath)
                    val doc = SeedReader.decryptJson(bytes)
                    walk(doc, mt, fpath)
                } catch (_: Throwable) {
                }
            }

            worldEntries.maxWithOrNull(compareBy<FoundEntry> { it.score }.thenBy { it.mtime })?.let { ws ->
                val w = ws.obj
                if (w.has("_encountDistance")) anchor.encDist = w.optDouble("_encountDistance")
                if (w.has("_nextEncountDistance")) anchor.nextEnc = w.optDouble("_nextEncountDistance")
                if (w.has("_positionX") && w.has("_positionZ")) {
                    anchor.pos = w.optDouble("_positionX") to w.optDouble("_positionZ")
                }
                if (w.has("_currentFieldLabel")) anchor.curLabel = w.optString("_currentFieldLabel")
                if (w.has("_currentAreaName")) anchor.curArea = w.optString("_currentAreaName")
                anchor.wsFile = ws.fullPath
            }

            mazeEntries.maxWithOrNull(compareBy<FoundEntry> { it.score }.thenBy { it.mtime })?.let { mz ->
                val m = mz.obj
                if (m.has("_fieldNum")) anchor.fieldNum = m.optInt("_fieldNum")
                if (m.has("_masterExpeditionFieldId")) anchor.masterFieldId = m.optInt("_masterExpeditionFieldId")
                if (m.has("_randomEncountCount")) anchor.rc = m.optInt("_randomEncountCount")
                if (m.has("_symbolEncountCount")) anchor.sc = m.optInt("_symbolEncountCount")
                anchor.mazeFile = mz.fullPath
            }
        }

        anchor.inMaze = anchor.fieldNum > 0
        if (anchor.masterFieldId != 0) {
            data.masterIdToLabel[anchor.masterFieldId]?.let { anchor.mapId = it }
        }
        if (anchor.mapId.isNullOrEmpty() && anchor.curLabel?.startsWith("JEE") == true) {
            anchor.mapId = anchor.curLabel
        }
        return anchor
    }
}
