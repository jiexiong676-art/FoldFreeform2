package com.example.foldfreeform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class EdgeDockService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var displayManager: DisplayManager
    private lateinit var floatingManager: FloatingWindowManager

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var handleView: View? = null
    private var panelView: View? = null
    private var isPanelOpen = false

    private var latestHingeBounds: Rect? = null
    private var latestPostureLabel: String = "标准屏幕"

    private val syncGeometryRunnable = Runnable {
        val currentBounds = FreeformLauncher.getScreenBounds(this)
        floatingManager.onScreenGeometryChanged(currentBounds, latestHingeBounds)
        if (isPanelOpen) {
            closeDockPanel()
            openDockPanel()
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                scheduleGeometrySync()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        displayManager = getSystemService(DISPLAY_SERVICE) as DisplayManager
        floatingManager = FloatingWindowManager(this)

        showEdgeHandle()
        registerFoldStateMonitors()
    }

    private fun registerFoldStateMonitors() {
        displayManager.registerDisplayListener(displayListener, mainHandler)

        try {
            val defaultDisplay = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
            val windowContext = createDisplayContext(defaultDisplay)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)

            serviceScope.launch {
                WindowInfoTracker.getOrCreate(windowContext)
                    .windowLayoutInfo(windowContext)
                    .collect { layoutInfo ->
                        val foldingFeature = layoutInfo.displayFeatures
                            .filterIsInstance<FoldingFeature>()
                            .firstOrNull()

                        if (foldingFeature != null) {
                            latestHingeBounds = foldingFeature.bounds
                            latestPostureLabel = when (foldingFeature.state) {
                                FoldingFeature.State.HALF_OPENED -> "半折叠悬停模式"
                                FoldingFeature.State.FLAT -> "内屏完全展开"
                                else -> "内屏模式"
                            }
                        } else {
                            latestHingeBounds = null
                            val w = FreeformLauncher.getScreenBounds(this@EdgeDockService).width()
                            latestPostureLabel = if (w > 1500) "内屏完全展开" else "外屏折叠模式"
                        }

                        scheduleGeometrySync()
                    }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        scheduleGeometrySync()
    }

    private fun scheduleGeometrySync() {
        mainHandler.removeCallbacks(syncGeometryRunnable)
        mainHandler.postDelayed(syncGeometryRunnable, 120L)
        mainHandler.postDelayed(syncGeometryRunnable, 360L)
    }

    private fun startForegroundNotification() {
        val channelId = "fold_freeform_dock"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "折叠屏自由分屏侧边栏",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = Notification.Builder(this, channelId)
            .setContentTitle("FoldFreeform 自适应侧边栏运行中")
            .setContentText("支持内外屏无缝切换与自由小窗自适应重排")
            .setSmallIcon(android.R.drawable.ic_menu_crop)
            .build()
        startForeground(1001, notification)
    }

    private fun showEdgeHandle() {
        val handle = View(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#99FFFFFF"))
                cornerRadius = 24f
                setStroke(2, Color.parseColor("#66000000"))
            }
            setOnClickListener { toggleDockPanel() }
        }

        val params = WindowManager.LayoutParams(
            22,
            240,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            x = 4
        }

        handleView = handle
        windowManager.addView(handle, params)
    }

    private fun toggleDockPanel() {
        if (isPanelOpen) closeDockPanel() else openDockPanel()
    }

    private fun openDockPanel() {
        if (isPanelOpen) return
        val prefs = getSharedPreferences("fold_prefs", Context.MODE_PRIVATE)
        val savedPackages = prefs.getStringSet("dock_apps", emptySet())?.toList() ?: emptyList()
        val screen = FreeformLauncher.getScreenBounds(this)
        val panelWidth = if (screen.width() > 1500) 560 else (screen.width() * 0.56f).toInt()
        val listHeight = (screen.height() * 0.34f).toInt().coerceIn(420, 660)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 28, 28, 28)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EE1E1E24"))
                cornerRadius = 42f
            }
        }

        val title = TextView(this).apply {
            text = "自由小窗 · $latestPostureLabel"
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(0, 0, 0, 16)
        }
        root.addView(title)

        if (savedPackages.size >= 3) {
            val tripleBtn = Button(this).apply {
                text = "⚡ 一键三分屏工作台"
                textSize = 13f
                setOnClickListener {
                    closeDockPanel()
                    val leftPkg = savedPackages[0]
                    val topRightPkg = savedPackages[1]
                    val botRightPkg = savedPackages[2]

                    floatingManager.underlyingLeftPackage = leftPkg
                    FreeformLauncher.launchInFreeform(this@EdgeDockService, leftPkg, FreeformLauncher.WindowSlot.HALF_LEFT)

                    FreeformLauncher.launchInFreeform(this@EdgeDockService, topRightPkg, FreeformLauncher.WindowSlot.FLOATING_TOP_RIGHT)?.let { rect ->
                        floatingManager.attachTitleBar(topRightPkg, rect)
                    }
                    FreeformLauncher.launchInFreeform(this@EdgeDockService, botRightPkg, FreeformLauncher.WindowSlot.FLOATING_BOT_RIGHT)?.let { rect ->
                        floatingManager.attachTitleBar(botRightPkg, rect)
                    }
                }
            }
            root.addView(tripleBtn)
        }

        val scroll = ScrollView(this)
        val appListLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val pm = packageManager
        for (pkg in savedPackages) {
            try {
                val appInfo = pm.getApplicationInfo(pkg, 0)
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(8, 16, 8, 16)

                    setOnClickListener {
                        closeDockPanel()
                        val rect = FreeformLauncher.launchInFreeform(
                            this@EdgeDockService,
                            pkg,
                            FreeformLauncher.WindowSlot.FLOATING_CENTER
                        )
                        if (rect != null) {
                            floatingManager.attachTitleBar(pkg, rect)
                        }
                    }

                    setOnLongClickListener {
                        closeDockPanel()
                        floatingManager.underlyingLeftPackage = pkg
                        FreeformLauncher.launchInFreeform(
                            this@EdgeDockService,
                            pkg,
                            FreeformLauncher.WindowSlot.HALF_LEFT
                        )
                        true
                    }
                }

                val icon = ImageView(this).apply {
                    setImageDrawable(pm.getApplicationIcon(appInfo))
                    layoutParams = LinearLayout.LayoutParams(80, 80)
                }
                val label = TextView(this).apply {
                    text = "${pm.getApplicationLabel(appInfo)}
(点按带栏小窗 / 长按左屏)"
                    setTextColor(Color.WHITE)
                    textSize = 12f
                    setPadding(18, 0, 0, 0)
                }

                row.addView(icon)
                row.addView(label)
                appListLayout.addView(row)
            } catch (_: Exception) {
            }
        }

        scroll.addView(appListLayout)
        root.addView(scroll, LinearLayout.LayoutParams(panelWidth, listHeight))

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val clearBtn = Button(this).apply {
            text = "清理小窗栏"
            textSize = 12f
            setOnClickListener {
                floatingManager.clearAll()
                closeDockPanel()
            }
        }
        val closeBtn = Button(this).apply {
            text = "收起"
            textSize = 12f
            setOnClickListener { closeDockPanel() }
        }
        actionRow.addView(clearBtn)
        actionRow.addView(closeBtn)
        root.addView(actionRow)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            x = 36
        }

        panelView = root
        windowManager.addView(root, params)
        isPanelOpen = true
    }

    private fun closeDockPanel() {
        panelView?.let {
            if (it.isAttachedToWindow) windowManager.removeView(it)
            panelView = null
        }
        isPanelOpen = false
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacks(syncGeometryRunnable)
        displayManager.unregisterDisplayListener(displayListener)
        serviceScope.cancel()
        closeDockPanel()
        floatingManager.clearAll()
        handleView?.let { if (it.isAttachedToWindow) windowManager.removeView(it) }
    }
}
