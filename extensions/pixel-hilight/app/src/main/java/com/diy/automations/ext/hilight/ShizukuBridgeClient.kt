package com.diy.automations.ext.hilight

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * App-side Shizuku `UserService` client that connects to the persistent daemon [HiLightUserService].
 */
object ShizukuBridgeClient {
    private const val BIND_TIMEOUT_MS = 6_000L
    private const val SHIZUKU_MANAGER_PKG = "moe.shizuku.privileged.api"

    private val lock = Any()
    private var cachedService: IHiLightController? = null
    private var activeConnection: ServiceConnection? = null

    enum class ShizukuState {
        NOT_INSTALLED,
        NOT_RUNNING,
        NEEDS_PERMISSION,
        READY,
    }

    fun isShizukuInstalled(context: Context): Boolean =
        runCatching {
            context.packageManager.getPackageInfo(SHIZUKU_MANAGER_PKG, 0)
            true
        }.getOrDefault(false)

    fun isBinderAlive(): Boolean =
        runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean =
        try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }

    fun getShizukuVersion(): Int =
        runCatching { Shizuku.getVersion() }.getOrDefault(-1)

    fun inspectState(context: Context): ShizukuState =
        when {
            !isBinderAlive() -> if (isShizukuInstalled(context)) ShizukuState.NOT_RUNNING else ShizukuState.NOT_INSTALLED
            !hasPermission() -> ShizukuState.NEEDS_PERMISSION
            else -> ShizukuState.READY
        }

    private fun buildArgs(): Shizuku.UserServiceArgs =
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, HiLightUserService::class.java.name),
        )
            .daemon(true)
            .processNameSuffix("hilight")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)

    fun getOrBind(context: Context): Result<IHiLightController> {
        when (inspectState(context)) {
            ShizukuState.NOT_INSTALLED ->
                return Result.failure(IllegalStateException("Shizuku is not installed. Install & start Shizuku first."))
            ShizukuState.NOT_RUNNING ->
                return Result.failure(IllegalStateException("Shizuku is not running. Start Shizuku (Wireless Debugging or ADB) first."))
            ShizukuState.NEEDS_PERMISSION ->
                return Result.failure(
                    IllegalStateException(
                        "Shizuku permission not granted for Pixel HiLight. Run 'Pixel HiLight: Authorize Shizuku' or approve 'Smart · Pixel HiLight' in Shizuku.",
                    ),
                )
            ShizukuState.READY -> Unit
        }

        if (getShizukuVersion() in 0..9) {
            return Result.failure(IllegalStateException("Shizuku v10+ is required for UserService support."))
        }

        synchronized(lock) {
            val existing = cachedService
            if (existing != null && isAlive(existing)) {
                return Result.success(existing)
            }
            cachedService = null
        }

        val firstAttempt = bindOnce()
        if (firstAttempt.isSuccess) return firstAttempt

        // One clean retry in case a stale daemon was restarting
        clearCached()
        return bindOnce()
    }

    private fun bindOnce(): Result<IHiLightController> {
        val latch = CountDownLatch(1)
        var bound: IHiLightController? = null
        var failure: Throwable? = null

        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val iface = service?.let { IHiLightController.Stub.asInterface(it) }
                synchronized(lock) {
                    cachedService = iface
                    activeConnection = this
                }
                bound = iface
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                synchronized(lock) {
                    if (activeConnection === this) {
                        cachedService = null
                        activeConnection = null
                    }
                }
            }
        }

        try {
            Shizuku.bindUserService(buildArgs(), conn)
        } catch (t: Throwable) {
            failure = t
            latch.countDown()
        }

        val completed = runCatching { latch.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (failure != null) {
            return Result.failure(IllegalStateException("Failed to bind Shizuku HiLight service: ${failure?.message}"))
        }
        val svc = bound
        if (!completed || svc == null || !isAlive(svc)) {
            runCatching { Shizuku.unbindUserService(buildArgs(), conn, false) }
            return Result.failure(IllegalStateException("Timed out connecting to Shizuku HiLight daemon."))
        }
        return Result.success(svc)
    }

    private fun isAlive(svc: IHiLightController): Boolean =
        runCatching { svc.asBinder().isBinderAlive && svc.ping() }.getOrDefault(false)

    private fun clearCached() {
        synchronized(lock) {
            val conn = activeConnection
            cachedService = null
            activeConnection = null
            if (conn != null) {
                runCatching { Shizuku.unbindUserService(buildArgs(), conn, false) }
            }
        }
    }
}
