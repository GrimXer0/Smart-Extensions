package com.diy.automations.ext.pixelbuds

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.CRC32

/**
 * Pure-Kotlin implementation of Google's Maestro protocol (HDLC + Pigweed RPC + Protobuf over
 * Bluetooth Classic RFCOMM) ported directly from qzed/pbpctrl & techmandan/pixel-buds.
 */
object MaestroProtocol {
    val MAESTRO_UUID: UUID = UUID.fromString("25e97ff7-24ce-4c4c-8951-f764a708f7b5")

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
    private const val PEER_MAESTRO_A = 10
    private const val PEER_MAESTRO_B = 13

    private val SERVICE_MAESTRO = hash65599("maestro_pw.Maestro")
    private val METHOD_GET_SOFTWARE_INFO = hash65599("GetSoftwareInfo")
    private val METHOD_WRITE_SETTING = hash65599("WriteSetting")
    private val METHOD_READ_SETTING = hash65599("ReadSetting")
    private val METHOD_SUBSCRIBE_RUNTIME_INFO = hash65599("SubscribeRuntimeInfo")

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

    data class BudsStatus(
        val leftBattery: Int = -1,
        val rightBattery: Int = -1,
        val caseBattery: Int = -1,
        val ancMode: String = "Unknown",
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
            21 -> PEER_MAESTRO_A to PEER_RIGHT_BT_CORE
            23 -> PEER_MAESTRO_B to PEER_CASE
            24 -> PEER_MAESTRO_B to PEER_LEFT_BT_CORE
            26 -> PEER_MAESTRO_B to PEER_RIGHT_BT_CORE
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
            while (pos < data.size) {
                val b = data[pos++].toInt() and 0xFF
                res = res or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) break
                shift += 7
            }
            return res
        }

        fun readFixed32(): Int {
            if (pos + 4 > data.size) return 0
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

    // --- Bluetooth RFCOMM Transport ---

    @SuppressLint("MissingPermission")
    fun findPixelBuds(context: Context): BluetoothDevice? {
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter = bm?.adapter ?: return null
        val bonded = adapter.bondedDevices.orEmpty()
        // Prefer bonded device advertising the Maestro UUID, fallback to Pixel Buds name match
        return bonded.firstOrNull { dev ->
            dev.uuids?.any { it.uuid == MAESTRO_UUID } == true
        } ?: bonded.firstOrNull { dev ->
            val n = dev.name.orEmpty().lowercase()
            n.contains("pixel buds")
        }
    }

    private fun readNextRpcPacket(input: InputStream, timeoutMs: Long = 2500L): RpcPacket? {
        val deadline = System.currentTimeMillis() + timeoutMs
        val frameBuf = ByteArrayOutputStream()
        var inFrame = false
        var escaping = false

        while (System.currentTimeMillis() < deadline) {
            val avail = runCatching { input.available() }.getOrDefault(0)
            if (avail <= 0) {
                Thread.sleep(15)
                continue
            }
            val b = input.read()
            if (b < 0) return null
            if (b == HDLC_FLAG) {
                if (inFrame && frameBuf.size() > 0) {
                    val decoded = decodeHdlcFrame(frameBuf.toByteArray())
                    frameBuf.reset()
                    escaping = false
                    if (decoded != null && decoded.control == HDLC_CONTROL_UI) {
                        return decodeRpcPacket(decoded.data)
                    }
                } else {
                    inFrame = true
                    frameBuf.reset()
                    escaping = false
                }
            } else if (inFrame) {
                if (escaping) {
                    frameBuf.write(b xor HDLC_ESCAPE_MASK)
                    escaping = false
                } else if (b == HDLC_ESCAPE) {
                    escaping = true
                } else {
                    frameBuf.write(b)
                }
            }
        }
        return null
    }

    private fun sendRpc(out: OutputStream, pkt: RpcPacket) {
        val pb = encodeRpcPacket(pkt)
        val frame = encodeHdlcFrame(addressForChannel(pkt.channelId), HDLC_CONTROL_UI, pb)
        out.write(frame)
        out.flush()
    }

    private fun resolveChannel(input: InputStream, output: OutputStream): Int {
        val channels = intArrayOf(19, 21, 18, 24, 26, 23)
        for (ch in channels) {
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
        val deadline = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadline) {
            val pkt = readNextRpcPacket(input, timeoutMs = 400L) ?: continue
            if (pkt.type == PACKET_RESPONSE && pkt.methodId == METHOD_GET_SOFTWARE_INFO && pkt.status == 0) {
                return pkt.channelId
            }
        }
        error("Pixel Buds Maestro channel did not respond. Make sure your Pixel Buds Pro / Pro 2 are connected.")
    }

    @SuppressLint("MissingPermission")
    fun executeWithBuds(context: Context, block: (channel: Int, input: InputStream, output: OutputStream) -> BudsStatus?): BudsStatus? {
        val dev = findPixelBuds(context)
            ?: error("No paired Pixel Buds Pro / Pro 2 found. Pair your Pixel Buds first.")
        var socket: BluetoothSocket? = null
        try {
            socket = dev.createInsecureRfcommSocketToServiceRecord(MAESTRO_UUID)
            socket.connect()
            val input = socket.inputStream
            val output = socket.outputStream
            val channel = resolveChannel(input, output)
            return block(channel, input, output)
        } finally {
            runCatching { socket?.close() }
        }
    }

    fun writeSetting(context: Context, payload: ByteArray) {
        executeWithBuds(context) { ch, input, output ->
            sendRpc(
                output,
                RpcPacket(
                    type = PACKET_REQUEST,
                    channelId = ch,
                    serviceId = SERVICE_MAESTRO,
                    methodId = METHOD_WRITE_SETTING,
                    payload = payload,
                    callId = 1,
                ),
            )
            val rsp = readNextRpcPacket(input, timeoutMs = 2500L)
            if (rsp != null && rsp.type == PACKET_SERVER_ERROR) {
                error("Pixel Buds rejected setting (status ${rsp.status})")
            }
            null
        }
    }

    fun readBatteryAndAnc(context: Context): BudsStatus {
        return executeWithBuds(context) { ch, input, output ->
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
                    callId = 2,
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
                    callId = 3,
                ),
            )

            val deadline = System.currentTimeMillis() + 3000L
            while (System.currentTimeMillis() < deadline && (left < 0 || ancMode == "Unknown")) {
                val pkt = readNextRpcPacket(input, timeoutMs = 600L) ?: continue
                if (pkt.methodId == METHOD_READ_SETTING && pkt.payload.isNotEmpty()) {
                    ancMode = parseAncFromSettingsRsp(pkt.payload) ?: ancMode
                } else if (pkt.methodId == METHOD_SUBSCRIBE_RUNTIME_INFO && pkt.payload.isNotEmpty()) {
                    val (c, l, r) = parseBatteryFromRuntimeInfo(pkt.payload)
                    if (c >= 0) caseBat = c
                    if (l >= 0) left = l
                    if (r >= 0) right = r
                }
            }
            BudsStatus(left, right, caseBat, ancMode)
        } ?: BudsStatus()
    }

    private fun parseAncFromSettingsRsp(bytes: ByteArray): String? {
        val r = PbReader(bytes)
        while (r.hasMore()) {
            val tag = r.readVarint().toInt()
            val field = tag ushr 3
            val wire = tag and 0x7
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
