package com.diy.automations.ext.hilight

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Manifest discovery anchor for Smart Extension API v1 (`smart.extension.manifest` meta-data).
 *
 * All execution happens exclusively through [HiLightExtensionProvider] (kernel-authenticated
 * Binder IPC + `SIGNATURE_MATCH`), avoiding replayable broadcast tokens.
 */
class HiLightExtensionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        // Intentionally no-op: execution is strictly served by signature-verified HiLightExtensionProvider.
    }
}
