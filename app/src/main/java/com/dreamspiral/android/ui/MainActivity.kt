package com.dreamspiral.android.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamspiral.android.adb.AdbConnectionStatus
import com.dreamspiral.android.adb.PairingGuideService
import com.dreamspiral.android.core.AutoPlanRecord
import com.dreamspiral.android.core.GameData
import com.dreamspiral.android.core.RouteEngine
import com.dreamspiral.android.overlay.MiniTrackerOverlayService

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Settings.canDrawOverlays(this)) {
            MiniTrackerOverlayService.start(this)
        }
        setContent {
            DreamSpiralTheme {
                MainScreen(
                    vm = vm,
                    onStartPairingGuide = { startPairingFlow() },
                    onToggleHudOverlay = { enable -> toggleLiveHud(enable) }
                )
            }
        }
    }

    private fun startPairingFlow() {
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }
        PairingGuideService.startGuide(this)
        val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        try {
            startActivity(devIntent)
        } catch (_: Throwable) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun toggleLiveHud(enable: Boolean) {
        if (enable) {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
                return
            }
            vm.startLivePolling()
            MiniTrackerOverlayService.start(this)
        } else {
            vm.stopLivePolling()
            MiniTrackerOverlayService.stop(this)
        }
    }
}

@Composable
private fun MainScreen(
    vm: MainViewModel,
    onStartPairingGuide: () -> Unit,
    onToggleHudOverlay: (Boolean) -> Unit
) {
    val st by vm.ui.collectAsState()
    var tab by remember { mutableIntStateOf(0) }

    Scaffold(
        containerColor = DsColors.Bg,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DsColors.Surface)
                    .border(1.dp, DsColors.Border)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "梦幻螺旋路线搜索器",
                        color = DsColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    val dotColor = when (st.adb.status) {
                        AdbConnectionStatus.CONNECTED -> DsColors.Ok
                        AdbConnectionStatus.PAIRING, AdbConnectionStatus.CONNECTING -> DsColors.Warn
                        AdbConnectionStatus.ERROR -> DsColors.Err
                        else -> DsColors.TextSecondary
                    }
                    Text(
                        text = if (st.adb.status == AdbConnectionStatus.CONNECTED) "ADB 已连" else "ADB 未连",
                        color = dotColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(st.statusText, color = DsColors.TextSecondary, fontSize = 11.5.sp)
            }
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .padding(12.dp)
        ) {
            // Wireless Debugging Banner
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DsColors.Surface)
                    .border(1.dp, DsColors.Border)
                    .padding(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = onStartPairingGuide,
                        shape = RectangleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = DsColors.Accent),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("一键配对引导", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { vm.quickAutoConnect() },
                        shape = RectangleShape,
                        border = BorderStroke(1.dp, DsColors.Border),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("自动连接", fontSize = 12.sp, color = DsColors.TextPrimary)
                    }
                    OutlinedButton(
                        onClick = { vm.readSaveNow() },
                        shape = RectangleShape,
                        border = BorderStroke(1.dp, DsColors.Border)
                    ) {
                        Text("读档", fontSize = 12.sp, color = DsColors.Ok)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { onToggleHudOverlay(!st.isLiveTracking) },
                        shape = RectangleShape,
                        border = BorderStroke(1.dp, if (st.isLiveTracking) DsColors.Ok else DsColors.Border),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            if (st.isLiveTracking) "关闭实时追踪悬浮窗" else "开启实时追踪悬浮窗",
                            fontSize = 12.sp,
                            color = if (st.isLiveTracking) DsColors.Ok else DsColors.TextPrimary
                        )
                    }
                    OutlinedButton(
                        onClick = { vm.toggleLang() },
                        shape = RectangleShape,
                        border = BorderStroke(1.dp, DsColors.Border)
                    ) {
                        Text(if (st.lang == "cn") "繁中" else "日文", fontSize = 12.sp, color = DsColors.TextPrimary)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Tabs
            Row(modifier = Modifier.fillMaxWidth().border(1.dp, DsColors.Border)) {
                val tabs = listOf("条件演算", "候选方案 (${st.result?.plans?.size ?: 0})", "指引与掉落")
                tabs.forEachIndexed { idx, label ->
                    val active = tab == idx
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .background(if (active) DsColors.SurfaceAlt else DsColors.Surface)
                            .clickable { tab = idx }
                            .padding(vertical = 10.dp)
                    ) {
                        Text(
                            label,
                            fontSize = 12.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                            color = if (active) DsColors.Accent else DsColors.TextSecondary
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            when (tab) {
                0 -> PlannerTab(st = st, vm = vm, onSwitchToPlans = { tab = 1 })
                1 -> PlansTab(st = st, vm = vm, onSelectAndOpen = { idx -> vm.selectPlan(idx); tab = 2 })
                else -> DetailTab(st = st, vm = vm)
            }
        }
    }
}

@Composable
private fun PlannerTab(st: MainUiState, vm: MainViewModel, onSwitchToPlans: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!st.dataLoaded) {
            Text(
                "未检测到 assets/data/*.json（请先将 PC 项目的 data 文件夹复制到 app/src/main/assets/data/）",
                color = DsColors.Err,
                fontSize = 12.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DsColors.Surface)
                    .border(1.dp, DsColors.Err)
                    .padding(10.dp)
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = st.targetN,
                onValueChange = vm::updateTargetN,
                label = { Text("目标数量 N", fontSize = 11.sp) },
                singleLine = true,
                shape = RectangleShape,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = st.maxFields,
                onValueChange = vm::updateMaxFields,
                label = { Text("生命石上限", fontSize = 11.sp) },
                singleLine = true,
                shape = RectangleShape,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = st.segMax,
                onValueChange = vm::updateSegMax,
                label = { Text("单轮上限", fontSize = 11.sp) },
                singleLine = true,
                shape = RectangleShape,
                modifier = Modifier.weight(1f)
            )
        }

        OutlinedTextField(
            value = st.filterWords,
            onValueChange = vm::updateFilterWords,
            label = { Text("筛选词（逗号分隔，留空搜全部 SSR）", fontSize = 11.sp) },
            singleLine = true,
            shape = RectangleShape,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = st.quotaSpec,
            onValueChange = vm::updateQuotaSpec,
            label = { Text("精确配额（如 鬥志:2, 專屬:1，可选）", fontSize = 11.sp) },
            singleLine = true,
            shape = RectangleShape,
            modifier = Modifier.fillMaxWidth()
        )

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("倍率", color = DsColors.TextSecondary, fontSize = 12.sp)
            for (m in 1..5) {
                val active = m in st.multSelected
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .background(if (active) DsColors.Accent else DsColors.Surface)
                        .border(1.dp, if (active) DsColors.Accent else DsColors.Border)
                        .clickable { vm.toggleMult(m) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text("${m}x", color = Color.White, fontSize = 12.sp)
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("清场回合", color = DsColors.TextSecondary, fontSize = 12.sp)
            for (t in 1..4) {
                val active = st.turns == t
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .background(if (active) DsColors.SurfaceAlt else DsColors.Surface)
                        .border(1.dp, if (active) DsColors.Accent else DsColors.Border)
                        .clickable { vm.setTurns(t) }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text("${t}T", color = if (active) DsColors.Accent else DsColors.TextPrimary, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.weight(1f))
            Checkbox(checked = st.showLowRarity, onCheckedChange = { vm.toggleLowRarity() })
            Text("显示 R/SR", color = DsColors.TextPrimary, fontSize = 12.sp)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { vm.runSearch(); onSwitchToPlans() },
                enabled = !st.isBusy,
                shape = RectangleShape,
                colors = ButtonDefaults.buttonColors(containerColor = DsColors.Accent),
                modifier = Modifier.weight(1f)
            ) {
                Text(if (st.isBusy) "演算中…" else "开始演算", fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            if (st.isBusy) {
                OutlinedButton(
                    onClick = { vm.cancelSearch() },
                    shape = RectangleShape,
                    border = BorderStroke(1.dp, DsColors.Err)
                ) {
                    Text("取消", color = DsColors.Err, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun PlansTab(st: MainUiState, vm: MainViewModel, onSelectAndOpen: (Int) -> Unit) {
    val plans = st.result?.plans.orEmpty()
    if (plans.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("暂无方案，请先在「条件演算」运行搜索", color = DsColors.TextSecondary, fontSize = 12.5.sp)
        }
        return
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        itemsIndexed(plans) { idx, plan ->
            val selected = idx == st.selectedPlanIndex
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (selected) DsColors.SurfaceAlt else DsColors.Surface)
                    .border(1.dp, if (selected) DsColors.Accent else DsColors.Border)
                    .clickable { onSelectAndOpen(idx) }
                    .padding(10.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "方案 #${idx + 1} · ${plan.cost} 生命石 · ${plan.segs.size} 轮",
                        color = DsColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Text("${plan.fields} 场", color = DsColors.TextSecondary, fontSize = 11.5.sp)
                }
                Spacer(Modifier.height(4.dp))
                val segStr = plan.segs.joinToString(" → ") { s ->
                    if (s.q == -1) "${s.m}x(${s.p}撤)" else if (s.q > 0) "${s.m}x(${s.p}+B+${s.q})" else "${s.m}x(${s.p}+B)"
                }
                Text(segStr, color = DsColors.Accent, fontSize = 11.5.sp)
                val ssrNames = plan.hits.mapNotNull { h ->
                    val r = vm.engine.resolve(h.gv, h.fv, st.lang)
                    if (r.rk2 == "SSR通用" || r.rk2 == "SSR专属") "${r.name}(位${h.pos + 1})" else null
                }
                if (ssrNames.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text("SSR: ${ssrNames.joinToString(" · ")}", color = DsColors.Warn, fontSize = 11.5.sp)
                }
            }
        }
    }
}

@Composable
private fun DetailTab(st: MainUiState, vm: MainViewModel) {
    val plan: AutoPlanRecord? = vm.selectedPlan()
    if (plan == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("请先在「候选方案」中选中一条路线", color = DsColors.TextSecondary, fontSize = 12.5.sp)
        }
        return
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Live HUD summary card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(DsColors.Surface)
                .border(1.dp, DsColors.Border)
                .padding(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(st.hud.roundTitle, color = DsColors.TextSecondary, fontSize = 11.5.sp, modifier = Modifier.weight(1f))
                Text("< 上轮", color = DsColors.Accent, fontSize = 11.5.sp, modifier = Modifier.clickable { vm.stepRound(-1) }.padding(horizontal = 6.dp))
                Spacer(Modifier.width(4.dp))
                Text("下轮 >", color = DsColors.Accent, fontSize = 11.5.sp, modifier = Modifier.clickable { vm.stepRound(1) }.padding(horizontal = 6.dp))
            }
            Spacer(Modifier.height(4.dp))
            Text(st.hud.remainingHeadline, color = DsColors.Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            if (st.hud.currentFloorAction.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(st.hud.currentFloorAction, color = DsColors.TextPrimary, fontSize = 12.sp)
            }
            if (st.hud.nextDrops.isNotEmpty()) {
                val first = st.hud.nextDrops[0]
                Spacer(Modifier.height(6.dp))
                Text(
                    if (st.hud.nextDrops.size > 1) "下个掉落 · 同场 ×${st.hud.nextDrops.size}（${first.timing}）" else "下个掉落（${first.timing}）",
                    color = DsColors.TextSecondary,
                    fontSize = 11.sp
                )
                st.hud.nextDrops.forEach { nd ->
                    val col = when (nd.rarityKey) {
                        "SSR专属" -> DsColors.SsrOwn
                        "SSR通用" -> DsColors.Warn
                        "SR" -> DsColors.Sr
                        else -> DsColors.R
                    }
                    Text(
                        "[${nd.rarityKey}] ${nd.name} · ${nd.slotLabel}",
                        color = col,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Round-by-round map guide
        plan.mapMeta.forEachIndexed { idx, meta ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DsColors.Surface)
                    .border(1.dp, DsColors.Border)
                    .padding(10.dp)
            ) {
                val head = if (meta.q == -1) "第 ${idx + 1} 轮 · ${meta.m}x · 道中 ${meta.p} 战撤退"
                else if (meta.q > 0) "第 ${idx + 1} 轮 · ${meta.m}x · 道中 ${meta.p} → BOSS → 后置 ${meta.q}"
                else "第 ${idx + 1} 轮 · ${meta.m}x · 道中 ${meta.p} → BOSS"
                Text(head, color = DsColors.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                meta.floors.forEach { f ->
                    val fk = if (f.isFork && f.selIdx in f.candidates.indices) {
                        val sel = f.candidates[f.selIdx]
                        " [分岔选第${f.selIdx + 1}项: ${GameData.mapTypeCn(sel.type)}]"
                    } else ""
                    Text("${f.floor}F ${GameData.mapTypeCn(f.type)}$fk", color = DsColors.TextSecondary, fontSize = 11.5.sp)
                }
            }
        }

        // Drops list
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(DsColors.Surface)
                .border(1.dp, DsColors.Border)
                .padding(10.dp)
        ) {
            Text("预计掉落明细", color = DsColors.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            val activeFilters = RouteEngine.parseQuotaItems(st.quotaSpec).map { it.first }
                .ifEmpty { RouteEngine.parseFilterItems(st.filterWords) }
            val shownHits = plan.hits.filter { h ->
                val r = vm.engine.resolve(h.gv, h.fv, st.lang)
                val isFw = activeFilters.isNotEmpty() && vm.engine.dropFilterOk(h, activeFilters)
                st.showLowRarity || r.rk2 == "SSR通用" || r.rk2 == "SSR专属" || isFw
            }
            shownHits.forEach { h ->
                val r = vm.engine.resolve(h.gv, h.fv, st.lang)
                val col = when (r.rk2) {
                    "SSR专属" -> DsColors.SsrOwn
                    "SSR通用" -> DsColors.Warn
                    "SR" -> DsColors.Sr
                    else -> DsColors.R
                }
                val timing = when (h.tag) {
                    "b", "B", "BOSS" -> "第${h.segIdx}轮 BOSS"
                    "q", "N后" -> "第${h.segIdx}轮 BOSS后第${h.battle}场"
                    else -> "第${h.segIdx}轮 小怪第${h.battle}场"
                }
                Text(
                    "[$timing] 编队${h.pos + 1}位 · [${r.rk2}] ${r.name}",
                    color = col,
                    fontSize = 11.5.sp,
                    modifier = Modifier.padding(vertical = 2.dp)
                )
            }
        }
    }
}
