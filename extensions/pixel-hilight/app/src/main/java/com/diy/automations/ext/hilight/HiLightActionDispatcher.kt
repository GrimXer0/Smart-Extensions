package com.diy.automations.ext.hilight

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import org.json.JSONObject

/**
 * Action & diagnostics dispatcher for Smart Extension API v1 (`pixel-hilight`).
 */
object HiLightActionDispatcher {
    data class DispatchResult(
        val ok: Boolean,
        val message: String,
        val diagnostics: String? = null,
        val variables: Bundle = Bundle(),
    )

    fun dispatch(context: Context, actionId: String, paramsJson: String): DispatchResult {
        val params = parseParamsJson(paramsJson)
        return when (actionId) {
            "__diagnostics" -> runDiagnostics(context)
            "authorize_shizuku" -> authorizeShizuku(context)
            "read_status" -> readStatus(context)
            "turn_off" -> turnOff(context, params)
            "set_solid" -> setSolid(context, params)
            "set_pattern" -> setPattern(context, params)
            "flash_alert" -> flashAlert(context, params)
            "set_progress" -> setProgress(context, params)
            "set_custom_leds" -> setCustomLeds(context, params)
            else -> DispatchResult(false, "Unknown Pixel HiLight action: $actionId")
        }
    }

    private fun setSolid(context: Context, params: Map<String, String>): DispatchResult {
        val color = HiLightRenderer.parseColor(params["color"], 0x4285F4)
        val brightness = parseIntParam(params["brightness"], 80, 1, 100)
        val durationMs = parseDurationMs(params["duration_sec"], 0.0)
        val priority = parseIntParam(params["priority"], 5, HiLightRenderer.MIN_PRIORITY, HiLightRenderer.MAX_PRIORITY)

        val cfg = HiLightConfig(
            pattern = "solid",
            primaryColor = color,
            palette = intArrayOf(color),
            brightness = brightness,
            durationMs = durationMs,
            priority = priority,
        )
        return pushConfig(context, cfg)
    }

    private fun setPattern(context: Context, params: Map<String, String>): DispatchResult {
        val rawPattern = params["pattern"]?.trim()?.lowercase().orEmpty().ifEmpty { "pulse" }
        val pattern = if (rawPattern in HiLightRenderer.SUPPORTED_PATTERNS) rawPattern else "pulse"
        val primary = HiLightRenderer.parseColor(params["color"], 0x4285F4)
        val secStr = params["secondary_color"]?.trim().orEmpty()
        val secondary = if (secStr.isNotEmpty()) HiLightRenderer.parseColor(secStr, primary) else null
        val brightness = parseIntParam(params["brightness"], 85, 1, 100)
        val speedMs = parseLongParam(params["speed_ms"], 1600L, HiLightRenderer.MIN_SPEED_MS, HiLightRenderer.MAX_SPEED_MS)
        val durationMs = parseDurationMs(params["duration_sec"], 10.0)
        val priority = parseIntParam(params["priority"], 5, HiLightRenderer.MIN_PRIORITY, HiLightRenderer.MAX_PRIORITY)

        val palette = if (secondary != null) intArrayOf(primary, secondary) else intArrayOf(primary)
        val cfg = HiLightConfig(
            pattern = pattern,
            primaryColor = primary,
            secondaryColor = secondary,
            palette = palette,
            brightness = brightness,
            speedMs = speedMs,
            durationMs = durationMs,
            priority = priority,
        )
        return pushConfig(context, cfg)
    }

    private fun flashAlert(context: Context, params: Map<String, String>): DispatchResult {
        val color = HiLightRenderer.parseColor(params["color"], 0x00E5FF)
        val rawStyle = params["style"]?.trim()?.lowercase().orEmpty().ifEmpty { "pulse" }
        val pattern = when (rawStyle) {
            "flash", "pulse", "heartbeat", "comet", "rainbow" -> rawStyle
            else -> "pulse"
        }
        val count = parseIntParam(params["count"], 3, 1, 20)
        val brightness = parseIntParam(params["brightness"], 100, 1, 100)
        val speedMs = parseLongParam(params["speed_ms"], 650L, HiLightRenderer.MIN_SPEED_MS, 5_000L)
        val durationMs = (count.toLong() * speedMs).coerceIn(250L, 120_000L)

        val cfg = HiLightConfig(
            pattern = pattern,
            primaryColor = color,
            palette = intArrayOf(color),
            brightness = brightness,
            speedMs = speedMs,
            durationMs = durationMs,
            priority = 8,
        )
        return pushConfig(context, cfg)
    }

    private fun setProgress(context: Context, params: Map<String, String>): DispatchResult {
        val percent = params["percent"]?.trim()?.toDoubleOrNull()?.coerceIn(0.0, 100.0) ?: 50.0
        val rawColor = params["color"]?.trim().orEmpty().ifEmpty { "auto" }
        val autoColor = rawColor.equals("auto", ignoreCase = true)
        val fillColor = if (autoColor) HiLightRenderer.autoGaugeColor(percent) else HiLightRenderer.parseColor(rawColor, 0x34A853)
        val bgColor = HiLightRenderer.parseColor(params["background_color"], 0x000000)
        val brightness = parseIntParam(params["brightness"], 80, 1, 100)
        val pulseTip = !params["pulse_tip"].equals("false", ignoreCase = true)
        val durationMs = parseDurationMs(params["duration_sec"], 0.0)

        val cfg = HiLightConfig(
            pattern = "progress",
            primaryColor = fillColor,
            palette = intArrayOf(fillColor),
            brightness = brightness,
            speedMs = 1400L,
            durationMs = durationMs,
            priority = 5,
            percent = percent,
            autoColor = autoColor,
            backgroundColor = bgColor,
            pulseTip = pulseTip,
        )
        return pushConfig(context, cfg)
    }

    private fun setCustomLeds(context: Context, params: Map<String, String>): DispatchResult {
        val palette = HiLightRenderer.parseColorList(params["colors"], 0x4285F4)
        val brightness = parseIntParam(params["brightness"], 80, 1, 100)
        val rotateMs = parseLongParam(params["rotate_ms"], 0L, 0L, HiLightRenderer.MAX_SPEED_MS)
        val durationMs = parseDurationMs(params["duration_sec"], 0.0)

        val cfg = HiLightConfig(
            pattern = "custom",
            primaryColor = palette[0],
            palette = palette,
            brightness = brightness,
            durationMs = durationMs,
            priority = 5,
            rotateMs = rotateMs,
        )
        return pushConfig(context, cfg)
    }

    private fun pushConfig(context: Context, cfg: HiLightConfig): DispatchResult {
        val svc = ShizukuBridgeClient.getOrBind(context).getOrElse { err ->
            return DispatchResult(false, err.message ?: "Shizuku connection failed")
        }
        return try {
            val raw = svc.applyConfig(cfg.toJsonString())
            val obj = JSONObject(raw)
            val ok = obj.optBoolean("ok", false)
            val msg = obj.optString("message", if (ok) "Applied HiLight" else "Failed to apply HiLight")
            val vars = extractVariables(obj.optJSONObject("status"))
            DispatchResult(ok = ok, message = msg, variables = vars)
        } catch (t: Throwable) {
            DispatchResult(false, "HiLight daemon error: ${t.message ?: t::class.java.simpleName}")
        }
    }

    private fun turnOff(context: Context, params: Map<String, String>): DispatchResult {
        val forceClear = params["force_clear"].equals("true", ignoreCase = true)
        val svc = ShizukuBridgeClient.getOrBind(context).getOrElse { err ->
            return DispatchResult(false, err.message ?: "Shizuku connection failed")
        }
        return try {
            val raw = svc.turnOff(forceClear)
            val obj = JSONObject(raw)
            val ok = obj.optBoolean("ok", true)
            val msg = obj.optString("message", "HiLight turned off")
            val vars = extractVariables(obj.optJSONObject("status"))
            DispatchResult(ok = ok, message = msg, variables = vars)
        } catch (t: Throwable) {
            DispatchResult(false, "HiLight turn-off failed: ${t.message ?: t::class.java.simpleName}")
        }
    }

    private fun readStatus(context: Context): DispatchResult {
        val svc = ShizukuBridgeClient.getOrBind(context).getOrElse { err ->
            return DispatchResult(false, err.message ?: "Shizuku connection failed")
        }
        return try {
            val status = JSONObject(svc.getStatusJson())
            val vars = extractVariables(status)
            val active = status.optBoolean("active", false)
            val leds = status.optInt("ledCount", 0)
            val pattern = status.optString("pattern", "off")
            DispatchResult(
                ok = true,
                message = "HiLight: ${if (active) pattern else "off"} ($leds LEDs)",
                variables = vars,
            )
        } catch (t: Throwable) {
            DispatchResult(false, "Failed to read HiLight status: ${t.message ?: t::class.java.simpleName}")
        }
    }

    private fun authorizeShizuku(context: Context): DispatchResult =
        when (ShizukuBridgeClient.inspectState(context)) {
            ShizukuBridgeClient.ShizukuState.NOT_INSTALLED ->
                DispatchResult(false, "Shizuku is not installed on this device.")
            ShizukuBridgeClient.ShizukuState.NOT_RUNNING ->
                DispatchResult(false, "Shizuku is not running. Start Shizuku first, then try again.")
            ShizukuBridgeClient.ShizukuState.READY ->
                DispatchResult(true, "Shizuku permission is already granted for Pixel HiLight.")
            ShizukuBridgeClient.ShizukuState.NEEDS_PERMISSION -> {
                val launched = runCatching {
                    val intent = Intent(context, PermissionGrantActivity::class.java).apply {
                        putExtra("request_shizuku", true)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        val opts = ActivityOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
                        context.startActivity(intent, opts)
                    } else {
                        context.startActivity(intent)
                    }
                    true
                }.getOrDefault(false)
                if (launched) {
                    DispatchResult(true, "Opened Shizuku permission dialog for Pixel HiLight.")
                } else {
                    DispatchResult(
                        false,
                        "Could not open Shizuku dialog from background. Approve 'Smart · Pixel HiLight' inside the Shizuku app.",
                    )
                }
            }
        }

    private fun runDiagnostics(context: Context): DispatchResult {
        val sb = StringBuilder()
        sb.appendLine("Plugin: Smart · Pixel HiLight v${BuildConfig.VERSION_NAME} (API v1)")
        sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})")

        val shizukuState = ShizukuBridgeClient.inspectState(context)
        val shizukuVer = ShizukuBridgeClient.getShizukuVersion()
        sb.appendLine(
            "Shizuku: ${shizukuState.name}" +
                if (shizukuVer >= 0) " (v$shizukuVer)" else "",
        )

        if (shizukuState != ShizukuBridgeClient.ShizukuState.READY) {
            val hint = when (shizukuState) {
                ShizukuBridgeClient.ShizukuState.NOT_INSTALLED ->
                    "Install Shizuku and start it via Wireless Debugging or ADB."
                ShizukuBridgeClient.ShizukuState.NOT_RUNNING ->
                    "Open Shizuku and start the service via Wireless Debugging or ADB."
                ShizukuBridgeClient.ShizukuState.NEEDS_PERMISSION ->
                    "Tap Activate, run the 'Pixel HiLight: Authorize Shizuku' action, or enable 'Smart · Pixel HiLight' in Shizuku → Authorized applications."
                ShizukuBridgeClient.ShizukuState.READY -> ""
            }
            sb.appendLine("Action needed: $hint")
            return DispatchResult(
                ok = false,
                message = "Shizuku not ready (${shizukuState.name})",
                diagnostics = sb.toString().trim(),
            )
        }

        val svc = ShizukuBridgeClient.getOrBind(context).getOrElse { err ->
            sb.appendLine("Daemon: FAILED (${err.message})")
            return DispatchResult(
                ok = false,
                message = err.message ?: "Failed to bind Shizuku daemon",
                diagnostics = sb.toString().trim(),
            )
        }

        return try {
            val status = JSONObject(svc.getStatusJson())
            val uid = status.optInt("uid", -1)
            val pid = status.optInt("pid", -1)
            val ledCount = status.optInt("ledCount", 0)
            val minPeriod = status.optLong("minUpdatePeriodMs", 0L)
            val active = status.optBoolean("active", false)
            val sessionOpen = status.optBoolean("sessionOpen", false)
            val pattern = status.optString("pattern", "off")
            val clearStatus = status.optString("lastClearStatus", "idle")
            val lastErr = status.optString("lastError", "")

            sb.appendLine("Daemon: connected (pid=$pid, uid=$uid)")
            sb.appendLine("HiLight LEDs: $ledCount application light(s), minUpdatePeriod=${minPeriod}ms")
            sb.appendLine("State: ${if (active) "ACTIVE ($pattern)" else "IDLE"}, sessionOpen=$sessionOpen, lastClear=$clearStatus")
            val lights = status.optJSONArray("lights")
            if (lights != null && lights.length() > 0) {
                for (i in 0 until lights.length()) {
                    sb.appendLine("  LED[$i]: ${lights.optString(i)}")
                }
            }
            if (lastErr.isNotBlank()) {
                sb.appendLine("Last error: $lastErr")
            }

            val vars = extractVariables(status)
            if (ledCount > 0) {
                DispatchResult(
                    ok = true,
                    message = "Ready: $ledCount HiLight LEDs via Shizuku (uid=$uid)",
                    diagnostics = sb.toString().trim(),
                    variables = vars,
                )
            } else {
                sb.appendLine("Note: This device did not expose any LIGHT_TYPE_APPLICATION rear LEDs.")
                DispatchResult(
                    ok = false,
                    message = "Shizuku connected (uid=$uid), but 0 HiLight LEDs were found on this device.",
                    diagnostics = sb.toString().trim(),
                    variables = vars,
                )
            }
        } catch (t: Throwable) {
            sb.appendLine("Status read error: ${t.message ?: t::class.java.simpleName}")
            DispatchResult(
                ok = false,
                message = "HiLight diagnostics failed",
                diagnostics = sb.toString().trim(),
            )
        }
    }

    internal fun extractVariables(status: JSONObject?): Bundle {
        val b = Bundle()
        if (status == null) return b
        b.putString("hilight_active", status.optBoolean("active", false).toString())
        b.putString("hilight_led_count", status.optInt("ledCount", 0).toString())
        b.putString("hilight_pattern", status.optString("pattern", "off"))
        b.putString("hilight_color", status.optString("color", "#000000"))
        b.putString("hilight_brightness", status.optInt("brightness", 0).toString())
        return b
    }

    internal fun parseParamsJson(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val map = LinkedHashMap<String, String>()
            val it = obj.keys()
            while (it.hasNext()) {
                val k = it.next()
                map[k] = obj.optString(k, "")
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun parseIntParam(raw: String?, default: Int, minVal: Int, maxVal: Int): Int =
        raw?.trim()?.toDoubleOrNull()?.toInt()?.coerceIn(minVal, maxVal) ?: default

    private fun parseLongParam(raw: String?, default: Long, minVal: Long, maxVal: Long): Long =
        raw?.trim()?.toDoubleOrNull()?.toLong()?.coerceIn(minVal, maxVal) ?: default

    private fun parseDurationMs(rawSec: String?, defaultSec: Double): Long {
        val sec = rawSec?.trim()?.toDoubleOrNull() ?: defaultSec
        if (sec <= 0.0) return 0L
        return (sec * 1000.0).toLong().coerceIn(200L, HiLightRenderer.MAX_DURATION_MS)
    }
}
