package com.example.pubgclipper

import android.app.*
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class RecordService : Service() {

    companion object {
        const val ACTION_START = "START"
        const val ACTION_STOP = "STOP"
        private const val CHANNEL_ID = "pubg_clipper"
        private const val NOTIF_ID = 1
    }

    private lateinit var wm: WindowManager
    private var projection: MediaProjection? = null
    private var recorder: MediaRecorder? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var bubble: TextView? = null
    private var sessionDir: File? = null
    private var startTime = 0L
    private val kills = mutableListOf<Long>()
    private var stopping = false
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording(intent)
            ACTION_STOP -> stopAndProcess()
        }
        return START_NOT_STICKY
    }

    private fun startRecording(intent: Intent) {
        val notif = buildNotification("جاري التسجيل... دوس الفقاعة عند كل كيل")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        val resultCode = intent.getIntExtra("resultCode", Activity.RESULT_CANCELED)
        val data: Intent = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra("data", Intent::class.java)!!
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra("data")!!
        }

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val proj = mpm.getMediaProjection(resultCode, data)
        projection = proj
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = stopAndProcess()
        }, null)

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val root = getExternalFilesDir(Environment.DIRECTORY_MOVIES)
        val dir = File(root, "PUBG_$stamp").apply { mkdirs() }
        sessionDir = dir
        val fullDir = File(dir, "FullGame").apply { mkdirs() }

        val dm = resources.displayMetrics
        val w = maxOf(dm.widthPixels, dm.heightPixels)
        val h = minOf(dm.widthPixels, dm.heightPixels)

        recorder = MediaRecorder().apply {
            setVideoSource(MediaRecorder.VideoSource.SURFACE)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setOutputFile(File(fullDir, "game.mp4").absolutePath)
            setVideoSize(w, h)
            setVideoFrameRate(60)
            setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            setVideoEncodingBitRate(8_000_000)
            prepare()
        }

        virtualDisplay = proj.createVirtualDisplay(
            "PUBGClipper", w, h, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            recorder!!.surface, null, null
        )
        recorder!!.start()
        startTime = SystemClock.elapsedRealtime()

        showBubble()
    }

    private fun showBubble() {
        val size = dp(56)
        val params = WindowManager.LayoutParams(
            size, size,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = dp(80)
        }

        val view = TextView(this).apply {
            text = "0"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(190, 229, 57, 53))
            }
        }
        bubble = view

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                addKill()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                stopAndProcess()
            }
        })

        var downX = 0f
        var downY = 0f
        var baseX = 0
        var baseY = 0
        var dragging = false

        view.setOnTouchListener { _, e ->
            detector.onTouchEvent(e)
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    baseX = params.x; baseY = params.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (abs(dx) > 15 || abs(dy) > 15) dragging = true
                    if (dragging) {
                        params.x = baseX + dx.toInt()
                        params.y = baseY + dy.toInt()
                        wm.updateViewLayout(view, params)
                    }
                }
            }
            true
        }

        wm.addView(view, params)
    }

    private fun addKill() {
        kills.add(SystemClock.elapsedRealtime() - startTime)
        bubble?.text = kills.size.toString()
    }

    private fun stopAndProcess() {
        if (stopping) return
        stopping = true

        val totalMs = SystemClock.elapsedRealtime() - startTime

        try { recorder?.stop() } catch (_: RuntimeException) { }
        recorder?.release(); recorder = null
        virtualDisplay?.release(); virtualDisplay = null
        projection?.stop(); projection = null

        bubble?.let { wm.removeView(it) }
        bubble = null

        val dir = sessionDir ?: run { stopSelf(); return }
        val killList = kills.toList()

        startForeground(NOTIF_ID, buildNotification("جاري تقطيع ${killList.size} كيل..."))

        worker.execute {
            val full = File(dir, "FullGame/game.mp4")
            val saved = if (killList.isNotEmpty()) {
                ClipCutter.cut(full, File(dir, "Kills"), killList, totalMs)
            } else 0

            main.post {
                Toast.makeText(
                    this,
                    "تم حفظ $saved كليب. المسار: ${dir.absolutePath}",
                    Toast.LENGTH_LONG
                ).show()
            }

            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun buildNotification(text: String): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "PUBG Clipper", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, RecordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("PUBG Clipper")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .addAction(0, "إنهاء التصوير", stopIntent)
            .build()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}