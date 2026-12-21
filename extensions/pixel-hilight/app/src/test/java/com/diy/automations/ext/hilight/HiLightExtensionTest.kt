package com.diy.automations.ext.hilight

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HiLightExtensionTest {

    @Test
    fun parseColorHandlesHexShortHexAndNames() {
        assertEquals(0x4285F4, HiLightRenderer.parseColor("#4285F4"))
        assertEquals(0xFF00AA, HiLightRenderer.parseColor("ff00aa"))
        assertEquals(0xFF00CC, HiLightRenderer.parseColor("#F0C"))
        assertEquals(0x112233, HiLightRenderer.parseColor("#AA112233"))
        assertEquals(0xFF3B30, HiLightRenderer.parseColor("red"))
        assertEquals(0x00E5FF, HiLightRenderer.parseColor("Cyan"))
        assertEquals(0xFFE4B5, HiLightRenderer.parseColor("warm white"))
        assertEquals(0x123456, HiLightRenderer.parseColor("not-a-color", 0x123456))
    }

    @Test
    fun configFromJsonClampsOutOfRangeBounds() {
        val raw = JSONObject().apply {
            put("pattern", "nonexistent")
            put("primaryColor", "cyan")
            put("brightness", 999)
            put("speedMs", 5)
            put("durationMs", 999_999_999L)
            put("priority", 99)
            put("percent", 150.0)
        }.toString()

        val cfg = HiLightRenderer.fromJson(raw)
        assertEquals("solid", cfg.pattern)
        assertEquals(0x00E5FF, cfg.primaryColor)
        assertEquals(100, cfg.brightness)
        assertEquals(HiLightRenderer.MIN_SPEED_MS, cfg.speedMs)
        assertEquals(HiLightRenderer.MAX_DURATION_MS, cfg.durationMs)
        assertEquals(HiLightRenderer.MAX_PRIORITY, cfg.priority)
        assertEquals(100.0, cfg.percent, 0.001)
    }

    @Test
    fun staticDetectionDistinguishesStaticAndAnimatedModes() {
        assertTrue(HiLightRenderer.isStatic(HiLightConfig(pattern = "solid")))
        assertTrue(HiLightRenderer.isStatic(HiLightConfig(pattern = "gradient")))
        assertTrue(HiLightRenderer.isStatic(HiLightConfig(pattern = "custom", rotateMs = 0L)))
        assertFalse(HiLightRenderer.isStatic(HiLightConfig(pattern = "custom", rotateMs = 300L)))
        assertTrue(HiLightRenderer.isStatic(HiLightConfig(pattern = "progress", percent = 50.0, pulseTip = false)))
        assertFalse(HiLightRenderer.isStatic(HiLightConfig(pattern = "progress", percent = 50.0, pulseTip = true)))
        assertTrue(HiLightRenderer.isStatic(HiLightConfig(pattern = "progress", percent = 100.0, pulseTip = true)))
        assertFalse(HiLightRenderer.isStatic(HiLightConfig(pattern = "pulse")))
        assertFalse(HiLightRenderer.isStatic(HiLightConfig(pattern = "rainbow")))
    }

    @Test
    fun allSupportedPatternsRenderValid8LedFrames() {
        for (pattern in HiLightRenderer.SUPPORTED_PATTERNS) {
            val cfg = HiLightConfig(
                pattern = pattern,
                primaryColor = 0x4285F4,
                secondaryColor = 0x34A853,
                palette = intArrayOf(0xEA4335, 0xFBBC05, 0x34A853, 0x4285F4),
                brightness = 90,
                speedMs = 1000L,
                percent = 62.5,
                rotateMs = 250L,
            )
            val frame0 = HiLightRenderer.renderFrame(cfg, 8, 0L)
            val frameMid = HiLightRenderer.renderFrame(cfg, 8, 350L)
            assertEquals("Pattern $pattern should emit 8 LEDs", 8, frame0.size)
            assertEquals("Pattern $pattern should emit 8 LEDs at mid-cycle", 8, frameMid.size)
            for (c in frame0 + frameMid) {
                val rgb = c and 0x00FFFFFF
                if (rgb == 0) {
                    assertEquals("Dark pixel must be canonical 0x00000000", 0, c)
                } else {
                    assertEquals("Lit pixel must have opaque alpha 0xFF", 0xFF000000.toInt(), c and 0xFF000000.toInt())
                }
            }
        }
    }

    @Test
    fun progressGaugeLightsProportionalLedsAndAutoColor() {
        val half = HiLightRenderer.renderFrame(
            HiLightConfig(
                pattern = "progress",
                primaryColor = 0x00FF00,
                brightness = 100,
                percent = 50.0,
                pulseTip = false,
            ),
            ledCount = 8,
            elapsedMs = 0L,
        )
        for (i in 0 until 4) assertEquals(0xFF00FF00.toInt(), half[i])
        for (i in 4 until 8) assertEquals(0, half[i])

        assertEquals(0xFF3B30, HiLightRenderer.autoGaugeColor(0.0))
        assertEquals(0xFBBC05, HiLightRenderer.autoGaugeColor(50.0))
        assertEquals(0x34A853, HiLightRenderer.autoGaugeColor(100.0))
    }

    @Test
    fun hardwareBackendPerformsDoubleBlackWriteClearBeforeClose() {
        val events = mutableListOf<String>()
        val fakeDriver = object : LightsDriver {
            override fun discoverApplicationLights() = LightsDriver.DiscoveredLights(
                ids = intArrayOf(10, 11, 12, 13, 14, 15, 16, 17),
                minUpdatePeriodMs = 40L,
                details = listOf("fake"),
            )

            override fun openSession(priority: Int): Boolean {
                events.add("open:$priority")
                return true
            }

            override fun setLightStates(ids: IntArray, colors: IntArray): Boolean {
                events.add("set:${String.format("0x%08X", colors[0])}")
                return true
            }

            override fun closeSession(): Boolean {
                events.add("close")
                return true
            }
        }

        val slept = mutableListOf<Long>()
        val backend = HiLightHardwareBackend(fakeDriver) { slept.add(it) }
        assertTrue(backend.connect())
        assertEquals(8, backend.ledCount)
        assertTrue(backend.ensureSession(5))
        assertTrue(backend.pushFrame(IntArray(8) { 0xFF4285F4.toInt() }))
        assertTrue(backend.clearAndClose())
        assertFalse(backend.sessionOpen)
        assertEquals("cleared_and_closed", backend.lastClearStatus)

        assertEquals(
            listOf(
                "open:5",
                "set:0xFF4285F4",
                "set:0x01000000",
                "set:0x00000000",
                "close",
            ),
            events,
        )
        assertArrayEquals(longArrayOf(40L, 40L), slept.toLongArray())
    }

    @Test
    fun forceClearBorrowsCleanupPriorityWhenSessionAlreadyClosed() {
        val events = mutableListOf<String>()
        val fakeDriver = object : LightsDriver {
            override fun discoverApplicationLights() = LightsDriver.DiscoveredLights(
                ids = intArrayOf(1, 2),
                minUpdatePeriodMs = 33L,
                details = emptyList(),
            )

            override fun openSession(priority: Int): Boolean {
                events.add("open:$priority")
                return true
            }

            override fun setLightStates(ids: IntArray, colors: IntArray): Boolean {
                events.add("set:${String.format("0x%08X", colors[0])}")
                return true
            }

            override fun closeSession(): Boolean {
                events.add("close")
                return true
            }
        }

        val backend = HiLightHardwareBackend(fakeDriver) {}
        assertTrue(backend.connect())
        assertTrue(backend.clearAndClose(forceBorrowIfClosed = false))
        assertEquals("already_closed", backend.lastClearStatus)
        assertTrue(events.isEmpty())

        assertTrue(backend.clearAndClose(forceBorrowIfClosed = true))
        assertEquals("cleared_and_closed", backend.lastClearStatus)
        assertEquals(
            listOf(
                "open:${HiLightHardwareBackend.CLEANUP_PRIORITY}",
                "set:0x01000000",
                "set:0x00000000",
                "close",
            ),
            events,
        )
    }

    @Test
    fun extensionManifestIsValidApiV1Schema() {
        val manifestFile = File("src/main/res/raw/smart_extension_manifest.json")
        assertTrue("Manifest file must exist at ${manifestFile.absolutePath}", manifestFile.isFile)
        val obj = JSONObject(manifestFile.readText())
        assertEquals("pixel-hilight", obj.getString("id"))
        assertEquals(1, obj.getInt("minApiVersion"))
        assertTrue(obj.getBoolean("supportsDiagnostics"))

        val actions = obj.getJSONArray("actions")
        assertEquals(8, actions.length())
        val ids = mutableSetOf<String>()
        for (i in 0 until actions.length()) {
            val a = actions.getJSONObject(i)
            assertTrue("Duplicate action id", ids.add(a.getString("id")))
            assertEquals("NATIVE_IPC", a.getString("executionType"))
        }
        assertTrue("set_solid" in ids)
        assertTrue("set_pattern" in ids)
        assertTrue("flash_alert" in ids)
        assertTrue("set_progress" in ids)
        assertTrue("set_custom_leds" in ids)
        assertTrue("turn_off" in ids)
        assertTrue("read_status" in ids)
        assertTrue("authorize_shizuku" in ids)

        val vars = obj.getJSONArray("variables")
        assertEquals(5, vars.length())
    }
}
