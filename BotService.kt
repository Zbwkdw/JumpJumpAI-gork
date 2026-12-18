package com.jumpjump.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import kotlin.math.abs

/**
 * 前台服务：循环 截屏 → 识别 → 按压 → 观察落地 → 学习。
 */
class BotService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private lateinit var learning: LearningEngine
    private val detector = ImageDetector()

    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var running = false
    private var screenWidth = 0
    private var screenHeight = 0
    private var densityDpi = 0

    private var jumpCount = 0
    private var lastPlayer: Point2D? = null
    private var lastDistance = 0f
    private var lastPressTime = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        learning = LearningEngine(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val data = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (data != null) {
                    startForeground(NOTIFICATION_ID, buildNotification("准备中…"))
                    startBot(resultCode, data)
                } else {
                    stopSelf()
                }
            }
            ACTION_STOP -> stopBot()
            ACTION_UPDATE_FACTOR -> {
                val f = intent.getFloatExtra(EXTRA_FACTOR, learning.getFactor())
                learning.setFactor(f)
                broadcastStatus()
            }
        }
        return START_STICKY
    }

    private fun startBot(resultCode: Int, data: Intent) {
        if (running) return
        running = true

        val metrics = DisplayMetrics()
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        densityDpi = metrics.densityDpi

        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpm.getMediaProjection(resultCode, data)

        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post { stopBot() }
            }
        }, mainHandler)

        imageReader = ImageReader.newInstance(
            screenWidth, screenHeight, PixelFormat.RGBA_8888, 2
        )

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "JumpJumpCapture",
            screenWidth, screenHeight, densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface, null, null
        )

        workerThread = HandlerThread("JumpBotWorker").also { it.start() }
        workerHandler = Handler(workerThread!!.looper)

        broadcastStatus("运行中，请切到跳一跳游戏")
        // 稍等用户切回游戏
        workerHandler?.postDelayed({ loop() }, 2500)
    }

    private fun loop() {
        if (!running) return

        try {
            val bitmap = captureBitmap()
            if (bitmap != null) {
                processFrame(bitmap)
                bitmap.recycle()
            } else {
                broadcastStatus("截屏失败，重试中…")
            }
        } catch (e: Exception) {
            Log.e(TAG, "loop error", e)
            broadcastStatus("出错: ${e.message}")
        }

        // 下一轮：跳跃动画约 1~1.5s，再等稳定
        val delay = if (lastPressTime > 0) 1800L else 1200L
        workerHandler?.postDelayed({ loop() }, delay)
    }

    private fun processFrame(bitmap: Bitmap) {
        // 若有上一次跳跃，先根据当前位置学习
        evaluateLastJump(bitmap)

        val target = detector.detect(bitmap)
        if (target == null) {
            broadcastStatus("未识别到棋子/平台，等待中…")
            return
        }

        val pressTime = learning.calculatePressTime(target.distance)
        val service = AutoClickService.instance
        if (service == null) {
            broadcastStatus("无障碍服务未开启")
            return
        }

        // 按压位置：屏幕中央偏下（跳一跳任意位置长按均可）
        val pressX = screenWidth / 2f
        val pressY = screenHeight * 0.65f

        val ok = service.press(pressX, pressY, pressTime)
        if (!ok) {
            broadcastStatus("手势派发失败")
            return
        }

        lastPlayer = target.player
        lastDistance = target.distance
        lastPressTime = pressTime
        jumpCount++

        val msg = "跳跃 #$jumpCount  距离=${target.distance.toInt()}px  按压=${pressTime}ms  系数=${"%.2f".format(learning.getFactor())}"
        Log.i(TAG, msg)
        broadcastStatus(msg)
        updateNotification(msg)
    }

    /**
     * 根据跳跃后棋子新位置判断落点远近，用于学习。
     */
    private fun evaluateLastJump(bitmap: Bitmap) {
        val prev = lastPlayer ?: return
        if (lastDistance <= 0f) return

        val now = detector.detect(bitmap)?.player
        if (now == null) {
            // 可能掉下去了或识别失败
            learning.update(lastDistance, lastPressTime, LearningEngine.Outcome.UNKNOWN)
            lastPlayer = null
            return
        }

        val moved = hypot(now.x - prev.x, now.y - prev.y)
        // 期望移动距离约等于跳跃距离（透视下会略有偏差）
        val ratio = moved / lastDistance

        val outcome = when {
            ratio > 1.18f -> LearningEngine.Outcome.TOO_FAR
            ratio < 0.82f -> LearningEngine.Outcome.TOO_NEAR
            else -> LearningEngine.Outcome.GOOD
        }
        learning.update(lastDistance, lastPressTime, outcome)
        lastPlayer = null
        lastDistance = 0f
    }

    private fun captureBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        var image: Image? = null
        try {
            // 丢弃旧帧，取最新
            image = reader.acquireLatestImage() ?: return null
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * screenWidth

            val bitmap = Bitmap.createBitmap(
                screenWidth + rowPadding / pixelStride,
                screenHeight,
                Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)
            return if (rowPadding == 0) {
                bitmap
            } else {
                val cropped = Bitmap.createBitmap(bitmap, 0, 0, screenWidth, screenHeight)
                bitmap.recycle()
                cropped
            }
        } catch (e: Exception) {
            Log.e(TAG, "capture failed", e)
            return null
        } finally {
            image?.close()
        }
    }

    private fun stopBot() {
        running = false
        workerHandler?.removeCallbacksAndMessages(null)
        workerThread?.quitSafely()
        workerThread = null
        workerHandler = null

        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        mediaProjection?.stop()
        mediaProjection = null

        broadcastStatus("已停止")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun broadcastStatus(extra: String? = null) {
        val intent = Intent(ACTION_STATUS).apply {
            setPackage(packageName)
            putExtra(EXTRA_STATUS, extra ?: "运行中")
            putExtra(EXTRA_FACTOR, learning.getFactor())
            putExtra(EXTRA_JUMP_COUNT, jumpCount)
            putExtra(EXTRA_LAST_JUMP, if (lastPressTime > 0) {
                "距离 ${lastDistance.toInt()}px / ${lastPressTime}ms"
            } else "—")
            putExtra(EXTRA_RUNNING, running)
        }
        sendBroadcast(intent)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val stopIntent = Intent(this, BotService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = Intent(this, MainActivity::class.java)
        val openPi = PendingIntent.getActivity(
            this, 1, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(openPi)
            .addAction(0, "停止", stopPi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun hypot(a: Float, b: Float): Float =
        kotlin.math.sqrt(a * a + b * b)

    override fun onDestroy() {
        stopBot()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "JumpBot"
        const val CHANNEL_ID = "jump_bot"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.jumpjump.ai.START"
        const val ACTION_STOP = "com.jumpjump.ai.STOP"
        const val ACTION_UPDATE_FACTOR = "com.jumpjump.ai.UPDATE_FACTOR"
        const val ACTION_STATUS = "com.jumpjump.ai.STATUS"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_FACTOR = "factor"
        const val EXTRA_STATUS = "status"
        const val EXTRA_JUMP_COUNT = "jump_count"
        const val EXTRA_LAST_JUMP = "last_jump"
        const val EXTRA_RUNNING = "running"

        fun start(context: Context, resultCode: Int, data: Intent) {
            val i = Intent(context, BotService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun stop(context: Context) {
            val i = Intent(context, BotService::class.java).apply { action = ACTION_STOP }
            context.startService(i)
        }
    }
}
