package com.quvonchbek.herolite

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import android.util.Size
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.switchmaterial.SwitchMaterial
import com.quvonchbek.herolite.databinding.ActivityMainBinding
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var accountManager: HeroAccountManager

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var qrAnalyzer: QrCodeAnalyzer? = null
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val networkPool: ExecutorService = Executors.newCachedThreadPool()

    private var currentTab = 0 // 0=Scan, 1=Calendar, 2=Subjects
    private var selectedScheduleDay = defaultWeekdaySelection()

    private var isTorchOn = false
    private var isProjectorDimOn = false
    private var minZoomRatio = 1.0f
    private var maxZoomRatio = 10.0f
    private var currentZoomRatio = 2.0f

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted && currentTab == 0) {
            startCamera()
        } else if (!isGranted) {
            Toast.makeText(this, "Camera permission required — enable in Settings -> Permissions", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        accountManager = HeroAccountManager(this)
        currentZoomRatio = accountManager.getSettings().defaultZoom

        setupGlobalHeader()
        setupBottomNavigation()
        setupScannerControls()
        setupCameraPinchGesture()
        setupResultActions()
        setupScheduleActions()
        setupSubjectsNavigation()

        updateHeaderSummary()
        renderScheduleTab()
        renderSubjectsTab()

        switchTab(0)

        if (accountManager.getPrimaryAccount() != null) {
            refreshPortalDataAsync(silent = true)
        } else {
            binding.root.post { showAccountsDialog() }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopCamera()
        cameraExecutor.shutdown()
        networkPool.shutdown()
    }

    private fun defaultWeekdaySelection(): Int {
        val dow = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        return if (dow in Calendar.MONDAY..Calendar.FRIDAY) dow else Calendar.MONDAY
    }

    // ==================== HEADER & 3-TAB SOLID NAVBAR ====================

    private fun setupGlobalHeader() {
        binding.btnGlobalAccounts.setOnClickListener { showAccountsDialog() }
        binding.btnGlobalSettings.setOnClickListener { showSettingsDialog() }
    }

    private fun updateHeaderSummary() {
        val accounts = accountManager.getAccounts()
        val enabledCount = accounts.count { it.enabled }
        val primary = accountManager.getPrimaryAccount()
        val syncTime = accountManager.getCacheUpdatedTime()

        binding.tvGlobalAccountsCount.text = enabledCount.toString()
        binding.tvGlobalAccountLabel.text = if (primary == null) {
            "Tap 👥 to Sign In • Hero Study"
        } else {
            "${primary.label} • $syncTime"
        }
    }

    private fun setupBottomNavigation() {
        binding.navBtnScan.setOnClickListener { switchTab(0) }
        binding.navBtnCalendar.setOnClickListener { switchTab(1) }
        binding.navBtnSubjects.setOnClickListener { switchTab(2) }
    }

    private fun switchTab(index: Int) {
        val prevTab = currentTab
        currentTab = index

        binding.tabScanner.visibility = if (index == 0) View.VISIBLE else View.GONE
        binding.tabSchedule.visibility = if (index == 1) View.VISIBLE else View.GONE
        binding.tabSubjects.visibility = if (index == 2) View.VISIBLE else View.GONE

        if (index == 2) {
            binding.subjectsListView.visibility = View.VISIBLE
            binding.subjectDetailView.visibility = View.GONE
        }

        val active = Color.parseColor("#00E676")
        val inactive = Color.parseColor("#FFFFFF")
        val indicators = listOf(binding.indScan, binding.indCalendar, binding.indSubjects)
        val icons = listOf(binding.iconScan, binding.iconCalendar, binding.iconSubjects)
        val labels = listOf(binding.labelScan, binding.labelCalendar, binding.labelSubjects)

        for (i in labels.indices) {
            val isSel = (i == index)
            indicators[i].visibility = if (isSel) View.VISIBLE else View.INVISIBLE
            icons[i].setColorFilter(if (isSel) active else inactive)
            labels[i].setTextColor(if (isSel) active else inactive)
            labels[i].setTypeface(null, if (isSel) Typeface.BOLD else Typeface.NORMAL)
        }

        if (index == 0) {
            renderScannerRosterChips()
            qrAnalyzer?.resetLastScan()
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                startCamera()
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        } else if (prevTab == 0) {
            stopCamera()
        }
    }

    // ==================== PAGE 0: MULTI-ACCOUNT QR SCANNER ====================

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            try {
                val provider = cameraProviderFuture.get()
                cameraProvider = provider

                val resSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(1920, 1080),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val preview = Preview.Builder()
                    .setResolutionSelector(resSelector)
                    .build()
                    .also { it.setSurfaceProvider(binding.previewView.surfaceProvider) }

                val analyzer = QrCodeAnalyzer(
                    shouldScan = {
                        currentTab == 0 && binding.cardResult.visibility != View.VISIBLE
                    },
                    onQrCodeDetected = { qrText ->
                        runOnUiThread { onQrDetected(qrText) }
                    }
                )
                qrAnalyzer = analyzer

                val imageAnalysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { it.setAnalyzer(cameraExecutor, analyzer) }

                provider.unbindAll()
                camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageAnalysis)

                val cfg = accountManager.getSettings()
                isTorchOn = false
                isProjectorDimOn = cfg.autoProjectorDim
                applyProjectorExposure(isProjectorDimOn)

                camera?.cameraInfo?.zoomState?.observe(this) { zoomState ->
                    if (zoomState != null) {
                        minZoomRatio = zoomState.minZoomRatio
                        maxZoomRatio = zoomState.maxZoomRatio.coerceAtMost(10.0f)
                        currentZoomRatio = zoomState.zoomRatio
                        updateZoomUI(currentZoomRatio)
                    }
                }

                binding.previewView.postDelayed({
                    if (currentTab == 0) setZoom(cfg.defaultZoom)
                }, 250)
            } catch (e: Exception) {
                Toast.makeText(this, "Camera error: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun stopCamera() {
        try {
            if (isTorchOn) {
                camera?.cameraControl?.enableTorch(false)
                isTorchOn = false
            }
            cameraProvider?.unbindAll()
            camera = null
        } catch (_: Exception) {
        }
    }

    private fun applyProjectorExposure(dim: Boolean) {
        val cam = camera ?: return
        val expState = cam.cameraInfo.exposureState
        if (expState.isExposureCompensationSupported) {
            val range = expState.exposureCompensationRange
            val idx = if (dim) (range.lower / 2).coerceIn(range.lower, 0) else 0
            cam.cameraControl.setExposureCompensationIndex(idx)
        }
        binding.btnProjectorMode.text = if (dim) "Normal" else "Dim"
        binding.btnProjectorMode.setTextColor(Color.parseColor(if (dim) "#F59E0B" else "#FFFFFF"))
    }

    private fun setupScannerControls() {
        binding.btnProjectorMode.setOnClickListener {
            isProjectorDimOn = !isProjectorDimOn
            applyProjectorExposure(isProjectorDimOn)
        }

        binding.btnToggleTorch.setOnClickListener {
            camera?.let { cam ->
                isTorchOn = !isTorchOn
                cam.cameraControl.enableTorch(isTorchOn)
                binding.btnToggleTorch.setTextColor(Color.parseColor(if (isTorchOn) "#F59E0B" else "#00E676"))
            }
        }

        binding.seekBarZoom.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val ratio = minZoomRatio + (progress / 100f) * (maxZoomRatio - minZoomRatio)
                    setZoom(ratio)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.btnZoom1x.setOnClickListener { setZoom(1.0f) }
        binding.btnZoom2x.setOnClickListener { setZoom(2.0f) }
        binding.btnZoom3x.setOnClickListener { setZoom(3.0f) }
        binding.btnZoom5x.setOnClickListener { setZoom(5.0f) }
        binding.btnZoom10x.setOnClickListener { setZoom(10.0f) }
    }

    private fun setZoom(ratio: Float) {
        val clamped = ratio.coerceIn(minZoomRatio, maxZoomRatio)
        camera?.cameraControl?.setZoomRatio(clamped)
        currentZoomRatio = clamped
        updateZoomUI(clamped)
    }

    private fun updateZoomUI(ratio: Float) {
        binding.tvZoomRatio.text = String.format(Locale.US, "%.1fx", ratio)
        val span = (maxZoomRatio - minZoomRatio).coerceAtLeast(0.1f)
        val pct = (((ratio - minZoomRatio) / span) * 100f).toInt().coerceIn(0, 100)
        if (binding.seekBarZoom.progress != pct) {
            binding.seekBarZoom.progress = pct
        }
    }

    private fun setupCameraPinchGesture() {
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                setZoom(currentZoomRatio * detector.scaleFactor)
                return true
            }
        })
        binding.previewView.setOnTouchListener { v, event ->
            scaleDetector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP) v.performClick()
            true
        }
    }

    private fun renderScannerRosterChips() {
        val container = binding.containerRosterChips
        container.removeAllViews()
        val accounts = accountManager.getAccounts()
        val d = resources.displayMetrics.density

        if (accounts.isEmpty()) {
            val addBtn = MaterialButton(this).apply {
                text = "+ Sign In to Scan"
                textSize = 12f
                isAllCaps = false
                insetTop = 0
                insetBottom = 0
                cornerRadius = (12 * d).toInt()
                setTextColor(Color.parseColor("#05140C"))
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#00E676"))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (34 * d).toInt())
                setOnClickListener { showAccountsDialog() }
            }
            container.addView(addBtn)
            return
        }

        for (acc in accounts) {
            val btn = MaterialButton(this).apply {
                text = if (acc.enabled) "✓ ${acc.label}" else acc.label
                textSize = 12f
                isAllCaps = false
                insetTop = 0
                insetBottom = 0
                cornerRadius = (12 * d).toInt()
                setTextColor(Color.parseColor(if (acc.enabled) "#05140C" else "#FFFFFF"))
                backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (acc.enabled) "#00E676" else "#1E2736"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (34 * d).toInt()
                ).apply { setMargins(0, 0, (6 * d).toInt(), 0) }
                setOnClickListener {
                    accountManager.setAccountEnabled(acc.email, !acc.enabled)
                    updateHeaderSummary()
                    renderScannerRosterChips()
                }
            }
            container.addView(btn)
        }

        val plusBtn = MaterialButton(this).apply {
            text = "+ Friend"
            textSize = 12f
            isAllCaps = false
            insetTop = 0
            insetBottom = 0
            cornerRadius = (12 * d).toInt()
            setTextColor(Color.parseColor("#FFFFFF"))
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#233044"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (34 * d).toInt())
            setOnClickListener { showAccountsDialog() }
        }
        container.addView(plusBtn)
    }

    private fun onQrDetected(qrText: String) {
        val cfg = accountManager.getSettings()
        if (cfg.vibrateOnScan) vibratePhone()

        binding.cardResult.visibility = View.VISIBLE
        binding.tvScannedContent.text = qrText

        val isHero = qrText.contains("hero.study", true) || qrText.contains("code-active", true)
        if (isHero) {
            binding.btnSubmitAttendance.text = "Retry Batch"
            if (cfg.autoSubmitHeroQr) {
                runMultiAccountAttendance(qrText)
            } else {
                binding.tvResultBadge.text = "QR Locked"
                binding.tvResultBadge.setBackgroundColor(Color.parseColor("#0284C7"))
                binding.tvResultHeader.text = "Tap Retry Batch to submit"
                binding.containerAccountResults.removeAllViews()
                binding.tvTrailStatus.text = "Ready to submit for selected accounts."
            }
        } else {
            binding.tvResultBadge.text = "Generic QR"
            binding.tvResultBadge.setBackgroundColor(Color.parseColor("#334155"))
            binding.tvResultHeader.text = "External QR Code"
            binding.containerAccountResults.removeAllViews()
            binding.btnSubmitAttendance.text = "Open Link"
            binding.tvTrailStatus.text = "External link detected."
        }
    }

    private fun runMultiAccountAttendance(qrUrl: String) {
        val activeAccounts = accountManager.getEnabledAccounts()
        if (activeAccounts.isEmpty()) {
            binding.tvResultBadge.text = "Nobody Selected"
            binding.tvResultBadge.setBackgroundColor(Color.parseColor("#D97706"))
            binding.tvResultHeader.text = "Select at least 1 person chip below"
            binding.containerAccountResults.removeAllViews()
            binding.tvTrailStatus.text = "Toggle a student chip and tap Retry Batch."
            return
        }

        binding.tvResultBadge.text = "Checking (${activeAccounts.size})"
        binding.tvResultBadge.setBackgroundColor(Color.parseColor("#D97706"))
        binding.tvResultHeader.text = "Batch Attendance (${activeAccounts.size} selected)"
        binding.tvTrailStatus.text = "Submitting ${activeAccounts.size} requests concurrently..."
        binding.containerAccountResults.removeAllViews()

        val rowViews = mutableMapOf<String, TextView>()
        for (acc in activeAccounts) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1E2736"))
                    cornerRadius = 10f * resources.displayMetrics.density
                }
                setPadding(18, 12, 18, 12)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, 6) }
            }

            val tvName = TextView(this).apply {
                text = "${acc.label} (${acc.email})"
                setTextColor(Color.WHITE)
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val tvState = TextView(this).apply {
                text = "Pending..."
                setTextColor(Color.parseColor("#F59E0B"))
                textSize = 11f
                paint.isFakeBoldText = true
            }

            row.addView(tvName)
            row.addView(tvState)
            binding.containerAccountResults.addView(row)
            rowViews[acc.email] = tvState
        }

        networkPool.execute {
            val latch = CountDownLatch(activeAccounts.size)
            val outcomes = Collections.synchronizedList(mutableListOf<AttendanceOutcome>())

            for (acc in activeAccounts) {
                networkPool.execute {
                    val outcome = accountManager.submitAttendance(acc, qrUrl)
                    outcomes.add(outcome)
                    runOnUiThread {
                        rowViews[acc.email]?.apply {
                            text = outcome.statusBadge
                            setTextColor(
                                Color.parseColor(
                                    when {
                                        outcome.statusBadge.contains("🟢") -> "#00E676"
                                        outcome.statusBadge.contains("🟡") -> "#F59E0B"
                                        else -> "#EF4444"
                                    }
                                )
                            )
                        }
                    }
                    latch.countDown()
                }
            }

            latch.await()
            val presentCount = outcomes.count { it.statusBadge.contains("🟢") }
            val lateCount = outcomes.count { it.statusBadge.contains("🟡") }
            val errCount = outcomes.size - presentCount - lateCount
            val nowStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

            runOnUiThread {
                when {
                    presentCount == outcomes.size -> {
                        binding.tvResultBadge.text = "All Present ($presentCount/${outcomes.size})"
                        binding.tvResultBadge.setBackgroundColor(Color.parseColor("#1E6B42"))
                    }
                    presentCount + lateCount > 0 -> {
                        binding.tvResultBadge.text = "$presentCount OK • $lateCount Late • $errCount Err"
                        binding.tvResultBadge.setBackgroundColor(Color.parseColor("#D97706"))
                    }
                    else -> {
                        binding.tvResultBadge.text = outcomes.firstOrNull()?.statusBadge ?: "Failed"
                        binding.tvResultBadge.setBackgroundColor(Color.parseColor("#DC2626"))
                    }
                }
                binding.tvTrailStatus.text = "Batch completed at $nowStr ($presentCount present, $lateCount late)"
            }
        }
    }

    private fun setupResultActions() {
        binding.btnCloseResult.setOnClickListener {
            binding.cardResult.visibility = View.GONE
            qrAnalyzer?.resetLastScan()
        }

        binding.btnCopyResult.setOnClickListener {
            val text = binding.tvScannedContent.text.toString()
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Scanned QR", text))
            Toast.makeText(this, "Copied URL", Toast.LENGTH_SHORT).show()
        }

        binding.btnSubmitAttendance.setOnClickListener {
            val text = binding.tvScannedContent.text.toString()
            if (text.contains("hero.study", true) || text.contains("code-active", true)) {
                runMultiAccountAttendance(text)
            } else if (text.startsWith("http")) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(text)))
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun vibratePhone() {
        @Suppress("DEPRECATION")
        val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            v.vibrate(VibrationEffect.createOneShot(110, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(110)
        }
    }

    // ==================== PAGE 1: CALENDAR & TIMETABLE ====================

    private fun setupScheduleActions() {
        binding.btnSchedSetAlarm.setOnClickListener { setMorningClockAlarm() }
        binding.btnSchedAddCalendar.setOnClickListener {
            val sessions = accountManager.getScheduleSessions()
            val target = sessions.firstOrNull { it.dayIndex == selectedScheduleDay } ?: sessions.firstOrNull()
            if (target != null) addClassToGoogleCalendar(target)
            else Toast.makeText(this, "Sync your timetable first", Toast.LENGTH_SHORT).show()
        }
    }

    private fun renderScheduleTab() {
        val strip = binding.containerScheduleDayStrip
        strip.removeAllViews()
        val d = resources.displayMetrics.density

        val days = listOf(
            Calendar.MONDAY to "Mon",
            Calendar.TUESDAY to "Tue",
            Calendar.WEDNESDAY to "Wed",
            Calendar.THURSDAY to "Thu",
            Calendar.FRIDAY to "Fri",
            -1 to "Cal"
        )

        for ((dayId, label) in days) {
            val isSel = (dayId == selectedScheduleDay)
            val btn = MaterialButton(this).apply {
                text = label
                textSize = 12f
                isAllCaps = false
                insetTop = 0
                insetBottom = 0
                minimumWidth = 0
                minWidth = 0
                cornerRadius = (12 * d).toInt()
                setTextColor(Color.parseColor(if (isSel) "#05140C" else "#FFFFFF"))
                backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (isSel) "#00E676" else "#1E2736"))
                setTypeface(null, if (isSel) Typeface.BOLD else Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    (40 * d).toInt(),
                    1f
                ).apply { setMargins(0, 0, if (dayId != -1) (6 * d).toInt() else 0, 0) }
                setOnClickListener {
                    selectedScheduleDay = dayId
                    renderScheduleTab()
                }
            }
            strip.addView(btn)
        }

        val container = binding.containerScheduleItems
        container.removeAllViews()

        if (selectedScheduleDay == -1) {
            binding.tvScheduleSubtitle.text = "Official NewUU 2026–2027 Calendar"
            for (m in accountManager.getAcademicMilestones()) {
                val color = if (m.holiday.isNotBlank()) "#F59E0B" else if (m.week.contains("EXAM", true)) "#EF4444" else "#38BDF8"
                addStyledCard(
                    container,
                    "${m.week}: ${m.title}",
                    "${m.startDate} → ${m.endDate} • Tap to save to Calendar",
                    color
                ) { addMilestoneToGoogleCalendar(m) }
            }
            return
        }

        val dayLabel = days.firstOrNull { it.first == selectedScheduleDay }?.second ?: "Day"
        binding.tvScheduleSubtitle.text = "$dayLabel Classes • Tap to export to Calendar"

        val sessions = accountManager.getScheduleSessions().filter { it.dayIndex == selectedScheduleDay }
        if (sessions.isEmpty()) {
            val emptyTitle = if (accountManager.getPrimaryAccount() == null) "Sign in to load your timetable" else "No classes on $dayLabel"
            val emptySub = if (accountManager.getPrimaryAccount() == null) "Tap here to sign in with your @newuu.uz account" else "Sync live schedule or check another day"
            addStyledCard(container, emptyTitle, emptySub, "#38BDF8") {
                if (accountManager.getPrimaryAccount() == null) showAccountsDialog()
            }
            return
        }

        for (s in sessions) {
            val accent = when {
                s.type.contains("Lab", true) -> "#00E676"
                s.type.contains("Tut", true) -> "#F59E0B"
                else -> "#38BDF8"
            }
            addStyledCard(
                container,
                "${s.timeStr} — ${s.subject}",
                "${s.room} • ${s.type}" + if (s.professor.isNotBlank()) " • ${s.professor}" else "",
                accent
            ) { addClassToGoogleCalendar(s) }
        }
    }

    // ==================== PAGE 2: SUBJECTS, GRADES & HERO TIMELINE ====================

    private fun setupSubjectsNavigation() {
        binding.btnSubjectsSync.setOnClickListener {
            if (accountManager.getPrimaryAccount() == null) {
                showAccountsDialog()
            } else {
                Toast.makeText(this, "Syncing Hero Study...", Toast.LENGTH_SHORT).show()
                refreshPortalDataAsync(silent = false)
            }
        }
        binding.btnSubjectBack.setOnClickListener {
            binding.subjectDetailView.visibility = View.GONE
            binding.subjectsListView.visibility = View.VISIBLE
        }
    }

    private fun renderSubjectsTab() {
        val standings = accountManager.getCourseStandings()
        val container = binding.containerSubjectsList
        container.removeAllViews()

        if (standings.isEmpty()) {
            val title = if (accountManager.getPrimaryAccount() == null) "Sign in to view your Subjects" else "No Subjects Synced Yet"
            val sub = if (accountManager.getPrimaryAccount() == null) "Tap here to sign in with your @newuu.uz account" else "Tap Sync above to fetch your grades and attendance timeline"
            addStyledCard(container, title, sub, "#38BDF8") {
                if (accountManager.getPrimaryAccount() == null) showAccountsDialog() else refreshPortalDataAsync(silent = false)
            }
            return
        }

        val d = resources.displayMetrics.density
        for (c in standings) {
            val absColor = when {
                c.availableAbsences <= 3 -> "#EF4444"
                c.availableAbsences <= 6 -> "#F59E0B"
                else -> "#00E676"
            }

            val card = MaterialCardView(this).apply {
                radius = 16f * d
                cardElevation = 2f * d
                setCardBackgroundColor(Color.parseColor("#171F2C"))
                strokeWidth = (1 * d).toInt()
                strokeColor = Color.parseColor("#233044")
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, (10 * d).toInt()) }
                setOnClickListener { openSubjectDetail(c) }
            }

            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((16 * d).toInt(), (14 * d).toInt(), (16 * d).toInt(), (14 * d).toInt())
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val tvTitle = TextView(this).apply {
                text = c.name
                setTextColor(Color.WHITE)
                textSize = 15f
                paint.isFakeBoldText = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvAbs = TextView(this).apply {
                text = "${c.absenceCount}/${c.maxAllowedAbsences}h Abs"
                setTextColor(Color.parseColor(absColor))
                textSize = 12f
                paint.isFakeBoldText = true
            }
            topRow.addView(tvTitle)
            topRow.addView(tvAbs)

            val tvSub = TextView(this).apply {
                text = "Midterm: ${c.midtermMark.toInt()}% • CW Avg: ${c.averageCw.toInt()}% • Rating: ${c.currentRating.toInt()}%"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 12f
                setPadding(0, (6 * d).toInt(), 0, 0)
            }

            box.addView(topRow)
            box.addView(tvSub)
            card.addView(box)
            container.addView(card)
        }
    }

    private fun openSubjectDetail(c: CourseStanding) {
        binding.subjectsListView.visibility = View.GONE
        binding.subjectDetailView.visibility = View.VISIBLE

        binding.tvSubjectDetailTitle.text = c.name
        binding.tvSubjectGradeStats.text =
            "Midterm: ${c.midtermMark.toInt()}%  •  CW Avg: ${c.averageCw.toInt()}%  •  Rating: ${c.currentRating.toInt()}%\n${c.gradedSummary}"
        binding.tvSubjectAbsenceStats.text =
            "Absences: ${c.absenceCount} / ${c.maxAllowedAbsences} hrs (${c.availableAbsences}h left) • ${c.admitStatus}"

        val timelineContainer = binding.containerSubjectTimeline
        timelineContainer.removeAllViews()
        val events = accountManager.getSubjectTimeline(c.subjectId)

        if (events.isEmpty()) {
            addStyledCard(timelineContainer, "No Timeline Events", "Tap Sync on Subjects to fetch session attendance records", "#38BDF8")
            return
        }

        val d = resources.displayMetrics.density
        events.forEachIndexed { idx, ev ->
            val (statusLabel, statusColorHex) = when (ev.status) {
                1 -> "Present" to "#00E676"
                2 -> "Late" to "#F59E0B"
                3 -> "Absent" to "#EF4444"
                else -> "Scheduled" to "#64748B"
            }
            val statusColor = Color.parseColor(statusColorHex)

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            // Left Vertical Timeline Track + Node Dot
            val trackCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams((28 * d).toInt(), LinearLayout.LayoutParams.MATCH_PARENT)
            }

            val topLine = View(this).apply {
                setBackgroundColor(if (idx == 0) Color.TRANSPARENT else Color.parseColor("#233044"))
                layoutParams = LinearLayout.LayoutParams((2 * d).toInt(), (14 * d).toInt())
            }
            val dot = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(statusColor)
                }
                layoutParams = LinearLayout.LayoutParams((12 * d).toInt(), (12 * d).toInt())
            }
            val bottomLine = View(this).apply {
                setBackgroundColor(if (idx == events.lastIndex) Color.TRANSPARENT else Color.parseColor("#233044"))
                layoutParams = LinearLayout.LayoutParams((2 * d).toInt(), 0, 1f)
            }

            trackCol.addView(topLine)
            trackCol.addView(dot)
            trackCol.addView(bottomLine)

            // Right Event Card
            val card = MaterialCardView(this).apply {
                radius = 14f * d
                cardElevation = 1f * d
                setCardBackgroundColor(Color.parseColor("#171F2C"))
                strokeWidth = (1 * d).toInt()
                strokeColor = Color.parseColor("#233044")
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply { setMargins((6 * d).toInt(), 0, 0, (10 * d).toInt()) }
            }

            val cardInner = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
            }

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvLesson = TextView(this).apply {
                text = ev.lessonName
                setTextColor(Color.WHITE)
                textSize = 14f
                paint.isFakeBoldText = true
            }
            val tvDate = TextView(this).apply {
                text = if (ev.timeStr.isNotBlank()) "${ev.dateStr} • ${ev.timeStr}" else ev.dateStr
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 12f
                setPadding(0, (3 * d).toInt(), 0, 0)
            }
            infoCol.addView(tvLesson)
            infoCol.addView(tvDate)

            val rightCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
            }
            val tvBadge = TextView(this).apply {
                text = statusLabel
                setTextColor(if (ev.status == 1) Color.parseColor("#05140C") else Color.WHITE)
                textSize = 11f
                paint.isFakeBoldText = true
                background = GradientDrawable().apply {
                    setColor(statusColor)
                    cornerRadius = 8f * d
                }
                setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
            }
            rightCol.addView(tvBadge)

            if (ev.mark != null) {
                val tvMark = TextView(this).apply {
                    text = "Grade: ${ev.mark.toInt()}%"
                    setTextColor(Color.parseColor("#38BDF8"))
                    textSize = 11f
                    paint.isFakeBoldText = true
                    setPadding(0, (4 * d).toInt(), 0, 0)
                }
                rightCol.addView(tvMark)
            }

            cardInner.addView(infoCol)
            cardInner.addView(rightCol)
            card.addView(cardInner)

            row.addView(trackCol)
            row.addView(card)
            timelineContainer.addView(row)
        }
    }

    // ==================== ACCOUNTS & SETTINGS DIALOGS ====================

    private fun showAccountsDialog() {
        val v = LayoutInflater.from(this).inflate(R.layout.dialog_accounts, null)
        val containerList = v.findViewById<LinearLayout>(R.id.containerAccountsList)
        val etLabel = v.findViewById<EditText>(R.id.etNewLabel)
        val etEmail = v.findViewById<EditText>(R.id.etNewEmail)
        val etPass = v.findViewById<EditText>(R.id.etNewPassword)
        val tvStatus = v.findViewById<TextView>(R.id.tvAddAccountStatus)
        val btnVerifyAll = v.findViewById<MaterialButton>(R.id.btnVerifyAllAccounts)
        val btnAdd = v.findViewById<MaterialButton>(R.id.btnVerifyAddAccount)
        val btnDone = v.findViewById<MaterialButton>(R.id.btnCloseAccountsDialog)

        val dialog = AlertDialog.Builder(this, R.style.ThemeOverlay_Hero_Dialog).setView(v).create()

        fun renderRows() {
            containerList.removeAllViews()
            val accounts = accountManager.getAccounts()
            if (accounts.isEmpty()) {
                val hint = TextView(this).apply {
                    text = "Sign in below with your @newuu.uz account to load your Schedule, Subjects & Attendance Timeline. Friends added later are QR Scan Only."
                    setTextColor(Color.parseColor("#94A3B8"))
                    textSize = 12f
                    setPadding(4, 4, 4, 8)
                }
                containerList.addView(hint)
                return
            }

            for (acc in accounts) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#1E2736"))
                        cornerRadius = 12f * resources.displayMetrics.density
                    }
                    setPadding(24, 18, 18, 18)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, 0, 0, 10) }
                }

                val top = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }

                val info = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }

                val tvTitle = TextView(this).apply {
                    text = if (acc.isPrimary) "⭐ ${acc.label} (My Account + Scan)" else "👥 ${acc.label} (QR Scan Only)"
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    paint.isFakeBoldText = true
                }
                val tvSub = TextView(this).apply {
                    val tk = if (acc.token.isNotBlank()) "Token Ready" else "Ready"
                    text = "${acc.email} • $tk"
                    setTextColor(Color.parseColor("#94A3B8"))
                    textSize = 11f
                }
                info.addView(tvTitle)
                info.addView(tvSub)

                val switchScan = SwitchMaterial(this).apply {
                    text = "Scan"
                    setTextColor(Color.parseColor("#CBD5E1"))
                    textSize = 11f
                    isChecked = acc.enabled
                    setOnCheckedChangeListener { _, checked ->
                        accountManager.setAccountEnabled(acc.email, checked)
                        updateHeaderSummary()
                        if (currentTab == 0) renderScannerRosterChips()
                    }
                }

                top.addView(info)
                top.addView(switchScan)
                row.addView(top)

                if (!acc.isPrimary) {
                    val actions = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.END
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { setMargins(0, 8, 0, 0) }
                    }
                    val tvRoleNote = TextView(this).apply {
                        text = "Scanner only"
                        setTextColor(Color.parseColor("#64748B"))
                        textSize = 10f
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val btnDel = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                        text = "Remove"
                        textSize = 10f
                        isAllCaps = false
                        setTextColor(Color.parseColor("#EF4444"))
                        setOnClickListener {
                            accountManager.removeAccount(acc.email)
                            updateHeaderSummary()
                            renderRows()
                            if (currentTab == 0) renderScannerRosterChips()
                        }
                    }
                    actions.addView(tvRoleNote)
                    actions.addView(btnDel)
                    row.addView(actions)
                }
                containerList.addView(row)
            }
        }

        renderRows()

        btnVerifyAll.setOnClickListener {
            val accs = accountManager.getAccounts()
            if (accs.isEmpty()) return@setOnClickListener
            btnVerifyAll.isEnabled = false
            tvStatus.visibility = View.VISIBLE
            tvStatus.text = "Verifying all accounts..."
            tvStatus.setTextColor(Color.parseColor("#F59E0B"))

            networkPool.execute {
                var ok = 0
                for (a in accs) {
                    if (accountManager.loginAccount(a.email, a.password).success) ok++
                }
                runOnUiThread {
                    btnVerifyAll.isEnabled = true
                    tvStatus.text = "Verified $ok / ${accs.size} accounts!"
                    tvStatus.setTextColor(Color.parseColor("#00E676"))
                    renderRows()
                }
            }
        }

        btnAdd.setOnClickListener {
            val label = etLabel.text.toString().trim()
            val email = etEmail.text.toString().trim()
            val pass = etPass.text.toString()
            if (email.isBlank() || pass.isBlank()) {
                tvStatus.visibility = View.VISIBLE
                tvStatus.text = "Enter email and password."
                tvStatus.setTextColor(Color.parseColor("#EF4444"))
                return@setOnClickListener
            }
            val cleanLabel = label.ifBlank { email.substringBefore("@").take(12) }
            val wasEmpty = accountManager.getAccounts().isEmpty()
            btnAdd.isEnabled = false
            tvStatus.visibility = View.VISIBLE
            tvStatus.text = "Signing in with Hero Study..."
            tvStatus.setTextColor(Color.parseColor("#F59E0B"))

            networkPool.execute {
                val res = accountManager.loginAccount(email, pass)
                runOnUiThread {
                    btnAdd.isEnabled = true
                    if (res.success) {
                        accountManager.upsertAccount(
                            HeroAccount(
                                label = cleanLabel,
                                email = email,
                                password = pass,
                                enabled = true,
                                token = res.token,
                                userId = res.userId
                            )
                        )
                        etLabel.setText("")
                        etEmail.setText("")
                        etPass.setText("")
                        tvStatus.text = "Saved & Ready: $cleanLabel"
                        tvStatus.setTextColor(Color.parseColor("#00E676"))
                        updateHeaderSummary()
                        renderRows()
                        if (currentTab == 0) renderScannerRosterChips()
                        if (wasEmpty) refreshPortalDataAsync(silent = false)
                    } else {
                        tvStatus.text = "Login failed: ${res.error}"
                        tvStatus.setTextColor(Color.parseColor("#EF4444"))
                    }
                }
            }
        }

        btnDone.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    private fun showSettingsDialog() {
        val v = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)
        val spinnerZoom = v.findViewById<Spinner>(R.id.spinnerDefaultZoom)
        val swAutoDim = v.findViewById<SwitchMaterial>(R.id.swAutoDim)
        val swVibrate = v.findViewById<SwitchMaterial>(R.id.swVibrate)
        val swAutoSubmit = v.findViewById<SwitchMaterial>(R.id.swAutoSubmit)
        val swReminders = v.findViewById<SwitchMaterial>(R.id.swClassReminders)

        val etApiBase = v.findViewById<EditText>(R.id.etHeroApiBase)
        val btnForceSync = v.findViewById<MaterialButton>(R.id.btnForceSyncSettings)
        val btnPermissions = v.findViewById<MaterialButton>(R.id.btnAppPermissions)
        val btnClearCache = v.findViewById<MaterialButton>(R.id.btnClearCache)
        val btnSaveClose = v.findViewById<MaterialButton>(R.id.btnSaveSettingsClose)
        val btnCancel = v.findViewById<MaterialButton>(R.id.btnCancelSettings)

        val cfg = accountManager.getSettings()
        swAutoDim.isChecked = cfg.autoProjectorDim
        swVibrate.isChecked = cfg.vibrateOnScan
        swAutoSubmit.isChecked = cfg.autoSubmitHeroQr
        swReminders.isChecked = cfg.classRemindersEnabled
        etApiBase.setText(cfg.heroApiBase)

        val zoomVals = listOf(1.0f, 1.5f, 2.0f, 3.0f, 5.0f)
        val zoomLabels = listOf("1.0x", "1.5x", "2.0x", "3.0x", "5.0x")
        spinnerZoom.adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, zoomLabels) {
            override fun getView(pos: Int, cv: View?, parent: ViewGroup): View {
                val tv = super.getView(pos, cv, parent) as TextView
                tv.setTextColor(Color.WHITE)
                tv.textSize = 13f
                return tv
            }
            override fun getDropDownView(pos: Int, cv: View?, parent: ViewGroup): View {
                val tv = super.getDropDownView(pos, cv, parent) as TextView
                tv.setBackgroundColor(Color.parseColor("#1E2736"))
                tv.setTextColor(Color.WHITE)
                tv.setPadding(24, 20, 24, 20)
                return tv
            }
        }
        val zIdx = zoomVals.indexOfFirst { kotlin.math.abs(it - cfg.defaultZoom) < 0.2f }
        spinnerZoom.setSelection(if (zIdx >= 0) zIdx else 2)

        val dialog = AlertDialog.Builder(this, R.style.ThemeOverlay_Hero_Dialog).setView(v).create()

        btnForceSync.setOnClickListener {
            Toast.makeText(this, "Syncing live Hero Study data...", Toast.LENGTH_SHORT).show()
            refreshPortalDataAsync(silent = false)
        }
        btnPermissions.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", packageName, null)
                })
            } catch (_: Exception) {
            }
        }
        btnClearCache.setOnClickListener {
            accountManager.clearPortalCache()
            updateHeaderSummary()
            renderScheduleTab()
            renderSubjectsTab()
            Toast.makeText(this, "Portal cache cleared", Toast.LENGTH_SHORT).show()
        }
        btnSaveClose.setOnClickListener {
            accountManager.saveSettings(
                AppPrefs(
                    heroApiBase = etApiBase.text.toString().trim().trimEnd('/'),
                    defaultZoom = zoomVals[spinnerZoom.selectedItemPosition],
                    autoProjectorDim = swAutoDim.isChecked,
                    vibrateOnScan = swVibrate.isChecked,
                    autoSubmitHeroQr = swAutoSubmit.isChecked,
                    classRemindersEnabled = swReminders.isChecked
                )
            )
            updateHeaderSummary()
            Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }
        btnCancel.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    // ==================== SYNC & HELPERS ====================

    private fun refreshPortalDataAsync(silent: Boolean) {
        networkPool.execute {
            val ok = accountManager.syncPrimaryPortalData()
            runOnUiThread {
                updateHeaderSummary()
                renderScheduleTab()
                renderSubjectsTab()
                if (!silent) {
                    Toast.makeText(
                        this,
                        if (ok) "Synced live Hero Study data" else "Sync failed — check network or login",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun addStyledCard(
        parent: LinearLayout,
        title: String,
        subtitle: String,
        accentHex: String,
        onClick: (() -> Unit)? = null
    ) {
        val d = resources.displayMetrics.density
        val accentColor = Color.parseColor(accentHex)

        val card = MaterialCardView(this).apply {
            radius = 16f * d
            cardElevation = 2f * d
            setCardBackgroundColor(Color.parseColor("#171F2C"))
            strokeWidth = (1 * d).toInt()
            strokeColor = Color.parseColor("#233044")
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, (10 * d).toInt()) }
        }

        val rowWrapper = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
        }

        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accentColor)
            }
            layoutParams = LinearLayout.LayoutParams((8 * d).toInt(), (8 * d).toInt()).apply {
                setMargins(0, 0, (12 * d).toInt(), 0)
            }
        }

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tvTitle = TextView(this).apply {
            text = title
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 14f
            paint.isFakeBoldText = true
            setLineSpacing(2f * d, 1.0f)
        }

        val tvSub = TextView(this).apply {
            text = subtitle
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            setLineSpacing(2f * d, 1.05f)
            setPadding(0, (4 * d).toInt(), 0, 0)
        }

        textCol.addView(tvTitle)
        textCol.addView(tvSub)
        rowWrapper.addView(dot)
        rowWrapper.addView(textCol)

        if (onClick != null) {
            val tvChevron = TextView(this).apply {
                text = "›"
                setTextColor(Color.parseColor("#64748B"))
                textSize = 20f
                setPadding((8 * d).toInt(), 0, 0, 0)
            }
            rowWrapper.addView(tvChevron)
            card.setOnClickListener { onClick() }
        }

        card.addView(rowWrapper)
        parent.addView(card)
    }

    private fun setMorningClockAlarm() {
        val sessions = accountManager.getScheduleSessions()
        val cal = Calendar.getInstance()
        val todayDow = cal.get(Calendar.DAY_OF_WEEK)
        val firstClass = sessions.filter { it.dayIndex == todayDow }.minByOrNull { it.timeStr }
            ?: sessions.minByOrNull { it.timeStr }

        val timeParts = (firstClass?.timeStr?.substringBefore(" -")?.trim() ?: "08:30").split(":")
        val classHr = timeParts.getOrNull(0)?.toIntOrNull() ?: 8
        val classMin = timeParts.getOrNull(1)?.toIntOrNull() ?: 30

        val alarmCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, classHr)
            set(Calendar.MINUTE, classMin)
            add(Calendar.MINUTE, -45)
        }

        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, alarmCal.get(Calendar.HOUR_OF_DAY))
            putExtra(AlarmClock.EXTRA_MINUTES, alarmCal.get(Calendar.MINUTE))
            putExtra(AlarmClock.EXTRA_MESSAGE, "NewUU: ${firstClass?.subject ?: "Morning Class"} (${firstClass?.room ?: ""})")
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Could not launch Clock app", Toast.LENGTH_SHORT).show()
        }
    }

    private fun addClassToGoogleCalendar(s: ScheduleSession) {
        val partsStart = s.timeStr.substringBefore(" -").trim().split(":")
        val partsEnd = s.timeStr.substringAfter("- ").trim().split(":")
        val sHr = partsStart.getOrNull(0)?.toIntOrNull() ?: 8
        val sMin = partsStart.getOrNull(1)?.toIntOrNull() ?: 30
        val eHr = partsEnd.getOrNull(0)?.toIntOrNull() ?: 9
        val eMin = partsEnd.getOrNull(1)?.toIntOrNull() ?: 25

        val cal = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_WEEK, s.dayIndex)
            set(Calendar.HOUR_OF_DAY, sHr)
            set(Calendar.MINUTE, sMin)
            set(Calendar.SECOND, 0)
            if (timeInMillis < System.currentTimeMillis()) add(Calendar.WEEK_OF_YEAR, 1)
        }
        val startMs = cal.timeInMillis
        cal.set(Calendar.HOUR_OF_DAY, eHr)
        cal.set(Calendar.MINUTE, eMin)
        val endMs = cal.timeInMillis

        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            putExtra(CalendarContract.Events.TITLE, "${s.subject} (${s.type})")
            putExtra(CalendarContract.Events.EVENT_LOCATION, s.room)
            putExtra(CalendarContract.Events.DESCRIPTION, "Instructor: ${s.professor}")
            putExtra(CalendarContract.Events.RRULE, "FREQ=WEEKLY;COUNT=6")
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "No Calendar app found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun addMilestoneToGoogleCalendar(m: AcademicMilestone) {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val startMs = try {
            fmt.parse(m.startDate)?.time ?: System.currentTimeMillis()
        } catch (_: Exception) {
            System.currentTimeMillis()
        }
        val endMs = try {
            (fmt.parse(m.endDate)?.time ?: startMs) + 86_400_000L
        } catch (_: Exception) {
            startMs + 86_400_000L
        }

        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            putExtra(CalendarContract.Events.TITLE, "NewUU ${m.week}: ${m.title}")
            putExtra(CalendarContract.Events.EVENT_LOCATION, "New Uzbekistan University")
            putExtra(CalendarContract.Events.DESCRIPTION, "Official 2026–2027 NewUU Academic Calendar (newuu.uz)")
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "No Calendar app found", Toast.LENGTH_SHORT).show()
        }
    }
}
