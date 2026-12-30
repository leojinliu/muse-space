package top.niunaijun.blackboxa.view.setting

import android.content.Intent
import android.app.AlertDialog
import androidx.core.app.NotificationManagerCompat
import top.niunaijun.blackbox.core.system.notification.NotificationChecks
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import top.niunaijun.blackbox.core.system.notification.BNotificationManagerService
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.system.DaemonService
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.util.toast
import top.niunaijun.blackboxa.view.gms.GmsManagerActivity

class SettingFragment : PreferenceFragmentCompat() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.setting, rootKey)

        initGms()
        initBatteryKeepAlive()
        val ctx = requireContext().applicationContext
        findPreference<SwitchPreferenceCompat>("separate_messages")?.apply {
            isVisible = Build.VERSION.SDK_INT >= 26
            isChecked = BNotificationManagerService.separateMessages(ctx)
            setOnPreferenceChangeListener { _, enabled ->
                val saved = BNotificationManagerService.separateMessages(ctx, enabled == true)
                if (!saved) toast(R.string.notification_pref_failure)
                saved
            }
        }
        findPreference<Preference>("notification_channels")?.apply {
            isVisible = Build.VERSION.SDK_INT >= 26
            setOnPreferenceClickListener {
                if (Build.VERSION.SDK_INT >= 26) {
                    try {
                        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
                    } catch (_: Exception) { toast(R.string.notification_pref_failure) }
                }
                true
            }
        }

        invalidHideState {
            val rootHidePreference: Preference = findPreference("root_hide")!!
            rootHidePreference.setDefaultValue(AppManager.mBlackBoxLoader.hideRoot())
            rootHidePreference
        }

        invalidHideState {
            val daemonPreference: Preference = findPreference("daemon_enable")!!
            daemonPreference.setDefaultValue(AppManager.mBlackBoxLoader.daemonEnable())
            daemonPreference
        }

        invalidHideState {
            val presencePreference: Preference = findPreference("presence_enable")!!
            presencePreference.setDefaultValue(AppManager.mBlackBoxLoader.presenceEnable())
            presencePreference
        }

        invalidHideState {
            val disableFlagSecurePreference: Preference = findPreference("disable_flag_secure")!!
            disableFlagSecurePreference.setDefaultValue(AppManager.mBlackBoxLoader.disableFlagSecure())
            disableFlagSecurePreference
        }
    }

    private fun initGms() {
        val gmsManagerPreference: Preference = findPreference("gms_manager")!!
        if (BlackBoxCore.get().isSupportGms) {
            gmsManagerPreference.setOnPreferenceClickListener {
                GmsManagerActivity.start(requireContext())
                true
            }
        } else {
            gmsManagerPreference.summary = getString(R.string.no_gms)
            gmsManagerPreference.isEnabled = false
        }
    }

    private fun initBatteryKeepAlive() {
        findPreference<Preference>("battery_keep_alive")?.setOnPreferenceClickListener {
            val context = requireContext()
            val allowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
            val daemon = AppManager.mBlackBoxLoader.daemonEnable()
            val message = "System notifications " + (if (allowed) "on" else "off") +
                "\nDaemon setting " + (if (daemon) "on" else "off") +
                "\n\nRecent events · newest first\n" + NotificationChecks.recent(context)
            AlertDialog.Builder(context)
                .setTitle("Notification checks")
                .setMessage(message)
                .setPositiveButton("System settings") { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + context.packageName)))
                    } catch (_: Exception) {
                        toast(R.string.battery_keep_alive_summary)
                    }
                }
                .setNegativeButton(android.R.string.ok, null)
                .show()
            true
        }
    }

    private fun invalidHideState(block: () -> Preference) {
        val pref = block()
        pref.setOnPreferenceChangeListener { preference, newValue ->
            val enabled = (newValue == true)
            when (preference.key) {
                "root_hide" -> AppManager.mBlackBoxLoader.invalidHideRoot(enabled)
                "daemon_enable" -> {
                    AppManager.mBlackBoxLoader.invalidDaemonEnable(enabled)
                    val ctx = requireContext().applicationContext
                    val daemonIntent = Intent(ctx, DaemonService::class.java)
                    try {
                        if (enabled) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                ctx.startForegroundService(daemonIntent)
                            } else {
                                ctx.startService(daemonIntent)
                            }
                        } else {
                            ctx.stopService(daemonIntent)
                        }
                    } catch (_: Throwable) {
                    }
                }
                "presence_enable" -> AppManager.mBlackBoxLoader.invalidPresenceEnable(enabled)
                "disable_flag_secure" -> AppManager.mBlackBoxLoader.invalidDisableFlagSecure(enabled)
            }
            toast(R.string.restart_module)
            true
        }
    }
}
