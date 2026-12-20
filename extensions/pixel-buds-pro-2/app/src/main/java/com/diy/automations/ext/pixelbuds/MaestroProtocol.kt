package com.diy.automations.ext.pixelbuds

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32

/**
 * Pure-Kotlin implementation of Google's Maestro protocol (HDLC + Pigweed RPC + Protobuf over
 * Bluetooth Classic RFCOMM) and Google Fast Pair Message Stream (Hearable Controls) for
 * Pixel Buds Pro / Pro 2.
 */
object MaestroProtocol {
    val MAESTRO_UUID: UUID = UUID.fromString("25e97ff7-24ce-4c4c-8951-f764a708f7b5")
    val FAST_PAIR_STREAM_UUID: UUID = UUID.fromString("df21fe2c-2515-4fdb-8886-f12c4d67927c")

    private const val MAESTRO_FALLBACK_CHANNEL = 1
    private const val FAST_PAIR_FALLBACK_CHANNEL = 2

    private const val HDLC_FLAG: Int = 0x7E
    private const val HDLC_ESCAPE: Int = 0x7D
    private const val HDLC_ESCAPE_MASK: Int = 0x20
    private const val HDLC_CONTROL_UI: Int = 0x03

    private const val PACKET_REQUEST = 0
    private const val PACKET_RESPONSE = 1
    private const val PACKET_SERVER_ERROR = 5
    private const val PACKET_SERVER_STREAM = 7

    private const val PEER_CASE = 2
    private const val PEER_LEFT_BT_CORE = 3
    private const val PEER_RIGHT_BT_CORE = 4
    private const val PEER_LEFT_SENSOR_HUB = 5
    private const val PEER_RIGHT_SENSOR_HUB = 6
    private const val PEER_MAESTRO_A = 10
    private const val PEER_MAESTRO_B = 13

    private val SERVICE_MAESTRO = hash65599("maestro_pw.Maestro")
    private val METHOD_GET_SOFTWARE_INFO = hash65599("GetSoftwareInfo")
    private val METHOD_WRITE_SETTING = hash65599("WriteSetting")
    private val METHOD_READ_SETTING = hash65599("ReadSetting")
    private val METHOD_SUBSCRIBE_RUNTIME_INFO = hash65599("SubscribeRuntimeInfo")

    // Fast Pair Message Stream constants (official Google Fast Pair specification)
    private const val FP_GROUP_DEVICE_INFO = 0x03
    private const val FP_CODE_BATTERY_UPDATE = 0x03
    private const val FP_GROUP_HEARABLE = 0x08
    private const val FP_CODE_GET_ANC = 0x11
    private const val FP_CODE_SET_ANC = 0x12
    private const val FP_CODE_NOTIFY_ANC = 0x13
    private const val FP_GROUP_ACK = 0xFF
    private const val FP_CODE_ACK = 0x01
    private const val FP_CODE_NAK = 0x02

    data class HdlcFrame(val address: Int, val control: Int, val data: ByteArray)

    data class RpcPacket(
        val type: Int = 0,
        val channelId: Int = 0,
        val serviceId: Int = 0,
        val methodId: Int = 0,
        val payload: ByteArray = ByteArray(0),
        val status: Int = 0,
        val callId: Int = 0,
    )

    data class FastPairMessage(
        val group: Int,
        val code: Int,
        val data: ByteArray,
    )

    data class BudsStatus(
        val leftBattery: Int = -1,
        val rightBattery: Int = -1,
        val caseBattery: Int = -1,
        val ancMode: String = "Unknown",
        val firmware: String = "",
        val channelId: Int = -1,
        val transport: String = "",
    )

    data class DeviceSummary(
        val name: String,
        val address: String,
        val hasMaestroUuid: Boolean,
        val hasFastPairUuid: Boolean,
        val uuidList: List<String>,
    )

    /** Pigweed RPC 65599 hash — matches libmaestro/src/pwrpc/id.rs byte-for-byte. */
    fun hash65599(id: String): Int {
        var hash = id.length.toUInt()
        var coef = 65599u
        for (ch in id) {
            hash += coef * ch.code.toUInt()
            coef *= 65599u
        }
        return hash.toInt()
    }

    fun addressForChannel(channel: Int): Int {
        val (src, dst) = when (channel) {
            18 -> PEER_MAESTRO_A to PEER_CASE
            19 -> PEER_MAESTRO_A to PEER_LEFT_BT_CORE
            20 -> PEER_MAESTRO_A to PEER_LEFT_SENSOR_HUB
            21 -> PEER_MAESTRO_A to PEER_RIGHT_BT_CORE
            22 -> PEER_MAESTRO_A to PEER_RIGHT_SENSOR_HUB
            23 -> PEER_MAESTRO_B to PEER_CASE
            24 -> PEER_MAESTRO_B to PEER_LEFT_BT_CORE
            25 -> PEER_MAESTRO_B to PEER_LEFT_SENSOR_HUB
            26 -> PEER_MAESTRO_B to PEER_RIGHT_BT_CORE
            27 -> PEER_MAESTRO_B to PEER_RIGHT_SENSOR_HUB
            else -> PEER_MAESTRO_A to PEER_LEFT_BT_CORE
        }
        return ((src and 0xF) shl 6) or ((dst and 0xF) shl 10)
    }

    /** HDLC 7-bit varint encoding (LSB=1 on final byte). */
    fun encodeHdlcVarint(value: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var num = value.toUInt()
        while ((num shr 7) != 0u) {
            out.write((((num and 0x7Fu) shl 1).toInt()) and 0xFF)
            num = num shr 7
        }
        out.write(((((num and 0x7Fu) shl 1) or 1u).toInt()) and 0xFF)
        return out.toByteArray()
    }

    fun decodeHdlcVarint(bytes: ByteArray): Pair<Int, Int>? {
        var addr = 0L
        for (i in bytes.indices) {
            val b = bytes[i].toInt() and 0xFF
            addr = addr or (((b ushr 1).toLong()) shl (i * 7))
            if ((b and 0x01) == 0x01) {
                return addr.toInt() to (i + 1)
            }
            if (i >= 4) return null
        }
        return null
    }

    fun encodeHdlcFrame(address: Int, control: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(payload.size + 16)
        val crc = CRC32()

        fun writeEscaped(b: Int) {
            val v = b and 0xFF
            if (v == HDLC_FLAG || v == HDLC_ESCAPE) {
                out.write(HDLC_ESCAPE)
                out.write(v xor HDLC_ESCAPE_MASK)
            } else {
                out.write(v)
            }
        }

        fun writeChecked(b: Int) {
            val v = b and 0xFF
            crc.update(v)
            writeEscaped(v)
        }

        out.write(HDLC_FLAG)
        for (b in encodeHdlcVarint(address)) writeChecked(b.toInt())
        writeChecked(control)
        for (b in payload) writeChecked(b.toInt())

        val crcVal = crc.value.toInt()
        writeEscaped(crcVal and 0xFF)
        writeEscaped((crcVal ushr 8) and 0xFF)
        writeEscaped((crcVal ushr 16) and 0xFF)
        writeEscaped((crcVal ushr 24) and 0xFF)
        out.write(HDLC_FLAG)
        return out.toByteArray()
    }

    fun decodeHdlcFrame(rawBody: ByteArray): HdlcFrame? {
        if (rawBody.size < 6) return null
        val crcLen = 4
        val dataPart = rawBody.copyOfRange(0, rawBody.size - crcLen)
        val expectedCrc = ByteBuffer.wrap(rawBody, rawBody.size - crcLen, crcLen)
            .order(ByteOrder.LITTLE_ENDIAN).int
        val crc = CRC32().apply { update(dataPart) }
        if (crc.value.toInt() != expectedCrc) return null
        val (addr, addrLen) = decodeHdlcVarint(dataPart) ?: return null
        if (dataPart.size < addrLen + 1) return null
        val control = dataPart[addrLen].toInt() and 0xFF
        val payload = dataPart.copyOfRange(addrLen + 1, dataPart.size)
        return HdlcFrame(addr, control, payload)
    }

    /** Stateful streaming HDLC decoder that handles chunked RFCOMM reads and consecutive 0x7E flags. */
    class HdlcStreamDecoder {
        private val frameBuf = ByteArrayOutputStream()
        private var inFrame = false
        private var escaping = false

        fun feed(bytes: ByteArray, length: Int = bytes.size): List<HdlcFrame> {
            val out = mutableListOf<HdlcFrame>()
            for (i in 0 until length) {
                val b = bytes[i].toInt() and 0xFF
                if (b == HDLC_FLAG) {
                    if (inFrame && frameBuf.size() > 0 && !escaping) {
                        val decoded = decodeHdlcFrame(frameBuf.toByteArray())
                        if (decoded != null) out.add(decoded)
                    }
                    inFrame = true
                    frameBuf.reset()
                    escaping = false
                } else if (inFrame) {
                    if (escaping) {
                        frameBuf.write(b xor HDLC_ESCAPE_MASK)
                        escaping = false
                    } else if (b == HDLC_ESCAPE) {
                        escaping = true
                    } else {
                        if (frameBuf.size() < 8192) {
                            frameBuf.write(b)
                        } else {
                            // Guard against runaway corrupt frame
                            frameBuf.reset()
                            inFrame = false
                        }
                    }
                }
            }
            return out
        }
    }

    // --- Minimal Protobuf wire encoder / decoder ---

    private fun writePbVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value.toULong()
        while (v >= 0x80uL) {
            out.write(((v and 0x7FuL) or 0x80uL).toInt())
            v = v shr 7
        }
        out.write(v.toInt())
    }

    private fun writePbTag(out: ByteArrayOutputStream, fieldNumber: Int, wireType: Int) {
        writePbVarint(out, ((fieldNumber shl 3) or wireType).toLong())
    }

    private fun writePbFixed32(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun writePbFloat(out: ByteArrayOutputStream, fieldNumber: Int, value: Float) {
        if (value == 0f) return
        writePbTag(out, fieldNumber, 5)
        writePbFixed32(out, java.lang.Float.floatToRawIntBits(value))
    }

    private fun writePbBytes(out: ByteArrayOutputStream, fieldNumber: Int, data: ByteArray) {
        writePbTag(out, fieldNumber, 2)
        writePbVarint(out, data.size.toLong())
        out.write(data)
    }

    fun encodeRpcPacket(pkt: RpcPacket): ByteArray {
        val out = ByteArrayOutputStream()
        if (pkt.type != 0) {
            writePbTag(out, 1, 0)
            writePbVarint(out, pkt.type.toLong())
        }
        if (pkt.channelId != 0) {
            writePbTag(out, 2, 0)
            writePbVarint(out, pkt.channelId.toLong())
        }
        if (pkt.serviceId != 0) {
            writePbTag(out, 3, 5)
            writePbFixed32(out, pkt.serviceId)
        }
        if (pkt.methodId != 0) {
            writePbTag(out, 4, 5)
            writePbFixed32(out, pkt.methodId)
        }
        if (pkt.payload.isNotEmpty()) {
            writePbBytes(out, 5, pkt.payload)
        }
        if (pkt.status != 0) {
            writePbTag(out, 6, 0)
            writePbVarint(out, pkt.status.toLong())
        }
        if (pkt.callId != 0) {
            writePbTag(out, 7, 0)
            writePbVarint(out, pkt.callId.toUInt().toLong())
        }
        return out.toByteArray()
    }

    private class PbReader(private val data: ByteArray) {
        var pos = 0
        fun hasMore(): Boolean = pos < data.size

        fun readVarint(): Long {
            var res = 0L
            var shift = 0
            while (pos < data.size && shift < 70) {
                val b = data[pos++].toInt() and 0xFF
                res = res or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) break
                shift += 7
            }
            return res
        }

        fun readFixed32(): Int {
            if (pos + 4 > data.size) {
                pos = data.size
                return 0
            }
            val v = (data[pos].toInt() and 0xFF) or
                ((data[pos + 1].toInt() and 0xFF) shl 8) or
                ((data[pos + 2].toInt() and 0xFF) shl 16) or
                ((data[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return v
        }

        fun readBytes(): ByteArray {
            val len = readVarint().toInt().coerceAtLeast(0).coerceAtMost(data.size - pos)
            val slice = data.copyOfRange(pos, pos + len)
            pos += len
            return slice
        }

        fun skipField(wireType: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> pos = (pos + 8).coerceAtMost(data.size)
                2 -> readBytes()
                5 -> pos = (pos + 4).coerceAtMost(data.size)
                else -> pos = data.size
            }
        }
    }

    fun decodeRpcPacket(bytes: ByteArray): RpcPacket {
        val r = PbReader(bytes)
        var type = 0
        var channelId = 0
        var serviceId = 0
        var methodId = 0
        var payload = ByteArray(0)
        var status = 0
        var callId = 0
        while (r.hasMore()) {
            val tag = r.readVarint().toInt()
            val field = tag ushr 3
            val wire = tag and 0x7
            if (field == 0) break
            when (field) {
                1 -> type = r.readVarint().toInt()
                2 -> channelId = r.readVarint().toInt()
                3 -> serviceId = r.readFixed32()
                4 -> methodId = r.readFixed32()
                5 -> payload = r.readBytes()
                6 -> status = r.readVarint().toInt()
                7 -> callId = r.readVarint().toInt()
                else -> r.skipField(wire)
            }
        }
        return RpcPacket(type, channelId, serviceId, methodId, payload, status, callId)
    }

    // --- Maestro SettingValue builders ---

    fun buildWriteBoolSetting(fieldNumber: Int, enabled: Boolean): ByteArray {
        val settingVal = ByteArrayOutputStream().apply {
            writePbTag(this, fieldNumber, 0)
            writePbVarint(this, if (enabled) 1L else 0L)
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            writePbBytes(this, 4, settingVal) // WriteSettingMsg.setting = field 4
        }.toByteArray()
    }

    fun buildWriteVarintSetting(fieldNumber: Int, enumVal: Int): ByteArray {
        val settingVal = ByteArrayOutputStream().apply {
            writePbTag(this, fieldNumber, 0)
            writePbVarint(this, enumVal.toLong())
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            writePbBytes(this, 4, settingVal)
        }.toByteArray()
    }

    fun buildWriteEqPreset(preset: String): ByteArray {
        // 5-band EQ values (-6.0..6.0): low_bass, bass, mid, treble, upper_treble
        val bands = when (preset.lowercase()) {
            "heavy bass" -> floatArrayOf(5.0f, 3.5f, 0.0f, 0.5f, 1.0f)
            "light bass" -> floatArrayOf(-3.0f, -2.0f, 0.0f, 1.0f, 1.0f)
            "clarity" -> floatArrayOf(-1.0f, 0.0f, 1.5f, 3.0f, 2.5f)
            "vocal boost" -> floatArrayOf(-1.5f, -0.5f, 3.0f, 2.0f, 0.0f)
            "last heavy" -> floatArrayOf(4.0f, 2.5f, -0.5f, 1.5f, 2.0f)
            else -> floatArrayOf(0f, 0f, 0f, 0f, 0f)
        }
        val eqMsg = ByteArrayOutputStream().apply {
            writePbFloat(this, 1, bands[0])
            writePbFloat(this, 2, bands[1])
            writePbFloat(this, 3, bands[2])
            writePbFloat(this, 4, bands[3])
            writePbFloat(this, 5, bands[4])
        }.toByteArray()
        val settingVal = ByteArrayOutputStream().apply {
            writePbBytes(this, 16, eqMsg) // SettingValue.current_user_eq = field 16
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            writePbBytes(this, 4, settingVal)
        }.toByteArray()
    }

    fun buildReadSetting(allegroSettingId: Int): ByteArray =
        ByteArrayOutputStream().apply {
            writePbTag(this, 4, 0) // ReadSettingMsg.settings_id = field 4
            writePbVarint(this, allegroSettingId.toLong())
        }.toByteArray()

    // --- Fast Pair Message Stream framing helpers ---

    fun encodeFastPairMessage(group: Int, code: Int, data: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArray(4 + data.size)
        out[0] = (group and 0xFF).toByte()
        out[1] = (code and 0xFF).toByte()
        out[2] = ((data.size ushr 8) and 0xFF).toByte()
        out[3] = (data.size and 0xFF).toByte()
        System.arraycopy(data, 0, out, 4, data.size)
        return out
    }

    fun fastPairAncBitForMode(modeStr: String): Int = when (modeStr.lowercase().trim()) {
        "transparency", "aware" -> 0x80
        "adaptive" -> 0x40
        "off" -> 0x20
        "anc", "active", "noise cancellation" -> 0x08
        else -> 0x08
    }

    fun ancModeNameFromFastPairBit(bit: Int): String = when (bit and 0xFF) {
        0x80 -> "Transparency"
        0x40 -> "Adaptive"
        0x20 -> "Off"
        0x08 -> "ANC"
        else -> "Unknown"
    }

    fun buildFastPairSetAncMessage(
        modeStr: String,
        settableMask: Int = 0xE8,
        enabledMask: Int = 0xE8,
    ): ByteArray {
        val payload = ByteArray(20)
        payload[0] = 0x01 // Seeker version
        payload[1] = (settableMask and 0xFF).toByte()
        payload[2] = (enabledMask and 0xFF).toByte()
        payload[3] = fastPairAncBitForMode(modeStr).toByte()
        // Remaining 16 bytes stay zero (accepted on Pixel Buds Pro 2 firmware)
        return encodeFastPairMessage(FP_GROUP_HEARABLE, FP_CODE_SET_ANC, payload)
    }

    fun maestroAncEnumForMode(modeStr: String): Int = when (modeStr.lowercase().trim()) {
        "off" -> 1
        "anc", "active", "noise cancellation" -> 2
        "transparency", "aware" -> 3
        "adaptive" -> 4
        else -> 2
    }

    private const val PREFS_TRANSPORT = "pbp_transport_prefs"
    private const val KEY_PREFERRED_TRANSPORT = "preferred_transport"

    fun getPreferredTransport(context: Context): String? =
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_TRANSPORT, Context.MODE_PRIVATE)
                .getString(KEY_PREFERRED_TRANSPORT, null)
        }.getOrNull()

    private fun savePreferredTransport(context: Context, transport: String) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_TRANSPORT, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PREFERRED_TRANSPORT, transport)
                .apply()
        }
    }

    // --- Permissions & Bluetooth Device Discovery ---

    fun hasBluetoothPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun isOfficialPixelBudsAppInstalled(context: Context): Boolean =
        runCatching {
            context.packageManager.getPackageInfo("com.google.android.apps.wearables.maestro.companion", 0)
            true
        }.getOrDefault(false)

    @SuppressLint("MissingPermission")
    fun findPixelBuds(context: Context): BluetoothDevice? {
        if (!hasBluetoothPermission(context)) {
            error("Bluetooth permission not granted. Open Smart → Add-ons → Installed to grant Nearby Devices permission.")
        }
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter = bm?.adapter ?: error("Bluetooth adapter unavailable.")
        if (!adapter.isEnabled) {
            error("Bluetooth is turned off.")
        }
        val bonded = adapter.bondedDevices.orEmpty()
        if (bonded.isEmpty()) return null

        val nameMatches = bonded.filter { it.name.orEmpty().lowercase().contains("pixel buds") }
        // 1. Name matches Pixel Buds AND advertises Maestro UUID
        nameMatches.firstOrNull { dev -> dev.uuids?.any { it.uuid == MAESTRO_UUID } == true }?.let { return it }
        // 2. Any bonded device advertising Maestro UUID
        bonded.firstOrNull { dev -> dev.uuids?.any { it.uuid == MAESTRO_UUID } == true }?.let { return it }
        // 3. Name matches Pixel Buds (even if cached SDP UUIDs haven't been refreshed)
        nameMatches.firstOrNull()?.let { return it }
        // 4. Fallback: device advertising Fast Pair Message Stream UUID
        return bonded.firstOrNull { dev -> dev.uuids?.any { it.uuid == FAST_PAIR_STREAM_UUID } == true }
    }

    @SuppressLint("MissingPermission")
    fun inspectPairedBuds(context: Context): DeviceSummary? {
        val dev = findPixelBuds(context) ?: return null
        val uuids = dev.uuids?.map { it.uuid.toString() }.orEmpty()
        return DeviceSummary(
            name = dev.name ?: "(unnamed)",
            address = dev.address ?: "?",
            hasMaestroUuid = dev.uuids?.any { it.uuid == MAESTRO_UUID } == true,
            hasFastPairUuid = dev.uuids?.any { it.uuid == FAST_PAIR_STREAM_UUID } == true,
            uuidList = uuids,
        )
    }

    // --- Robust RFCOMM Socket Opener with Timeout Watchdog ---

    @SuppressLint("MissingPermission")
    private fun connectSocketWithTimeout(socket: BluetoothSocket, timeoutMs: Long) {
        val connected = AtomicBoolean(false)
        val timedOut = AtomicBoolean(false)
        val watchdog = Thread({
            try {
                Thread.sleep(timeoutMs)
                if (!connected.get()) {
                    timedOut.set(true)
                    runCatching { socket.close() }
                }
            } catch (_: InterruptedException) {
            }
        }, "pbp-bt-watchdog").apply { isDaemon = true; start() }

        try {
            socket.connect()
            connected.set(true)
        } catch (e: IOException) {
            runCatching { socket.close() }
            if (timedOut.get()) {
                throw IOException("RFCOMM connect timed out after ${timeoutMs}ms", e)
            }
            throw e
        } finally {
            watchdog.interrupt()
        }
    }

    @SuppressLint("MissingPermission")
    private fun openRfcommSocket(
        context: Context,
        dev: BluetoothDevice,
        uuid: UUID,
        fallbackChannel: Int,
        trace: MutableList<String>,
    ): Pair<BluetoothSocket, String> {
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        runCatching { bm?.adapter?.cancelDiscovery() }

        val errors = mutableListOf<String>()

        fun tryOpen(label: String, timeoutMs: Long, creator: () -> BluetoothSocket): BluetoothSocket? {
            return try {
                val sock = creator()
                connectSocketWithTimeout(sock, timeoutMs)
                trace.add("RFCOMM $label connected")
                sock
            } catch (e: Exception) {
                val msg = e.message ?: e::class.java.simpleName
                trace.add("RFCOMM $label failed: $msg")
                errors.add("$label: $msg")
                null
            }
        }

        // 1. Authenticated/encrypted RFCOMM via SDP UUID (expected by Pixel Buds Pro 2)
        tryOpen("secure-sdp", 2200L) { dev.createRfcommSocketToServiceRecord(uuid) }
            ?.let { return it to "secure-sdp" }

        // 2. Insecure RFCOMM via SDP UUID
        tryOpen("insecure-sdp", 1600L) { dev.createInsecureRfcommSocketToServiceRecord(uuid) }
            ?.let { return it to "insecure-sdp" }

        // 3. Direct channel fallback (in case Android SDP cache lacks the vendor UUID)
        if (fallbackChannel > 0) {
            tryOpen("secure-ch$fallbackChannel", 1500L) {
                val m = dev.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                m.invoke(dev, fallbackChannel) as BluetoothSocket
            }?.let { return it to "secure-ch$fallbackChannel" }
        }

        val officialHint = if (isOfficialPixelBudsAppInstalled(context)) {
            " Note: Google's Pixel Buds app is installed and may hold the RFCOMM channel while buds are active."
        } else {
            ""
        }
        throw IOException(
            "Could not connect RFCOMM ($uuid) to ${dev.name}: ${errors.joinToString(" | ")}. " +
                "Make sure Pixel Buds are connected and at least one bud is out of the case.$officialHint",
        )
    }

    // --- Maestro Session (Blocking Reader Thread, Passive Announcement + Active Probe) ---

    private fun sendRpc(out: OutputStream, pkt: RpcPacket) {
        val pb = encodeRpcPacket(pkt)
        val frame = encodeHdlcFrame(addressForChannel(pkt.channelId), HDLC_CONTROL_UI, pb)
        out.write(frame)
        out.flush()
    }

    private fun startMaestroReader(
        input: InputStream,
        queue: LinkedBlockingQueue<RpcPacket>,
        bytesRead: AtomicInteger,
        trace: MutableList<String>,
    ): Thread {
        return Thread({
            val decoder = HdlcStreamDecoder()
            val buf = ByteArray(4096)
            try {
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n == 0) continue
                    bytesRead.addAndGet(n)
                    val frames = decoder.feed(buf, n)
                    for (frame in frames) {
                        if (frame.control == HDLC_CONTROL_UI) {
                            val pkt = decodeRpcPacket(frame.data)
                            queue.offer(pkt)
                        }
                    }
                }
            } catch (e: IOException) {
                // Expected when socket is closed at end of session
                trace.add("Maestro reader closed (${bytesRead.get()} bytes read)")
            }
        }, "pbp-maestro-reader").apply { isDaemon = true; start() }
    }

    private fun resolveChannel(
        queue: LinkedBlockingQueue<RpcPacket>,
        output: OutputStream,
        bytesRead: AtomicInteger,
        trace: MutableList<String>,
    ): Pair<Int, String> {
        // Phase 1: Wait passively for the buds' unsolicited GetSoftwareInfo announcement (20-200ms after connect)
        val passiveDeadline = System.currentTimeMillis() + 1400L
        while (System.currentTimeMillis() < passiveDeadline) {
            val remaining = (passiveDeadline - System.currentTimeMillis()).coerceAtLeast(1L)
            val pkt = queue.poll(remaining.coerceAtMost(250L), TimeUnit.MILLISECONDS) ?: continue
            trace.add("RX passive: type=${pkt.type} ch=${pkt.channelId} method=0x${pkt.methodId.toUInt().toString(16)} status=${pkt.status} callId=${pkt.callId}")
            if (pkt.channelId in 18..27) {
                val fw = if (pkt.methodId == METHOD_GET_SOFTWARE_INFO) parseFirmwareFromSoftwareInfo(pkt.payload) else ""
                trace.add("Resolved channel ${pkt.channelId} passively${if (fw.isNotBlank()) " (fw=$fw)" else ""}")
                return pkt.channelId to fw
            }
        }

        // Phase 2: Active probe with callId = 0 (firmware 4.467 / standard pw_rpc)
        trace.add("No unsolicited announcement (${bytesRead.get()} bytes); probing channels with callId=0")
        val probeChannels = intArrayOf(19, 21, 24, 26, 18, 23)
        for (ch in probeChannels) {
            sendRpc(
                output,
                RpcPacket(
                    type = PACKET_REQUEST,
                    channelId = ch,
                    serviceId = SERVICE_MAESTRO,
                    methodId = METHOD_GET_SOFTWARE_INFO,
                    callId = 0,
                ),
            )
        }
        val probe1Deadline = System.currentTimeMillis() + 1200L
        while (System.currentTimeMillis() < probe1Deadline) {
            val remaining = (probe1Deadline - System.currentTimeMillis()).coerceAtLeast(1L)
            val pkt = queue.poll(remaining.coerceAtMost(250L), TimeUnit.MILLISECONDS) ?: continue
            trace.add("RX probe0: type=${pkt.type} ch=${pkt.channelId} method=0x${pkt.methodId.toUInt().toString(16)} status=${pkt.status}")
            if (pkt.channelId in 18..27 && pkt.status == 0) {
                val fw = if (pkt.methodId == METHOD_GET_SOFTWARE_INFO) parseFirmwareFromSoftwareInfo(pkt.payload) else ""
                return pkt.channelId to fw
            }
        }

        // Phase 3: Active probe with callId = 0xffffffff (firmware 5.x)
        trace.add("Probing channels with callId=0xffffffff")
        for (ch in intArrayOf(19, 21, 24, 26)) {
            sendRpc(
                output,
                RpcPacket(
                    type = PACKET_REQUEST,
                    channelId = ch,
                    serviceId = SERVICE_MAESTRO,
                    methodId = METHOD_GET_SOFTWARE_INFO,
                    callId = -1,
                ),
            )
        }
        val probe2Deadline = System.currentTimeMillis() + 1000L
        while (System.currentTimeMillis() < probe2Deadline) {
            val remaining = (probe2Deadline - System.currentTimeMillis()).coerceAtLeast(1L)
            val pkt = queue.poll(remaining.coerceAtMost(250L), TimeUnit.MILLISECONDS) ?: continue
            trace.add("RX probeFF: type=${pkt.type} ch=${pkt.channelId} method=0x${pkt.methodId.toUInt().toString(16)} status=${pkt.status}")
            if (pkt.channelId in 18..27 && pkt.status == 0) {
                val fw = if (pkt.methodId == METHOD_GET_SOFTWARE_INFO) parseFirmwareFromSoftwareInfo(pkt.payload) else ""
                return pkt.channelId to fw
            }
        }

        error("Maestro channel did not respond (${bytesRead.get()} bytes read). Ensure Pixel Buds are connected & awake.")
    }

    @SuppressLint("MissingPermission")
    fun <T> executeWithMaestro(
        context: Context,
        trace: MutableList<String> = mutableListOf(),
        block: (channel: Int, firmware: String, queue: LinkedBlockingQueue<RpcPacket>, output: OutputStream) -> T,
    ): T {
        val dev = findPixelBuds(context)
            ?: error("No paired Pixel Buds found. Pair your Pixel Buds Pro / Pro 2 first.")
        trace.add("Target: ${dev.name} (${dev.address})")

        val (socket, modeLabel) = openRfcommSocket(context, dev, MAESTRO_UUID, MAESTRO_FALLBACK_CHANNEL, trace)
        val queue = LinkedBlockingQueue<RpcPacket>()
        val bytesRead = AtomicInteger(0)
        var reader: Thread? = null
        try {
            val input = socket.inputStream
            val output = socket.outputStream
            reader = startMaestroReader(input, queue, bytesRead, trace)
            val (channel, firmware) = resolveChannel(queue, output, bytesRead, trace)
            trace.add("Maestro ready via $modeLabel on ch=$channel")
            return block(channel, firmware, queue, output)
        } finally {
            runCatching { socket.close() }
            runCatching { reader?.join(300L) }
        }
    }

    fun writeSetting(
        context: Context,
        payload: ByteArray,
        trace: MutableList<String> = mutableListOf(),
    ) {
        executeWithMaestro(context, trace) { ch, _, queue, output ->
            sendRpc(
                output,
                RpcPacket(
                    type = PACKET_REQUEST,
                    channelId = ch,
                    serviceId = SERVICE_MAESTRO,
                    methodId = METHOD_WRITE_SETTING,
                    payload = payload,
                    callId = 0,
                ),
            )
            val deadline = System.currentTimeMillis() + 2500L
            while (System.currentTimeMillis() < deadline) {
                val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
                val rsp = queue.poll(remaining.coerceAtMost(300L), TimeUnit.MILLISECONDS) ?: continue
                trace.add("RX writeRsp: type=${rsp.type} method=0x${rsp.methodId.toUInt().toString(16)} status=${rsp.status}")
                if (rsp.methodId == METHOD_WRITE_SETTING) {
                    if (rsp.type == PACKET_SERVER_ERROR || rsp.status != 0) {
                        error("Pixel Buds rejected setting (type=${rsp.type}, status=${rsp.status})")
                    }
                    return@executeWithMaestro
                }
            }
            error("Timed out waiting for Pixel Buds WriteSetting acknowledgement.")
        }
    }

    // --- Fast Pair Message Stream Session (DLCI 0x04 — ANC & Battery) ---

    private fun readExact(input: InputStream, buf: ByteArray, len: Int): Boolean {
        var offset = 0
        while (offset < len) {
            val n = input.read(buf, offset, len - offset)
            if (n < 0) return false
            offset += n
        }
        return true
    }

    private fun startFastPairReader(
        input: InputStream,
        queue: LinkedBlockingQueue<FastPairMessage>,
        trace: MutableList<String>,
    ): Thread {
        return Thread({
            val hdr = ByteArray(4)
            try {
                while (true) {
                    if (!readExact(input, hdr, 4)) break
                    val group = hdr[0].toInt() and 0xFF
                    val code = hdr[1].toInt() and 0xFF
                    val len = ((hdr[2].toInt() and 0xFF) shl 8) or (hdr[3].toInt() and 0xFF)
                    if (len > 4096) break
                    val data = ByteArray(len)
                    if (len > 0 && !readExact(input, data, len)) break
                    queue.offer(FastPairMessage(group, code, data))
                }
            } catch (_: IOException) {
                trace.add("FastPair reader closed")
            }
        }, "pbp-fp-reader").apply { isDaemon = true; start() }
    }

    fun setAncFastPair(
        context: Context,
        modeStr: String,
        trace: MutableList<String> = mutableListOf(),
    ) {
        val dev = findPixelBuds(context)
            ?: error("No paired Pixel Buds found. Pair your Pixel Buds Pro / Pro 2 first.")
        val (socket, modeLabel) = openRfcommSocket(context, dev, FAST_PAIR_STREAM_UUID, FAST_PAIR_FALLBACK_CHANNEL, trace)
        val queue = LinkedBlockingQueue<FastPairMessage>()
        var reader: Thread? = null
        try {
            val input = socket.inputStream
            val output = socket.outputStream
            reader = startFastPairReader(input, queue, trace)

            // Query current ANC state first to read valid settable/enabled masks
            output.write(encodeFastPairMessage(FP_GROUP_HEARABLE, FP_CODE_GET_ANC))
            output.flush()

            var settableMask = 0xE8
            var enabledMask = 0xE8
            var sawNotify = false
            val queryDeadline = System.currentTimeMillis() + 900L
            while (System.currentTimeMillis() < queryDeadline && !sawNotify) {
                val rem = (queryDeadline - System.currentTimeMillis()).coerceAtLeast(1L)
                val msg = queue.poll(rem.coerceAtMost(200L), TimeUnit.MILLISECONDS) ?: continue
                trace.add("FP RX: grp=0x${msg.group.toString(16)} code=0x${msg.code.toString(16)} len=${msg.data.size}")
                if (msg.group == FP_GROUP_HEARABLE && msg.code == FP_CODE_NOTIFY_ANC && msg.data.size >= 4) {
                    settableMask = msg.data[1].toInt() and 0xFF
                    enabledMask = msg.data[2].toInt() and 0xFF
                    sawNotify = true
                }
            }

            if (sawNotify && settableMask == 0) {
                error("Put at least one Pixel Bud in your ear to change ANC mode.")
            }

            val req = buildFastPairSetAncMessage(
                modeStr = modeStr,
                settableMask = if (settableMask != 0) settableMask else 0xE8,
                enabledMask = if (enabledMask != 0) enabledMask else 0xE8,
            )
            output.write(req)
            output.flush()
            trace.add("FP TX SetANC($modeStr) via $modeLabel")

            val ackDeadline = System.currentTimeMillis() + 1800L
            while (System.currentTimeMillis() < ackDeadline) {
                val rem = (ackDeadline - System.currentTimeMillis()).coerceAtLeast(1L)
                val msg = queue.poll(rem.coerceAtMost(250L), TimeUnit.MILLISECONDS) ?: continue
                trace.add("FP RX: grp=0x${msg.group.toString(16)} code=0x${msg.code.toString(16)} len=${msg.data.size}")
                if (msg.group == FP_GROUP_ACK && msg.code == FP_CODE_ACK &&
                    msg.data.size >= 2 &&
                    (msg.data[0].toInt() and 0xFF) == FP_GROUP_HEARABLE &&
                    (msg.data[1].toInt() and 0xFF) == FP_CODE_SET_ANC
                ) {
                    return
                }
                if (msg.group == FP_GROUP_ACK && msg.code == FP_CODE_NAK && msg.data.isNotEmpty()) {
                    val reason = msg.data[0].toInt() and 0xFF
                    val reasonText = when (reason) {
                        0x00 -> "Not supported"
                        0x01 -> "Device busy"
                        0x02 -> "Not allowed right now (put at least one bud in your ear)"
                        0x03 -> "Rejected MAC"
                        else -> "Code 0x${reason.toString(16)}"
                    }
                    error("Pixel Buds rejected ANC change: $reasonText")
                }
            }
            error("Timed out waiting for Fast Pair ANC ACK.")
        } finally {
            runCatching { socket.close() }
            runCatching { reader?.join(300L) }
        }
    }

    /**
     * Sets Noise Control mode using the last known working transport first (or Maestro first on
     * cold start), automatically falling back to the alternate transport if busy or rejected.
     */
    fun setAncMode(
        context: Context,
        modeStr: String,
        trace: MutableList<String> = mutableListOf(),
    ): String {
        val preferFastPair = getPreferredTransport(context) == "FastPair"
        if (preferFastPair) {
            val fpErr = try {
                setAncFastPair(context, modeStr, trace)
                savePreferredTransport(context, "FastPair")
                return "Fast Pair"
            } catch (e: Exception) {
                trace.add("Fast Pair ANC failed (${e.message}); trying Maestro…")
                e
            }
            return try {
                val ancVal = maestroAncEnumForMode(modeStr)
                writeSetting(context, buildWriteVarintSetting(13, ancVal), trace)
                savePreferredTransport(context, "Maestro")
                "Maestro"
            } catch (maestroErr: Exception) {
                error("ANC failed on both Fast Pair (${fpErr.message}) and Maestro (${maestroErr.message})")
            }
        }

        val maestroErr = try {
            val ancVal = maestroAncEnumForMode(modeStr)
            writeSetting(context, buildWriteVarintSetting(13, ancVal), trace)
            savePreferredTransport(context, "Maestro")
            return "Maestro"
        } catch (e: Exception) {
            trace.add("Maestro ANC failed (${e.message}); trying Fast Pair Message Stream…")
            e
        }

        return try {
            setAncFastPair(context, modeStr, trace)
            savePreferredTransport(context, "FastPair")
            "Fast Pair"
        } catch (fpErr: Exception) {
            error("ANC failed on both Maestro (${maestroErr.message}) and Fast Pair (${fpErr.message})")
        }
    }

    fun readStatusFastPair(
        context: Context,
        trace: MutableList<String> = mutableListOf(),
    ): BudsStatus {
        val dev = findPixelBuds(context)
            ?: error("No paired Pixel Buds found. Pair your Pixel Buds Pro / Pro 2 first.")
        val (socket, _) = openRfcommSocket(context, dev, FAST_PAIR_STREAM_UUID, FAST_PAIR_FALLBACK_CHANNEL, trace)
        val queue = LinkedBlockingQueue<FastPairMessage>()
        var reader: Thread? = null
        try {
            val input = socket.inputStream
            val output = socket.outputStream
            reader = startFastPairReader(input, queue, trace)

            output.write(encodeFastPairMessage(FP_GROUP_HEARABLE, FP_CODE_GET_ANC))
            output.flush()

            var left = -1
            var right = -1
            var caseBat = -1
            var ancMode = "Unknown"

            val deadline = System.currentTimeMillis() + 1800L
            while (System.currentTimeMillis() < deadline && (left < 0 || ancMode == "Unknown")) {
                val rem = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
                val msg = queue.poll(rem.coerceAtMost(250L), TimeUnit.MILLISECONDS) ?: continue
                trace.add("FP RX: grp=0x${msg.group.toString(16)} code=0x${msg.code.toString(16)} len=${msg.data.size}")
                if (msg.group == FP_GROUP_HEARABLE && msg.code == FP_CODE_NOTIFY_ANC && msg.data.size >= 4) {
                    ancMode = ancModeNameFromFastPairBit(msg.data[3].toInt() and 0xFF)
                } else if (msg.group == FP_GROUP_DEVICE_INFO && msg.code == FP_CODE_BATTERY_UPDATE && msg.data.size >= 3) {
                    val l = msg.data[0].toInt() and 0x7F
                    val r = msg.data[1].toInt() and 0x7F
                    val c = msg.data[2].toInt() and 0x7F
                    if (l in 0..100) left = l
                    if (r in 0..100) right = r
                    if (c in 0..100) caseBat = c
                }
            }
            return BudsStatus(left, right, caseBat, ancMode, transport = "Fast Pair")
        } finally {
            runCatching { socket.close() }
            runCatching { reader?.join(300L) }
        }
    }

    fun readBatteryAndAnc(
        context: Context,
        trace: MutableList<String> = mutableListOf(),
    ): BudsStatus {
        val preferFastPair = getPreferredTransport(context) == "FastPair"
        if (preferFastPair) {
            val fpFirst = runCatching { readStatusFastPair(context, trace) }.getOrNull()
            if (fpFirst != null && (fpFirst.ancMode != "Unknown" || fpFirst.leftBattery >= 0 || fpFirst.rightBattery >= 0)) {
                savePreferredTransport(context, "FastPair")
                return fpFirst
            }
            trace.add("Fast Pair read incomplete; trying Maestro…")
        }

        var maestroStatus: BudsStatus? = null
        var maestroErr: Exception? = null
        try {
            maestroStatus = executeWithMaestro(context, trace) { ch, firmware, queue, output ->
                var left = -1
                var right = -1
                var caseBat = -1
                var ancMode = "Unknown"

                // 1. Read current ANC state (ALLEGRO_CURRENT_ANCR_STATE = 13)
                sendRpc(
                    output,
                    RpcPacket(
                        type = PACKET_REQUEST,
                        channelId = ch,
                        serviceId = SERVICE_MAESTRO,
                        methodId = METHOD_READ_SETTING,
                        payload = buildReadSetting(13),
                        callId = 0,
                    ),
                )
                // 2. Subscribe runtime info for battery snapshot
                sendRpc(
                    output,
                    RpcPacket(
                        type = PACKET_REQUEST,
                        channelId = ch,
                        serviceId = SERVICE_MAESTRO,
                        methodId = METHOD_SUBSCRIBE_RUNTIME_INFO,
                        callId = 0,
                    ),
                )

                val deadline = System.currentTimeMillis() + 2600L
                while (System.currentTimeMillis() < deadline && (left < 0 || ancMode == "Unknown")) {
                    val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
                    val pkt = queue.poll(remaining.coerceAtMost(300L), TimeUnit.MILLISECONDS) ?: continue
                    trace.add("RX status: type=${pkt.type} method=0x${pkt.methodId.toUInt().toString(16)} len=${pkt.payload.size}")
                    if (pkt.methodId == METHOD_READ_SETTING && pkt.payload.isNotEmpty()) {
                        ancMode = parseAncFromSettingsRsp(pkt.payload) ?: ancMode
                    } else if (pkt.methodId == METHOD_SUBSCRIBE_RUNTIME_INFO && pkt.payload.isNotEmpty()) {
                        val (c, l, r) = parseBatteryFromRuntimeInfo(pkt.payload)
                        if (c >= 0) caseBat = c
                        if (l >= 0) left = l
                        if (r >= 0) right = r
                    }
                }
                BudsStatus(left, right, caseBat, ancMode, firmware, ch, "Maestro")
            }
        } catch (e: Exception) {
            maestroErr = e
            trace.add("Maestro read failed (${e.message}); trying Fast Pair Message Stream…")
        }

        if (maestroStatus != null && maestroStatus.ancMode != "Unknown" && (maestroStatus.leftBattery >= 0 || maestroStatus.rightBattery >= 0)) {
            savePreferredTransport(context, "Maestro")
            return maestroStatus
        }

        // Supplement or fallback via Fast Pair Message Stream
        val fpStatus = if (preferFastPair) null else runCatching { readStatusFastPair(context, trace) }.getOrNull()
        if (maestroStatus != null && fpStatus != null) {
            return maestroStatus.copy(
                leftBattery = if (maestroStatus.leftBattery >= 0) maestroStatus.leftBattery else fpStatus.leftBattery,
                rightBattery = if (maestroStatus.rightBattery >= 0) maestroStatus.rightBattery else fpStatus.rightBattery,
                caseBattery = if (maestroStatus.caseBattery >= 0) maestroStatus.caseBattery else fpStatus.caseBattery,
                ancMode = if (maestroStatus.ancMode != "Unknown") maestroStatus.ancMode else fpStatus.ancMode,
                transport = "Maestro+FastPair",
            )
        }
        if (fpStatus != null) savePreferredTransport(context, "FastPair")
        return maestroStatus ?: fpStatus ?: throw (maestroErr ?: IllegalStateException("Could not read Pixel Buds status"))
    }

    // --- Protobuf Response Parsers ---

    fun parseFirmwareFromSoftwareInfo(bytes: ByteArray): String {
        val r = PbReader(bytes)
        while (r.hasMore()) {
            val tag = r.readVarint().toInt()
            val field = tag ushr 3
            val wire = tag and 0x7
            if (field == 0) break
            if (field == 4 && wire == 2) {
                val fwReader = PbReader(r.readBytes())
                while (fwReader.hasMore()) {
                    val ftag = fwReader.readVarint().toInt()
                    val ff = ftag ushr 3
                    val fw = ftag and 0x7
                    if (ff == 0) break
                    if (fw == 2 && ff in 1..3) {
                        val verReader = PbReader(fwReader.readBytes())
                        while (verReader.hasMore()) {
                            val vtag = verReader.readVarint().toInt()
                            val vf = vtag ushr 3
                            val vw = vtag and 0x7
                            if (vf == 2 && vw == 2) {
                                val s = verReader.readBytes().toString(Charsets.UTF_8).trim()
                                if (s.isNotEmpty()) return s
                            } else {
                                verReader.skipField(vw)
                            }
                        }
                    } else {
                        fwReader.skipField(fw)
                    }
                }
            } else {
                r.skipField(wire)
            }
        }
        return ""
    }

    private fun parseAncFromSettingsRsp(bytes: ByteArray): String? {
        val r = PbReader(bytes)
        while (r.hasMore()) {
            val tag = r.readVarint().toInt()
            val field = tag ushr 3
            val wire = tag and 0x7
            if (field == 0) break
            if (field == 4 && wire == 2) {
                val inner = PbReader(r.readBytes())
                while (inner.hasMore()) {
                    val itag = inner.readVarint().toInt()
                    if ((itag ushr 3) == 13 && (itag and 0x7) == 0) {
                        return when (inner.readVarint().toInt()) {
                            1 -> "Off"
                            2 -> "ANC"
                            3 -> "Transparency"
                            4 -> "Adaptive"
                            else -> "Unknown"
                        }
                    } else {
                        inner.skipField(itag and 0x7)
                    }
                }
            } else {
                r.skipField(wire)
            }
        }
        return null
    }

    private fun parseBatteryFromRuntimeInfo(bytes: ByteArray): Triple<Int, Int, Int> {
        var casePct = -1
        var leftPct = -1
        var rightPct = -1
        val r = PbReader(bytes)
        while (r.hasMore()) {
            val tag = r.readVarint().toInt()
            val field = tag ushr 3
            val wire = tag and 0x7
            if (field == 0) break
            if (field == 6 && wire == 2) { // RuntimeInfo.battery_info
                val bReader = PbReader(r.readBytes())
                while (bReader.hasMore()) {
                    val btag = bReader.readVarint().toInt()
                    val bf = btag ushr 3
                    val bw = btag and 0x7
                    if (bw == 2 && bf in 1..3) {
                        val level = parseDeviceBatteryLevel(bReader.readBytes())
                        when (bf) {
                            1 -> casePct = level
                            2 -> leftPct = level
                            3 -> rightPct = level
                        }
                    } else {
                        bReader.skipField(bw)
                    }
                }
            } else {
                r.skipField(wire)
            }
        }
        return Triple(casePct, leftPct, rightPct)
    }

    private fun parseDeviceBatteryLevel(bytes: ByteArray): Int {
        val r = PbReader(bytes)
        while (r.hasMore()) {
            val tag = r.readVarint().toInt()
            if ((tag ushr 3) == 1 && (tag and 0x7) == 0) {
                return r.readVarint().toInt()
            } else {
                r.skipField(tag and 0x7)
            }
        }
        return -1
    }
}
