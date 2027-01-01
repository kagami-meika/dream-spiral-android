package com.dreamspiral.android.core

import com.dreamspiral.android.adb.AdbManager
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class LiveSnapshot(
    val anchor: FullAnchor,
    val rate: Int,
    val wins: Int,
    val stamp: String,
    val energy: Int,
    val minHpPermille: Int,
    val startTime: Long
)

data class BossTip(val headline: String, val detail: String, val severity: String)
data class LiveNotice(val text: String, val severity: String)
data class NextDropInfo(val rarityKey: String, val name: String, val slotLabel: String, val timing: String, val isImminent: Boolean)

data class LiveHudState(
    val hasSnapshot: Boolean = false,
    val inMaze: Boolean = false,
    val floor: Int = 0,
    val rate: Int = 0,
    val energy: Int = -1,
    val minHpPermille: Int = -1,
    val vitalBattles: Int = 0,
    val remainingHardCap: Int = 0,
    val anchorLine: String = "等待连接无线调试…",
    val vitalLine: String = "",
    val hasPlan: Boolean = false,
    val roundIndex: Int = 0,
    val totalRounds: Int = 0,
    val roundTitle: String = "未选定方案",
    val remainingHeadline: String = "在主界面演算并选中一条方案即可开始跟打",
    val currentFloorAction: String = "",
    val nextFloorHint: String = "",
    val nextDrops: List<NextDropInfo> = emptyList(),
    val bossAdvice: BossTip? = null,
    val alert: LiveNotice? = null,
    val isDrifted: Boolean = false,
    val planCompleted: Boolean = false
)

object AdbLiveSaveReader {
    suspend fun buildLiveStamp(adb: AdbManager, savePath: String, wsPath: String?, mazePath: String?, hpPath: String?): String {
        val paths = listOfNotNull(savePath, wsPath, mazePath, hpPath)
        val mtimes = adb.statMtimes(paths)
        return "${mtimes[savePath] ?: 0}|${mtimes[wsPath] ?: 0}|${mtimes[mazePath] ?: 0}|${mtimes[hpPath] ?: 0}"
    }

    suspend fun readMinHpPermille(adb: AdbManager, hpPath: String?): Int {
        if (hpPath.isNullOrBlank()) return -1
        return try {
            val raw = adb.readFileBytes(hpPath)
            val root = SeedReader.decryptJson(raw) as? JSONArray ?: return -1
            if (root.length() == 0) return -1
            val chars = root.optJSONObject(0)?.optJSONArray("_characterStatus") ?: return -1
            var minPermille = 1000
            var valid = 0
            for (i in 0 until chars.length()) {
                val ch = chars.optJSONObject(i) ?: continue
                if (!ch.has("_savedHp") || !ch.has("_savedMaxHp")) continue
                val hp = ch.optInt("_savedHp", -1)
                val maxHp = ch.optInt("_savedMaxHp", -1)
                if (maxHp < 1 || hp < 0 || hp > maxHp) continue
                val permille = if (hp > 1) (hp * 1000.0 / maxHp).roundToInt() else 0
                if (permille < minPermille) minPermille = permille
                valid++
            }
            if (valid > 0) minPermille else -1
        } catch (_: Throwable) {
            -1
        }
    }

    suspend fun readFastSnapshot(
        adb: AdbManager,
        data: GameData,
        savePath: String,
        wsPath: String?,
        mazePath: String?,
        hpPath: String?
    ): LiveSnapshot {
        val stampBefore = buildLiveStamp(adb, savePath, wsPath, mazePath, hpPath)
        val anchor = FullAnchor(path = savePath, wsFile = wsPath, mazeFile = mazePath)

        val saveRoot = SeedReader.decryptJson(adb.readFileBytes(savePath))
        for ((lt, isS18) in listOf(18 to true, 14 to false)) {
            val st = SeedReader.extractStream(saveRoot, lt) ?: continue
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

        if (!wsPath.isNullOrBlank()) {
            try {
                val wsRoot = SeedReader.decryptJson(adb.readFileBytes(wsPath))
                findBestObject(wsRoot, "_encountDistance", "_currentFieldLabel")?.let { w ->
                    if (w.has("_encountDistance")) anchor.encDist = w.optDouble("_encountDistance")
                    if (w.has("_nextEncountDistance")) anchor.nextEnc = w.optDouble("_nextEncountDistance")
                    if (w.has("_positionX") && w.has("_positionZ")) {
                        anchor.pos = w.optDouble("_positionX") to w.optDouble("_positionZ")
                    }
                    if (w.has("_currentFieldLabel")) anchor.curLabel = w.optString("_currentFieldLabel")
                    if (w.has("_currentAreaName")) anchor.curArea = w.optString("_currentAreaName")
                }
            } catch (_: Throwable) {
            }
        }

        var rate = 0
        var wins = 0
        var energy = -1
        var startTime = 0L

        if (!mazePath.isNullOrBlank()) {
            try {
                val mzRoot = SeedReader.decryptJson(adb.readFileBytes(mazePath))
                findBestObject(mzRoot, "_fieldNum", "_masterExpeditionFieldId")?.let { m ->
                    if (m.has("_fieldNum")) anchor.fieldNum = m.optInt("_fieldNum")
                    if (m.has("_masterExpeditionFieldId")) anchor.masterFieldId = m.optInt("_masterExpeditionFieldId")
                    if (m.has("_randomEncountCount")) anchor.rc = m.optInt("_randomEncountCount")
                    if (m.has("_symbolEncountCount")) anchor.sc = m.optInt("_symbolEncountCount")
                    if (m.has("_consumeRate")) rate = m.optInt("_consumeRate")
                    if (m.has("_battleClearCount")) wins = m.optInt("_battleClearCount")
                    if (m.has("_cost")) {
                        val rawCost = m.optInt("_cost", -1)
                        energy = if (rawCost in 0..100) rawCost else -1
                    }
                    if (m.has("_startTime")) startTime = m.optLong("_startTime", 0L)
                }
            } catch (_: Throwable) {
            }
        }

        anchor.inMaze = anchor.fieldNum > 0
        if (anchor.masterFieldId != 0) data.masterIdToLabel[anchor.masterFieldId]?.let { anchor.mapId = it }
        if (anchor.mapId.isNullOrEmpty() && anchor.curLabel?.startsWith("JEE") == true) anchor.mapId = anchor.curLabel

        val minHp = readMinHpPermille(adb, hpPath)
        val stampAfter = buildLiveStamp(adb, savePath, wsPath, mazePath, hpPath)
        return LiveSnapshot(anchor, rate, wins, stampAfter.ifEmpty { stampBefore }, energy, minHp, startTime)
    }

    private fun findBestObject(root: Any?, propA: String, propB: String): JSONObject? {
        var best: JSONObject? = null
        var bestScore = -1
        fun walk(el: Any?, depth: Int) {
            if (el == null || depth > 6) return
            when (el) {
                is JSONObject -> {
                    if (el.has(propA) || el.has(propB)) {
                        var score = 0
                        if (el.optString("_currentFieldLabel", "").startsWith("JEE")) score += 1000
                        if (el.optInt("_fieldNum", 0) > 0) score += 500
                        if (el.has(propA)) score += 20
                        if (el.has(propB)) score += 20
                        if (score > bestScore) { bestScore = score; best = el }
                    }
                    val keys = el.keys()
                    while (keys.hasNext()) walk(el.opt(keys.next()), depth + 1)
                }
                is JSONArray -> {
                    val lim = min(el.length(), 500)
                    for (i in 0 until lim) walk(el.opt(i), depth + 1)
                }
            }
        }
        walk(root, 0)
        return best
    }
}

class BossEnergyAdvisor {
    private var restRunStartTime = 0L
    private var lastBossEnergy = -1
    private var savedRest = false
    private var usedRest = false

    fun reset() {
        restRunStartTime = 0L
        lastBossEnergy = -1
        savedRest = false
        usedRest = false
    }

    companion object {
        fun fights(a: FullAnchor, wins: Int = 0, bossFloor: Int = 55): Int {
            var sc = a.sc ?: 0
            val bossCleared = a.inMaze && (a.fieldNum > bossFloor || (a.fieldNum == bossFloor && wins > 0))
            if (bossCleared && sc > 0) sc--
            return (a.rc ?: 0) + sc
        }

        fun energyCostPerBattle(turns: Int): Int = 7 + 3 * (turns.coerceIn(1, 4) - 1)

        fun roundCap(turns: Int): Int {
            val t = turns.coerceIn(1, 4)
            val cost = energyCostPerBattle(t)
            return if (t == 1) 19 else max(1, (100 + cost - 1) / cost + 5 / t - 1)
        }

        fun vitalBattles(inMaze: Boolean, energy: Int, hpPermille: Int, turns: Int): Int {
            val t = turns.coerceIn(1, 4)
            if (!inMaze) return roundCap(t)
            if (energy < 0) return 0
            val cost = energyCostPerBattle(t)
            val energyBattles = (energy + cost - 1) / cost
            val hpBattles = if (hpPermille >= 0) ((hpPermille + 5) / 200).coerceIn(0, 5) / t else 0
            return energyBattles + hpBattles
        }

        fun remainingHardCap(a: FullAnchor, wins: Int, energy: Int, hpPermille: Int, turns: Int, bossFloor: Int = 55): Int =
            min(max(0, 20 - fights(a, wins, bossFloor)), vitalBattles(a.inMaze, energy, hpPermille, turns))

        fun shouldSaveRestForLater(energy: Int, turns: Int): Boolean =
            turns.coerceIn(1, 4) == 1 && energy in 1..7 && max(0, energy + 5 - 7) == 0

        fun evaluateLastBattleNotice(snap: LiveSnapshot, remainingPlanned: Int, nextIsBoss: Boolean, vitalBattles: Int): LiveNotice? {
            if (!snap.anchor.inMaze) return null
            if (vitalBattles <= 0 && snap.energy >= 0) return LiveNotice("余量不足，请先停下核对能量与 HP", "err")
            val targetLabel = if (nextIsBoss) "首领" else "小怪"
            if (remainingPlanned == 1) {
                return if (vitalBattles <= 1 && snap.energy >= 0) {
                    LiveNotice("最后一战 · $targetLabel，当前余量预计仅够这场", "warn")
                } else {
                    LiveNotice("本轮最后一战 · $targetLabel，打完核对掉落", "info")
                }
            }
            if (remainingPlanned > 1 && vitalBattles == 1 && snap.energy >= 0) {
                val msg = if (snap.energy == 0) "能量已空，剩余 HP 估计只够 1 战" else "能量与 HP 估计仅够 1 战，注意续航"
                return LiveNotice(msg, "warn")
            }
            return null
        }
    }

    fun observeRest(snap: LiveSnapshot, turns: Int, bossFloor: Int = 55) {
        if (!snap.anchor.inMaze) { reset(); return }
        if (snap.startTime > 0 && snap.startTime != restRunStartTime) {
            restRunStartTime = snap.startTime
            lastBossEnergy = -1
            savedRest = false
            usedRest = false
        }
        if (snap.anchor.fieldNum == bossFloor && snap.energy >= 0) {
            if (lastBossEnergy >= 0 && snap.energy > lastBossEnergy) usedRest = true
            if (snap.wins == 0 && !usedRest && shouldSaveRestForLater(snap.energy, turns)) savedRest = true
            lastBossEnergy = snap.energy
        }
    }

    fun evaluateBossTip(snap: LiveSnapshot, plannedPostQ: Int, turns: Int, bossFloor: Int = 55): BossTip? {
        if (!snap.anchor.inMaze || snap.anchor.fieldNum != bossFloor) return null
        val en = snap.energy
        val nextF = bossFloor + 1
        return if (snap.wins == 0) {
            when {
                en >= 0 && !usedRest && (savedRest || shouldSaveRestForLater(en, turns)) ->
                    BossTip("${bossFloor}F 剩 $en 点能量：先打首领，别先补 +5", "当前 1T 清场先吃 +5 会被首领战直接耗光，打完再补。", "warn")
                en >= 0 && plannedPostQ > 0 ->
                    BossTip("${bossFloor}F 首领层（能量 $en）：换主力队打 BOSS", "打完首领后还需推进 $plannedPostQ 战。", "info")
                else ->
                    BossTip("${bossFloor}F 首领层：换主力队打 BOSS", "本轮首领后无后续场次，打完直接撤退。", "info")
            }
        } else {
            when {
                plannedPostQ > 0 && usedRest ->
                    BossTip("${bossFloor}F 首领已击破（已吃 +5）", "继续前往 ${nextF}F+ 完成剩余 $plannedPostQ 战。", "ok")
                plannedPostQ > 0 ->
                    BossTip("${bossFloor}F 首领已击破：现在补 +5 再继续", "本轮后置还需 $plannedPostQ 战，补完休息点再进 ${nextF}F。", "warn")
                else ->
                    BossTip("${bossFloor}F 首领已击破：本轮到此结束，可撤退", "核对掉落后即可退出迷宫。", "ok")
            }
        }
    }
}

class LiveTrackerSession {
    private data class PlanProgress(val roundIndex: Int, val baseFights: Int, val originFloor: Int, val init0BaseFights: Int, val init0OriginFloor: Int)
    private val planProgress = HashMap<String, PlanProgress>()

    var plan: AutoPlanRecord? = null
        private set
    var roundIndex: Int = 0
        private set
    var roundBaseFights: Int = 0
        private set
    var roundOriginFloor: Int = 0
        private set
    private var init0BaseFights: Int = 0
    private var init0OriginFloor: Int = 0
    var lastSnapshot: LiveSnapshot? = null
        private set
    val advisor = BossEnergyAdvisor()

    fun currentBossFloor(): Int =
        plan?.mapMeta?.getOrNull(roundIndex)?.floors?.firstOrNull { it.type == "Boss" }?.floor ?: 55

    private fun planKey(p: AutoPlanRecord): String =
        p.segs.joinToString(";") { "${it.m}:${it.p}:${it.q}" }

    private fun saveCurrentProgress() {
        val p = plan ?: return
        if (p.segs.isNotEmpty()) {
            planProgress[planKey(p)] = PlanProgress(roundIndex, roundBaseFights, roundOriginFloor, init0BaseFights, init0OriginFloor)
        }
    }

    fun attachPlan(newPlan: AutoPlanRecord?, planAnchor: LiveSnapshot?, planStartedInMaze: Boolean, turns: Int = 1) {
        if (newPlan == null) {
            planProgress.clear()
            plan = null
            roundIndex = 0
            roundBaseFights = 0
            roundOriginFloor = 0
            init0BaseFights = 0
            init0OriginFloor = 0
            advisor.reset()
            return
        }
        saveCurrentProgress()
        plan = newPlan
        val saved = planProgress[planKey(newPlan)]
        if (saved != null) {
            roundIndex = saved.roundIndex.coerceIn(0, newPlan.segs.size)
            roundBaseFights = saved.baseFights
            roundOriginFloor = saved.originFloor
            init0BaseFights = saved.init0BaseFights
            init0OriginFloor = saved.init0OriginFloor
        } else {
            roundIndex = 0
            if (planStartedInMaze && planAnchor?.anchor?.inMaze == true) {
                val bf = currentBossFloor()
                roundBaseFights = BossEnergyAdvisor.fights(planAnchor.anchor, planAnchor.wins, bf)
                roundOriginFloor = planAnchor.anchor.fieldNum
                init0BaseFights = roundBaseFights
                init0OriginFloor = roundOriginFloor
            } else {
                roundBaseFights = 0
                roundOriginFloor = 0
                init0BaseFights = 0
                init0OriginFloor = 0
            }
            saveCurrentProgress()
        }
        advisor.reset()
        (lastSnapshot ?: planAnchor)?.let { advisor.observeRest(it, turns, currentBossFloor()) }
    }

    fun stepRound(delta: Int, current: LiveSnapshot?, turns: Int = 1) {
        val segs = plan?.segs ?: return
        if (segs.isEmpty()) return
        val next = (roundIndex + delta).coerceIn(0, segs.size - 1)
        if (next != roundIndex) {
            roundIndex = next
            if (next == 0) {
                roundBaseFights = init0BaseFights
                roundOriginFloor = init0OriginFloor
            } else {
                roundBaseFights = 0
                roundOriginFloor = 0
            }
            saveCurrentProgress()
            advisor.reset()
            current?.let { advisor.observeRest(it, turns, currentBossFloor()) }
        }
    }

    fun applySnapshot(fresh: LiveSnapshot, turns: Int) {
        val prev = lastSnapshot
        val isNextRun = prev != null && prev.anchor.inMaze && fresh.anchor.inMaze &&
            prev.startTime > 0 && fresh.startTime > 0 && prev.startTime != fresh.startTime
        val isRunFinished = prev != null && prev.anchor.inMaze && (!fresh.anchor.inMaze || isNextRun)
        if (plan != null && plan!!.segs.isNotEmpty() && isRunFinished) {
            if (roundIndex < plan!!.segs.size) roundIndex++
            roundBaseFights = 0
            roundOriginFloor = 0
            saveCurrentProgress()
            advisor.reset()
        }
        lastSnapshot = fresh
        advisor.observeRest(fresh, turns, currentBossFloor())
    }

    fun buildHud(
        snap: LiveSnapshot?,
        turns: Int,
        engine: RouteEngine,
        data: GameData,
        lang: String = "cn",
        showLowRarity: Boolean = false
    ): LiveHudState {
        if (snap == null) {
            return LiveHudState(
                hasSnapshot = false,
                hasPlan = plan != null && plan!!.segs.isNotEmpty(),
                anchorLine = "尚未读取到存档",
                remainingHeadline = "先完成无线调试连接并读档"
            )
        }
        val a = snap.anchor
        val activeBossFloor = currentBossFloor()
        val vital = BossEnergyAdvisor.vitalBattles(a.inMaze, snap.energy, snap.minHpPermille, turns)
        val hardCap = BossEnergyAdvisor.remainingHardCap(a, snap.wins, snap.energy, snap.minHpPermille, turns, activeBossFloor)
        val floorTxt = if (a.inMaze) "${a.fieldNum}F（迷宫内）" else "${if (a.fieldNum > 0) a.fieldNum else 51}F（迷宫外）"
        val rateTxt = if (a.inMaze && snap.rate > 0) " · ${snap.rate}x" else ""
        val encTxt = if (a.encDist != null) " · 暗雷 %.0f/%s".format(a.encDist, a.nextEnc?.let { "%.0f".format(it) } ?: "—") else ""
        val enTxt = if (a.inMaze && snap.energy >= 0) "能量 ${snap.energy}" else "能量 —"
        val hpTxt = if (snap.minHpPermille >= 0) "最低HP %.0f%%".format(snap.minHpPermille / 10.0) else "最低HP —"
        val vitalTxt = if (a.inMaze) {
            "$enTxt · $hpTxt · ${turns}T 余量约 $vital 战（本轮上限剩 $hardCap 战）"
        } else {
            "$hpTxt · ${turns}T 单轮预计上限 ${BossEnergyAdvisor.roundCap(turns)} 战"
        }

        val curPlan = plan
        if (curPlan == null || curPlan.segs.isEmpty()) {
            return LiveHudState(
                hasSnapshot = true, inMaze = a.inMaze, floor = a.fieldNum, rate = snap.rate,
                energy = snap.energy, minHpPermille = snap.minHpPermille,
                vitalBattles = vital, remainingHardCap = hardCap,
                anchorLine = "$floorTxt$rateTxt$encTxt", vitalLine = vitalTxt,
                hasPlan = false
            )
        }

        if (roundIndex >= curPlan.segs.size) {
            return LiveHudState(
                hasSnapshot = true, inMaze = a.inMaze, floor = a.fieldNum, rate = snap.rate,
                energy = snap.energy, minHpPermille = snap.minHpPermille,
                vitalBattles = vital, remainingHardCap = hardCap,
                anchorLine = "$floorTxt$rateTxt$encTxt", vitalLine = vitalTxt,
                hasPlan = true, roundIndex = curPlan.segs.size, totalRounds = curPlan.segs.size,
                roundTitle = "全部 ${curPlan.segs.size} 轮已完成",
                remainingHeadline = "方案执行完毕，核对目标掉落",
                planCompleted = true,
                alert = LiveNotice("全部轮次已完成", "ok")
            )
        }

        val seg = curPlan.segs[roundIndex]
        val meta = curPlan.mapMeta.getOrNull(roundIndex)
        val segSummary = when {
            seg.q == -1 -> "道中 ${seg.p} 战撤退"
            seg.q > 0 -> "道中 ${seg.p} → BOSS → 后置 ${seg.q}"
            else -> "道中 ${seg.p} → BOSS"
        }
        val roundTitle = "第 ${roundIndex + 1}/${curPlan.segs.size} 轮 · ${seg.m}x · $segSummary"
        val hudBossFloor = meta?.floors?.firstOrNull { it.type == "Boss" }?.floor ?: activeBossFloor
        val curFights = if (a.inMaze) BossEnergyAdvisor.fights(a, snap.wins, hudBossFloor) else 0
        val deltaFights = max(0, curFights - roundBaseFights)

        var remainingPlanned = 0
        var nextIsBoss = false
        val remainingHeadline: String = when {
            !a.inMaze -> {
                remainingPlanned = seg.p + max(0, seg.q) + if (seg.q >= 0) 1 else 0
                "请以 ${seg.m} 倍生命石进迷宫（$segSummary）"
            }
            seg.q == -1 -> {
                val rem = max(0, seg.p - deltaFights)
                remainingPlanned = rem
                if (rem > 0) "剩余 $rem 战后撤退（已打 $deltaFights/${seg.p}）" else "已打满本轮场次，可直接撤退"
            }
            else -> {
                val remPre = max(0, seg.p - deltaFights)
                val bossDone = a.fieldNum > hudBossFloor || (a.fieldNum == hudBossFloor && snap.wins > 0)
                if (!bossDone) {
                    if (remPre > 0) {
                        remainingPlanned = remPre + 1 + seg.q
                        "道中剩余 $remPre 战 → ${hudBossFloor}F BOSS（已打 $deltaFights/${seg.p}）"
                    } else {
                        nextIsBoss = true
                        remainingPlanned = 1 + seg.q
                        if (a.fieldNum == hudBossFloor) "已到 ${hudBossFloor}F：直接打 BOSS" else "道中已够，直奔 ${hudBossFloor}F 打 BOSS"
                    }
                } else {
                    val postDone = max(0, deltaFights - seg.p)
                    val remPost = max(0, seg.q - postDone)
                    remainingPlanned = remPost
                    if (remPost > 0) "首领已过 · 后置剩余 $remPost 战" else "本轮已全部打完，可撤退"
                }
            }
        }

        var curAction = ""
        var nextHint = ""
        if (meta != null && meta.floors.isNotEmpty()) {
            val preFl = meta.floors.takeWhile { it.type != "Boss" }.filter { !a.inMaze || it.floor >= a.fieldNum }
            val (aEff, bEff) = EncounterBudget.rangeParams(data.model, listOf("Normal"))
            val remEnc = if (a.inMaze && a.nextEnc != null && a.encDist != null) max(0.0, a.nextEnc!! - a.encDist!!) else null
            val remP = if (a.inMaze) max(0, seg.p - deltaFights) else seg.p
            val plan2d = engine.computeFloorBattlePlan(preFl, remP, aEff, bEff, remEnc)
            val targetFloor = if (a.inMaze) a.fieldNum else 51
            meta.floors.firstOrNull { it.floor == targetFloor }?.let {
                curAction = describeFloor(it, meta, seg, plan2d, engine, data, lang, hudBossFloor)
            }
            meta.floors.firstOrNull { it.floor == targetFloor + 1 }?.let {
                nextHint = "下层 " + describeFloor(it, meta, seg, plan2d, engine, data, lang, hudBossFloor)
            }
        }

        val curBossDone = a.inMaze && seg.q >= 0 && (a.fieldNum > hudBossFloor || (a.fieldNum == hudBossFloor && snap.wins > 0))
        val nextDrops = findNextDrops(curPlan, roundIndex + 1, a.inMaze, deltaFights, seg.p, curBossDone, engine, lang, showLowRarity)
        val drift = detectDrift(roundBaseFights, roundOriginFloor, snap, meta, seg, hudBossFloor)
        val bossTip = if (seg.q >= 0) advisor.evaluateBossTip(snap, max(0, seg.q), turns, hudBossFloor) else null
        val alert = if (drift != null) LiveNotice(drift, "err") else BossEnergyAdvisor.evaluateLastBattleNotice(snap, remainingPlanned, nextIsBoss, vital)

        return LiveHudState(
            hasSnapshot = true, inMaze = a.inMaze, floor = a.fieldNum, rate = snap.rate,
            energy = snap.energy, minHpPermille = snap.minHpPermille,
            vitalBattles = vital, remainingHardCap = hardCap,
            anchorLine = "$floorTxt$rateTxt$encTxt", vitalLine = vitalTxt,
            hasPlan = true, roundIndex = roundIndex, totalRounds = curPlan.segs.size,
            roundTitle = roundTitle, remainingHeadline = remainingHeadline,
            currentFloorAction = curAction, nextFloorHint = nextHint,
            nextDrops = nextDrops, bossAdvice = bossTip, alert = alert,
            isDrifted = drift != null
        )
    }

    private fun detectDrift(baseFights: Int, originFloor: Int, now: LiveSnapshot, meta: SegmentMapMeta?, seg: SegSpec, bossFloor: Int = 55): String? {
        if (!now.anchor.inMaze) return null
        if (now.rate > 0 && now.rate != seg.m) return "倍率不符：当前 ${now.rate}x，方案要求 ${seg.m}x"
        if (originFloor > 0 && now.anchor.fieldNum < originFloor) return "楼层回退：当前 ${now.anchor.fieldNum}F"
        meta?.exitFloor?.let { ef -> if (now.anchor.fieldNum > ef) return "已超过本轮撤退层 ${ef}F" }
        val delta = BossEnergyAdvisor.fights(now.anchor, now.wins, bossFloor) - baseFights
        val totalMobs = seg.p + max(0, seg.q)
        if (delta < 0) return "战斗计数回退，请重新读档"
        if (delta > totalMobs) return "道中场次超出：已打 $delta 战，上限 $totalMobs 战"
        if (seg.q >= 0 && now.anchor.fieldNum >= bossFloor && delta < seg.p) return "已到 ${now.anchor.fieldNum}F 但道中不足：$delta/${seg.p} 战"
        return null
    }

    private fun findNextDrops(
        plan: AutoPlanRecord, currentRound1: Int, inMaze: Boolean,
        deltaFights: Int, segP: Int, bossDone: Boolean,
        engine: RouteEngine, lang: String, showLowRarity: Boolean
    ): List<NextDropInfo> {
        fun phaseRank(tag: String) = when (tag) { "b", "B", "BOSS" -> 1; "q", "N后" -> 2; else -> 0 }
        var best: RawHit? = null
        val batch = ArrayList<Triple<RawHit, String, String>>()
        for (h in plan.hits) {
            val res = engine.resolve(h.gv, h.fv, lang)
            val isSsr = res.rk2 == "SSR通用" || res.rk2 == "SSR专属"
            if (!isSsr && !showLowRarity) continue
            if (h.segIdx < currentRound1) continue
            if (h.segIdx == currentRound1 && inMaze) {
                val ph = phaseRank(h.tag)
                if (ph == 0 && (bossDone || h.battle <= deltaFights)) continue
                if (ph == 1 && bossDone) continue
                if (ph == 2) {
                    val postDone = if (bossDone) max(0, deltaFights - segP) else 0
                    if (h.battle <= postDone) continue
                }
            }
            if (best == null) {
                best = h
                batch.add(Triple(h, res.rk2, res.name))
            } else {
                val cmp = compareBattle(h, best)
                if (cmp < 0) {
                    best = h
                    batch.clear()
                    batch.add(Triple(h, res.rk2, res.name))
                } else if (cmp == 0) {
                    batch.add(Triple(h, res.rk2, res.name))
                }
            }
        }
        if (best == null || batch.isEmpty()) return emptyList()
        val ph = phaseRank(best.tag)
        val baseTiming = when (ph) {
            1 -> "第${best.segIdx}轮 · BOSS"
            2 -> "第${best.segIdx}轮 · BOSS后第${best.battle}场"
            else -> "第${best.segIdx}轮 · 小怪第${best.battle}场"
        }
        var imminent = false
        var suffix = ""
        if (best.segIdx == currentRound1 && inMaze) {
            when (ph) {
                0 -> {
                    val diff = best.battle - deltaFights
                    if (diff == 1) { suffix = " · 下场即掉"; imminent = true }
                    else if (diff > 1) suffix = " · 还差 $diff 战"
                }
                1 -> {
                    val remPre = max(0, segP - deltaFights)
                    if (remPre == 0) { suffix = " · 本场BOSS"; imminent = true }
                    else suffix = " · 道中剩 $remPre 战后打BOSS"
                }
                else -> {
                    val postDone = if (bossDone) max(0, deltaFights - segP) else 0
                    val diff = best.battle - postDone
                    if (bossDone && diff == 1) { suffix = " · 下场即掉"; imminent = true }
                    else if (bossDone && diff > 1) suffix = " · 后置还差 $diff 战"
                }
            }
        }
        val fullTiming = baseTiming + suffix
        return batch
            .sortedBy { it.first.pos }
            .map { (hit, rk, nm) -> NextDropInfo(rk, nm, "编队第 ${hit.pos + 1} 位", fullTiming, imminent) }
    }

    private fun compareBattle(a: RawHit, b: RawHit): Int {
        fun ph(tag: String) = when (tag) { "b", "B", "BOSS" -> 1; "q", "N后" -> 2; else -> 0 }
        var c = a.segIdx.compareTo(b.segIdx); if (c != 0) return c
        c = ph(a.tag).compareTo(ph(b.tag)); if (c != 0) return c
        return a.battle.compareTo(b.battle)
    }

    private fun describeFloor(
        f: FloorInfo, meta: SegmentMapMeta, seg: SegSpec,
        plan: FloorBattlePlan, engine: RouteEngine, data: GameData, lang: String, bossFloor: Int = 55
    ): String {
        val typeCn = GameData.mapTypeCn(f.type).replace("图", "")
        val norm = GameData.normType(f.type)
        val parts = ArrayList<String>()
        if (f.isFork && f.candidates.size > 1 && f.selIdx in f.candidates.indices) {
            val sel = f.candidates[f.selIdx]
            val ev = data.fieldEventText(sel.type, f.selIdx, lang)
            parts.add("分岔选第 ${f.selIdx + 1} 项(${GameData.mapTypeCn(sel.type)})" + if (!ev.isNullOrEmpty()) "「$ev」" else "")
        }
        when (norm) {
            "Boss" -> parts.add(if (seg.q > 0) "打 BOSS 后继续 ${bossFloor + 1}F+" else "打 BOSS 后撤退")
            "MonsterHouse" -> {
                val (sOn, sTot) = data.symbolsOf(f.map)
                parts.add(if (sTot > 0) "怪屋无暗雷（最少 $sOn 战 / 最多 $sTot 战）" else "怪屋无暗雷")
            }
            else -> {
                val (cap, capKind) = engine.floorCap(f)
                if (cap != null) parts.add("上限 $cap 战($capKind)")
                if (plan.topupFloor == f.floor && plan.topupN > 0) parts.add("本层绕路补约 ${plan.topupN} 战")
                if (f.floor > bossFloor && seg.q > 0) parts.add("BOSS 后补足 ${seg.q} 战")
                if (parts.isEmpty()) parts.add("正常推进")
            }
        }
        if (meta.kind == "exit_only" && meta.exitFloor == f.floor) parts.add("本层撤退")
        return "${f.floor}F $typeCn · ${parts.joinToString(" · ")}"
    }
}
