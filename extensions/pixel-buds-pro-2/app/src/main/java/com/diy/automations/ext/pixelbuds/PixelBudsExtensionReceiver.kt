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
import org.json.JSONObject

class PixelBudsExtensionReceiver : BroadcastReceiver() {
    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** Parses flat JSON object into Map<String, String> without reflection (100% R8-safe). */
        internal fun parseParamsJson(raw: String): Map<String, String> {
            if (raw.isBlank()) return emptyMap()
            return runCatching {
                val obj = JSONObject(raw)
                val out = LinkedHashMap<String, String>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    out[k] = obj.optString(k, "")
                }
                out
            }.getOrDefault(emptyMap())
        }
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
                if (!MaestroProtocol.hasBluetoothPermission(context)) {
                    error("Bluetooth permission not granted. Open Smart → Add-ons → Installed to grant Nearby Devices permission.")
                }
                val params = parseParamsJson(paramsJson)
                val varsBundle = Bundle()

                when (actionId) {
                    "set_anc" -> {
                        val modeStr = params["mode"].orEmpty().ifBlank { "ANC" }
                        MaestroProtocol.setAncMode(context, modeStr)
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

                    "head_gestures" -> {
                        val enabled = params["enabled"].equals("true", ignoreCase = true)
                        MaestroProtocol.writeSetting(context, MaestroProtocol.buildWriteVarintSetting(29, if (enabled) 2 else 1))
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
                        val preset = params["preset"].orEmpty().ifBlank { "Balanced" }
                        MaestroProtocol.writeSetting(context, MaestroProtocol.buildWriteEqPreset(preset))
                    }

                    "read_status" -> {
                        val status = MaestroProtocol.readBatteryAndAnc(context)
                        if (status.leftBattery >= 0) varsBundle.putString("buds_left_battery", status.leftBattery.toString())
                        if (status.rightBattery >= 0) varsBundle.putString("buds_right_battery", status.rightBattery.toString())
                        if (status.caseBattery >= 0) varsBundle.putString("buds_case_battery", status.caseBattery.toString())
                        varsBundle.putString("buds_anc_mode", status.ancMode)
                    }

                    "__diagnostics" -> {
                        val trace = mutableListOf<String>()
                        val dev = runCatching { MaestroProtocol.inspectPairedBuds(context) }.getOrNull()
                        val official = MaestroProtocol.isOfficialPixelBudsAppInstalled(context)
                        val header = buildString {
                            appendLine("Device: ${dev?.name ?: "Not found"} (${dev?.address ?: "—"})")
                            if (dev != null) {
                                appendLine("Maestro UUID: ${if (dev.hasMaestroUuid) "Yes" else "No"} · Fast Pair UUID: ${if (dev.hasFastPairUuid) "Yes" else "No"}")
                            }
                            appendLine("Official Pixel Buds app installed: ${if (official) "Yes" else "No"}")
                        }
                        val testMode = params["test_anc"].orEmpty().trim()
                        val resultText = if (testMode.isNotEmpty()) {
                            runCatching {
                                val transport = MaestroProtocol.setAncMode(context, testMode, trace)
                                "SUCCESS: Set ANC to $testMode via $transport"
                            }.getOrElse { "FAILED: ${it.message}" }
                        } else {
                            runCatching {
                                val s = MaestroProtocol.readBatteryAndAnc(context, trace)
                                "SUCCESS (${s.transport}${if (s.channelId >= 0) ", ch=${s.channelId}" else ""})\n" +
                                    "Firmware: ${s.firmware.ifBlank { "—" }}\n" +
                                    "ANC: ${s.ancMode}\n" +
                                    "Left: ${s.leftBattery}% · Right: ${s.rightBattery}% · Case: ${s.caseBattery}%"
                            }.getOrElse { "FAILED: ${it.message}" }
                        }
                        val fullReport = buildString {
                            append(header)
                            appendLine()
                            appendLine(resultText)
                            if (trace.isNotEmpty()) {
                                appendLine()
                                appendLine("--- Trace ---")
                                append(trace.joinToString("\n"))
                            }
                        }
                        val extras = Bundle().apply { putString("diagnostics", fullReport) }
                        pending.setResult(Activity.RESULT_OK, fullReport, extras)
                        return@launch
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
