package com.diy.automations.ext.pixelbuds

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Manifest discovery anchor and fallback broadcast receiver for Smart Extension API v1.
 * Primary execution uses [PixelBudsExtensionProvider] (Binder IPC) to avoid Android 14/15
 * BroadcastReceiver 10-second `goAsync()` limits during Bluetooth RFCOMM handshakes.
 */
class PixelBudsExtensionReceiver : BroadcastReceiver() {
    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        internal fun parseParamsJson(raw: String): Map<String, String> =
            PixelBudsActionDispatcher.parseParamsJson(raw)
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != "com.diy.automations.extension.ACTION_EXECUTE") return
        // Verify kernel-authenticated caller token issued by Smart (com.diy.automations)
        @Suppress("DEPRECATION")
        val callerToken = intent.getParcelableExtra<PendingIntent>("caller_token")
        if (callerToken?.creatorPackage != "com.diy.automations") {
            return
        }
        val actionId = intent.getStringExtra("action_id").orEmpty()
        val paramsJson = intent.getStringExtra("params_json").orEmpty()
        val pending = goAsync()

        scope.launch {
            try {
                val res = PixelBudsActionDispatcher.dispatch(context.applicationContext, actionId, paramsJson)
                val extras = Bundle().apply {
                    if (!res.diagnostics.isNullOrBlank()) putString("diagnostics", res.diagnostics)
                    if (!res.variables.isEmpty) putBundle("variables", res.variables)
                }
                pending.setResult(
                    if (res.ok) Activity.RESULT_OK else Activity.RESULT_CANCELED,
                    res.message,
                    extras,
                )
            } catch (e: Exception) {
                pending.setResult(Activity.RESULT_CANCELED, e.message ?: "Pixel Buds command failed", null)
            } finally {
                runCatching { pending.finish() }
            }
        }
    }
}
