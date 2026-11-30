package com.quvonchbek.herolite

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class OverlayService : LifecycleService() {

    private lateinit var windowManager: WindowManager
    private lateinit var historyManager: QrHistoryManager
    private lateinit var appSettings: AppSettings
    private lateinit var cameraExecutor: ExecutorService
    private val mainHandler = Handler(Looper.getMainLooper())

    private var bubbleView: View? = null
    private var viewfinderView: View? = null

    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var viewfinderParams: WindowManager.LayoutParams

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var isTorchOn = false
    private var isExpanded = false

    companion object {
        const val ACTION_EXPAND = "com.quvonchbek.herolite.ACTION_EXPAND"
        const val ACTION_STOP = "com.quvonchbek.herolite.ACTION_STOP"
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        historyManager = QrHistoryManager(this)
        appSettings = AppSettings(this)
        cameraExecutor = Executors.newSingleThreadExecutor()

        startForegroundNotification()
        initLayoutParameters()
        showBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Crucial for LifecycleService to dispatch ON_START lifecycle state
        super.onStartCommand(intent, flags, startId)

        when (intent?.action) {
            ACTION_EXPAND -> {
                if (!isExpanded) {
                    expandViewfinder()
                }
            }
            ACTION_STOP -> {
                Toast.makeText(this, "TeleQR Overlay stopped", Toast.LENGTH_SHORT).show()
                stopSelf()
            }
        }

        return START_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "teleqr_channel"
        val channelName = "TeleQR Floating Scanner"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, channelName, NotificationManager.IMPORTANCE_LOW)
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }

        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // Action to stop overlay directly from notification shade
        val stopIntent = Intent(this, OverlayService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("TeleQR Telephoto Active")
            .setContentText("Tap bubble to zoom scan. Long-press bubble or tap below to close.")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(pendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "✕ Stop Overlay", stopPendingIntent)
            .setOngoing(true)
            .build()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    1001,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                )
            } else {
                startForeground(1001, notification)
            }
        } catch (e: Exception) {
            try {
                startForeground(1001, notification)
            } catch (_: Exception) {}
        }
    }

    private fun initLayoutParameters() {
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // Floating Bubble params
        bubbleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 350
        }

        // Expanded Viewfinder params
        viewfinderParams = WindowManager.LayoutParams(
            dpToPx(320),
            dpToPx(480),
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        if (bubbleView != null) return

        try {
            val contextThemeWrapper = ContextThemeWrapper(this, R.style.Theme_TeleQR)
            val inflater = LayoutInflater.from(contextThemeWrapper)
            bubbleView = inflater.inflate(R.layout.overlay_bubble, null)

            var initialX = 0
            var initialY = 0
            var initialTouchX = 0f
            var initialTouchY = 0f
            var touchStartTime = 0L
            var isLongPressTriggered = false

            val longPressRunnable = Runnable {
                isLongPressTriggered = true
                vibrateDevice()
                Toast.makeText(this, "TeleQR Overlay stopped", Toast.LENGTH_SHORT).show()
                stopSelf()
            }

            bubbleView?.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = bubbleParams.x
                        initialY = bubbleParams.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        touchStartTime = System.currentTimeMillis()
                        isLongPressTriggered = false

                        // Start 700ms timer for long press to stop overlay
                        mainHandler.postDelayed(longPressRunnable, 700)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val deltaX = (event.rawX - initialTouchX).toInt()
                        val deltaY = (event.rawY - initialTouchY).toInt()

                        // If user moved finger more than 10px, cancel long-press
                        if (Math.abs(deltaX) > 10 || Math.abs(deltaY) > 10) {
                            mainHandler.removeCallbacks(longPressRunnable)
                        }

                        bubbleParams.x = initialX + deltaX
                        bubbleParams.y = initialY + deltaY
                        try {
                            windowManager.updateViewLayout(bubbleView, bubbleParams)
                        } catch (_: Exception) {}
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        mainHandler.removeCallbacks(longPressRunnable)
                        if (isLongPressTriggered) return@setOnTouchListener true

                        val deltaX = Math.abs(event.rawX - initialTouchX)
                        val deltaY = Math.abs(event.rawY - initialTouchY)
                        val duration = System.currentTimeMillis() - touchStartTime

                        // Short tap -> expand viewfinder!
                        if (deltaX < 18 && deltaY < 18 && duration < 400) {
                            expandViewfinder()
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        mainHandler.removeCallbacks(longPressRunnable)
                        true
                    }
                    else -> false
                }
            }

            windowManager.addView(bubbleView, bubbleParams)
            isExpanded = false
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(this, "Could not show overlay bubble: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun hideBubble() {
        if (bubbleView != null) {
            try {
                windowManager.removeView(bubbleView)
            } catch (_: Exception) {}
            bubbleView = null
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun expandViewfinder() {
        if (isExpanded) return
        hideBubble()

        try {
            val contextThemeWrapper = ContextThemeWrapper(this, R.style.Theme_TeleQR)
            val inflater = LayoutInflater.from(contextThemeWrapper)
            viewfinderView = inflater.inflate(R.layout.overlay_viewfinder, null)

            val headerBar = viewfinderView?.findViewById<View>(R.id.headerBar)
            val previewView = viewfinderView?.findViewById<PreviewView>(R.id.cameraPreviewView)
            val btnMinimize = viewfinderView?.findViewById<ImageButton>(R.id.btnMinimize)
            val btnClose = viewfinderView?.findViewById<ImageButton>(R.id.btnClose)
            val btnTorch = viewfinderView?.findViewById<ImageButton>(R.id.btnTorch)
            val seekBarZoom = viewfinderView?.findViewById<SeekBar>(R.id.seekBarZoom)
            val tvZoomValue = viewfinderView?.findViewById<TextView>(R.id.tvZoomValue)
            val tvCameraWarning = viewfinderView?.findViewById<TextView>(R.id.tvCameraWarning)

            val btnZoom1x = viewfinderView?.findViewById<Button>(R.id.btnZoom1x)
            val btnZoom2x = viewfinderView?.findViewById<Button>(R.id.btnZoom2x)
            val btnZoom3x = viewfinderView?.findViewById<Button>(R.id.btnZoom3x)
            val btnZoom5x = viewfinderView?.findViewById<Button>(R.id.btnZoom5x)
            val btnZoom10x = viewfinderView?.findViewById<Button>(R.id.btnZoom10x)

            val resultCard = viewfinderView?.findViewById<LinearLayout>(R.id.resultCard)
            val tvDecodedUrl = viewfinderView?.findViewById<TextView>(R.id.tvDecodedUrl)
            val tvScanNotice = viewfinderView?.findViewById<TextView>(R.id.tvScanNotice)
            val btnOpenUrl = viewfinderView?.findViewById<Button>(R.id.btnOpenUrl)
            val btnCopyUrl = viewfinderView?.findViewById<Button>(R.id.btnCopyUrl)

            // Header draggable physics
            var dragStartX = 0
            var dragStartY = 0
            var touchStartX = 0f
            var touchStartY = 0f

            headerBar?.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        dragStartX = viewfinderParams.x
                        dragStartY = viewfinderParams.y
                        touchStartX = event.rawX
                        touchStartY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        viewfinderParams.x = dragStartX + (event.rawX - touchStartX).toInt()
                        viewfinderParams.y = dragStartY + (event.rawY - touchStartY).toInt()
                        try {
                            windowManager.updateViewLayout(viewfinderView, viewfinderParams)
                        } catch (_: Exception) {}
                        true
                    }
                    else -> false
                }
            }

            // Minimize to bubble
            btnMinimize?.setOnClickListener {
                collapseViewfinder()
            }

            // Close/stop overlay completely
            btnClose?.setOnClickListener {
                Toast.makeText(this, "TeleQR Overlay stopped", Toast.LENGTH_SHORT).show()
                stopSelf()
            }

            // Torch toggle
            btnTorch?.setOnClickListener {
                camera?.let { cam ->
                    isTorchOn = !isTorchOn
                    cam.cameraControl.enableTorch(isTorchOn)
                    btnTorch.setColorFilter(
                        if (isTorchOn) ContextCompat.getColor(this, R.color.accent_green)
                        else ContextCompat.getColor(this, R.color.text_secondary)
                    )
                }
            }

            // Zoom Slider
            seekBarZoom?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val linearZoom = progress / 100f
                        camera?.cameraControl?.setLinearZoom(linearZoom)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })

            // Zoom Presets
            btnZoom1x?.setOnClickListener { applyLinearZoom(0.0f, seekBarZoom) }
            btnZoom2x?.setOnClickListener { applyLinearZoom(0.15f, seekBarZoom) }
            btnZoom3x?.setOnClickListener { applyLinearZoom(0.30f, seekBarZoom) }
            btnZoom5x?.setOnClickListener { applyLinearZoom(0.55f, seekBarZoom) }
            btnZoom10x?.setOnClickListener { applyLinearZoom(1.0f, seekBarZoom) }

            // Pinch-to-zoom on preview
            val scaleGestureDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    camera?.let { cam ->
                        val zoomState = cam.cameraInfo.zoomState.value ?: return false
                        val currentRatio = zoomState.zoomRatio
                        val delta = detector.scaleFactor
                        val targetRatio = currentRatio * delta
                        cam.cameraControl.setZoomRatio(targetRatio.coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio))
                    }
                    return true
                }
            })

            previewView?.setOnTouchListener { _, event ->
                scaleGestureDetector.onTouchEvent(event)
                // Tap to focus on projector screen
                if (event.action == MotionEvent.ACTION_UP && !scaleGestureDetector.isInProgress) {
                    try {
                        val factory = previewView.meteringPointFactory
                        val point = factory.createPoint(event.x, event.y)
                        val action = FocusMeteringAction.Builder(point).build()
                        camera?.cameraControl?.startFocusAndMetering(action)
                    } catch (_: Exception) {}
                }
                true
            }

            var lastScannedUri: String? = null
            btnOpenUrl?.setOnClickListener {
                lastScannedUri?.let { url ->
                    openUrlInApp(url)
                }
            }

            btnCopyUrl?.setOnClickListener {
                lastScannedUri?.let { url ->
                    copyUrlToClipboard(url)
                    Toast.makeText(this, "Copied to clipboard!", Toast.LENGTH_SHORT).show()
                }
            }

            windowManager.addView(viewfinderView, viewfinderParams)
            isExpanded = true

            startCameraX(previewView, tvCameraWarning) { detectedText ->
                lastScannedUri = detectedText
                historyManager.addScan(detectedText)

                if (appSettings.isHapticEnabled) {
                    vibrateDevice()
                }

                if (appSettings.isAutoCopyEnabled) {
                    copyUrlToClipboard(detectedText)
                }

                resultCard?.post {
                    tvDecodedUrl?.text = detectedText
                    if (appSettings.isAutoCopyEnabled) {
                        tvScanNotice?.visibility = View.VISIBLE
                        tvScanNotice?.text = "Auto-copied ✓"
                    } else {
                        tvScanNotice?.visibility = View.GONE
                    }
                    resultCard.visibility = View.VISIBLE
                }

                if (appSettings.isAutoOpenEnabled) {
                    openUrlInApp(detectedText)
                }
            }

        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(this, "Error opening viewfinder: ${e.message}", Toast.LENGTH_LONG).show()
            collapseViewfinder()
        }
    }

    private fun applyLinearZoom(linear: Float, seekBar: SeekBar?) {
        camera?.cameraControl?.setLinearZoom(linear)
        seekBar?.progress = (linear * 100).toInt()
    }

    private fun openUrlInApp(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            collapseViewfinder()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not open URL: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyUrlToClipboard(url: String) {
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("Attendance QR Link", url)
            clipboard.setPrimaryClip(clip)
        } catch (_: Exception) {}
    }

    private fun startCameraX(previewView: PreviewView?, tvWarning: TextView?, onScan: (String) -> Unit) {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                cameraProvider = providerFuture.get()

                val preview = Preview.Builder().build().also {
                    if (previewView != null) {
                        it.setSurfaceProvider(previewView.surfaceProvider)
                    }
                }

                val imageAnalyzer = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also {
                        it.setAnalyzer(cameraExecutor, QrCodeAnalyzer { qrText ->
                            onScan(qrText)
                        })
                    }

                val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

                cameraProvider?.unbindAll()
                camera = cameraProvider?.bindToLifecycle(
                    this,
                    cameraSelector,
                    preview,
                    imageAnalyzer
                )

                tvWarning?.visibility = View.GONE

                // Apply initial zoom from settings
                val initialZoom = appSettings.defaultZoom
                if (initialZoom > 1.0f) {
                    camera?.cameraControl?.setZoomRatio(initialZoom)
                }

                // Observe Zoom State to update text value & slider
                val tvZoomValue = viewfinderView?.findViewById<TextView>(R.id.tvZoomValue)
                val seekBarZoom = viewfinderView?.findViewById<SeekBar>(R.id.seekBarZoom)
                camera?.cameraInfo?.zoomState?.observe(this) { zoomState ->
                    val ratio = zoomState.zoomRatio
                    val linear = zoomState.linearZoom
                    tvZoomValue?.text = String.format("%.1fx", ratio)
                    seekBarZoom?.progress = (linear * 100).toInt()
                }

            } catch (exc: Exception) {
                exc.printStackTrace()
                // If camera is held by another app (e.g. Hero Study), show warning banner
                tvWarning?.visibility = View.VISIBLE
                tvWarning?.text = "⚠️ Camera Locked By Another App!\n\nHero Study has the camera open. Please exit Hero Study's camera scanner so TeleQR can stream."
                Toast.makeText(this, "Camera locked by another app. Exit Hero Study's camera scanner first!", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun vibrateDevice() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vibratorManager?.defaultVibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                @Suppress("DEPRECATION")
                v?.vibrate(70)
            }
        } catch (_: Exception) {}
    }

    private fun collapseViewfinder() {
        if (!isExpanded) return
        try {
            cameraProvider?.unbindAll()
            if (viewfinderView != null) {
                windowManager.removeView(viewfinderView)
                viewfinderView = null
            }
        } catch (_: Exception) {}

        isExpanded = false
        showBubble()
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        cameraExecutor.shutdown()
        cameraProvider?.unbindAll()
        hideBubble()
        if (viewfinderView != null) {
            try {
                windowManager.removeView(viewfinderView)
            } catch (_: Exception) {}
        }
    }
}
