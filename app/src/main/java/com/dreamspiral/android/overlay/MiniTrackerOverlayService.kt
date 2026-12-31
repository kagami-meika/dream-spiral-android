package com.dreamspiral.android.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.dreamspiral.android.core.LiveHudState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

object LiveHudBus {
    private val _hud = MutableStateFlow(LiveHudState())
    val hud: StateFlow<LiveHudState> = _hud.asStateFlow()

    fun publish(state: LiveHudState) {
        _hud.value = state
    }
}

class MiniTrackerOverlayService : Service() {
    companion object {
        private const val CHANNEL_ID = "dream_spiral_live_hud"
        private const val NOTIF_ID = 1002

        fun start(context: Context) {
            context.startForegroundService(Intent(context, MiniTrackerOverlayService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MiniTrackerOverlayService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var wm: WindowManager

    private var rootView: LinearLayout? = null
    private var bodyBox: LinearLayout? = null
    private var statusTv: TextView? = null
    private var anchorTv: TextView? = null
    private var vitalTv: TextView? = null
    private var roundTv: TextView? = null
    private var headlineTv: TextView? = null
    private var floorActionTv: TextView? = null
    private var nextFloorTv: TextView? = null
    private var dropBox: LinearLayout? = null
    private var dropSubTv: TextView? = null
    private var dropItemsBox: LinearLayout? = null
    private var bossBox: TextView? = null
    private var alertBox: TextView? = null
    private var collapsed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification())
        if (Settings.canDrawOverlays(this) && rootView == null) {
            attachHud()
            observeHud()
        }
        return START_STICKY
    }

    private fun observeHud() {
        scope.launch {
            LiveHudBus.hud.collectLatest { st ->
                statusTv?.text = if (st.hasSnapshot) "实时追踪 · 已同步" else "实时追踪 · 待命"
                statusTv?.setTextColor(Color.parseColor(if (st.hasSnapshot) "#5EC28A" else "#9AA4B2"))
                anchorTv?.text = st.anchorLine
                vitalTv?.text = st.vitalLine
                vitalTv?.visibility = if (st.vitalLine.isNotEmpty()) View.VISIBLE else View.GONE
                roundTv?.text = st.roundTitle
                headlineTv?.text = st.remainingHeadline
                floorActionTv?.text = st.currentFloorAction
                floorActionTv?.visibility = if (st.currentFloorAction.isNotEmpty()) View.VISIBLE else View.GONE
                nextFloorTv?.text = st.nextFloorHint
                nextFloorTv?.visibility = if (st.nextFloorHint.isNotEmpty()) View.VISIBLE else View.GONE

                val drops = st.nextDrops
                if (drops.isNotEmpty()) {
                    dropBox?.visibility = View.VISIBLE
                    val first = drops[0]
                    val headerColor = when (first.rarityKey) {
                        "SSR专属" -> "#D8A657"
                        "SSR通用" -> "#E5C07B"
                        "SR" -> "#B48EAD"
                        else -> "#88C0D0"
                    }
                    dropBox?.background = sharpBox("#141923", if (first.isImminent) headerColor else "#2A3342")
                    dropSubTv?.text = if (drops.size > 1) "同场 ×${drops.size} · ${first.timing}" else "下个掉落 · ${first.timing}"
                    dropItemsBox?.removeAllViews()
                    for (d in drops) {
                        val itemCol = when (d.rarityKey) {
                            "SSR专属" -> "#D8A657"
                            "SSR通用" -> "#E5C07B"
                            "SR" -> "#B48EAD"
                            else -> "#88C0D0"
                        }
                        val tv = TextView(this@MiniTrackerOverlayService).apply {
                            text = "[${d.rarityKey}] ${d.name} · ${d.slotLabel}"
                            textSize = 11.5f
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(Color.parseColor(itemCol))
                            setPadding(0, dp(2), 0, 0)
                        }
                        dropItemsBox?.addView(tv)
                    }
                } else {
                    dropItemsBox?.removeAllViews()
                    dropBox?.visibility = View.GONE
                }

                val boss = st.bossAdvice
                if (boss != null) {
                    bossBox?.visibility = View.VISIBLE
                    bossBox?.text = "${boss.headline}\n${boss.detail}"
                    val col = when (boss.severity) { "warn" -> "#E5C07B"; "ok" -> "#5EC28A"; else -> "#7CA6FF" }
                    bossBox?.setTextColor(Color.parseColor(col))
                    bossBox?.background = sharpBox("#171C24", col)
                } else {
                    bossBox?.visibility = View.GONE
                }

                val al = st.alert
                if (al != null) {
                    alertBox?.visibility = View.VISIBLE
                    alertBox?.text = al.text
                    val col = when (al.severity) { "err" -> "#E06C75"; "warn" -> "#E5C07B"; "ok" -> "#5EC28A"; else -> "#7CA6FF" }
                    alertBox?.setTextColor(Color.parseColor(col))
                    alertBox?.background = sharpBox("#1B1418", col)
                } else {
                    alertBox?.visibility = View.GONE
                }
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun sharpBox(bgHex: String, borderHex: String): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 0f
            setColor(Color.parseColor(bgHex))
            setStroke(dp(1), Color.parseColor(borderHex))
        }

    private fun attachHud() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = sharpBox("#EA0E1116", "#2E3746")
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        statusTv = TextView(this).apply {
            text = "实时追踪 · 待命"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#9AA4B2"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val foldBtn = TextView(this).apply {
            text = "收起"
            textSize = 11f
            setTextColor(Color.parseColor("#9AA4B2"))
            setPadding(dp(8), dp(2), dp(8), dp(2))
            setOnClickListener {
                collapsed = !collapsed
                bodyBox?.visibility = if (collapsed) View.GONE else View.VISIBLE
                text = if (collapsed) "展开" else "收起"
            }
        }

        val closeBtn = TextView(this).apply {
            text = "✕"
            textSize = 12f
            setTextColor(Color.parseColor("#9AA4B2"))
            setPadding(dp(6), dp(2), dp(2), dp(2))
            setOnClickListener { stopSelf() }
        }

        header.addView(statusTv)
        header.addView(foldBtn)
        header.addView(closeBtn)

        bodyBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
        }

        anchorTv = TextView(this).apply {
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#F0F4F8"))
        }
        vitalTv = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.parseColor("#A8B3C2"))
            setPadding(0, dp(2), 0, dp(6))
        }
        roundTv = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.parseColor("#8D99AE"))
        }
        headlineTv = TextView(this).apply {
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#6BA3FF"))
            setPadding(0, dp(2), 0, dp(4))
        }
        floorActionTv = TextView(this).apply {
            textSize = 11.5f
            setTextColor(Color.parseColor("#E6EAF0"))
        }
        nextFloorTv = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.parseColor("#9AA4B2"))
            setPadding(0, dp(2), 0, 0)
        }

        dropBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(5), dp(8), dp(5))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        dropSubTv = TextView(this).apply {
            textSize = 10.5f
            setTextColor(Color.parseColor("#C5CEDB"))
        }
        dropItemsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        dropBox?.addView(dropSubTv)
        dropBox?.addView(dropItemsBox)

        bossBox = TextView(this).apply {
            textSize = 11f
            setPadding(dp(8), dp(5), dp(8), dp(5))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }

        alertBox = TextView(this).apply {
            textSize = 11f
            setPadding(dp(8), dp(5), dp(8), dp(5))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }

        bodyBox?.apply {
            addView(anchorTv)
            addView(vitalTv)
            addView(roundTv)
            addView(headlineTv)
            addView(floorActionTv)
            addView(nextFloorTv)
            addView(dropBox)
            addView(bossBox)
            addView(alertBox)
        }

        root.addView(header)
        root.addView(bodyBox)

        val params = WindowManager.LayoutParams(
            dp(276),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(64)
        }

        var initX = 0; var initY = 0; var touchX = 0f; var touchY = 0f
        header.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { initX = params.x; initY = params.y; touchX = e.rawX; touchY = e.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (e.rawX - touchX).toInt()
                    params.y = initY + (e.rawY - touchY).toInt()
                    try { wm.updateViewLayout(root, params) } catch (_: Throwable) {}
                    true
                }
                else -> false
            }
        }

        rootView = root
        wm.addView(root, params)
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "实时追踪悬浮窗", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("梦幻螺旋 · 实时追踪运行中")
            .setContentText("悬浮窗正在同步本地存档")
            .setOngoing(true)
            .build()

    override fun onDestroy() {
        scope.cancel()
        rootView?.let { try { wm.removeView(it) } catch (_: Throwable) {} }
        rootView = null
        super.onDestroy()
    }
}
