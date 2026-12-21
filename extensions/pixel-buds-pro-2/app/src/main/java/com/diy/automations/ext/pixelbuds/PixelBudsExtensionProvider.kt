package com.diy.automations.ext.pixelbuds

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/**
 * Primary synchronous Binder IPC endpoint for Smart (`content://com.diy.automations.ext.pixelbuds.smart.extension`).
 *
 * Security:
 * - Verifies BOTH kernel-authenticated `callingPackage == "com.diy.automations"` AND cryptographic
 *   signing-certificate equality (`PackageManager.SIGNATURE_MATCH`) with this official plugin.
 */
class PixelBudsExtensionProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context?.applicationContext
            ?: return Bundle().apply {
                putBoolean("ok", false)
                putString("message", "Extension context unavailable")
            }
        val pm = ctx.packageManager
        if (callingPackage != SMART_HOST_PACKAGE ||
            pm.checkSignatures(ctx.packageName, SMART_HOST_PACKAGE) != PackageManager.SIGNATURE_MATCH
        ) {
            throw SecurityException("Unauthorized caller: $callingPackage")
        }

        return when (method) {
            "ping" -> Bundle().apply {
                putBoolean("ok", true)
                putString("message", "pong")
            }

            "execute" -> {
                val actionId = arg?.takeIf { it.isNotBlank() }
                    ?: extras?.getString("action_id").orEmpty()
                val paramsJson = extras?.getString("params_json").orEmpty()
                val res = PixelBudsActionDispatcher.dispatch(ctx, actionId, paramsJson)
                Bundle().apply {
                    putBoolean("ok", res.ok)
                    putString("message", res.message)
                    if (!res.diagnostics.isNullOrBlank()) {
                        putString("diagnostics", res.diagnostics)
                    }
                    if (!res.variables.isEmpty) {
                        putBundle("variables", res.variables)
                    }
                }
            }

            else -> Bundle().apply {
                putBoolean("ok", false)
                putString("message", "Unsupported method: $method")
            }
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private const val SMART_HOST_PACKAGE = "com.diy.automations"
    }
}
