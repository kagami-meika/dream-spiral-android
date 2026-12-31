package com.dreamspiral.android.adb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class PairingGuideService : Service() {
    companion object {
        const val ACTION_START = "com.dreamspiral.android.adb.ACTION_START_GUIDE"
        const val ACTION_STOP = "com.dreamspiral.android.adb.ACTION_STOP_GUIDE"
        const val ACTION_SUBMIT_CODE = "com.dreamspiral.android.adb.ACTION_SUBMIT_CODE"
        const val KEY_PAIRING_CODE = "key_pairing_code"

        private const val CHANNEL_ID = "dream_spiral_adb_pairing"
        private const val NOTIF_ID = 1001

        fun startGuide(context: Context) {
            val intent = Intent(context, PairingGuideService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun stopGuide(context: Context) {
            val intent = Intent(context, PairingGuideService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private lateinit var mdns: AdbMdnsDiscovery
    private lateinit var adb: AdbManager

    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var statusTitleTv: TextView? = null
    private var stepBodyTv: TextView? = null
    private var inputRow: LinearLayout? = null
    private var codeEdit: EditText? = null
    private var pairBtn: Button? = null
    private var devBtn: Button? = null

    private var latestPairing: MdnsEndpoint? = null
    private var latestConnect: MdnsEndpoint? = null
    private var isPairedWaitingConnect = false
    private var isFocusableMode = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        mdns = AdbMdnsDiscovery(this)
        adb = AdbManager.getInstance(this)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SUBMIT_CODE -> {
                val results = RemoteInput.getResultsFromIntent(intent)
                val code = results?.getCharSequence(KEY_PAIRING_CODE)?.toString()?.trim().orEmpty()
                if (code.length == 6) {
                    submitPairingCode(code)
                }
                return START_NOT_STICKY
            }
            else -> {
                startForeground(NOTIF_ID, buildNotification("等待进入「无线调试 → 使用配对码配对」", canReply = false))
                if (Settings.canDrawOverlays(this) && overlayView == null) {
                    attachOverlay()
                }
                mdns.start()
                observeMdns()
                return START_STICKY
            }
        }
    }

    private fun observeMdns() {
        scope.launch {
            mdns.state.collectLatest { st ->
                latestPairing = st.pairing
                latestConnect = st.connect

                if (isPairedWaitingConnect && st.connect != null) {
                    isPairedWaitingConnect = false
                    autoConnect(st.connect)
                    return@collectLatest
                }

                if (st.pairing != null) {
                    val text = "已发现配对端口 :${st.pairing.port}\n请在此处或通知栏直接输入 6 位配对码"
                    statusTitleTv?.text = "无线调试配对 · 已就绪"
                    statusTitleTv?.setTextColor(Color.parseColor("#5EC28A"))
                    stepBodyTv?.text = text
                    inputRow?.visibility = View.VISIBLE
                    devBtn?.visibility = View.GONE
                    updateNotification("已发现配对端口 :${st.pairing.port}，下拉直接输入 6 位配对码", canReply = true)
                } else if (!isPairedWaitingConnect) {
                    statusTitleTv?.text = "无线调试引导 · 监听中"
                    statusTitleTv?.setTextColor(Color.parseColor("#7CA6FF"))
                    stepBodyTv?.text = "1. 打开「无线调试」开关\n2. 点击「使用配对码配对」\n配对码弹出后会自动出现输入框"
                    inputRow?.visibility = View.GONE
                    devBtn?.visibility = View.VISIBLE
                    setOverlayFocusable(false)
                    updateNotification("请点击「无线调试 → 使用配对码配对」", canReply = false)
                }
            }
        }
    }

    private fun submitPairingCode(code: String) {
        val ep = latestPairing
        if (ep == null) {
            stepBodyTv?.text = "尚未检测到配对端口，请保持「使用配对码配对」弹窗打开"
            return
        }
        setOverlayFocusable(false)
        pairBtn?.isEnabled = false
        stepBodyTv?.text = "正在向 ${ep.host}:${ep.port} 发送配对码…"
        updateNotification("正在配对 ${ep.host}:${ep.port}…", canReply = false)

        scope.launch {
            val res = adb.pairDevice(ep.host, ep.port, code)
            pairBtn?.isEnabled = true
            if (res.getOrNull() == true) {
                isPairedWaitingConnect = true
                statusTitleTv?.text = "配对成功 · 正在连接"
                statusTitleTv?.setTextColor(Color.parseColor("#5EC28A"))
                stepBodyTv?.text = "配对完成！正在自动连接无线调试端口…"
                inputRow?.visibility = View.GONE
                val conn = latestConnect
                if (conn != null) {
                    isPairedWaitingConnect = false
                    autoConnect(conn)
                }
            } else {
                statusTitleTv?.text = "配对失败 · 请重试"
                statusTitleTv?.setTextColor(Color.parseColor("#E06C75"))
                stepBodyTv?.text = adb.uiState.value.message
                updateNotification("配对失败，请重新输入 6 位配对码", canReply = true)
            }
        }
    }

    private fun autoConnect(ep: MdnsEndpoint) {
        scope.launch {
            val res = adb.connectDevice(ep.host, ep.port)
            if (res.getOrNull() == true) {
                statusTitleTv?.text = "已连接本地 ADB ✓"
                statusTitleTv?.setTextColor(Color.parseColor("#5EC28A"))
                stepBodyTv?.text = adb.uiState.value.message
                updateNotification("已连接无线调试 (${ep.host}:${ep.port})", canReply = false)
                delay(1500)
                stopSelf()
            } else {
                statusTitleTv?.text = "连接失败"
                statusTitleTv?.setTextColor(Color.parseColor("#E06C75"))
                stepBodyTv?.text = adb.uiState.value.message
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

    private fun attachOverlay() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = sharpBox("#EE12151B", "#3A4558")
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        statusTitleTv = TextView(this).apply {
            text = "无线调试引导 · 监听中"
            textSize = 13f
            setTextColor(Color.parseColor("#7CA6FF"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = TextView(this).apply {
            text = "✕"
            textSize = 14f
            setTextColor(Color.parseColor("#9AA4B2"))
            setPadding(dp(8), dp(2), dp(4), dp(2))
            setOnClickListener { stopSelf() }
        }
        header.addView(statusTitleTv)
        header.addView(closeBtn)

        stepBodyTv = TextView(this).apply {
            text = "1. 打开「无线调试」开关\n2. 点击「使用配对码配对」"
            textSize = 12f
            setTextColor(Color.parseColor("#E6EAF0"))
            setPadding(0, dp(6), 0, dp(8))
        }

        devBtn = Button(this).apply {
            text = "打开开发者选项"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.parseColor("#E6EAF0"))
            background = sharpBox("#1F293A", "#4A6FA5")
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener {
                val i = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    startActivity(i)
                } catch (_: Throwable) {
                }
            }
        }

        inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }

        codeEdit = EditText(this).apply {
            hint = "6位配对码"
            setHintTextColor(Color.parseColor("#7D8796"))
            setTextColor(Color.parseColor("#FFFFFF"))
            textSize = 14f
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(6))
            background = sharpBox("#0B0E13", "#4A6FA5")
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnTouchListener { _, _ ->
                if (!isFocusableMode) setOverlayFocusable(true)
                false
            }
        }

        pairBtn = Button(this).apply {
            text = "配对"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.parseColor("#FFFFFF"))
            background = sharpBox("#2B59C3", "#4A7CE0")
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(8) }
            setOnClickListener {
                val code = codeEdit?.text?.toString()?.trim().orEmpty()
                if (code.length == 6) {
                    submitPairingCode(code)
                } else {
                    stepBodyTv?.text = "请输入完整的 6 位数字配对码"
                }
            }
        }

        inputRow?.addView(codeEdit)
        inputRow?.addView(pairBtn)

        root.addView(header)
        root.addView(stepBodyTv)
        root.addView(devBtn)
        root.addView(inputRow)

        val params = WindowManager.LayoutParams(
            dp(290),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(48)
        }

        var initY = 0
        var initTouchY = 0f
        header.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initY = params.y
                    initTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.y = initY + (event.rawY - initTouchY).toInt()
                    try {
                        windowManager.updateViewLayout(root, params)
                    } catch (_: Throwable) {
                    }
                    true
                }
                else -> false
            }
        }

        overlayView = root
        layoutParams = params
        windowManager.addView(root, params)
    }

    private fun setOverlayFocusable(focusable: Boolean) {
        val v = overlayView ?: return
        val lp = layoutParams ?: return
        isFocusableMode = focusable
        lp.flags = if (focusable) {
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        try {
            windowManager.updateViewLayout(v, lp)
        } catch (_: Throwable) {
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "无线调试配对引导",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun updateNotification(text: String, canReply: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text, canReply))
    }

    private fun buildNotification(text: String, canReply: Boolean): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("梦幻螺旋 · 无线调试配对")
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)

        if (canReply) {
            val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
                .setLabel("输入 6 位配对码")
                .build()
            val replyIntent = Intent(this, PairingGuideService::class.java).apply {
                action = ACTION_SUBMIT_CODE
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val replyPending = PendingIntent.getService(this, 100, replyIntent, flags)
            val action = NotificationCompat.Action.Builder(
                android.R.drawable.ic_menu_send,
                "输入配对码",
                replyPending
            ).addRemoteInput(remoteInput).build()
            builder.addAction(action)
        }

        val stopIntent = Intent(this, PairingGuideService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this, 101, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "关闭引导", stopPending)

        return builder.build()
    }

    override fun onDestroy() {
        mdns.stop()
        scope.cancel()
        overlayView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Throwable) {
            }
        }
        overlayView = null
        super.onDestroy()
    }
}
