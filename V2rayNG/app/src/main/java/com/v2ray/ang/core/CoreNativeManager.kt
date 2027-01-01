package com.v2ray.ang.core

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import go.Seq
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.util.concurrent.atomic.AtomicBoolean

/**
 * V2Ray Native Library Manager
 *
 * Thread-safe singleton wrapper for Libv2ray native methods.
 * Provides initialization protection and unified API for V2Ray core operations.
 */
object CoreNativeManager {
    private val initialized = AtomicBoolean(false)

    /**
     * Initialize V2Ray core environment.
     * This method is thread-safe and ensures initialization happens only once.
     * Subsequent calls will be ignored silently.
     *
     */
    /**
     * Returns false instead of throwing when the native core cannot load.
     * A missing libgojni.so surfaces as UnsatisfiedLinkError /
     * NoClassDefFoundError (Errors); rethrowing either crashed the daemon
     * and test processes ("keeps stopping", testing stuck forever).
     * Callers that need the core check the result / a null controller.
     */
    // Synchronized: probe threads may race the first init; later
    // callers wait for the real init instead of seeing the CAS flag
    // set early and probing before the env exists. Never call this
    // on a foreground-service main thread (5s FGS deadline).
    @Synchronized
    fun initCoreEnv(context: Context?): Boolean {
        if (!initialized.compareAndSet(false, true)) {
            LogUtil.d(AppConfig.TAG, "V2Ray core environment already initialized, skipping")
            return true
        }
        return try {
            Seq.setContext(context?.applicationContext)
            val assetPath = Utils.userAssetPath(context)
            val deviceId = Utils.getDeviceIdForXUDPBaseKey()
            Libv2ray.initCoreEnv(assetPath, deviceId)
            LogUtil.i(AppConfig.TAG, "V2Ray core environment initialized successfully")
            true
        } catch (t: Throwable) {
            LogUtil.e(AppConfig.TAG, "Failed to initialize V2Ray core environment", t)
            initialized.set(false)
            false
        }
    }

    fun reconcileBrowserDialer(dialerAddr: String) {
        try {
            Libv2ray.reconcileBrowserDialer(dialerAddr)
            LogUtil.i(AppConfig.TAG, "Browser dialer reconciled successfully with address: $dialerAddr")
        } catch (t: Throwable) {
            LogUtil.e(AppConfig.TAG, "Failed to reconcile browser dialer with address: $dialerAddr", t)
        }
    }


    /**
     * Get V2Ray core version.
     *
     * @return Version string of the V2Ray core
     */
    fun getLibVersion(): String {
        return try {
            Libv2ray.checkVersionX()
        } catch (t: Throwable) {
            LogUtil.e(AppConfig.TAG, "Failed to check V2Ray version", t)
            "Unknown"
        }
    }

    /**
     * Native delay timeout in seconds for the 2.4.10 core API
     * (0 = core default, 12s). Our settings value caps the whole
     * probe (warm retries included) at 45s by default, so passing
     * it straight through would make every dead config wait 45s
     * natively. Only a user choice below the core default is
     * forwarded; anything else keeps the core default.
     */
    internal fun nativeTimeoutSec(): Long {
        val configured = SettingsManager.getRealDelayTestTimeoutSeconds()
        return if (configured in 1 until 12) configured.toLong() else 0L
    }

    /**
     * Measure outbound connection delay.
     *
     * @param config The configuration JSON string
     * @param testUrl The URL to test against
     * @return Delay in milliseconds, or -1 if test failed
     */
    fun measureOutboundDelay(config: String, testUrl: String): Long {
        return try {
            Libv2ray.measureOutboundDelay(config, testUrl, nativeTimeoutSec())
        } catch (t: Throwable) {
            LogUtil.e(AppConfig.TAG, "Failed to measure outbound delay", t)
            -1L
        }
    }

    /**
     * Create a new core controller instance.
     *
     * @param handler The callback handler for core events
     * @return A new CoreController instance
     */
    /** Null when the native core library is missing/unloadable; never throws. */
    fun newCoreController(handler: CoreCallbackHandler): CoreController? {
        return try {
            Libv2ray.newCoreController(handler)
        } catch (t: Throwable) {
            LogUtil.e(AppConfig.TAG, "Failed to create core controller (native core unavailable)", t)
            null
        }
    }
}