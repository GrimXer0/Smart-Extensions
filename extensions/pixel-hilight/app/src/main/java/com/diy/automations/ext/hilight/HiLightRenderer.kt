package com.diy.automations.ext.hilight

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure-Kotlin configuration & animation renderer for Pixel HiLight rear LED arrays.
 * Contains zero Android framework dependencies so every pattern and color path is JVM-testable.
 */
data class HiLightConfig(
    val pattern: String = "solid",
    val primaryColor: Int = 0x4285F4,
    val secondaryColor: Int? = null,
    val palette: IntArray = intArrayOf(0x4285F4),
    val brightness: Int = 80,
    val speedMs: Long = 1600L,
    val durationMs: Long = 0L,
    val priority: Int = 5,
    val percent: Double = 50.0,
    val autoColor: Boolean = false,
    val backgroundColor: Int = 0x000000,
    val pulseTip: Boolean = true,
    val rotateMs: Long = 0L,
) {
    fun toJsonString(): String =
        JSONObject().apply {
            put("pattern", pattern)
            put("primaryColor", HiLightRenderer.formatHex(primaryColor))
            if (secondaryColor != null) {
                put("secondaryColor", HiLightRenderer.formatHex(secondaryColor))
            }
            put(
                "palette",
                JSONArray().apply {
                    palette.forEach { put(HiLightRenderer.formatHex(it)) }
                },
            )
            put("brightness", brightness)
            put("speedMs", speedMs)
            put("durationMs", durationMs)
            put("priority", priority)
            put("percent", percent)
            put("autoColor", autoColor)
            put("backgroundColor", HiLightRenderer.formatHex(backgroundColor))
            put("pulseTip", pulseTip)
            put("rotateMs", rotateMs)
        }.toString()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HiLightConfig) return false
        return pattern == other.pattern &&
            primaryColor == other.primaryColor &&
            secondaryColor == other.secondaryColor &&
            palette.contentEquals(other.palette) &&
            brightness == other.brightness &&
            speedMs == other.speedMs &&
            durationMs == other.durationMs &&
            priority == other.priority &&
            percent == other.percent &&
            autoColor == other.autoColor &&
            backgroundColor == other.backgroundColor &&
            pulseTip == other.pulseTip &&
            rotateMs == other.rotateMs
    }

    override fun hashCode(): Int {
        var result = pattern.hashCode()
        result = 31 * result + primaryColor
        result = 31 * result + (secondaryColor ?: 0)
        result = 31 * result + palette.contentHashCode()
        result = 31 * result + brightness
        result = 31 * result + speedMs.hashCode()
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + priority
        result = 31 * result + percent.hashCode()
        result = 31 * result + autoColor.hashCode()
        result = 31 * result + backgroundColor
        result = 31 * result + pulseTip.hashCode()
        result = 31 * result + rotateMs.hashCode()
        return result
    }
}

object HiLightRenderer {
    const val MIN_SPEED_MS = 150L
    const val MAX_SPEED_MS = 15_000L
    const val MAX_DURATION_MS = 86_400_000L
    const val MIN_PRIORITY = -10
    const val MAX_PRIORITY = 10
    const val MAX_PALETTE_COLORS = 32

    private val NAMED_COLORS = mapOf(
        "red" to 0xFF3B30,
        "crimson" to 0xDC143C,
        "coral" to 0xFF6F61,
        "orange" to 0xFF9500,
        "amber" to 0xFFBF00,
        "gold" to 0xFFD700,
        "yellow" to 0xFBBC05,
        "lime" to 0xAEEA00,
        "green" to 0x34A853,
        "mint" to 0x00E676,
        "teal" to 0x00BFA5,
        "cyan" to 0x00E5FF,
        "aqua" to 0x00FFFF,
        "sky" to 0x38BDF8,
        "blue" to 0x4285F4,
        "google" to 0x4285F4,
        "pixel" to 0x4285F4,
        "indigo" to 0x5C6BC0,
        "purple" to 0x9C27B0,
        "violet" to 0x7C4DFF,
        "magenta" to 0xFF00FF,
        "pink" to 0xFF4081,
        "white" to 0xFFFFFF,
        "warm" to 0xFFE4B5,
        "warmwhite" to 0xFFE4B5,
        "coolwhite" to 0xE0F2FE,
        "black" to 0x000000,
        "off" to 0x000000,
    )

    val SUPPORTED_PATTERNS = setOf(
        "solid",
        "pulse",
        "breathe",
        "flash",
        "rainbow",
        "comet",
        "wave",
        "heartbeat",
        "strobe",
        "bounce",
        "radar",
        "converge",
        "police",
        "gradient",
        "twinkle",
        "progress",
        "custom",
    )

    fun parseColor(raw: String?, fallback: Int = 0x4285F4): Int {
        val cleaned = raw?.trim().orEmpty()
        if (cleaned.isEmpty()) return fallback and 0x00FFFFFF
        val key = cleaned.lowercase().replace(" ", "").replace("_", "").replace("-", "")
        NAMED_COLORS[key]?.let { return it }

        val hex = cleaned.removePrefix("#").removePrefix("0x").removePrefix("0X")
        return when (hex.length) {
            3 -> {
                val r = hex[0].digitToIntOrNull(16) ?: return fallback and 0x00FFFFFF
                val g = hex[1].digitToIntOrNull(16) ?: return fallback and 0x00FFFFFF
                val b = hex[2].digitToIntOrNull(16) ?: return fallback and 0x00FFFFFF
                ((r * 17) shl 16) or ((g * 17) shl 8) or (b * 17)
            }
            6 -> hex.toIntOrNull(16)?.and(0x00FFFFFF) ?: (fallback and 0x00FFFFFF)
            8 -> hex.toLongOrNull(16)?.toInt()?.and(0x00FFFFFF) ?: (fallback and 0x00FFFFFF)
            else -> fallback and 0x00FFFFFF
        }
    }

    fun parseColorList(raw: String?, fallback: Int = 0x4285F4): IntArray {
        val parts = raw.orEmpty()
            .split(',', ';', ' ')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(MAX_PALETTE_COLORS)
        if (parts.isEmpty()) return intArrayOf(fallback and 0x00FFFFFF)
        return IntArray(parts.size) { i -> parseColor(parts[i], fallback) }
    }

    fun formatHex(rgb: Int): String = String.format("#%06X", rgb and 0x00FFFFFF)

    fun fromJson(rawJson: String): HiLightConfig {
        val obj = JSONObject(rawJson)
        val rawPattern = obj.optString("pattern", "solid").trim().lowercase()
        val pattern = if (rawPattern in SUPPORTED_PATTERNS) rawPattern else "solid"
        val primary = parseColor(obj.optString("primaryColor", "#4285F4"), 0x4285F4)
        val secRaw = obj.optString("secondaryColor", "").trim()
        val secondary = if (secRaw.isNotEmpty()) parseColor(secRaw, primary) else null

        val palJson = obj.optJSONArray("palette")
        val palette = if (palJson != null && palJson.length() > 0) {
            val count = min(palJson.length(), MAX_PALETTE_COLORS)
            IntArray(count) { idx -> parseColor(palJson.optString(idx, ""), primary) }
        } else if (secondary != null) {
            intArrayOf(primary, secondary)
        } else {
            intArrayOf(primary)
        }

        val brightness = obj.optInt("brightness", 80).coerceIn(1, 100)
        val speedMs = obj.optLong("speedMs", 1600L).coerceIn(MIN_SPEED_MS, MAX_SPEED_MS)
        val durationMs = obj.optLong("durationMs", 0L).coerceIn(0L, MAX_DURATION_MS)
        val priority = obj.optInt("priority", 5).coerceIn(MIN_PRIORITY, MAX_PRIORITY)
        val percent = obj.optDouble("percent", 50.0).let { if (it.isNaN()) 50.0 else it }.coerceIn(0.0, 100.0)
        val autoColor = obj.optBoolean("autoColor", false)
        val bgColor = parseColor(obj.optString("backgroundColor", "#000000"), 0x000000)
        val pulseTip = obj.optBoolean("pulseTip", true)
        val rotateMs = obj.optLong("rotateMs", 0L).coerceIn(0L, MAX_SPEED_MS)

        return HiLightConfig(
            pattern = pattern,
            primaryColor = primary,
            secondaryColor = secondary,
            palette = palette,
            brightness = brightness,
            speedMs = speedMs,
            durationMs = durationMs,
            priority = priority,
            percent = percent,
            autoColor = autoColor,
            backgroundColor = bgColor,
            pulseTip = pulseTip,
            rotateMs = rotateMs,
        )
    }

    /** True if the LED output never changes over time (so only 1 Binder write is needed). */
    fun isStatic(config: HiLightConfig): Boolean =
        when (config.pattern) {
            "solid", "gradient" -> true
            "custom" -> config.rotateMs < 50L
            "progress" -> !config.pulseTip || config.percent <= 0.0 || config.percent >= 100.0
            else -> false
        }

    /**
     * Renders one ARGB frame (`0xFFRRGGBB` when lit, `0x00000000` when dark) for [ledCount] LEDs.
     */
    fun renderFrame(config: HiLightConfig, ledCount: Int, elapsedMs: Long): IntArray {
        val n = ledCount.coerceIn(1, MAX_PALETTE_COLORS)
        val out = IntArray(n)
        val t = max(0L, elapsedMs)
        val speed = config.speedMs.coerceIn(MIN_SPEED_MS, MAX_SPEED_MS)
        val phase = (t % speed).toDouble() / speed.toDouble()
        val p1 = config.primaryColor and 0x00FFFFFF
        val p2 = (config.secondaryColor ?: p1) and 0x00FFFFFF
        val pal = if (config.palette.isNotEmpty()) config.palette else intArrayOf(p1)

        when (config.pattern) {
            "solid" -> {
                for (i in 0 until n) out[i] = p1
            }

            "gradient" -> {
                for (i in 0 until n) {
                    val f = if (n == 1) 0.0 else i.toDouble() / (n - 1).toDouble()
                    out[i] = lerpRgb(p1, p2, f)
                }
            }

            "pulse" -> {
                val k = 0.5 - 0.5 * cos(phase * 2.0 * PI)
                val eased = 0.06 + 0.94 * k
                for (i in 0 until n) {
                    val base = if (config.secondaryColor != null && n > 1) {
                        lerpRgb(p1, p2, i.toDouble() / (n - 1))
                    } else {
                        p1
                    }
                    out[i] = scaleRgb(base, eased)
                }
            }

            "breathe" -> {
                // Smooth asymmetric inhale/exhale curve
                val k = if (phase < 0.45) {
                    val u = phase / 0.45
                    0.5 - 0.5 * cos(u * PI)
                } else if (phase < 0.55) {
                    1.0
                } else {
                    val u = (phase - 0.55) / 0.45
                    0.5 + 0.5 * cos(u * PI)
                }
                val level = 0.04 + 0.96 * k.pow(1.4)
                for (i in 0 until n) out[i] = scaleRgb(p1, level)
            }

            "flash" -> {
                val on = phase < 0.5
                val c = if (on) p1 else 0x000000
                for (i in 0 until n) out[i] = c
            }

            "rainbow" -> {
                for (i in 0 until n) {
                    val hue = ((phase + i.toDouble() / n.toDouble()) % 1.0) * 360.0
                    out[i] = hsvToRgb(hue, 1.0, 1.0)
                }
            }

            "comet" -> {
                val head = phase * n
                for (i in 0 until n) {
                    var dist = head - i
                    if (dist < 0.0) dist += n
                    val tail = exp(-dist * 0.85)
                    val base = if (config.secondaryColor != null) {
                        lerpRgb(p1, p2, (dist / n).coerceIn(0.0, 1.0))
                    } else {
                        p1
                    }
                    out[i] = scaleRgb(base, tail)
                }
            }

            "wave" -> {
                for (i in 0 until n) {
                    val angle = (phase + i.toDouble() / n.toDouble()) * 2.0 * PI
                    val mix = 0.5 - 0.5 * cos(angle)
                    out[i] = if (config.secondaryColor != null) {
                        lerpRgb(p1, p2, mix)
                    } else {
                        scaleRgb(p1, 0.12 + 0.88 * mix)
                    }
                }
            }

            "heartbeat" -> {
                val k = when {
                    phase < 0.08 -> (phase / 0.08) * 0.8
                    phase < 0.24 -> 0.8 * exp(-(phase - 0.08) * 14.0)
                    phase < 0.30 -> (phase - 0.24) / 0.06
                    phase < 0.62 -> exp(-(phase - 0.30) * 8.5)
                    else -> 0.0
                }
                for (i in 0 until n) out[i] = scaleRgb(p1, k)
            }

            "strobe" -> {
                if (phase < 0.48) {
                    val sub = (phase / 0.48) * 3.0
                    val frac = sub - floor(sub)
                    if (frac < 0.5) {
                        for (i in 0 until n) out[i] = p1
                    }
                }
            }

            "bounce" -> {
                val pos = (if (phase < 0.5) phase * 2.0 else (1.0 - phase) * 2.0) * max(1, n - 1)
                for (i in 0 until n) {
                    val dist = abs(pos - i)
                    val k = max(0.0, 1.0 - dist / 1.6)
                    out[i] = scaleRgb(p1, k)
                }
            }

            "radar" -> {
                val head = phase * n
                for (i in 0 until n) {
                    var d = head - i
                    if (d < 0.0) d += n
                    out[i] = scaleRgb(p1, exp(-d * 0.55))
                }
            }

            "converge" -> {
                val travel = if (phase < 0.5) phase * 2.0 else (1.0 - phase) * 2.0
                val mid = (n - 1) / 2.0
                val leftPos = travel * mid
                val rightPos = (n - 1) - travel * mid
                val boost = if (travel > 0.85) ((travel - 0.85) / 0.15) * 0.3 else 0.0
                for (i in 0 until n) {
                    val k = max(max(0.0, 1.0 - abs(leftPos - i)), max(0.0, 1.0 - abs(rightPos - i))) + boost
                    out[i] = scaleRgb(p1, min(1.0, k))
                }
            }

            "police" -> {
                val half = max(1, n / 2)
                val firstColor = if (config.primaryColor != 0x4285F4) p1 else 0xFF1744
                val secondColor = config.secondaryColor ?: 0x2979FF
                val sub = (phase * 4.0)
                val flashOn = (sub - floor(sub)) < 0.55
                val leftActive = phase < 0.5
                for (i in 0 until n) {
                    val isLeft = i < half
                    out[i] = if (flashOn && isLeft == leftActive) {
                        if (isLeft) firstColor else secondColor
                    } else {
                        0x000000
                    }
                }
            }

            "twinkle" -> {
                for (i in 0 until n) {
                    val offset = ((i * 37 + 13) % 100) / 100.0
                    val p = (phase + offset) % 1.0
                    val sparkle = 0.15 + 0.85 * sin(p * PI).pow(2.5)
                    val base = pal[i % pal.size]
                    out[i] = scaleRgb(base, sparkle)
                }
            }

            "progress" -> {
                val fillRgb = if (config.autoColor) autoGaugeColor(config.percent) else p1
                val bgRgb = config.backgroundColor and 0x00FFFFFF
                val exact = (config.percent.coerceIn(0.0, 100.0) / 100.0) * n
                val fullLeds = floor(exact).toInt()
                val partial = exact - fullLeds
                val tipPulse = if (config.pulseTip && config.percent > 0.0 && config.percent < 100.0) {
                    0.45 + 0.55 * (0.5 - 0.5 * cos(phase * 2.0 * PI))
                } else {
                    1.0
                }
                for (i in 0 until n) {
                    out[i] = when {
                        i < fullLeds -> {
                            val isLeading = i == fullLeds - 1 && partial < 0.05 && config.pulseTip && fullLeds < n
                            if (isLeading) lerpRgb(bgRgb, fillRgb, tipPulse) else fillRgb
                        }
                        i == fullLeds && partial >= 0.05 -> {
                            lerpRgb(bgRgb, fillRgb, (partial * tipPulse).coerceIn(0.0, 1.0))
                        }
                        else -> bgRgb
                    }
                }
            }

            "custom" -> {
                val shift = if (config.rotateMs >= 50L) ((t / config.rotateMs) % n).toInt() else 0
                for (i in 0 until n) {
                    out[i] = pal[(i + shift) % pal.size]
                }
            }

            else -> {
                for (i in 0 until n) out[i] = p1
            }
        }

        val scale = perceptualBrightnessScale(config.brightness)
        for (i in 0 until n) {
            val rgb = scaleRgb(out[i], scale) and 0x00FFFFFF
            out[i] = if (rgb == 0) 0 else (0xFF000000.toInt() or rgb)
        }
        return out
    }

    /** Perceptual curve (gamma ~1.6) so brightness 1-100% feels linear to the human eye. */
    fun perceptualBrightnessScale(brightnessPercent: Int): Double {
        val clamped = brightnessPercent.coerceIn(0, 100)
        if (clamped == 0) return 0.0
        val linear = clamped / 100.0
        return linear.pow(1.6).coerceIn(0.02, 1.0)
    }

    fun autoGaugeColor(percent: Double): Int {
        val p = percent.coerceIn(0.0, 100.0)
        return when {
            p <= 50.0 -> lerpRgb(0xFF3B30, 0xFBBC05, p / 50.0)
            else -> lerpRgb(0xFBBC05, 0x34A853, (p - 50.0) / 50.0)
        }
    }

    fun scaleRgb(rgb: Int, factor: Double): Int {
        val f = factor.coerceIn(0.0, 1.0)
        val r = (((rgb shr 16) and 0xFF) * f).roundToInt().coerceIn(0, 255)
        val g = (((rgb shr 8) and 0xFF) * f).roundToInt().coerceIn(0, 255)
        val b = ((rgb and 0xFF) * f).roundToInt().coerceIn(0, 255)
        return (r shl 16) or (g shl 8) or b
    }

    fun lerpRgb(a: Int, b: Int, t: Double): Int {
        val f = t.coerceIn(0.0, 1.0)
        val ar = (a shr 16) and 0xFF
        val ag = (a shr 8) and 0xFF
        val ab = a and 0xFF
        val br = (b shr 16) and 0xFF
        val bg = (b shr 8) and 0xFF
        val bb = b and 0xFF
        val r = (ar + (br - ar) * f).roundToInt().coerceIn(0, 255)
        val g = (ag + (bg - ag) * f).roundToInt().coerceIn(0, 255)
        val bl = (ab + (bb - ab) * f).roundToInt().coerceIn(0, 255)
        return (r shl 16) or (g shl 8) or bl
    }

    fun hsvToRgb(hueDeg: Double, sat: Double, value: Double): Int {
        val h = ((hueDeg % 360.0) + 360.0) % 360.0
        val s = sat.coerceIn(0.0, 1.0)
        val v = value.coerceIn(0.0, 1.0)
        val c = v * s
        val x = c * (1.0 - abs((h / 60.0) % 2.0 - 1.0))
        val m = v - c
        val (rf, gf, bf) = when {
            h < 60.0 -> Triple(c, x, 0.0)
            h < 120.0 -> Triple(x, c, 0.0)
            h < 180.0 -> Triple(0.0, c, x)
            h < 240.0 -> Triple(0.0, x, c)
            h < 300.0 -> Triple(x, 0.0, c)
            else -> Triple(c, 0.0, x)
        }
        val r = ((rf + m) * 255.0).roundToInt().coerceIn(0, 255)
        val g = ((gf + m) * 255.0).roundToInt().coerceIn(0, 255)
        val b = ((bf + m) * 255.0).roundToInt().coerceIn(0, 255)
        return (r shl 16) or (g shl 8) or b
    }
}
