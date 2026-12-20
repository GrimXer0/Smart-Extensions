package com.diy.automations.ext.pixelbuds

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PixelBudsExtensionReceiver : BroadcastReceiver() {
    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val gson = Gson()
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != "com.diy.automations.extension.ACTION_EXECUTE") return
        val actionId = intent.getStringExtra("action_id").orEmpty()
        val paramsJson = intent.getStringExtra("params_json").orEmpty()
        val pending = goAsync()

        scope.launch {
            try {
                val params: Map<String, String> = runCatching {
                    val t = object : TypeToken<Map<String, String>>() {}.type
                    gson.fromJson<Map<String, String>>(paramsJson, t).orEmpty()
                }.getOrDefault(emptyMap())

                val varsBundle = Bundle()
                when (actionId) {
                    "set_anc" -> {
                        val modeStr = params["mode"] ?: "ANC"
                        val ancVal = when (modeStr.lowercase()) {
                            "off" -> 1
                            "anc", "active", "noise cancellation" -> 2
                            "transparency", "aware" -> 3
                            "adaptive" -> 4
                            else -> 2
                        }
                        MaestroProtocol.writeSetting(context, MaestroProtocol.buildWriteVarintSetting(13, ancVal))
                        varsBundle.putString("buds_anc_mode", modeStr)
                    }

                    "conversation_detection" -> {
                        val enabled = params["enabled"].equals("true", ignoreCase = true)
                        MaestroProtocol.writeSetting(context, MaestroProtocol.buildWriteBoolSetting(22, enabled))
                    }

                    "in_ear_detection" -> {
                        val enabled = params["enabled"].equals("true", ignoreCase = true)
                        MaestroProtocol.writeSetting(context, MaestroProtocol.buildWriteBoolSetting(2, enabled))
                    }

                    "multipoint" -> {
                        val enabled = params["enabled"].equals("true", ignoreCase = true)
                        MaestroProtocol.writeSetting(context, MaestroProtocol.buildWriteBoolSetting(11, enabled))
                    }

                    "touch_controls" -> {
                        val enabled = params["enabled"].equals("true", ignoreCase = true)
                        MaestroProtocol.writeSetting(context, MaestroProtocol.buildWriteBoolSetting(4, enabled))
                    }

                    "volume_eq" -> {
                        val enabled = params["enabled"].equals("true", ignoreCase = true)
                        MaestroProtocol.writeSetting(context, MaestroProtocol.buildWriteBoolSetting(15, enabled))
                    }

                    "mono_audio" -> {
                        val enabled = params["enabled"].equals("true", ignoreCase = true)
                        MaestroProtocol.writeSetting(context, MaestroProtocol.buildWriteBoolSetting(19, enabled))
                    }

                    "set_eq_preset" -> {
                        val preset = params["preset"] ?: "Balanced"
                        MaestroProtocol.writeSetting(context, MaestroProtocol.buildWriteEqPreset(preset))
                    }

                    "read_status" -> {
                        val status = MaestroProtocol.readBatteryAndAnc(context)
                        if (status.leftBattery >= 0) varsBundle.putString("buds_left_battery", status.leftBattery.toString())
                        if (status.rightBattery >= 0) varsBundle.putString("buds_right_battery", status.rightBattery.toString())
                        if (status.caseBattery >= 0) varsBundle.putString("buds_case_battery", status.caseBattery.toString())
                        varsBundle.putString("buds_anc_mode", status.ancMode)
                    }

                    else -> error("Unknown Pixel Buds action: $actionId")
                }

                val extras = Bundle().apply { putBundle("variables", varsBundle) }
                pending.setResult(Activity.RESULT_OK, "OK", extras)
            } catch (e: Exception) {
                pending.setResult(Activity.RESULT_CANCELED, e.message ?: "Pixel Buds command failed", null)
            } finally {
                runCatching { pending.finish() }
            }
        }
    }
}
