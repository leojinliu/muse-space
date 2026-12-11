package top.niunaijun.blackboxa.view.main

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.niunaijun.blackbox.BlackBoxCore

class ShortcutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overridePendingTransition(0, 0)

        val pkg = intent.getStringExtra("pkg")
        val userID = intent.getIntExtra("userId", 0)

        lifecycleScope.launch {
            if (!pkg.isNullOrBlank()) {
                withContext(Dispatchers.IO) {
                    BlackBoxCore.get().launchApk(pkg, userID)
                }
            }
            finish()
            overridePendingTransition(0, 0)
        }
    }
}
