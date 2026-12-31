package top.niunaijun.blackboxa.util

import android.content.Context
import android.content.Intent
import top.niunaijun.blackboxa.view.main.ShortcutActivity

/** Shared home-shortcut entry: ShortcutActivity launches the app in this guest profile. */
internal object AppShortcutIntent {
    fun create(context: Context, packageName: String, userId: Int): Intent =
        Intent(context, ShortcutActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .putExtra("pkg", packageName)
            .putExtra("userId", userId)
}
