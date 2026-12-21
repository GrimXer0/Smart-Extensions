package com.diy.automations.ext.pixelbuds

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Manifest discovery anchor for Smart Extension API v1 (`smart.extension.manifest` meta-data).
 *
 * All execution happens exclusively through [PixelBudsExtensionProvider] (kernel-authenticated
 * Binder IPC + `SIGNATURE_MATCH`), avoiding replayable broadcast tokens and Android's 10-second
 * `BroadcastReceiver.goAsync()` timeout.
 */
class PixelBudsExtensionReceiver : BroadcastReceiver() {
    companion object {
        internal fun parseParamsJson(raw: String): Map<String, String> =
            PixelBudsActionDispatcher.parseParamsJson(raw)
    }

    override fun onReceive(context: Context, intent: Intent?) {
        // Intentionally no-op: execution is strictly served by signature-verified PixelBudsExtensionProvider.
    }
}
