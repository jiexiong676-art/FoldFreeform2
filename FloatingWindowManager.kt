package com.example.foldfreeform

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

class FloatingWindowManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    companion object {
        private const val RESIZE_HANDLE_SIZE_PX = 72
        private const val RESIZE_HANDLE_OVERLAP_PX = 8
        private const val MIN_WINDOW_WIDTH_PX = 420
        private const val MIN_WINDOW_HEIGHT_PX = 380
    }

    private data class TitleBarHolder(
        val view: View,
        val params: WindowManager.LayoutParams
    )

    private data class ResizeHandleHolder(
        val view: ResizeCornerView,
        val params: WindowManager.LayoutParams
    )

    private data class BubbleHolder(
        val view: View,
        val params: WindowManager.LayoutParams,
        var isRightEdge: Boolean,
        var yRatio: Float
    )

    private val windowBoundsMap = mutableMapOf<String, Rect>()
    private val normalBoundsBackupMap = mutableMapOf<String, Rect>()
    private val packageTaskIdMap = mutableMapOf<String, Int>()
    private val activeTitleBars = mutableMapOf<String, TitleBarHolder>()
    private val activeResizeHandles = mutableMapOf<String, ResizeHandleHolder>()
    private val minimizedBubbles = mutableMapOf<String, BubbleHolder>()

    private var lastScreenBounds: Rect = FreeformLauncher.getScreenBounds(context)
    private var currentHingeBounds: Rect? = null

    var underlyingLeftPackage: String? = null

    private fun getActiveFreeformTaskIds(): List<Int> {
        return activeTitleBars.keys.mapNotNull { pkg -> resolveTaskId(pkg) }
    }

    private fun resolveTaskId(packageName: String): Int? {
        packageTaskIdMap[packageName]?.let { return it }
        val found = ShizukuTaskController.findTaskIdForPackage(packageName)
        if (found != null) {
            packageTaskIdMap[packageName] = found
        }
        return found
    }

    private fun bindTaskIdAsync(packageName: String, bounds: Rect) {
        val delays = listOf(60L, 180L, 380L)
        for (delay in delays) {
            mainHandler.postDelayed({
                if (!windowBoundsMap.containsKey(packageName)) return@postDelayed
                val id = ShizukuTaskController.findTaskIdForPackage(packageName)
                if (id != null) {
                    packageTaskIdMap[packageName] = id
                    ShizukuTaskController.updateTaskBoundsAndKeepActive(
                        taskId = id,
                        bounds = windowBoundsMap[packageName] ?: bounds,
                        bringToTop = true,
                        allActiveFreeformTaskIds = getActiveFreeformTaskIds()
                    )
                }
            }, delay)
        }
    }

    fun onScreenGeometryChanged(newScreen: Rect, hingeBounds: Rect?) {
        val screenChanged = newScreen != lastScreenBounds
        val hingeChanged = hingeBounds != currentHingeBounds
        if (!screenChanged && !hingeChanged) return

        val oldScreen = Rect(lastScreenBounds)
        lastScreenBounds = Rect(newScreen)
        currentHingeBounds = hingeBounds?.let { Rect(it) }

        val insets = FreeformLauncher.getSystemSafeInsets(context)
        val minBarY = insets.top + 4
        val activeIds = getActiveFreeformTaskIds()

        for (pkg in windowBoundsMap.keys.toList()) {
            val oldRect = windowBoundsMap[pkg] ?: continue
            val recalculatedRect = FreeformLauncher.recalculateBoundsForScreenChange(
                context = context,
                oldRect = oldRect,
                oldScreen = oldScreen,
                newScreen = newScreen,
                hingeBounds = currentHingeBounds
            )
            windowBoundsMap[pkg] = recalculatedRect

            normalBoundsBackupMap[pkg]?.let { oldBackup ->
                normalBoundsBackupMap[pkg] = FreeformLauncher.recalculateBoundsForScreenChange(
                    context = context,
                    oldRect = oldBackup,
                    oldScreen = oldScreen,
                    newScreen = newScreen,
                    hingeBounds = null
                )
            }

            activeTitleBars[pkg]?.let { holder ->
                holder.params.width = recalculatedRect.width()
                holder.params.height = FreeformLauncher.TITLE_BAR_HEIGHT_PX
                holder.params.x = recalculatedRect.left
                holder.params.y = (recalculatedRect.top - FreeformLauncher.TITLE_BAR_HEIGHT_PX)
                    .coerceAtLeast(minBarY)
                if (holder.view.isAttachedToWindow) {
                    windowManager.updateViewLayout(holder.view, holder.params)
                }
            }

            syncResizeHandlePosition(pkg, recalculatedRect, newScreen)

            FreeformLauncher.launchWithBounds(
                context = context,
                packageName = pkg,
                bounds = recalculatedRect,
                isReposition = true,
                knownTaskId = resolveTaskId(pkg),
                activeFreeformTaskIds = activeIds
            )
        }

        val bubbleSize = 132
        val safeBubbleTop = insets.top + 24
        val safeBubbleBot = (newScreen.height() - insets.bottom - bubbleSize - 24).coerceAtLeast(safeBubbleTop)

        for (holder in minimizedBubbles.values) {
            holder.params.x = if (holder.isRightEdge) {
                (newScreen.width() - bubbleSize - 20).coerceAtLeast(20)
            } else {
                20
            }
            holder.params.y = (holder.yRatio * newScreen.height()).toInt().coerceIn(safeBubbleTop, safeBubbleBot)
            if (holder.view.isAttachedToWindow) {
                windowManager.updateViewLayout(holder.view, holder.params)
            }
        }
    }

    fun attachTitleBar(packageName: String, bounds: Rect) {
        removeTitleBar(packageName)
        removeResizeHandle(packageName)
        removeBubble(packageName)

        lastScreenBounds = FreeformLauncher.getScreenBounds(context)
        val insets = FreeformLauncher.getSystemSafeInsets(context)
        val minBarY = insets.top + 4

        windowBoundsMap[packageName] = Rect(bounds)
        val barView = createTitleBarView(packageName)

        val params = WindowManager.LayoutParams(
            bounds.width(),
            FreeformLauncher.TITLE_BAR_HEIGHT_PX,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = bounds.left
            y = (bounds.top - FreeformLauncher.TITLE_BAR_HEIGHT_PX).coerceAtLeast(minBarY)
        }

        setupTitleBarDrag(barView, params, packageName)
        windowManager.addView(barView, params)
        activeTitleBars[packageName] = TitleBarHolder(barView, params)

        attachResizeHandle(packageName, bounds)
        bindTaskIdAsync(packageName, bounds)
    }

    private fun attachResizeHandle(packageName: String, bounds: Rect) {
        removeResizeHandle(packageName)

        val screen = FreeformLauncher.getScreenBounds(context)
        val handleView = ResizeCornerView(context)
        val params = WindowManager.LayoutParams(
            RESIZE_HANDLE_SIZE_PX,
            RESIZE_HANDLE_SIZE_PX,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = computeResizeHandleX(bounds, screen)
            y = computeResizeHandleY(bounds, screen)
        }

        setupResizeHandleDrag(handleView, params, packageName)
        windowManager.addView(handleView, params)
        activeResizeHandles[packageName] = ResizeHandleHolder(handleView, params)
    }

    private fun computeResizeHandleX(bounds: Rect, screen: Rect): Int {
        return (bounds.right - RESIZE_HANDLE_SIZE_PX + RESIZE_HANDLE_OVERLAP_PX)
            .coerceIn(0, (screen.width() - RESIZE_HANDLE_SIZE_PX).coerceAtLeast(0))
    }

    private fun computeResizeHandleY(bounds: Rect, screen: Rect): Int {
        return (bounds.bottom - RESIZE_HANDLE_SIZE_PX + RESIZE_HANDLE_OVERLAP_PX)
            .coerceIn(0, (screen.height() - RESIZE_HANDLE_SIZE_PX).coerceAtLeast(0))
    }

    private fun syncResizeHandlePosition(packageName: String, bounds: Rect, screen: Rect) {
        activeResizeHandles[packageName]?.let { holder ->
            holder.params.x = computeResizeHandleX(bounds, screen)
            holder.params.y = computeResizeHandleY(bounds, screen)
            if (holder.view.isAttachedToWindow) {
                windowManager.updateViewLayout(holder.view, holder.params)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupResizeHandleDrag(
        handleView: ResizeCornerView,
        handleParams: WindowManager.LayoutParams,
        packageName: String
    ) {
        var initialBounds = Rect()
        var initialTouchX = 0f
        var initialTouchY = 0f
        var lastSyncTime = 0L

        handleView.setOnTouchListener { _, event ->
            val currentRect = windowBoundsMap[packageName] ?: return@setOnTouchListener false
            val screen = FreeformLauncher.getScreenBounds(context)
            val insets = FreeformLauncher.getSystemSafeInsets(context)
            val syncInterval = if (ShizukuTaskController.isReady()) 16L else 85L

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialBounds = Rect(currentRect)
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    handleView.setActive(true)
                    resolveTaskId(packageName)?.let { ShizukuTaskController.focusTask(it) }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()

                    val maxW = (screen.width() - initialBounds.left - 12).coerceAtLeast(MIN_WINDOW_WIDTH_PX)
                    val maxH = (screen.height() - insets.bottom - initialBounds.top - 12)
                        .coerceAtLeast(MIN_WINDOW_HEIGHT_PX)

                    val newW = (initialBounds.width() + dx).coerceIn(MIN_WINDOW_WIDTH_PX, maxW)
                    val newH = (initialBounds.height() + dy).coerceIn(MIN_WINDOW_HEIGHT_PX, maxH)

                    val resizedRect = Rect(
                        initialBounds.left,
                        initialBounds.top,
                        initialBounds.left + newW,
                        initialBounds.top + newH
                    )
                    windowBoundsMap[packageName] = resizedRect

                    handleParams.x = computeResizeHandleX(resizedRect, screen)
                    handleParams.y = computeResizeHandleY(resizedRect, screen)
                    if (handleView.isAttachedToWindow) {
                        windowManager.updateViewLayout(handleView, handleParams)
                    }

                    activeTitleBars[packageName]?.let { titleHolder ->
                        titleHolder.params.width = newW
                        if (titleHolder.view.isAttachedToWindow) {
                            windowManager.updateViewLayout(titleHolder.view, titleHolder.params)
                        }
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastSyncTime >= syncInterval) {
                        lastSyncTime = now
                        FreeformLauncher.launchWithBounds(
                            context = context,
                            packageName = packageName,
                            bounds = resizedRect,
                            isReposition = true,
                            knownTaskId = resolveTaskId(packageName),
                            activeFreeformTaskIds = getActiveFreeformTaskIds()
                        )
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handleView.setActive(false)
                    normalBoundsBackupMap.remove(packageName)

                    val finalRect = windowBoundsMap[packageName] ?: return@setOnTouchListener true
                    FreeformLauncher.launchWithBounds(
                        context = context,
                        packageName = packageName,
                        bounds = finalRect,
                        isReposition = true,
                        knownTaskId = resolveTaskId(packageName),
                        activeFreeformTaskIds = getActiveFreeformTaskIds()
                    )
                    true
                }
                else -> false
            }
        }
    }

    private fun createTitleBarView(packageName: String): View {
        val pm = context.packageManager
        val appInfo = pm.getApplicationInfo(packageName, 0)
        val appName = pm.getApplicationLabel(appInfo).toString()
        val appIcon = pm.getApplicationIcon(appInfo)

        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(20, 0, 14, 0)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F222242C"))
                cornerRadii = floatArrayOf(28f, 28f, 28f, 28f, 0f, 0f, 0f, 0f)
                setStroke(2, Color.parseColor("#44FFFFFF"))
            }

            val iconView = ImageView(context).apply {
                setImageDrawable(appIcon)
                layoutParams = LinearLayout.LayoutParams(44, 44)
            }
            addView(iconView)

            val titleView = TextView(context).apply {
                text = appName
                setTextColor(Color.WHITE)
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(14, 0, 12, 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            addView(titleView)

            val dragPill = View(context).apply {
                background = GradientDrawable().apply {
                    setColor(
                        if (ShizukuTaskController.isReady()) Color.parseColor("#CC8AB4F8")
                        else Color.parseColor("#88FFFFFF")
                    )
                    cornerRadius = 10f
                }
                layoutParams = LinearLayout.LayoutParams(64, 10).apply {
                    marginEnd = 16
                }
            }
            addView(dragPill)

            addView(createControlChip("—", "#3A3D4A") { minimizeToBubble(packageName) })
            addView(createControlChip("□", "#3A3D4A") { toggleMaximize(packageName) })
            addView(createControlChip("✕", "#B83B3B") { closeFloatingWindow(packageName) })
        }
    }

    private fun createControlChip(symbol: String, bgColorHex: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = symbol
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgColorHex))
                cornerRadius = 16f
            }
            layoutParams = LinearLayout.LayoutParams(62, 54).apply {
                marginStart = 10
            }
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTitleBarDrag(
        barView: View,
        params: WindowManager.LayoutParams,
        packageName: String
    ) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var lastSyncTime = 0L

        barView.setOnTouchListener { _, event ->
            val currentRect = windowBoundsMap[packageName] ?: return@setOnTouchListener false
            val winW = currentRect.width()
            val winH = currentRect.height()
            val screen = FreeformLauncher.getScreenBounds(context)
            val insets = FreeformLauncher.getSystemSafeInsets(context)
            val syncInterval = if (ShizukuTaskController.isReady()) 16L else 90L

            val minBarX = 12
            val maxBarX = (screen.width() - winW - 12).coerceAtLeast(minBarX)
            val minBarY = insets.top + 4
            val maxBarY = (screen.height() - insets.bottom - winH - FreeformLauncher.TITLE_BAR_HEIGHT_PX - 12)
                .coerceAtLeast(minBarY)

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    resolveTaskId(packageName)?.let { ShizukuTaskController.focusTask(it) }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()

                    val newBarX = (initialX + dx).coerceIn(minBarX, maxBarX)
                    val newBarY = (initialY + dy).coerceIn(minBarY, maxBarY)

                    params.x = newBarX
                    params.y = newBarY
                    windowManager.updateViewLayout(barView, params)

                    val updatedRect = Rect(
                        newBarX,
                        newBarY + FreeformLauncher.TITLE_BAR_HEIGHT_PX,
                        newBarX + winW,
                        newBarY + FreeformLauncher.TITLE_BAR_HEIGHT_PX + winH
                    )
                    windowBoundsMap[packageName] = updatedRect
                    syncResizeHandlePosition(packageName, updatedRect, screen)

                    val now = System.currentTimeMillis()
                    if (now - lastSyncTime >= syncInterval) {
                        lastSyncTime = now
                        FreeformLauncher.launchWithBounds(
                            context = context,
                            packageName = packageName,
                            bounds = updatedRect,
                            isReposition = true,
                            knownTaskId = resolveTaskId(packageName),
                            activeFreeformTaskIds = getActiveFreeformTaskIds()
                        )
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val finalRect = windowBoundsMap[packageName] ?: return@setOnTouchListener true
                    FreeformLauncher.launchWithBounds(
                        context = context,
                        packageName = packageName,
                        bounds = finalRect,
                        isReposition = true,
                        knownTaskId = resolveTaskId(packageName),
                        activeFreeformTaskIds = getActiveFreeformTaskIds()
                    )
                    true
                }
                else -> false
            }
        }
    }

    fun minimizeToBubble(packageName: String) {
        val taskId = resolveTaskId(packageName)
        removeTitleBar(packageName)
        removeResizeHandle(packageName)
        FreeformLauncher.sendWindowToBackground(context, packageName, taskId, underlyingLeftPackage)

        if (minimizedBubbles.containsKey(packageName)) return

        val pm = context.packageManager
        val appInfo = pm.getApplicationInfo(packageName, 0)
        val appIcon = pm.getApplicationIcon(appInfo)
        val bubbleSize = 132

        val bubbleContainer = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            setPadding(16, 16, 16, 16)
            elevation = 16f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#F01E2028"))
                setStroke(4, Color.parseColor("#CC8AB4F8"))
            }
            val icon = ImageView(context).apply {
                setImageDrawable(appIcon)
                layoutParams = LinearLayout.LayoutParams(88, 88)
            }
            addView(icon)
        }

        val screen = FreeformLauncher.getScreenBounds(context)
        val insets = FreeformLauncher.getSystemSafeInsets(context)
        val stackIndex = minimizedBubbles.size
        val startY = (insets.top + 220 + stackIndex * (bubbleSize + 24))
            .coerceIn(insets.top + 24, (screen.height() - insets.bottom - bubbleSize - 24).coerceAtLeast(insets.top + 24))

        val params = WindowManager.LayoutParams(
            bubbleSize,
            bubbleSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screen.width() - bubbleSize - 20
            y = startY
        }

        val holder = BubbleHolder(
            view = bubbleContainer,
            params = params,
            isRightEdge = true,
            yRatio = startY.toFloat() / screen.height().coerceAtLeast(1)
        )

        setupBubbleGestures(holder, packageName, bubbleSize)
        windowManager.addView(bubbleContainer, params)
        minimizedBubbles[packageName] = holder
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBubbleGestures(
        holder: BubbleHolder,
        packageName: String,
        bubbleSize: Int
    ) {
        val bubbleView = holder.view
        val params = holder.params
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false
        var isLongPressed = false

        val longPressRunnable = Runnable {
            if (!isDragging) {
                isLongPressed = true
                removeBubble(packageName)
                windowBoundsMap.remove(packageName)
                packageTaskIdMap.remove(packageName)
                Toast.makeText(context, "已关闭悬浮气泡", Toast.LENGTH_SHORT).show()
            }
        }

        bubbleView.setOnTouchListener { _, event ->
            val screen = FreeformLauncher.getScreenBounds(context)
            val insets = FreeformLauncher.getSystemSafeInsets(context)
            val minY = insets.top + 24
            val maxY = (screen.height() - insets.bottom - bubbleSize - 24).coerceAtLeast(minY)

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    isLongPressed = false
                    mainHandler.postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        isDragging = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (isDragging) {
                        params.x = (initialX + dx).coerceIn(0, screen.width() - bubbleSize)
                        params.y = (initialY + dy).coerceIn(minY, maxY)
                        windowManager.updateViewLayout(bubbleView, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (isLongPressed) return@setOnTouchListener true

                    if (!isDragging) {
                        restoreFromBubble(packageName)
                    } else {
                        val snapRight = params.x + bubbleSize / 2 >= screen.width() / 2
                        holder.isRightEdge = snapRight
                        holder.yRatio = params.y.toFloat() / screen.height().coerceAtLeast(1)

                        val targetX = if (snapRight) screen.width() - bubbleSize - 20 else 20
                        animateBubbleSnap(bubbleView, params, params.x, targetX)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun animateBubbleSnap(
        view: View,
        params: WindowManager.LayoutParams,
        fromX: Int,
        toX: Int
    ) {
        ValueAnimator.ofInt(fromX, toX).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener { animator ->
                if (view.isAttachedToWindow) {
                    params.x = animator.animatedValue as Int
                    windowManager.updateViewLayout(view, params)
                }
            }
            start()
        }
    }

    private fun restoreFromBubble(packageName: String) {
        val currentScreen = FreeformLauncher.getScreenBounds(context)
        val rawSaved = windowBoundsMap[packageName]
        val safeBounds = if (rawSaved != null) {
            FreeformLauncher.recalculateBoundsForScreenChange(
                context = context,
                oldRect = rawSaved,
                oldScreen = lastScreenBounds,
                newScreen = currentScreen,
                hingeBounds = currentHingeBounds
            )
        } else {
            FreeformLauncher.calculateSlotRect(context, FreeformLauncher.WindowSlot.FLOATING_CENTER)
        }

        removeBubble(packageName)
        val ok = FreeformLauncher.launchWithBounds(
            context = context,
            packageName = packageName,
            bounds = safeBounds,
            isReposition = true,
            knownTaskId = resolveTaskId(packageName),
            activeFreeformTaskIds = getActiveFreeformTaskIds()
        )
        if (ok) {
            attachTitleBar(packageName, safeBounds)
        }
    }

    private fun toggleMaximize(packageName: String) {
        val current = windowBoundsMap[packageName] ?: return
        val backup = normalBoundsBackupMap[packageName]
        val taskId = resolveTaskId(packageName)
        val activeIds = getActiveFreeformTaskIds()

        if (backup == null) {
            normalBoundsBackupMap[packageName] = Rect(current)
            val screen = FreeformLauncher.getScreenBounds(context)
            val insets = FreeformLauncher.getSystemSafeInsets(context)
            val expandedRect = Rect(
                24,
                insets.top + FreeformLauncher.TITLE_BAR_HEIGHT_PX + 12,
                screen.width() - 24,
                screen.height() - insets.bottom - 16
            )
            FreeformLauncher.launchWithBounds(
                context = context,
                packageName = packageName,
                bounds = expandedRect,
                isReposition = true,
                knownTaskId = taskId,
                activeFreeformTaskIds = activeIds
            )
            attachTitleBar(packageName, expandedRect)
        } else {
            normalBoundsBackupMap.remove(packageName)
            FreeformLauncher.launchWithBounds(
                context = context,
                packageName = packageName,
                bounds = backup,
                isReposition = true,
                knownTaskId = taskId,
                activeFreeformTaskIds = activeIds
            )
            attachTitleBar(packageName, backup)
        }
    }

    private fun closeFloatingWindow(packageName: String) {
        val taskId = resolveTaskId(packageName)
        removeTitleBar(packageName)
        removeResizeHandle(packageName)
        removeBubble(packageName)
        windowBoundsMap.remove(packageName)
        normalBoundsBackupMap.remove(packageName)
        packageTaskIdMap.remove(packageName)

        if (ShizukuTaskController.isReady() && taskId != null) {
            ShizukuTaskController.removeTask(taskId)
        } else {
            FreeformLauncher.sendWindowToBackground(context, packageName, taskId, underlyingLeftPackage)
        }
    }

    private fun removeTitleBar(packageName: String) {
        activeTitleBars.remove(packageName)?.let {
            if (it.view.isAttachedToWindow) windowManager.removeView(it.view)
        }
    }

    private fun removeResizeHandle(packageName: String) {
        activeResizeHandles.remove(packageName)?.let {
            if (it.view.isAttachedToWindow) windowManager.removeView(it.view)
        }
    }

    private fun removeBubble(packageName: String) {
        minimizedBubbles.remove(packageName)?.let {
            if (it.view.isAttachedToWindow) windowManager.removeView(it.view)
        }
    }

    fun clearAll() {
        activeTitleBars.values.forEach { if (it.view.isAttachedToWindow) windowManager.removeView(it.view) }
        activeTitleBars.clear()
        activeResizeHandles.values.forEach { if (it.view.isAttachedToWindow) windowManager.removeView(it.view) }
        activeResizeHandles.clear()
        minimizedBubbles.values.forEach { if (it.view.isAttachedToWindow) windowManager.removeView(it.view) }
        minimizedBubbles.clear()
        windowBoundsMap.clear()
        normalBoundsBackupMap.clear()
        packageTaskIdMap.clear()
    }

    private class ResizeCornerView(context: Context) : View(context) {
        private var isDragging = false

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CC1E2028")
            style = Paint.Style.FILL
        }

        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#55FFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }

        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E6FFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = 6.5f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val cornerPath = Path()

        fun setActive(active: Boolean) {
            if (isDragging == active) return
            isDragging = active
            arcPaint.color = if (active) Color.parseColor("#FF8AB4F8") else Color.parseColor("#E6FFFFFF")
            arcPaint.strokeWidth = if (active) 8.5f else 6.5f
            bgPaint.color = if (active) Color.parseColor("#F02A2E3B") else Color.parseColor("#CC1E2028")
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val pad = 8f

            canvas.drawRoundRect(pad, pad, w - pad, h - pad, 22f, 22f, bgPaint)
            canvas.drawRoundRect(pad, pad, w - pad, h - pad, 22f, 22f, borderPaint)

            val inset = 22f
            val armLen = 20f
            val cornerR = 10f
            val rightX = w - inset
            val bottomY = h - inset

            cornerPath.reset()
            cornerPath.moveTo(rightX, bottomY - armLen)
            cornerPath.lineTo(rightX, bottomY - cornerR)
            cornerPath.quadTo(rightX, bottomY, rightX - cornerR, bottomY)
            cornerPath.lineTo(rightX - armLen, bottomY)

            canvas.drawPath(cornerPath, arcPaint)
        }
    }
}
