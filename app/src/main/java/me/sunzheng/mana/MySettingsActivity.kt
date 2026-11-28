package me.sunzheng.mana

import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.databinding.DataBindingUtil
import androidx.lifecycle.lifecycleScope
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreference
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.sunzheng.mana.core.net.v2.routing.RoutingPreferences
import me.sunzheng.mana.databinding.ActivityMySettingsBinding
import me.sunzheng.mana.download.config.DownloadPreferences
import me.sunzheng.mana.download.engine.DownloadRepository
import me.sunzheng.mana.download.storage.StoragePermissionGate
import me.sunzheng.mana.download.ui.DownloadPathController
import me.sunzheng.mana.videoplayer.floating.AndroidOverlayPermissionHelper
import me.sunzheng.mana.videoplayer.floating.FloatingWindowConfig
import me.sunzheng.mana.videoplayer.floating.OverlayPermissionChecker
import javax.inject.Inject

@AndroidEntryPoint
class MySettingsActivity : AppCompatActivity() {
    val binding: ActivityMySettingsBinding by lazy {
        DataBindingUtil.setContentView(this, R.layout.activity_my_settings)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setSupportActionBar(binding.toolbar)
        supportFragmentManager.beginTransaction()
            .replace(binding.fragmentContainer.id, GeneralSettingsFragment())
            .commit()
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        android.R.id.home -> {
            onBackPressedDispatcher.onBackPressed()
            true
        }

        else -> super.onOptionsItemSelected(item)
    }
}

@AndroidEntryPoint
class GeneralSettingsFragment : PreferenceFragmentCompat() {

    @Inject
    lateinit var downloadPreferences: DownloadPreferences

    @Inject
    lateinit var downloadRepository: DownloadRepository

    @Inject
    lateinit var storagePermissionGate: StoragePermissionGate

    private lateinit var downloadPathController: DownloadPathController
    private var downloadPathSummaryJob: Job? = null

    private val overlayPermissionChecker: OverlayPermissionChecker by lazy {
        AndroidOverlayPermissionHelper(requireContext().applicationContext)
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingEnableFloatingWindow: Boolean = false
    private var isRecheckingOverlayPermission: Boolean = false
    private var overlayPermissionDialog: AlertDialog? = null
    private val overlayPermissionRecheckRunnable = Runnable {
        onOverlayPermissionRecheckFinished()
    }
    private val overlaySettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        consumePendingOverlayPermissionResult()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        downloadPathController = DownloadPathController(
            fragment = this,
            repository = downloadRepository,
            permissionGate = storagePermissionGate,
            onPathUpdated = { refreshDownloadPathSummary() }
        )
        pendingEnableFloatingWindow =
            savedInstanceState?.getBoolean(STATE_PENDING_ENABLE_FLOATING_WINDOW, false) ?: false
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        downloadRepository.pathConfig.observe(viewLifecycleOwner) {
            refreshDownloadPathSummary()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_PENDING_ENABLE_FLOATING_WINDOW, pendingEnableFloatingWindow)
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.pref_settings, rootKey)
        preferenceScreen.findPreference<ListPreference>(getString(R.string.pref_key_dark_theme))
            ?.apply {
                this.summary = this.entries[this.value.toString().toInt()]
            }?.setOnPreferenceChangeListener { preference, newValue ->
                if (preference is ListPreference)
                    preference.summary = preference.entries[newValue.toString().toInt()]
                var model = when (newValue.toString()) {
                    "0" -> ThemeMode.LIGHT
                    "1" -> ThemeMode.DARK
                    else -> ThemeMode.SYSTEM
                }
                setAppCompatDelegateTheme(model)
                true
            }
        setupFloatingWindowPreference()
        setupCurrentNodePreference()
        setupDownloadConcurrencyPreference()
        setupDownloadPathPreference()
    }

    override fun onResume() {
        super.onResume()
        refreshDownloadConcurrencyPreference()
        refreshDownloadPathSummary()
        if (pendingEnableFloatingWindow) {
            consumePendingOverlayPermissionResult()
            return
        }
        syncFloatingWindowSwitchWithPermission()
    }

    override fun onStop() {
        cancelOverlayPermissionRecheck()
        super.onStop()
    }

    override fun onDestroyView() {
        downloadPathSummaryJob?.cancel()
        downloadPathSummaryJob = null
        cancelOverlayPermissionRecheck()
        overlayPermissionDialog?.dismiss()
        overlayPermissionDialog = null
        super.onDestroyView()
    }

    private fun setupFloatingWindowPreference() {
        val floatingSwitch = findFloatingWindowSwitch() ?: return
        floatingSwitch.setOnPreferenceChangeListener { _, newValue ->
            val targetEnabled = newValue as? Boolean ?: false
            handleFloatingWindowToggle(targetEnabled)
        }
    }

    private fun handleFloatingWindowToggle(targetEnabled: Boolean): Boolean {
        if (!targetEnabled) {
            pendingEnableFloatingWindow = false
            cancelOverlayPermissionRecheck()
            return true
        }
        if (overlayPermissionChecker.canDrawOverlays()) {
            return true
        }
        pendingEnableFloatingWindow = false
        showOverlayPermissionDialog()
        return false
    }

    private fun showOverlayPermissionDialog() {
        val hostContext = context ?: return
        overlayPermissionDialog?.dismiss()
        overlayPermissionDialog = AlertDialog.Builder(hostContext)
            .setTitle(R.string.floating_window_permission_dialog_title)
            .setMessage(R.string.floating_window_permission_dialog_message)
            .setPositiveButton(R.string.floating_window_permission_go_settings) { _, _ ->
                onGoToOverlaySettingsClicked()
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                pendingEnableFloatingWindow = false
            }
            .setOnCancelListener {
                pendingEnableFloatingWindow = false
            }
            .setOnDismissListener {
                overlayPermissionDialog = null
            }
            .show()
    }

    private fun onGoToOverlaySettingsClicked() {
        val launched = overlayPermissionChecker.launchManageOverlaySettings(overlaySettingsLauncher)
        if (launched) {
            pendingEnableFloatingWindow = true
            return
        }
        pendingEnableFloatingWindow = false
        setFloatingWindowSwitchChecked(false)
        showOverlayPermissionDeniedToast()
    }

    private fun consumePendingOverlayPermissionResult() {
        if (!pendingEnableFloatingWindow) {
            return
        }
        pendingEnableFloatingWindow = false
        cancelOverlayPermissionRecheck()
        if (overlayPermissionChecker.canDrawOverlays()) {
            setFloatingWindowSwitchChecked(true)
            return
        }
        if (isApi26To27AppOpsDelayAffected()) {
            isRecheckingOverlayPermission = true
            mainHandler.postDelayed(
                overlayPermissionRecheckRunnable,
                FloatingWindowConfig.OVERLAY_PERMISSION_RECHECK_DELAY_MS
            )
            return
        }
        setFloatingWindowSwitchChecked(false)
        showOverlayPermissionDeniedToast()
    }

    private fun onOverlayPermissionRecheckFinished() {
        isRecheckingOverlayPermission = false
        if (!isAdded || view == null) {
            return
        }
        if (overlayPermissionChecker.canDrawOverlays()) {
            setFloatingWindowSwitchChecked(true)
            return
        }
        setFloatingWindowSwitchChecked(false)
        showOverlayPermissionDeniedToast()
    }

    private fun syncFloatingWindowSwitchWithPermission() {
        if (isRecheckingOverlayPermission) {
            return
        }
        val floatingSwitch = findFloatingWindowSwitch() ?: return
        if (floatingSwitch.isChecked && !overlayPermissionChecker.canDrawOverlays()) {
            floatingSwitch.isChecked = false
        }
    }

    private fun cancelOverlayPermissionRecheck() {
        mainHandler.removeCallbacks(overlayPermissionRecheckRunnable)
        isRecheckingOverlayPermission = false
    }

    private fun findFloatingWindowSwitch(): SwitchPreference? {
        return preferenceScreen?.findPreference(FloatingWindowConfig.PREF_KEY_FLOATING_WINDOW)
    }

    private fun setFloatingWindowSwitchChecked(checked: Boolean) {
        findFloatingWindowSwitch()?.isChecked = checked
    }

    private fun showOverlayPermissionDeniedToast() {
        val hostContext = context ?: return
        Toast.makeText(
            hostContext,
            R.string.floating_window_permission_denied,
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun isApi26To27AppOpsDelayAffected(): Boolean {
        return Build.VERSION.SDK_INT in Build.VERSION_CODES.O..Build.VERSION_CODES.O_MR1
    }

    /** T6: 下载并发数与下载管理页共用 Hilt @Singleton DownloadPreferences, 保证双向实时一致且上限 5. */
    private fun setupDownloadConcurrencyPreference() {
        val key = getString(R.string.pref_key_download_concurrency)
        val preference = preferenceScreen.findPreference<ListPreference>(key) ?: return
        refreshDownloadConcurrencyPreference(preference)
        preference.setOnPreferenceChangeListener { _, newValue ->
            val limit = DownloadPreferences.clampConcurrency(
                newValue?.toString()?.toIntOrNull() ?: DownloadPreferences.DEFAULT_CONCURRENCY
            )
            downloadPreferences.setMaxConcurrency(limit)
            preference.value = limit.toString()
            preference.summary = getString(R.string.download_concurrency_summary, limit)
            true
        }
    }

    private fun refreshDownloadConcurrencyPreference(
        preference: ListPreference? = preferenceScreen?.findPreference(
            getString(R.string.pref_key_download_concurrency)
        )
    ) {
        val target = preference ?: return
        val current = downloadPreferences.getMaxConcurrency()
        target.value = current.toString()
        target.summary = getString(R.string.download_concurrency_summary, current)
    }

    private fun setupDownloadPathPreference() {
        val key = getString(R.string.pref_key_download_path)
        val preference = preferenceScreen.findPreference<Preference>(key) ?: return
        preference.setOnPreferenceClickListener {
            downloadPathController.showPathConfigDialog()
            true
        }
    }

    private fun refreshDownloadPathSummary() {
        if (!isAdded || view == null) {
            return
        }
        downloadPathSummaryJob?.cancel()
        downloadPathSummaryJob = viewLifecycleOwner.lifecycleScope.launch {
            val health = downloadRepository.inspectStorageHealth()
            if (!isAdded || view == null) {
                return@launch
            }
            val key = getString(R.string.pref_key_download_path)
            val preference = preferenceScreen?.findPreference<Preference>(key) ?: return@launch
            preference.summary = DownloadPathController.formatSettingsSummary(requireContext(), health)
        }
    }

    /**
     * FR-7：设置页只做展示（不提供编辑入口）。
     * 配置按项目既有约定直接读同一份 SP，不走注入（见 app-modules.md §4）。
     */
    private fun setupCurrentNodePreference() {
        val target = preferenceScreen.findPreference<Preference>("pref_key_current_node") ?: return
        val routingPreferences = RoutingPreferences(requireContext())
        val preference = routingPreferences.preference()
        target.summary = when {
            routingPreferences.capability() == RoutingPreferences.CAPABILITY_NO ->
                getString(R.string.node_unsupported)

            preference.isBackend -> {
                val region = routingPreferences.cachedBackends()
                    ?.firstOrNull { it.id == preference.backendId }
                    ?.region
                val label = preference.label
                    ?: routingPreferences.cachedBackends()
                        ?.firstOrNull { it.id == preference.backendId }
                        ?.displayLabel
                    ?: preference.backendId
                if (region.isNullOrBlank()) label else "$label（$region）"
            }

            else -> getString(R.string.node_auto)
        }
    }

    companion object {
        private const val STATE_PENDING_ENABLE_FLOATING_WINDOW =
            "state_pending_enable_floating_window"
    }
}