package com.v2ray.ang

import android.app.Application
import android.content.Context
import androidx.work.Configuration
import androidx.work.WorkManager
import com.v2ray.ang.AppConfig.ANG_PACKAGE
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.AutoRealDelay
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.ui.mobile.compose.ThemeManager
import com.v2ray.ang.util.SilcoLog

class AngApplication : Application(), Configuration.Provider {
    companion object {
        lateinit var application: AngApplication
    }

    /**
     * Attaches the base context to the application.
     * @param base The base context.
     */
    override fun attachBaseContext(base: Context?) {
        // AppCompat reads the system locale from this context on Android 12 and earlier.
        super.attachBaseContext(base)
        application = this
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setDefaultProcessName("${ANG_PACKAGE}:bg")
            .build()

    /**
     * Initializes the application.
     */
    override fun onCreate() {
        super.onCreate()
        // :psiphon runs only the Psiphon tunnel; MMKV/WorkManager/theme
        // init there risks cross-process corruption and slow starts.
        if (try { getProcessName() } catch (e: Throwable) { "" }.endsWith(":psiphon")) {
            SilcoLog.init(this)
            return
        }

        MmkvManager.initialize(this)
        AutoRealDelay.init(this)

        // In-app log capture (ring buffer + file) in every process,
        // including the daemon that runs the core.
        SilcoLog.init(this)

        AppLocaleManager.initialize(this)

        // Ensure critical preference defaults are present in MMKV early
        SettingsManager.initApp(this)

        // Fast start on weak phones: WorkManager and one-time profile
        // scans are not needed for the first frame or for connecting.
        Thread {
            Thread.sleep(2_000)
            runCatching { WorkManager.getInstance(this) }
            runCatching { SettingsManager.initDeferred() }
        }.apply { isDaemon = true; name = "silcong-deferred-init" }.start()

        // Initialize theme state from MMKV
        ThemeManager.refresh()
    }
}
