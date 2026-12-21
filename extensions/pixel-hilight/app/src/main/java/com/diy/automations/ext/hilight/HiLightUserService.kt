package com.diy.automations.ext.hilight

import android.os.Process
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.system.exitProcess

/**
 * Shizuku UserService running in a shell-UID (2000) or root-UID (0) daemon process (`:hilight`).
 *
 * Holds `android.permission.CONTROL_DEVICE_LIGHTS` so it can open and drive an `ILightsManager`
 * session for the Pixel 11 Pro rear 8-LED HiLight array even when the headless plugin process is
 * frozen or the screen is off.
 */
class HiLightUserService : IHiLightController.Stub() {
    private val lock = ReentrantLock()
    private val wakeCondition = lock.newCondition()
    private val backend = HiLightHardwareBackend(AndroidLightsDriver())

    @Volatile
    private var running = true

    private var activeConfig: HiLightConfig? = null
    private var startedAtMs: Long = 0L
    private var configGeneration: Long = 0L
    private var pendingForceClear: Boolean = false
    private var active: Boolean = false

    private val renderThread = Thread({ renderLoop() }, "SmartHiLightRenderLoop").apply {
        isDaemon = true
        start()
    }

    init {
        lock.withLock {
            backend.connect()
        }
    }

    override fun ping(): Boolean = running

    override fun applyConfig(configJson: String?): String {
        val parsed = try {
            HiLightRenderer.fromJson(configJson.orEmpty())
        } catch (t: Throwable) {
            return JSONObject().apply {
                put("ok", false)
                put("message", "Invalid HiLight config: ${t.message}")
            }.toString()
        }

        lock.withLock {
            if (backend.ledCount == 0) {
                backend.connect()
            }
            if (backend.ledCount == 0) {
                return JSONObject().apply {
                    put("ok", false)
                    put(
                        "message",
                        backend.lastError
                            ?: "No Pixel HiLight application LEDs detected on this device (requires Pixel 11 Pro series / LIGHT_TYPE_APPLICATION).",
                    )
                    put("status", buildStatusObjectLocked())
                }.toString()
            }
            activeConfig = parsed
            startedAtMs = SystemClock.elapsedRealtime()
            configGeneration++
            pendingForceClear = false
            active = true
            wakeCondition.signalAll()
            return JSONObject().apply {
                put("ok", true)
                put(
                    "message",
                    "HiLight active (${parsed.pattern}, ${HiLightRenderer.formatHex(parsed.primaryColor)}, ${parsed.brightness}%)",
                )
                put("status", buildStatusObjectLocked())
            }.toString()
        }
    }

    override fun turnOff(forceClear: Boolean): String {
        lock.withLock {
            activeConfig = null
            active = false
            configGeneration++
            pendingForceClear = pendingForceClear || forceClear
            wakeCondition.signalAll()
        }
        // Wait briefly so synchronous turn_off guarantees the LED clear finished before returning
        val deadline = SystemClock.elapsedRealtime() + 1_500L
        while (SystemClock.elapsedRealtime() < deadline) {
            val settled = lock.withLock { !backend.sessionOpen && !pendingForceClear }
            if (settled) break
            runCatching { Thread.sleep(25L) }
        }
        return lock.withLock {
            JSONObject().apply {
                put("ok", true)
                put("message", "HiLight turned off (${backend.lastClearStatus})")
                put("status", buildStatusObjectLocked())
            }.toString()
        }
    }

    override fun getStatusJson(): String =
        lock.withLock {
            if (backend.ledCount == 0) {
                backend.connect()
            }
            buildStatusObjectLocked().toString()
        }

    override fun destroy() {
        try {
            lock.withLock {
                running = false
                activeConfig = null
                active = false
                configGeneration++
                wakeCondition.signalAll()
            }
            runCatching { renderThread.join(1_500L) }
            lock.withLock {
                if (backend.sessionOpen) {
                    backend.clearAndClose(forceBorrowIfClosed = false)
                }
            }
        } finally {
            exitProcess(0)
        }
    }

    private fun renderLoop() {
        var pushedStaticGen = -1L
        while (true) {
            val cfg: HiLightConfig?
            val gen: Long
            val startMs: Long
            val doForceClear: Boolean
            val keepRunning: Boolean

            lock.withLock {
                keepRunning = running
                cfg = activeConfig
                gen = configGeneration
                startMs = startedAtMs
                doForceClear = pendingForceClear
                pendingForceClear = false

                if (!keepRunning) {
                    if (backend.sessionOpen) {
                        backend.clearAndClose(forceBorrowIfClosed = false)
                    }
                    return
                }

                if (cfg == null) {
                    if (backend.sessionOpen || doForceClear) {
                        backend.clearAndClose(forceBorrowIfClosed = doForceClear)
                    }
                    active = false
                    pushedStaticGen = -1L
                    if (running && activeConfig == null && !pendingForceClear) {
                        runCatching { wakeCondition.await() }
                    }
                    return@withLock
                }

                val now = SystemClock.elapsedRealtime()
                val elapsed = (now - startMs).coerceAtLeast(0L)
                if (cfg.durationMs > 0L && elapsed >= cfg.durationMs) {
                    activeConfig = null
                    active = false
                    pushedStaticGen = -1L
                    backend.clearAndClose(forceBorrowIfClosed = false)
                    return@withLock
                }

                val isStatic = HiLightRenderer.isStatic(cfg)
                if (!isStatic || pushedStaticGen != gen || !backend.sessionOpen) {
                    if (!backend.ensureSession(cfg.priority)) {
                        activeConfig = null
                        active = false
                        pushedStaticGen = -1L
                        return@withLock
                    }
                    val frame = HiLightRenderer.renderFrame(cfg, backend.ledCount, elapsed)
                    if (!backend.pushFrame(frame)) {
                        activeConfig = null
                        active = false
                        pushedStaticGen = -1L
                        return@withLock
                    }
                    if (isStatic) {
                        pushedStaticGen = gen
                    }
                }

                // Wait until next frame or until duration expires / new command arrives
                if (isStatic) {
                    if (cfg.durationMs > 0L) {
                        val remainMs = (cfg.durationMs - (SystemClock.elapsedRealtime() - startMs)).coerceAtLeast(10L)
                        runCatching { wakeCondition.await(remainMs, TimeUnit.MILLISECONDS) }
                    } else {
                        runCatching { wakeCondition.await() }
                    }
                } else {
                    val frameIntervalMs = backend.minUpdatePeriodMs.coerceIn(33L, 100L)
                    val waitMs = if (cfg.durationMs > 0L) {
                        val remainMs = (cfg.durationMs - (SystemClock.elapsedRealtime() - startMs)).coerceAtLeast(10L)
                        minOf(frameIntervalMs, remainMs)
                    } else {
                        frameIntervalMs
                    }
                    runCatching { wakeCondition.await(waitMs, TimeUnit.MILLISECONDS) }
                }
            }
        }
    }

    private fun buildStatusObjectLocked(): JSONObject {
        val cfg = activeConfig
        val remainingMs = if (cfg != null && cfg.durationMs > 0L) {
            (cfg.durationMs - (SystemClock.elapsedRealtime() - startedAtMs)).coerceAtLeast(0L)
        } else {
            0L
        }
        return JSONObject().apply {
            put("uid", Process.myUid())
            put("pid", Process.myPid())
            put("versionCode", BuildConfig.VERSION_CODE)
            put("ledCount", backend.ledCount)
            put("minUpdatePeriodMs", backend.minUpdatePeriodMs)
            put("active", active && cfg != null)
            put("sessionOpen", backend.sessionOpen)
            put("pattern", cfg?.pattern ?: "off")
            put("color", if (cfg != null) HiLightRenderer.formatHex(cfg.primaryColor) else "#000000")
            put("brightness", cfg?.brightness ?: 0)
            put("priority", cfg?.priority ?: 0)
            put("remainingMs", remainingMs)
            put("lastClearStatus", backend.lastClearStatus)
            if (!backend.lastError.isNullOrBlank()) {
                put("lastError", backend.lastError)
            }
            put(
                "lights",
                JSONArray().apply {
                    backend.lightDetails.forEach { put(it) }
                },
            )
        }
    }
}
