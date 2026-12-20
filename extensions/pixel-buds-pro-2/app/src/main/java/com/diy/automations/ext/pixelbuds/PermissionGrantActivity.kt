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
 * over Smart without Shizuku/Root. Finishes immediately once the system dialog resolves.
 */
class PermissionGrantActivity : Activity() {
    private var requestedAtMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // When invoked purely to clear Android 15+ FLAG_STOPPED, finish silently on the first frame
        if (intent?.getBooleanExtra("wake_only", false) == true) {
            setResult(RESULT_OK)
            finishSilently()
            return
        }

        val requested = intent?.getStringArrayExtra("permissions")
            ?.filter { it.isNotBlank() }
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
            finish()
            return
        }

        // If Android auto-denied instantly ("Don't ask again"), open App Info so the user can toggle it
        val elapsed = System.currentTimeMillis() - requestedAtMs
        val canAskAgain = permissions.any { shouldShowRequestPermissionRationale(it) }
        if (!canAskAgain && elapsed < 350L) {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
                )
            }
        }
        setResult(RESULT_CANCELED)
        finish()
    }

    private fun defaultRequiredPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            emptyList()
        }

    companion object {
        private const val REQ_CODE = 4041
    }
}
