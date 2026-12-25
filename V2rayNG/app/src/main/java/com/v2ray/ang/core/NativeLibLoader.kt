package com.v2ray.ang.core

import android.app.Application

/**
 * One Go runtime per process. CI patches go.Seq's static initializer to
 * call this instead of System.loadLibrary("gojni") directly: the
 * :psiphon process loads Psiphon's runtime (libpsiphon.so), every other
 * process loads Xray's (libgojni.so). Loading both runtimes in one
 * process crashed the app instantly on Psiphon connect (v1.0.3).
 */
object NativeLibLoader {
    @JvmStatic
    fun load(name: String) {
        val process = try { Application.getProcessName() } catch (e: Throwable) { "" }
        val lib = if (process.endsWith(":psiphon")) "psiphon" else name
        System.loadLibrary(lib)
    }
}
