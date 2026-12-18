package com.jumpjump.ai

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvFactor: TextView
    private lateinit var tvLastJump: TextView
    private lateinit var tvJumpCount: TextView
    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var tvCaptureStatus: TextView
    private lateinit var tvFactorValue: TextView
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button

    private lateinit var learning: LearningEngine

    private var projectionResultCode: Int = 0
    private var projectionData: Intent? = null
    private var hasCapturePermission = false

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BotService.ACTION_STATUS) return
            val status = intent.getStringExtra(BotService.EXTRA_STATUS) ?: return
            val factor = intent.getFloatExtra(BotService.EXTRA_FACTOR, learning.getFactor())
            val count = intent.getIntExtra(BotService.EXTRA_JUMP_COUNT, 0)
            val last = intent.getStringExtra(BotService.EXTRA_LAST_JUMP) ?: "—"
            val running = intent.getBooleanExtra(BotService.EXTRA_RUNNING, false)

            tvStatus.text = "状态：$status"
            tvFactor.text = "按压系数：${"%.2f".format(factor)}"
            tvFactorValue.text = "%.2f".format(factor)
            tvJumpCount.text = "已跳跃：$count 次"
            tvLastJump.text = "上次跳跃：$last"
            learning.setFactor(factor)

            btnStart.isEnabled = !running
            btnStop.isEnabled = running
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        learning = LearningEngine(this)

        tvStatus = findViewById(R.id.tvStatus)
        tvFactor = findViewById(R.id.tvFactor)
        tvLastJump = findViewById(R.id.tvLastJump)
        tvJumpCount = findViewById(R.id.tvJumpCount)
        tvAccessibilityStatus = findViewById(R.id.tvAccessibilityStatus)
        tvCaptureStatus = findViewById(R.id.tvCaptureStatus)
        tvFactorValue = findViewById(R.id.tvFactorValue)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)

        tvFactorValue.text = "%.2f".format(learning.getFactor())
        tvFactor.text = "按压系数：${"%.2f".format(learning.getFactor())}"

        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnScreenCapture).setOnClickListener {
            requestScreenCapture()
        }

        findViewById<Button>(R.id.btnFactorDown).setOnClickListener {
            adjustFactor(-0.05f)
        }
        findViewById<Button>(R.id.btnFactorUp).setOnClickListener {
            adjustFactor(0.05f)
        }

        btnStart.setOnClickListener { startBot() }
        btnStop.setOnClickListener {
            BotService.stop(this)
            btnStart.isEnabled = true
            btnStop.isEnabled = false
            tvStatus.text = "状态：已停止"
        }

        findViewById<Button>(R.id.btnTestPress).setOnClickListener {
            val svc = AutoClickService.instance
            if (svc == null) {
                Toast.makeText(this, "请先开启无障碍服务", Toast.LENGTH_SHORT).show()
            } else {
                val dm = resources.displayMetrics
                svc.press(dm.widthPixels / 2f, dm.heightPixels * 0.6f, 300L)
                Toast.makeText(this, "已发送测试按压", Toast.LENGTH_SHORT).show()
            }
        }

        val filter = IntentFilter(BotService.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(statusReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(statusReceiver, filter)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAccessibilityStatus()
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(statusReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun refreshAccessibilityStatus() {
        val enabled = AutoClickService.isEnabled()
        if (enabled) {
            tvAccessibilityStatus.text = "无障碍：已开启 ✓"
            tvAccessibilityStatus.setTextColor(0xFF27AE60.toInt())
        } else {
            tvAccessibilityStatus.text = "无障碍：未开启（请在设置中找到「跳一跳助手」并打开）"
            tvAccessibilityStatus.setTextColor(0xFFE74C3C.toInt())
        }
    }

    private fun adjustFactor(delta: Float) {
        val next = (learning.getFactor() + delta).coerceIn(0.5f, 2.8f)
        // 保留两位小数
        val rounded = (next * 100).roundToInt() / 100f
        learning.setFactor(rounded)
        tvFactorValue.text = "%.2f".format(rounded)
        tvFactor.text = "按压系数：${"%.2f".format(rounded)}"

        // 若服务在跑，同步过去
        val i = Intent(this, BotService::class.java).apply {
            action = BotService.ACTION_UPDATE_FACTOR
            putExtra(BotService.EXTRA_FACTOR, rounded)
        }
        startService(i)
    }

    private fun requestScreenCapture() {
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), REQUEST_MEDIA_PROJECTION)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_MEDIA_PROJECTION) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                projectionResultCode = resultCode
                projectionData = data
                hasCapturePermission = true
                tvCaptureStatus.text = "截屏权限：已授予 ✓"
                tvCaptureStatus.setTextColor(0xFF27AE60.toInt())
                Toast.makeText(this, "屏幕捕获权限已获取", Toast.LENGTH_SHORT).show()
            } else {
                hasCapturePermission = false
                tvCaptureStatus.text = "截屏权限：未授予"
                tvCaptureStatus.setTextColor(0xFFE74C3C.toInt())
                Toast.makeText(this, "需要屏幕捕获权限才能识别画面", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun startBot() {
        if (!AutoClickService.isEnabled()) {
            Toast.makeText(this, "请先开启无障碍服务", Toast.LENGTH_LONG).show()
            return
        }
        if (!hasCapturePermission || projectionData == null) {
            Toast.makeText(this, "请先申请屏幕捕获权限", Toast.LENGTH_LONG).show()
            requestScreenCapture()
            return
        }

        BotService.start(this, projectionResultCode, projectionData!!)
        btnStart.isEnabled = false
        btnStop.isEnabled = true
        tvStatus.text = "状态：启动中，请切到跳一跳…"
        Toast.makeText(this, "已启动，请切换到微信跳一跳游戏画面", Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val REQUEST_MEDIA_PROJECTION = 1001
    }
}
