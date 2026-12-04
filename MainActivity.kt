package com.example.foldfreeform

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    companion object {
        private const val REQ_CODE_SHIZUKU = 2001
    }

    private lateinit var statusText: TextView

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { updateShizukuStatus() }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        ShizukuTaskController.resetCache()
        runOnUiThread { updateShizukuStatus() }
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQ_CODE_SHIZUKU) {
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                val ok = ShizukuTaskController.enableSystemFreeformFlags()
                Toast.makeText(
                    this,
                    if (ok) "Shizuku 已授权，已自动开启免重启自由窗口与双开保活" else "Shizuku 已授权",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                Toast.makeText(this, "Shizuku 授权被拒绝，将使用兼容模式运行", Toast.LENGTH_SHORT).show()
            }
            updateShizukuStatus()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
        }

        statusText = TextView(this).apply {
            textSize = 14f
            setPadding(0, 0, 0, 28)
        }
        layout.addView(statusText)

        val shizukuBtn = Button(this).apply {
            text = "1. 授权 Shizuku 并自动激活多小窗环境（免重启）"
            setOnClickListener { handleShizukuAuth() }
        }
        layout.addView(shizukuBtn)

        val permBtn = Button(this).apply {
            text = "2. 授予悬浮窗权限"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                } else {
                    Toast.makeText(this@MainActivity, "悬浮窗权限已就绪", Toast.LENGTH_SHORT).show()
                }
            }
        }
        layout.addView(permBtn)

        val selectAppsBtn = Button(this).apply {
            text = "3. 选择侧边栏与三分屏应用"
            setOnClickListener { showAppPickerDialog() }
        }
        layout.addView(selectAppsBtn)

        val startServiceBtn = Button(this).apply {
            text = "4. 启动全局自由分屏侧边栏"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "请先授予悬浮窗权限", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (ShizukuTaskController.isReady()) {
                    ShizukuTaskController.enableSystemFreeformFlags()
                }
                startForegroundService(Intent(this@MainActivity, EdgeDockService::class.java))
                Toast.makeText(this@MainActivity, "侧边栏已启动，请点击屏幕右侧白条使用", Toast.LENGTH_SHORT).show()
            }
        }
        layout.addView(startServiceBtn)

        setContentView(layout)
        updateShizukuStatus()
    }

    private fun handleShizukuAuth() {
        if (!Shizuku.pingBinder()) {
            Toast.makeText(this, "未检测到运行中的 Shizuku 服务，请先打开 Shizuku App 并启动", Toast.LENGTH_LONG).show()
            return
        }
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            val ok = ShizukuTaskController.enableSystemFreeformFlags()
            Toast.makeText(
                this,
                if (ok) "Shizuku 已就绪，系统自由窗口与多应用保活参数已刷新" else "Shizuku 已授权",
                Toast.LENGTH_SHORT
            ).show()
            updateShizukuStatus()
        } else {
            Shizuku.requestPermission(REQ_CODE_SHIZUKU)
        }
    }

    private fun updateShizukuStatus() {
        val state = when {
            !Shizuku.pingBinder() -> "🔴 Shizuku 未启动（当前为兼容降级模式，调大小可能闪烁）"
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED ->
                "🟡 Shizuku 已运行，等待点击下方第 1 步授权"
            else -> "🟢 Shizuku 已直连（WindowContainerTransaction 零闪烁引擎 + 双小窗同时活跃已开启）"
        }
        statusText.text = """
            Pixel 9 Pro Fold 自由分屏助手
            
            当前引擎状态：
            $state
        """.trimIndent()
    }

    private fun showAppPickerDialog() {
        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .distinctBy { it.first }
            .sortedBy { it.second }

        val prefs = getSharedPreferences("fold_prefs", Context.MODE_PRIVATE)
        val selectedSet = prefs.getStringSet("dock_apps", emptySet())?.toMutableSet() ?: mutableSetOf()

        val labels = apps.map { it.second }.toTypedArray()
        val checked = apps.map { selectedSet.contains(it.first) }.toBooleanArray()

        AlertDialog.Builder(this)
            .setTitle("勾选侧边栏应用（前3个用于一键三分屏）")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val pkg = apps[which].first
                if (isChecked) selectedSet.add(pkg) else selectedSet.remove(pkg)
            }
            .setPositiveButton("保存") { _, _ ->
                prefs.edit().putStringSet("dock_apps", selectedSet).apply()
                Toast.makeText(this, "已保存 ${selectedSet.size} 个应用", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
    }
}
