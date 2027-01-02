package top.niunaijun.blackboxa.view.setting

import android.content.Intent
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.niunaijun.blackboxa.view.main.NasDiagnostics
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

        initNasDiagnostics()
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

    private fun initNasDiagnostics() {
        val preference = findPreference<Preference>("nas_diagnostics") ?: return
        preference.isVisible = Build.VERSION.SDK_INT >= 34
        val ctx = requireContext().applicationContext
        fun summary() {
            preference.summary = if (NasDiagnostics.configured(ctx))
                "凭证已保存 · 诊断优先 NAS，失败回退已连接的 Drive 文件"
            else "填写 Access Client ID、Client Secret 和工作区钥匙"
        }
        summary()
        preference.setOnPreferenceClickListener {
            val fields = listOf("Access Client ID", "Client Secret", "工作区钥匙").map { label ->
                EditText(requireContext()).apply {
                    hint = label
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    setSingleLine(true)
                    isSaveEnabled = false
                    if (Build.VERSION.SDK_INT >= 26) importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
                }
            }
            val layout = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                val pad = (20 * resources.displayMetrics.density).toInt()
                setPadding(pad, 0, pad, 0)
                fields.forEach { addView(it) }
            }
            val dialog = AlertDialog.Builder(requireContext())
                .setTitle("NAS 诊断导出")
                .setMessage("凭证只保存在本机应用私有存储，不加入备份或诊断。留空保留已存值；“清除”删除全部凭证。保存后每次上传自动使用。")
                .setView(layout)
                .setPositiveButton("保存", null)
                .setNeutralButton("清除", null)
                .setNegativeButton(android.R.string.cancel, null).create()
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            dialog.setOnShowListener {
                fun save(clear: Boolean) {
                    val old = runCatching { NasDiagnostics.credentials(ctx) }.getOrNull()
                    if (old == null) { preference.summary = "读取凭证失败：本地存储"; return }
                    val values = if (clear) listOf("", "", "") else fields.map { it.text.toString().trim() }
                        .zip(listOf(old.clientId, old.clientSecret, old.workspaceKey)) { entered, saved -> entered.ifEmpty { saved } }
                    if (values.any { !NasDiagnostics.validValue(it) }) {
                        fields.forEachIndexed { i, field -> if (!NasDiagnostics.validValue(values[i])) field.error = "仅接受非空白 ASCII 字符，最多 4096 字符" }
                        return
                    }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = false
                    lifecycleScope.launch {
                        val saved = withContext(Dispatchers.IO) {
                            runCatching { NasDiagnostics.save(ctx, NasDiagnostics.Credentials(values[0], values[1], values[2])) }.getOrDefault(false)
                        }
                        if (saved) { summary(); dialog.dismiss() }
                        else {
                            preference.summary = "保存凭证失败：本地存储"
                            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = true
                        }
                    }
                }
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { save(false) }
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { save(true) }
            }
            dialog.show()
            true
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
