package com.example.foldfreeform

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.IBinder
import android.util.Log
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
object ShizukuTaskController {

    private const val TAG = "ShizukuTaskController"
    private const val WINDOWING_MODE_FREEFORM = 5

    private var cachedAtm: Any? = null
    private var cachedWoc: Any? = null

    fun isReady(): Boolean {
        return try {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun enableSystemFreeformFlags(): Boolean {
        if (!isReady()) return false
        return try {
            val commands = listOf(
                "settings put global enable_freeform_support 1",
                "settings put global force_resizable_activities 1",
                "settings put global enable_non_resizable_multi_window 1"
            )
            for (cmd in commands) {
                execShizukuShell(cmd)
            }
            true
        } catch (e: Throwable) {
            Log.e(TAG, "开启系统自由窗口参数失败", e)
            false
        }
    }

    private fun execShizukuShell(command: String) {
        val newProcessMethod = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        ).apply { isAccessible = true }

        val process = newProcessMethod.invoke(
            null,
            arrayOf("sh", "-c", command),
            null,
            null
        ) as Process
        process.waitFor()
    }

    private fun getActivityTaskManager(): Any? {
        if (!isReady()) {
            cachedAtm = null
            cachedWoc = null
            return null
        }
        cachedAtm?.let { return it }

        return try {
            val rawBinder: IBinder = SystemServiceHelper.getSystemService("activity_task") ?: return null
            val wrappedBinder = ShizukuBinderWrapper(rawBinder)
            val stubClass = Class.forName("android.app.IActivityTaskManager\$Stub")
            val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
            asInterface.invoke(null, wrappedBinder).also { cachedAtm = it }
        } catch (e: Throwable) {
            Log.e(TAG, "获取 IActivityTaskManager 失败", e)
            null
        }
    }

    private fun getWindowOrganizerController(): Any? {
        cachedWoc?.let { return it }
        val atm = getActivityTaskManager() ?: return null
        return try {
            val getWoc = atm.javaClass.getMethod("getWindowOrganizerController")
            getWoc.invoke(atm).also { cachedWoc = it }
        } catch (e: Throwable) {
            Log.e(TAG, "获取 IWindowOrganizerController 失败", e)
            null
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun getRunningTasks(maxNum: Int = 30): List<ActivityManager.RunningTaskInfo> {
        val atm = getActivityTaskManager() ?: return emptyList()
        return try {
            val method4 = atm.javaClass.getMethod(
                "getTasks",
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            method4.invoke(atm, maxNum, false, false, 0) as? List<ActivityManager.RunningTaskInfo> ?: emptyList()
        } catch (_: NoSuchMethodException) {
            try {
                val method3 = atm.javaClass.getMethod(
                    "getTasks",
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType
                )
                method3.invoke(atm, maxNum, false, false) as? List<ActivityManager.RunningTaskInfo> ?: emptyList()
            } catch (e: Throwable) {
                Log.e(TAG, "getTasks 调用失败", e)
                emptyList()
            }
        } catch (e: Throwable) {
            Log.e(TAG, "getTasks 调用失败", e)
            emptyList()
        }
    }

    fun findTaskIdForPackage(packageName: String): Int? {
        val tasks = getRunningTasks(30)
        val matched = tasks.firstOrNull { info ->
            info.topActivity?.packageName == packageName ||
                info.baseActivity?.packageName == packageName ||
                info.baseIntent?.component?.packageName == packageName
        }
        return matched?.taskId
    }

    private fun findTaskInfoById(taskId: Int): ActivityManager.RunningTaskInfo? {
        return getRunningTasks(30).firstOrNull { it.taskId == taskId }
    }

    fun updateTaskBoundsAndKeepActive(
        taskId: Int,
        bounds: Rect,
        bringToTop: Boolean = true,
        allActiveFreeformTaskIds: Collection<Int> = emptyList()
    ): Boolean {
        val atm = getActivityTaskManager() ?: return false
        val targetInfo = findTaskInfoById(taskId) ?: return false

        val woc = getWindowOrganizerController()
        if (woc != null) {
            try {
                val tokenField = targetInfo.javaClass.getField("token")
                val targetToken = tokenField.get(targetInfo)

                val wctClass = Class.forName("android.window.WindowContainerTransaction")
                val tokenClass = Class.forName("android.window.WindowContainerToken")
                val wct = wctClass.getDeclaredConstructor().newInstance()

                val setWindowingMode = wctClass.getMethod(
                    "setWindowingMode",
                    tokenClass,
                    Int::class.javaPrimitiveType
                )
                val setBounds = wctClass.getMethod("setBounds", tokenClass, Rect::class.java)
                val reorder = wctClass.getMethod(
                    "reorder",
                    tokenClass,
                    Boolean::class.javaPrimitiveType
                )

                for (otherId in allActiveFreeformTaskIds) {
                    if (otherId == taskId) continue
                    val otherInfo = findTaskInfoById(otherId) ?: continue
                    val otherToken = tokenField.get(otherInfo) ?: continue
                    setWindowingMode.invoke(wct, otherToken, WINDOWING_MODE_FREEFORM)
                    reorder.invoke(wct, otherToken, true)
                }

                if (targetToken != null) {
                    setWindowingMode.invoke(wct, targetToken, WINDOWING_MODE_FREEFORM)
                    setBounds.invoke(wct, targetToken, bounds)
                    if (bringToTop) {
                        reorder.invoke(wct, targetToken, true)
                    }
                    runCatching {
                        val setAlwaysOnTop = wctClass.getMethod(
                            "setAlwaysOnTop",
                            tokenClass,
                            Boolean::class.javaPrimitiveType
                        )
                        setAlwaysOnTop.invoke(wct, targetToken, true)
                    }
                }

                val applyTransaction = woc.javaClass.getMethod("applyTransaction", wctClass)
                applyTransaction.invoke(woc, wct)

                if (bringToTop) {
                    focusTask(atm, taskId)
                }
                return true
            } catch (e: Throwable) {
                Log.w(TAG, "WCT 提交异常，自动降级为 resizeTask: ${e.message}")
            }
        }

        return try {
            runCatching {
                val setMode = atm.javaClass.getMethod(
                    "setTaskWindowingMode",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType
                )
                setMode.invoke(atm, taskId, WINDOWING_MODE_FREEFORM, bringToTop)
            }
            val resizeTask = atm.javaClass.getMethod(
                "resizeTask",
                Int::class.javaPrimitiveType,
                Rect::class.java,
                Int::class.javaPrimitiveType
            )
            resizeTask.invoke(atm, taskId, bounds, 0)
            if (bringToTop) focusTask(atm, taskId)
            true
        } catch (e: Throwable) {
            Log.e(TAG, "resizeTask 调用失败", e)
            false
        }
    }

    fun focusTask(taskId: Int) {
        val atm = getActivityTaskManager() ?: return
        focusTask(atm, taskId)
    }

    private fun focusTask(atm: Any, taskId: Int) {
        runCatching {
            val setFocusedTask = atm.javaClass.getMethod(
                "setFocusedTask",
                Int::class.javaPrimitiveType
            )
            setFocusedTask.invoke(atm, taskId)
        }
    }

    fun moveTaskToBack(taskId: Int): Boolean {
        val atm = getActivityTaskManager() ?: return false
        val targetInfo = findTaskInfoById(taskId) ?: return false

        return try {
            val woc = getWindowOrganizerController()
            if (woc != null) {
                val tokenField = targetInfo.javaClass.getField("token")
                val targetToken = tokenField.get(targetInfo)
                val wctClass = Class.forName("android.window.WindowContainerTransaction")
                val tokenClass = Class.forName("android.window.WindowContainerToken")
                val wct = wctClass.getDeclaredConstructor().newInstance()

                runCatching {
                    val setAlwaysOnTop = wctClass.getMethod(
                        "setAlwaysOnTop",
                        tokenClass,
                        Boolean::class.javaPrimitiveType
                    )
                    setAlwaysOnTop.invoke(wct, targetToken, false)
                }
                val reorder = wctClass.getMethod(
                    "reorder",
                    tokenClass,
                    Boolean::class.javaPrimitiveType
                )
                reorder.invoke(wct, targetToken, false)

                woc.javaClass.getMethod("applyTransaction", wctClass).invoke(woc, wct)
                return true
            }
            false
        } catch (e: Throwable) {
            Log.e(TAG, "moveTaskToBack 失败", e)
            false
        }
    }

    fun removeTask(taskId: Int): Boolean {
        val atm = getActivityTaskManager() ?: return false
        return try {
            val removeTask = atm.javaClass.getMethod("removeTask", Int::class.javaPrimitiveType)
            removeTask.invoke(atm, taskId) as? Boolean ?: true
        } catch (e: Throwable) {
            Log.e(TAG, "removeTask 失败", e)
            false
        }
    }

    fun resetCache() {
        cachedAtm = null
        cachedWoc = null
    }
}
