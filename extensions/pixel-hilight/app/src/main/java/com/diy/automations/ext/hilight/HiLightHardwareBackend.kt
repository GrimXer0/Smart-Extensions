package com.diy.automations.ext.hilight

import android.hardware.lights.Light
import android.hardware.lights.LightState
import android.os.Binder
import android.os.IBinder
import java.lang.reflect.Method

/**
 * Seam around Android's hidden `ILightsManager` system Binder interface so session management and
 * Pixel 11 double-black-write clear behavior can be verified in plain JVM unit tests.
 */
interface LightsDriver {
    data class DiscoveredLights(
        val ids: IntArray,
        val minUpdatePeriodMs: Long,
        val details: List<String>,
    )

    fun discoverApplicationLights(): DiscoveredLights
    fun openSession(priority: Int): Boolean
    fun setLightStates(ids: IntArray, colors: IntArray): Boolean
    fun closeSession(): Boolean
}

/**
 * Production reflection bridge over `ServiceManager.getService("lights")` (`ILightsManager`).
 * Requires `android.permission.CONTROL_DEVICE_LIGHTS` (held by Shizuku shell UID 2000 or root UID 0).
 */
class AndroidLightsDriver : LightsDriver {
    private var service: Any? = null
    private var getLightsMethod: Method? = null
    private var openSessionMethod: Method? = null
    private var closeSessionMethod: Method? = null
    private var setLightStatesMethod: Method? = null
    private var sessionToken: IBinder? = null

    private fun ensureBound() {
        if (service != null) return
        val smClass = Class.forName("android.os.ServiceManager")
        val binder = smClass.getMethod("getService", String::class.java).invoke(null, "lights") as? IBinder
            ?: throw IllegalStateException("Android 'lights' system service is unavailable")
        val iface = Class.forName("android.hardware.lights.ILightsManager")
        val stub = Class.forName("android.hardware.lights.ILightsManager\$Stub")
        val instance = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            ?: throw IllegalStateException("Failed to bind ILightsManager interface")

        getLightsMethod = iface.getMethod("getLights")
        openSessionMethod = iface.getMethod("openSession", IBinder::class.java, Int::class.javaPrimitiveType)
        closeSessionMethod = iface.getMethod("closeSession", IBinder::class.java)
        setLightStatesMethod = iface.getMethod(
            "setLightStates",
            IBinder::class.java,
            IntArray::class.java,
            Array<LightState>::class.java,
        )
        service = instance
    }

    @Suppress("UNCHECKED_CAST")
    override fun discoverApplicationLights(): LightsDriver.DiscoveredLights {
        ensureBound()
        val raw = (getLightsMethod!!.invoke(service) as? List<Light>).orEmpty()
        val appLights = raw
            .filter { it.type == LIGHT_TYPE_APPLICATION }
            .sortedWith(compareBy<Light>({ it.ordinal }, { it.id }))

        var periodMs = DEFAULT_MIN_UPDATE_PERIOD_MS
        val details = ArrayList<String>(appLights.size)
        val ids = IntArray(appLights.size)
        appLights.forEachIndexed { idx, light ->
            ids[idx] = light.id
            val minPeriod = runCatching {
                val m = Light::class.java.getMethod("getMinUpdatePeriodMillis")
                (m.invoke(light) as? Long) ?: DEFAULT_MIN_UPDATE_PERIOD_MS
            }.getOrDefault(DEFAULT_MIN_UPDATE_PERIOD_MS)
            if (minPeriod > periodMs) periodMs = minPeriod
            val rgb = runCatching { light.hasRgbControl() }.getOrDefault(false)
            val bright = runCatching { light.hasBrightnessControl() }.getOrDefault(false)
            details.add("id=${light.id} ord=${light.ordinal} rgb=$rgb bright=$bright period=${minPeriod}ms")
        }
        return LightsDriver.DiscoveredLights(
            ids = ids,
            minUpdatePeriodMs = periodMs.coerceIn(16L, MAX_SETTLE_PERIOD_MS),
            details = details,
        )
    }

    override fun openSession(priority: Int): Boolean {
        ensureBound()
        if (sessionToken != null) return true
        val token = Binder()
        openSessionMethod!!.invoke(service, token, priority)
        sessionToken = token
        return true
    }

    override fun setLightStates(ids: IntArray, colors: IntArray): Boolean {
        val token = sessionToken ?: return false
        if (ids.isEmpty() || colors.isEmpty()) return false
        val states = Array(ids.size) { i ->
            LightState.Builder()
                .setColor(colors[i % colors.size])
                .build()
        }
        setLightStatesMethod!!.invoke(service, token, ids, states)
        return true
    }

    override fun closeSession(): Boolean {
        val token = sessionToken ?: return true
        return try {
            closeSessionMethod!!.invoke(service, token)
            sessionToken = null
            true
        } catch (t: Throwable) {
            sessionToken = null
            throw t
        }
    }

    companion object {
        const val LIGHT_TYPE_APPLICATION = 10
        const val DEFAULT_MIN_UPDATE_PERIOD_MS = 33L
        const val MAX_SETTLE_PERIOD_MS = 250L
    }
}

/**
 * Stateful hardware controller around [LightsDriver] implementing Pixel 11's safe
 * double-black-write clear (`0x01000000` alpha-black → settle → `0x00000000` canonical black →
 * settle → `closeSession`) so rear LEDs never remain latched after session release.
 */
class HiLightHardwareBackend(
    private val driver: LightsDriver,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) {
    var ledIds: IntArray = IntArray(0)
        private set
    var minUpdatePeriodMs: Long = AndroidLightsDriver.DEFAULT_MIN_UPDATE_PERIOD_MS
        private set
    var lightDetails: List<String> = emptyList()
        private set
    var sessionOpen: Boolean = false
        private set
    var sessionPriority: Int = 0
        private set
    var lastClearStatus: String = "idle"
        private set
    var lastError: String? = null
        private set

    val ledCount: Int
        get() = ledIds.size

    fun connect(): Boolean =
        try {
            val discovered = driver.discoverApplicationLights()
            ledIds = discovered.ids
            minUpdatePeriodMs = discovered.minUpdatePeriodMs.coerceIn(16L, AndroidLightsDriver.MAX_SETTLE_PERIOD_MS)
            lightDetails = discovered.details
            lastError = null
            true
        } catch (t: Throwable) {
            lastError = t.message ?: t::class.java.simpleName
            false
        }

    fun ensureSession(priority: Int): Boolean {
        if (ledIds.isEmpty() && !connect()) return false
        if (ledIds.isEmpty()) {
            lastError = "No application-controllable HiLight LEDs (LIGHT_TYPE_APPLICATION) found on this device"
            return false
        }
        if (sessionOpen && sessionPriority == priority) return true
        if (sessionOpen) {
            runCatching { driver.closeSession() }
            sessionOpen = false
        }
        return try {
            val opened = driver.openSession(priority)
            sessionOpen = opened
            if (opened) {
                sessionPriority = priority
                lastError = null
            }
            opened
        } catch (t: Throwable) {
            sessionOpen = false
            lastError = t.message ?: t::class.java.simpleName
            false
        }
    }

    fun pushFrame(colors: IntArray): Boolean {
        if (!sessionOpen || ledIds.isEmpty()) return false
        return try {
            driver.setLightStates(ledIds, colors)
        } catch (t: Throwable) {
            lastError = t.message ?: t::class.java.simpleName
            runCatching { driver.closeSession() }
            sessionOpen = false
            false
        }
    }

    /**
     * Forces two distinct black writes before closing the session:
     * 1. `0x01000000` (alpha-only black — bypasses LightsService integer deduplication while keeping RGB dark)
     * 2. settle wait (`minUpdatePeriodMs`)
     * 3. `0x00000000` (canonical black)
     * 4. settle wait (`minUpdatePeriodMs`)
     * 5. `closeSession()`
     */
    fun clearAndClose(forceBorrowIfClosed: Boolean = false): Boolean {
        if (ledIds.isEmpty()) {
            sessionOpen = false
            lastClearStatus = "no_lights"
            return true
        }
        if (!sessionOpen && !forceBorrowIfClosed) {
            lastClearStatus = "already_closed"
            return true
        }
        if (!sessionOpen) {
            val borrowed = ensureSession(CLEANUP_PRIORITY)
            if (!borrowed) {
                lastClearStatus = "borrow_failed"
                return false
            }
        }
        val settleMs = minUpdatePeriodMs.coerceIn(16L, AndroidLightsDriver.MAX_SETTLE_PERIOD_MS)
        val alphaOk = runCatching {
            driver.setLightStates(ledIds, IntArray(ledIds.size) { ALPHA_BLACK })
        }.getOrDefault(false)
        if (alphaOk) {
            runCatching { sleeper(settleMs) }
        }
        val zeroOk = runCatching {
            driver.setLightStates(ledIds, IntArray(ledIds.size) { CANONICAL_BLACK })
        }.getOrDefault(false)
        if (zeroOk) {
            runCatching { sleeper(settleMs) }
        }
        val closed = runCatching { driver.closeSession() }.getOrDefault(false)
        sessionOpen = false
        lastClearStatus = when {
            alphaOk && zeroOk && closed -> "cleared_and_closed"
            closed -> "closed_partial_clear"
            else -> "close_failed"
        }
        return closed
    }

    companion object {
        const val ALPHA_BLACK = 0x01000000
        const val CANONICAL_BLACK = 0x00000000
        const val CLEANUP_PRIORITY = -1_000
    }
}
