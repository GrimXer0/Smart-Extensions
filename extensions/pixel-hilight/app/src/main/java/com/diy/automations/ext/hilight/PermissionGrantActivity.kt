package com.diy.automations.ext.hilight

import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import rikka.shizuku.Shizuku

/**
 * Headless, translucent activity with no UI and no launcher icon.
 *
 * Invoked by Smart on **Activate** (clears Android 15+ `FLAG_STOPPED`) or via the
 * **Authorize Shizuku** action. Whenever Shizuku is running and has not yet been granted to this
 * plugin, immediately opens Shizuku's native 1-tap permission prompt right over Smart.
 */
class PermissionGrantActivity : Activity() {
    private var listenerRegistered = false

    private val shizukuListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQ_SHIZUKU) {
            setResult(if (grantResult == PackageManager.PERMISSION_GRANTED) RESULT_OK else RESULT_CANCELED)
            finishSilently()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // On Android 14+, verify the launcher is either signature-matched Smart or this plugin itself
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val launcherPkg = launchedFromPackage
            val isSelf = launcherPkg == packageName
            val isOfficialSmart = launcherPkg == SMART_HOST_PACKAGE &&
                packageManager.checkSignatures(packageName, SMART_HOST_PACKAGE) == PackageManager.SIGNATURE_MATCH
            if (!isSelf && !isOfficialSmart) {
                setResult(RESULT_CANCELED)
                finishSilently()
                return
            }
        }

        // Request Shizuku access in 1 tap whenever Shizuku is alive and permission is missing
        if (ShizukuBridgeClient.isBinderAlive() && !ShizukuBridgeClient.hasPermission()) {
            if (savedInstanceState == null) {
                try {
                    Shizuku.addRequestPermissionResultListener(shizukuListener)
                    listenerRegistered = true
                    Shizuku.requestPermission(REQ_SHIZUKU)
                    return
                } catch (_: Throwable) {
                    unregisterListener()
                }
            } else {
                Shizuku.addRequestPermissionResultListener(shizukuListener)
                listenerRegistered = true
                return
            }
        }

        setResult(RESULT_OK)
        finishSilently()
    }

    override fun onDestroy() {
        unregisterListener()
        super.onDestroy()
    }

    private fun unregisterListener() {
        if (listenerRegistered) {
            runCatching { Shizuku.removeRequestPermissionResultListener(shizukuListener) }
            listenerRegistered = false
        }
    }

    private fun finishSilently() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        private const val REQ_SHIZUKU = 4077
        private const val SMART_HOST_PACKAGE = "com.diy.automations"
    }
}
