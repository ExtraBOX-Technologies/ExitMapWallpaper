package tech.extrabox.exitmapwallpaper.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateFormat
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import tech.extrabox.exitmapwallpaper.R
import tech.extrabox.exitmapwallpaper.core.CheckOutcome
import tech.extrabox.exitmapwallpaper.core.ExitChecker
import tech.extrabox.exitmapwallpaper.data.AlertMode
import tech.extrabox.exitmapwallpaper.data.Prefs
import tech.extrabox.exitmapwallpaper.data.WallpaperTarget
import tech.extrabox.exitmapwallpaper.map.TileMapRenderer
import tech.extrabox.exitmapwallpaper.service.ExitMonitorService
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import java.util.Date
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var checker: ExitChecker
    private lateinit var previewExecutor: ExecutorService
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var bannerNotifications: View
    private lateinit var bannerBattery: View
    private lateinit var textIp: TextView
    private lateinit var textFlag: TextView
    private lateinit var textCountry: TextView
    private lateinit var textCity: TextView
    private lateinit var textIsp: TextView
    private lateinit var textLastCheck: TextView
    private lateinit var textMonitoringState: TextView
    private lateinit var switchMonitoring: MaterialSwitch
    private lateinit var buttonRefresh: MaterialButton
    private lateinit var progress: LinearProgressIndicator
    private lateinit var imagePreview: ImageView
    private lateinit var textPreviewEmpty: TextView
    private lateinit var textZoom: TextView
    private lateinit var sliderZoom: Slider
    private lateinit var groupAlert: MaterialButtonToggleGroup
    private lateinit var groupTarget: MaterialButtonToggleGroup
    private lateinit var switchHud: MaterialSwitch
    private lateinit var switchBoot: MaterialSwitch

    private var pendingJobs = 0
    private var previewGeneration = 0

    /** True while code (not the user) is moving a control, so its listener must not act. */
    private var syncingControls = false

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshBanners()
            checker.notifier.refreshStatus(prefs)
        }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            Prefs.KEY_LAST_CHECK_AT, Prefs.KEY_LAST_CHECK_FAILED, Prefs.KEY_EXIT_IP, Prefs.KEY_EXIT_TS -> renderStatus()
            Prefs.KEY_LAST_RENDER_AT -> loadPreview()
            Prefs.KEY_MONITORING -> renderMonitoring()
        }
    }

    private val persistZoom = Runnable {
        val zoom = sliderZoom.value.toInt()
        if (zoom != prefs.zoomLevel) {
            prefs.zoomLevel = zoom
            rerender()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)
        checker = ExitChecker.get(this)
        previewExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "ExitMapWallpaper-Preview") }

        bindViews()
        applyInsets()
        initSettings()

        switchMonitoring.setOnCheckedChangeListener { _, checked -> onMonitoringToggled(checked) }
        buttonRefresh.setOnClickListener { refreshNow() }
        findViewById<View>(R.id.buttonNotifications).setOnClickListener { requestNotifications() }
        findViewById<View>(R.id.buttonBattery).setOnClickListener { requestBatteryExemption() }
    }

    override fun onStart() {
        super.onStart()
        prefs.raw.registerOnSharedPreferenceChangeListener(prefsListener)
        // Monitoring should be on but the service is gone (killed, or app updated without a reboot): revive it.
        if (prefs.monitoringEnabled && !ExitMonitorService.isRunning) ExitMonitorService.start(this)
        renderStatus()
        renderMonitoring()
        loadPreview()
    }

    override fun onResume() {
        super.onResume()
        refreshBanners()
    }

    override fun onPause() {
        // Don't lose a zoom change made just before leaving the screen.
        if (handler.hasCallbacks(persistZoom)) {
            handler.removeCallbacks(persistZoom)
            persistZoom.run()
        }
        super.onPause()
    }

    override fun onStop() {
        prefs.raw.unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacks(persistZoom)
        previewExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun bindViews() {
        bannerNotifications = findViewById(R.id.bannerNotifications)
        bannerBattery = findViewById(R.id.bannerBattery)
        textIp = findViewById(R.id.textIp)
        textFlag = findViewById(R.id.textFlag)
        textCountry = findViewById(R.id.textCountry)
        textCity = findViewById(R.id.textCity)
        textIsp = findViewById(R.id.textIsp)
        textLastCheck = findViewById(R.id.textLastCheck)
        textMonitoringState = findViewById(R.id.textMonitoringState)
        switchMonitoring = findViewById(R.id.switchMonitoring)
        buttonRefresh = findViewById(R.id.buttonRefresh)
        progress = findViewById(R.id.progress)
        imagePreview = findViewById(R.id.imagePreview)
        textPreviewEmpty = findViewById(R.id.textPreviewEmpty)
        textZoom = findViewById(R.id.textZoom)
        sliderZoom = findViewById(R.id.sliderZoom)
        groupAlert = findViewById(R.id.groupAlert)
        groupTarget = findViewById(R.id.groupTarget)
        switchHud = findViewById(R.id.switchHud)
        switchBoot = findViewById(R.id.switchBoot)
    }

    /** targetSdk 35+ is always edge-to-edge; pad the content clear of the system bars and cutout. */
    private fun applyInsets() {
        val content = findViewById<LinearLayout>(R.id.content)
        val base = resources.getDimensionPixelSize(R.dimen.screen_padding)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.scroll)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            content.setPadding(base + bars.left, base + bars.top, base + bars.right, base + bars.bottom)
            insets
        }
    }

    // region Settings

    private fun initSettings() {
        sliderZoom.value = prefs.zoomLevel.toFloat()
        textZoom.text = getString(R.string.zoom_label, prefs.zoomLevel)
        sliderZoom.setLabelFormatter { it.toInt().toString() }
        sliderZoom.addOnChangeListener { _, value, fromUser ->
            textZoom.text = getString(R.string.zoom_label, value.toInt())
            if (fromUser) {
                // Debounced so dragging (or keyboard/TalkBack nudges) re-renders once, after the user settles.
                handler.removeCallbacks(persistZoom)
                handler.postDelayed(persistZoom, ZOOM_SETTLE_MS)
            }
        }

        groupAlert.check(
            when (prefs.alertMode) {
                AlertMode.COUNTRY_ONLY -> R.id.buttonAlertCountry
                AlertMode.ANY_IP -> R.id.buttonAlertAnyIp
            },
        )
        groupAlert.addOnButtonCheckedListener { _, id, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            prefs.alertMode = if (id == R.id.buttonAlertAnyIp) AlertMode.ANY_IP else AlertMode.COUNTRY_ONLY
        }

        groupTarget.check(
            when (prefs.wallpaperTarget) {
                WallpaperTarget.BOTH -> R.id.buttonTargetBoth
                WallpaperTarget.LOCK_ONLY -> R.id.buttonTargetLock
                WallpaperTarget.HOME_ONLY -> R.id.buttonTargetHome
            },
        )
        groupTarget.addOnButtonCheckedListener { _, id, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val target = when (id) {
                R.id.buttonTargetLock -> WallpaperTarget.LOCK_ONLY
                R.id.buttonTargetHome -> WallpaperTarget.HOME_ONLY
                else -> WallpaperTarget.BOTH
            }
            if (target != prefs.wallpaperTarget) {
                prefs.wallpaperTarget = target
                rerender()
            }
        }

        switchHud.isChecked = prefs.showHudStamp
        switchHud.setOnCheckedChangeListener { _, checked ->
            if (checked != prefs.showHudStamp) {
                prefs.showHudStamp = checked
                rerender()
            }
        }

        switchBoot.isChecked = prefs.startOnBoot
        switchBoot.setOnCheckedChangeListener { _, checked -> prefs.startOnBoot = checked }
    }

    /** Settings that change the picture re-render from the cached exit without a new IP lookup. */
    private fun rerender() {
        if (prefs.lastExit == null) return
        beginJob()
        checker.requestRerender { applied ->
            if (isDestroyed) return@requestRerender
            endJob()
            if (applied == false) toast(getString(R.string.refresh_done_no_wallpaper, prefs.lastExit?.placeLabel.orEmpty()))
        }
    }

    // endregion

    // region Monitoring + refresh

    /** Only ever runs for a real user toggle; programmatic updates go through [renderMonitoring]. */
    private fun onMonitoringToggled(checked: Boolean) {
        if (syncingControls) return
        prefs.monitoringEnabled = checked
        if (checked) {
            if (needsNotificationPermission()) requestNotifications()
            if (!ExitMonitorService.start(this)) {
                prefs.monitoringEnabled = false
                toast(getString(R.string.monitor_start_failed))
            }
        } else {
            ExitMonitorService.stop(this)
        }
        renderMonitoring()
    }

    private fun renderMonitoring() {
        val enabled = prefs.monitoringEnabled
        if (switchMonitoring.isChecked != enabled) {
            syncingControls = true
            switchMonitoring.isChecked = enabled
            syncingControls = false
        }
        textMonitoringState.setText(if (enabled) R.string.monitoring_on else R.string.monitoring_off)
    }

    private fun refreshNow() {
        beginJob()
        checker.requestCheck(forceRender = true) { outcome ->
            if (isDestroyed) return@requestCheck
            endJob()
            when (outcome) {
                is CheckOutcome.Updated -> {
                    val label = "${outcome.info.flagEmoji} ${outcome.info.placeLabel}".trim()
                    toast(
                        if (outcome.wallpaperApplied == false) {
                            getString(R.string.refresh_done_no_wallpaper, label)
                        } else {
                            getString(R.string.refresh_done, label)
                        },
                    )
                }
                is CheckOutcome.Failed -> toast(getString(R.string.refresh_failed, outcome.reason))
            }
        }
    }

    private fun beginJob() {
        pendingJobs++
        updateBusy()
    }

    private fun endJob() {
        pendingJobs = (pendingJobs - 1).coerceAtLeast(0)
        updateBusy()
    }

    private fun updateBusy() {
        val busy = pendingJobs > 0
        progress.visibility = if (busy) View.VISIBLE else View.INVISIBLE
        buttonRefresh.isEnabled = !busy
        buttonRefresh.setText(if (busy) R.string.refresh_running else R.string.refresh_now)
    }

    // endregion

    // region Status + preview

    private fun renderStatus() {
        val exit = prefs.lastExit
        if (exit == null) {
            textIp.setText(R.string.value_unknown)
            textFlag.text = GLOBE
            textCountry.setText(R.string.value_no_exit)
            textCity.text = ""
            textIsp.setText(R.string.value_unknown)
        } else {
            textIp.text = exit.ip
            textFlag.text = exit.flagEmoji.ifEmpty { GLOBE }
            textCountry.text = exit.countryName.ifBlank { exit.countryCode.ifBlank { getString(R.string.value_unknown) } }
            textCity.text = listOf(exit.city, exit.region).filter { it.isNotBlank() }.distinct().joinToString(", ")
            textIsp.text = exit.ispOrg.ifBlank { getString(R.string.value_unknown) }
        }
        textCity.isVisible = textCity.text.isNotEmpty()

        val lastCheck = prefs.lastCheckAt
        if (lastCheck == 0L) {
            textLastCheck.setText(R.string.value_never)
            textLastCheck.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        } else {
            val date = Date(lastCheck)
            val stamp = "${DateFormat.getMediumDateFormat(this).format(date)} ${DateFormat.getTimeFormat(this).format(date)}"
            val failed = prefs.lastCheckFailed
            textLastCheck.text = getString(if (failed) R.string.last_check_failed else R.string.last_check_ok, stamp)
            textLastCheck.setTextColor(ContextCompat.getColor(this, if (failed) R.color.error else R.color.text_primary))
        }
    }

    /** Decodes the saved wallpaper PNG downsampled for the thumbnail, off the main thread. */
    private fun loadPreview() {
        val generation = ++previewGeneration
        val file = TileMapRenderer.outputFile(this)
        val targetHeight = resources.getDimensionPixelSize(R.dimen.preview_height)
        previewExecutor.execute {
            val bitmap: Bitmap? = if (file.isFile) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                var sample = 1
                while (bounds.outHeight / (sample * 2) >= targetHeight) sample *= 2
                BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            } else {
                null
            }
            handler.post {
                if (isDestroyed || generation != previewGeneration) return@post
                imagePreview.setImageBitmap(bitmap)
                textPreviewEmpty.isVisible = bitmap == null
            }
        }
    }

    // endregion

    // region Permissions

    private fun needsNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED

    private fun refreshBanners() {
        bannerNotifications.isVisible = !checker.notifier.canPost()
        val power = getSystemService(PowerManager::class.java)
        bannerBattery.isVisible = power != null && !power.isIgnoringBatteryOptimizations(packageName)
    }

    /** Called only from explicit user actions (banner tap, turning monitoring on). */
    private fun requestNotifications() {
        val permanentlyDenied = needsNotificationPermission() &&
            prefs.notificationPermissionRequested &&
            !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
        when {
            permanentlyDenied -> openNotificationSettings()
            needsNotificationPermission() -> {
                prefs.notificationPermissionRequested = true
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            // Permission granted but notifications blocked in system settings.
            else -> openNotificationSettings()
        }
    }

    private fun openNotificationSettings() {
        startSettings(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
        )
    }

    @SuppressLint("BatteryLife") // Sideloaded security tool; a direct exemption prompt is the point.
    private fun requestBatteryExemption() {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:$packageName".toUri())
        if (!startSettings(direct)) startSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    private fun startSettings(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }

    // endregion

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private companion object {
        const val ZOOM_SETTLE_MS = 700L
        const val GLOBE = "🌐"
    }
}
