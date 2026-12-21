package com.diy.automations.ext.pixelbuds

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings

/**
 * Headless, translucent activity with no UI and no launcher icon.
 * Launched by Smart only when the user needs to grant Android runtime permissions directly
 * over Smart without Shizuku/Root, or silently clear Android 15+ `FLAG_STOPPED` (`wake_only`).
 */
class PermissionGrantActivity : Activity() {
    private var requestedAtMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // On Android 14+, verify the launching app is official signature-matched Smart
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val launcherPkg = launchedFromPackage
            if (launcherPkg != SMART_HOST_PACKAGE ||
                packageManager.checkSignatures(packageName, SMART_HOST_PACKAGE) != PackageManager.SIGNATURE_MATCH
            ) {
                setResult(RESULT_CANCELED)
                finishSilently()
                return
            }
        }

        // When invoked purely to clear Android 15+ FLAG_STOPPED, finish silently on the first frame
        if (intent?.getBooleanExtra("wake_only", false) == true) {
            setResult(RESULT_OK)
            finishSilently()
            return
        }

        val allowed = defaultRequiredPermissions().toSet()
        val requested = intent?.getStringArrayExtra("permissions")
            ?.filter { it in allowed }
            ?.distinct()
            ?.ifEmpty { null }
            ?: defaultRequiredPermissions()

        val missing = requested.filter { perm ->
            checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isEmpty()) {
            setResult(RESULT_OK)
            finishSilently()
            return
        }

        if (savedInstanceState == null) {
            requestedAtMs = System.currentTimeMillis()
            requestPermissions(missing.toTypedArray(), REQ_CODE)
        }
    }

    private fun finishSilently() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val allGranted = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        if (allGranted) {
            setResult(RESULT_OK)
            finishSilently()
            return
        }

        // Only open App Info fallback if legitimate declared permissions were permanently auto-denied
        val allowed = defaultRequiredPermissions().toSet()
        val elapsed = System.currentTimeMillis() - requestedAtMs
        val validPermissions = permissions.filter { it in allowed }
        val canAskAgain = validPermissions.any { shouldShowRequestPermissionRationale(it) }
        if (validPermissions.isNotEmpty() && !canAskAgain && elapsed < 350L) {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
                )
            }
        }
        setResult(RESULT_CANCELED)
        finishSilently()
    }

    private fun defaultRequiredPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            emptyList()
        }

    companion object {
        private const val REQ_CODE = 4041
        private const val SMART_HOST_PACKAGE = "com.diy.automations"
    }
}
