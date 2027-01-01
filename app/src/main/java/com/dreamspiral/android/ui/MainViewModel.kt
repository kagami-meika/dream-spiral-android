package com.dreamspiral.android.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dreamspiral.android.adb.AdbConnectionStatus
import com.dreamspiral.android.adb.AdbManager
import com.dreamspiral.android.adb.AdbMdnsDiscovery
import com.dreamspiral.android.adb.AdbUiState
import com.dreamspiral.android.core.AdbLiveSaveReader
import com.dreamspiral.android.core.AutoPlanRecord
import com.dreamspiral.android.core.AutoRouteResult
import com.dreamspiral.android.core.FullAnchor
import com.dreamspiral.android.core.GameData
import com.dreamspiral.android.core.LiveHudState
import com.dreamspiral.android.core.LiveSnapshot
import com.dreamspiral.android.core.LiveTrackerSession
import com.dreamspiral.android.core.MapPredictor
import com.dreamspiral.android.core.RouteEngine
import com.dreamspiral.android.overlay.LiveHudBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

data class MainUiState(
    val adb: AdbUiState = AdbUiState(),
    val dataLoaded: Boolean = false,
    val dataWarnings: List<String> = emptyList(),
    val anchor: FullAnchor? = null,
    val statusText: String = "请先通过无线调试连接本地 ADB",
    val isBusy: Boolean = false,
    val targetN: String = "1",
    val maxFields: String = "120",
    val segMax: String = "20",
    val filterWords: String = "",
    val quotaSpec: String = "",
    val multSelected: Set<Int> = setOf(1, 2, 3, 4, 5),
    val showLowRarity: Boolean = false,
    val lang: String = "cn",
    val turns: Int = 1,
    val result: AutoRouteResult? = null,
    val selectedPlanIndex: Int = 0,
    val isLiveTracking: Boolean = false,
    val hud: LiveHudState = LiveHudState()
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val appCtx = application.applicationContext
    val adb = AdbManager.getInstance(appCtx)
    val gameData = GameData(appCtx)
    val engine = RouteEngine(gameData)
    private val predictor = MapPredictor(gameData)
    private val liveSession = LiveTrackerSession()

    private val _ui = MutableStateFlow(
        MainUiState(
            dataLoaded = gameData.isLoaded,
            dataWarnings = gameData.warnings.toList()
        )
    )
    val ui: StateFlow<MainUiState> = _ui.asStateFlow()

    private var searchJob: Job? = null
    private var livePollJob: Job? = null
    private var cancelFlag = AtomicBoolean(false)

    init {
        startLivePolling()
        viewModelScope.launch {
            adb.uiState.collect { st ->
                _ui.update { it.copy(adb = st) }
                if (st.status == AdbConnectionStatus.CONNECTED && st.detectedSavePath != null && _ui.value.anchor == null) {
                    readSaveNow()
                }
            }
        }
    }

    fun updateTargetN(v: String) = _ui.update { it.copy(targetN = v) }
    fun updateMaxFields(v: String) = _ui.update { it.copy(maxFields = v) }
    fun updateSegMax(v: String) = _ui.update { it.copy(segMax = v) }
    fun updateFilterWords(v: String) = _ui.update { it.copy(filterWords = v) }
    fun updateQuotaSpec(v: String) = _ui.update { it.copy(quotaSpec = v) }

    fun toggleMult(m: Int) = _ui.update { st ->
        val next = st.multSelected.toMutableSet()
        if (m in next && next.size > 1) next.remove(m) else next.add(m)
        st.copy(multSelected = next)
    }

    fun toggleLowRarity() {
        _ui.update { it.copy(showLowRarity = !it.showLowRarity) }
        refreshHudOnly()
    }

    fun toggleLang() {
        _ui.update { it.copy(lang = if (it.lang == "cn") "ja" else "cn") }
        refreshHudOnly()
    }

    fun setTurns(t: Int) {
        val clamped = t.coerceIn(1, 4)
        _ui.update { it.copy(turns = clamped) }
        liveSession.lastSnapshot?.let { liveSession.advisor.observeRest(it, clamped, liveSession.currentBossFloor()) }
        refreshHudOnly()
    }

    fun quickAutoConnect() {
        viewModelScope.launch {
            _ui.update { it.copy(isBusy = true, statusText = "正在通过 mDNS 搜索已配对的无线调试端口…") }
            val mdns = AdbMdnsDiscovery(appCtx)
            mdns.start()
            val ep = withTimeoutOrNull(8000L) {
                mdns.state.firstOrNull { it.connect != null }?.connect
            }
            mdns.stop()
            if (ep == null) {
                _ui.update {
                    it.copy(
                        isBusy = false,
                        statusText = "未发现无线调试端口，请确认已在开发者选项开启「无线调试」"
                    )
                }
                return@launch
            }
            val res = adb.connectDevice(ep.host, ep.port)
            _ui.update {
                it.copy(
                    isBusy = false,
                    statusText = if (res.getOrNull() == true) "已连接 ${ep.host}:${ep.port}" else adb.uiState.value.message
                )
            }
        }
    }

    fun readSaveNow() {
        viewModelScope.launch {
            if (adb.uiState.value.status != AdbConnectionStatus.CONNECTED) {
                _ui.update { it.copy(statusText = "请先连接本地无线调试") }
                return@launch
            }
            _ui.update { it.copy(isBusy = true, statusText = "正在通过本地 ADB 读取并解密存档…") }
            try {
                val path = adb.uiState.value.detectedSavePath ?: adb.locateSavePath()
                if (path == null) {
                    _ui.update { it.copy(isBusy = false, statusText = "未找到 _bcdb0_ 存档，请先进入游戏打一场梦幻螺旋") }
                    return@launch
                }
                val anchor = withContext(Dispatchers.IO) {
                    predictor.readFullAnchorViaAdb(adb, path)
                }
                val dir = path.substringBeforeLast('/', "")
                val hpPath = if (dir.isNotEmpty()) "$dir/${AdbManager.HP_FILE_NAME}" else null
                val snap = withContext(Dispatchers.IO) {
                    AdbLiveSaveReader.readFastSnapshot(adb, gameData, path, anchor.wsFile, anchor.mazeFile, hpPath)
                }
                liveSession.applySnapshot(snap, _ui.value.turns)
                val hud = liveSession.buildHud(snap, _ui.value.turns, engine, gameData, _ui.value.lang, _ui.value.showLowRarity)
                LiveHudBus.publish(hud)
                _ui.update {
                    it.copy(
                        isBusy = false,
                        anchor = anchor,
                        hud = hud,
                        statusText = "读档成功 · stream18=${anchor.s18?.idx ?: "-"} · ${if (anchor.inMaze) "${anchor.fieldNum}F(迷宫内)" else "迷宫外"}"
                    )
                }
            } catch (t: Throwable) {
                _ui.update { it.copy(isBusy = false, statusText = "读档失败：${t.message}") }
            }
        }
    }

    fun runSearch() {
        val anchor = _ui.value.anchor
        if (anchor == null) {
            _ui.update { it.copy(statusText = "请先读档再开始演算") }
            return
        }
        if (!gameData.isLoaded) {
            _ui.update { it.copy(statusText = "缺少 assets/data/*.json 数据文件，请按 README 复制") }
            return
        }
        val st = _ui.value
        if (st.quotaSpec.isNotBlank() && RouteEngine.parseQuotaItems(st.quotaSpec).isEmpty()) {
            _ui.update { it.copy(statusText = "配额格式无效，请检查输入（示例：专属:1, 暴击:2）") }
            return
        }
        searchJob?.cancel()
        cancelFlag = AtomicBoolean(false)
        val targetN = st.targetN.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val maxFields = st.maxFields.toIntOrNull()?.coerceIn(10, 600) ?: 120
        val segMax = st.segMax.toIntOrNull()?.coerceIn(10, 24) ?: 20

        searchJob = viewModelScope.launch {
            _ui.update { it.copy(isBusy = true, statusText = "正在演算最优路线…") }
            val res = withContext(Dispatchers.Default) {
                engine.autoRoutePlan(
                    anchorCtx = anchor,
                    targetN = targetN,
                    filterWords = st.filterWords.ifBlank { null },
                    maxFields = maxFields,
                    segMax = segMax,
                    multSet = st.multSelected.sorted(),
                    nodeBudget = 20000,
                    collectPlans = 5,
                    quotaSpec = st.quotaSpec.ifBlank { null },
                    cancelFlag = cancelFlag,
                    onProgress = { pops, bestCost ->
                        _ui.update { cur ->
                            cur.copy(statusText = "演算中… 已展开 $pops 节点" + (bestCost?.let { " · 当前最优 $it 石" } ?: ""))
                        }
                    }
                )
            }
            val topPlan = res.plans.firstOrNull()
            liveSession.attachPlan(null, null, false, _ui.value.turns)
            if (res.ok && topPlan != null) {
                liveSession.attachPlan(topPlan, liveSession.lastSnapshot, anchor.inMaze, _ui.value.turns)
            }
            val hud = liveSession.buildHud(liveSession.lastSnapshot, _ui.value.turns, engine, gameData, _ui.value.lang, _ui.value.showLowRarity)
            LiveHudBus.publish(hud)
            _ui.update {
                it.copy(
                    isBusy = false,
                    result = res,
                    selectedPlanIndex = 0,
                    hud = hud,
                    statusText = if (res.ok) {
                        "找到 ${res.plans.size} 条方案 · 最优 ${res.cost} 生命石 (${"%.2f".format(res.elapsedSeconds)}s)"
                    } else {
                        res.msg ?: "未找到可行方案"
                    }
                )
            }
        }
    }

    fun cancelSearch() {
        cancelFlag.set(true)
    }

    fun selectPlan(index: Int) {
        val plans = _ui.value.result?.plans ?: return
        val plan = plans.getOrNull(index) ?: return
        liveSession.attachPlan(plan, liveSession.lastSnapshot, _ui.value.anchor?.inMaze == true, _ui.value.turns)
        val hud = liveSession.buildHud(liveSession.lastSnapshot, _ui.value.turns, engine, gameData, _ui.value.lang, _ui.value.showLowRarity)
        LiveHudBus.publish(hud)
        _ui.update { it.copy(selectedPlanIndex = index, hud = hud) }
    }

    fun stepRound(delta: Int) {
        liveSession.stepRound(delta, liveSession.lastSnapshot, _ui.value.turns)
        refreshHudOnly()
    }

    fun startLivePolling() {
        if (livePollJob?.isActive == true) return
        _ui.update { it.copy(isLiveTracking = true) }
        livePollJob = viewModelScope.launch(Dispatchers.IO) {
            var lastStamp = ""
            while (isActive) {
                try {
                    val anchor = _ui.value.anchor
                    if (adb.uiState.value.status == AdbConnectionStatus.CONNECTED && anchor != null && anchor.path.isNotEmpty()) {
                        val dir = anchor.path.substringBeforeLast('/', "")
                        val hpPath = if (dir.isNotEmpty()) "$dir/${AdbManager.HP_FILE_NAME}" else null
                        val stamp = AdbLiveSaveReader.buildLiveStamp(adb, anchor.path, anchor.wsFile, anchor.mazeFile, hpPath)
                        if (stamp != lastStamp) {
                            delay(145L)
                            val snap = AdbLiveSaveReader.readFastSnapshot(adb, gameData, anchor.path, anchor.wsFile, anchor.mazeFile, hpPath)
                            lastStamp = snap.stamp
                            liveSession.applySnapshot(snap, _ui.value.turns)
                            val hud = liveSession.buildHud(snap, _ui.value.turns, engine, gameData, _ui.value.lang, _ui.value.showLowRarity)
                            LiveHudBus.publish(hud)
                            _ui.update { it.copy(hud = hud) }
                        }
                    }
                } catch (_: Throwable) {
                }
                delay(250L)
            }
        }
    }

    fun stopLivePolling() {
        livePollJob?.cancel()
        livePollJob = null
        _ui.update { it.copy(isLiveTracking = false) }
    }

    private fun refreshHudOnly() {
        val hud = liveSession.buildHud(liveSession.lastSnapshot, _ui.value.turns, engine, gameData, _ui.value.lang, _ui.value.showLowRarity)
        LiveHudBus.publish(hud)
        _ui.update { it.copy(hud = hud) }
    }

    fun selectedPlan(): AutoPlanRecord? = _ui.value.result?.plans?.getOrNull(_ui.value.selectedPlanIndex)
}
