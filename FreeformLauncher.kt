package com.example.foldfreeform

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Insets
import android.graphics.Rect
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Toast

object FreeformLauncher {

    private const val WINDOWING_MODE_FREEFORM = 5
    const val TITLE_BAR_HEIGHT_PX = 84

    enum class WindowSlot {
        FLOATING_CENTER,
        FLOATING_TOP_RIGHT,
        FLOATING_BOT_RIGHT,
        HALF_LEFT,
        HALF_RIGHT
    }

    fun getScreenBounds(context: Context): Rect {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return wm.currentWindowMetrics.bounds
    }

    fun getSystemSafeInsets(context: Context): Insets {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
    }

    fun calculateSlotRect(context: Context, slot: WindowSlot): Rect {
        val screen = getScreenBounds(context)
        val insets = getSystemSafeInsets(context)
        val w = screen.width()
        val h = screen.height()
        val isUnfolded = w > 1500

        val pad = (w * 0.015f).toInt().coerceAtLeast(16)
        val topSafe = insets.top + TITLE_BAR_HEIGHT_PX + 12
        val botSafe = h - insets.bottom - 16

        return when (slot) {
            WindowSlot.FLOATING_CENTER -> {
                val winW = if (isUnfolded) (w * 0.44f).toInt() else (w * 0.84f).toInt()
                val winH = (h * 0.56f).toInt()
                val left = (w - winW) / 2
                val top = ((h - winH) / 2).coerceIn(topSafe, (botSafe - winH).coerceAtLeast(topSafe))
                Rect(left, top, left + winW, top + winH)
            }
            WindowSlot.FLOATING_TOP_RIGHT -> {
                val left = if (isUnfolded) (w * 0.51f).toInt() else (w * 0.14f).toInt()
                Rect(left, topSafe, w - pad, (h * 0.48f).toInt())
            }
            WindowSlot.FLOATING_BOT_RIGHT -> {
                val left = if (isUnfolded) (w * 0.51f).toInt() else (w * 0.14f).toInt()
                Rect(left, (h * 0.50f).toInt() + TITLE_BAR_HEIGHT_PX, w - pad, botSafe)
            }
            WindowSlot.HALF_LEFT -> {
                Rect(pad, topSafe, (w * 0.495f).toInt(), botSafe)
            }
            WindowSlot.HALF_RIGHT -> {
                Rect((w * 0.505f).toInt(), topSafe, w - pad, botSafe)
            }
        }
    }

    fun recalculateBoundsForScreenChange(
        context: Context,
        oldRect: Rect,
        oldScreen: Rect,
        newScreen: Rect,
        hingeBounds: Rect? = null
    ): Rect {
        val oldW = oldScreen.width().coerceAtLeast(1)
        val oldH = oldScreen.height().coerceAtLeast(1)
        val newW = newScreen.width()
        val newH = newScreen.height()

        val wasUnfolded = oldW > 1500
        val isUnfolded = newW > 1500

        val insets = getSystemSafeInsets(context)
        val pad = (newW * 0.015f).toInt().coerceAtLeast(16)
        val minWindowTop = insets.top + TITLE_BAR_HEIGHT_PX + 8
        val maxWindowBottom = newH - insets.bottom - 16

        val maxAvailW = (newW - pad * 2).coerceAtLeast(320)
        val maxAvailH = (maxWindowBottom - minWindowTop).coerceAtLeast(360)

        val targetW: Int
        val targetH: Int
        when {
            wasUnfolded && !isUnfolded -> {
                targetW = (newW * 0.85f).toInt().coerceIn(320, maxAvailW)
                targetH = (newH * 0.52f).toInt().coerceIn(360, maxAvailH)
            }
            !wasUnfolded && isUnfolded -> {
                targetW = (newW * 0.44f).toInt().coerceIn(480, maxAvailW)
                targetH = (newH * 0.56f).toInt().coerceIn(520, maxAvailH)
            }
            else -> {
                targetW = oldRect.width().coerceIn(320, maxAvailW)
                targetH = oldRect.height().coerceIn(360, maxAvailH)
            }
        }

        val relX = oldRect.left.toFloat() / oldW
        val relY = oldRect.top.toFloat() / oldH

        var newLeft = (relX * newW).toInt()
        var newTop = (relY * newH).toInt()

        if (hingeBounds != null && hingeBounds.width() > hingeBounds.height()) {
            val hingeTop = hingeBounds.top
            val hingeBottom = hingeBounds.bottom
            if (newTop < hingeBottom && (newTop + targetH) > hingeTop) {
                newTop = if (oldRect.centerY() < oldH / 2) {
                    (hingeTop - targetH - 12).coerceAtLeast(minWindowTop)
                } else {
                    hingeBottom + TITLE_BAR_HEIGHT_PX + 12
                }
            }
        }

        val maxLeft = (newW - targetW - pad).coerceAtLeast(pad)
        val maxTop = (maxWindowBottom - targetH).coerceAtLeast(minWindowTop)

        newLeft = newLeft.coerceIn(pad, maxLeft)
        newTop = newTop.coerceIn(minWindowTop, maxTop)

        return Rect(newLeft, newTop, newLeft + targetW, newTop + targetH)
    }

    fun launchInFreeform(context: Context, packageName: String, slot: WindowSlot): Rect? {
        val bounds = calculateSlotRect(context, slot)

        if (ShizukuTaskController.isReady()) {
            val existingTaskId = ShizukuTaskController.findTaskIdForPackage(packageName)
            if (existingTaskId != null) {
                val ok = ShizukuTaskController.updateTaskBoundsAndKeepActive(
                    taskId = existingTaskId,
                    bounds = bounds,
                    bringToTop = true
                )
                if (ok) return bounds
            }
        }

        val success = launchViaStartActivity(context, packageName, bounds, isReposition = false)
        return if (success) bounds else null
    }

    fun launchWithBounds(
        context: Context,
        packageName: String,
        bounds: Rect,
        isReposition: Boolean,
        knownTaskId: Int? = null,
        activeFreeformTaskIds: Collection<Int> = emptyList()
    ): Boolean {
        if (ShizukuTaskController.isReady()) {
            val taskId = knownTaskId ?: ShizukuTaskController.findTaskIdForPackage(packageName)
            if (taskId != null) {
                val ok = ShizukuTaskController.updateTaskBoundsAndKeepActive(
                    taskId = taskId,
                    bounds = bounds,
                    bringToTop = true,
                    allActiveFreeformTaskIds = activeFreeformTaskIds
                )
                if (ok) return true
            }
        }
        return launchViaStartActivity(context, packageName, bounds, isReposition)
    }

    private fun launchViaStartActivity(
        context: Context,
        packageName: String,
        bounds: Rect,
        isReposition: Boolean
    ): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent == null) {
            Toast.makeText(context, "未找到应用: $packageName", Toast.LENGTH_SHORT).show()
            return false
        }

        if (isReposition) {
            launchIntent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        } else {
            launchIntent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT
            )
        }

        val options = ActivityOptions.makeBasic().apply {
            setLaunchBounds(bounds)
            try {
                val method = ActivityOptions::class.java.getMethod(
                    "setLaunchWindowingMode",
                    Int::class.javaPrimitiveType
                )
                method.invoke(this, WINDOWING_MODE_FREEFORM)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        return try {
            context.startActivity(launchIntent, options.toBundle())
            true
        } catch (e: Exception) {
            Toast.makeText(context, "窗口调度失败，请授权 Shizuku 或开启自由窗口开关", Toast.LENGTH_SHORT).show()
            false
        }
    }

    fun sendWindowToBackground(context: Context, packageName: String, taskId: Int?, underlyingPackage: String?) {
        if (ShizukuTaskController.isReady()) {
            val targetId = taskId ?: ShizukuTaskController.findTaskIdForPackage(packageName)
            if (targetId != null && ShizukuTaskController.moveTaskToBack(targetId)) {
                return
            }
        }

        if (underlyingPackage != null) {
            val intent = context.packageManager.getLaunchIntentForPackage(underlyingPackage)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                context.startActivity(intent)
                return
            }
        }
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(homeIntent)
    }
}
