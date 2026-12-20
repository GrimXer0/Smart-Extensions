package com.diy.automations.ext.pixelbuds

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** Verifies our Kotlin Maestro & Fast Pair implementations match exact protocol byte vectors. */
class MaestroProtocolTest {
    @Test
    fun hash65599MatchesPigweedKnownVectors() {
        assertEquals(0x7ede71ea, MaestroProtocol.hash65599("maestro_pw.Maestro"))
        assertEquals(0x7199fa44, MaestroProtocol.hash65599("GetSoftwareInfo"))
        assertEquals(0x2821adf5, MaestroProtocol.hash65599("SubscribeToSettingsChanges"))
        assertEquals(0x9e8c9a1d.toInt(), MaestroProtocol.hash65599("WriteSetting"))
    }

    @Test
    fun hdlcVarintMatchesPbpctrlTestVectors() {
        assertArrayEquals(byteArrayOf(0x01), MaestroProtocol.encodeHdlcVarint(0x00))
        assertArrayEquals(byteArrayOf(0x03), MaestroProtocol.encodeHdlcVarint(0x01))
        assertArrayEquals(byteArrayOf(0x68, 0x49), MaestroProtocol.encodeHdlcVarint(0x01234))
        assertArrayEquals(byteArrayOf(0x06, 0x08, 0x09), MaestroProtocol.encodeHdlcVarint(0x010203))
        // Pixel Buds Pro 2 observed request addresses for channels 19, 21, 24, 26
        assertArrayEquals(byteArrayOf(0x00, 0x3b), MaestroProtocol.encodeHdlcVarint(MaestroProtocol.addressForChannel(19)))
        assertArrayEquals(byteArrayOf(0x00, 0x4b), MaestroProtocol.encodeHdlcVarint(MaestroProtocol.addressForChannel(21)))
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0x3d), MaestroProtocol.encodeHdlcVarint(MaestroProtocol.addressForChannel(24)))
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0x4d), MaestroProtocol.encodeHdlcVarint(MaestroProtocol.addressForChannel(26)))
    }

    @Test
    fun hdlcFrameEncodeAndStreamDecodeMatchRealWireCapture() {
        // Real Pixel Buds Pro 2 capture: WriteSetting(gesture_enable = false) on channel 21, call_id = 0
        val pkt = MaestroProtocol.RpcPacket(
            type = 0,
            channelId = 21,
            serviceId = MaestroProtocol.hash65599("maestro_pw.Maestro"),
            methodId = MaestroProtocol.hash65599("WriteSetting"),
            payload = MaestroProtocol.buildWriteBoolSetting(4, false),
            callId = 0,
        )
        val encoded = MaestroProtocol.encodeHdlcFrame(
            MaestroProtocol.addressForChannel(21),
            0x03,
            MaestroProtocol.encodeRpcPacket(pkt),
        )
        val expectedWire = byteArrayOf(
            0x7e, 0x00, 0x4b, 0x03, 0x10, 0x15, 0x1d, 0xea.toByte(), 0x71, 0xde.toByte(),
            0x7d, 0x5e, 0x25, 0x1d, 0x9a.toByte(), 0x8c.toByte(), 0x9e.toByte(),
            0x2a, 0x04, 0x22, 0x02, 0x20, 0x00, 0x53, 0x90.toByte(), 0x8d.toByte(), 0x4b, 0x7e,
        )
        assertArrayEquals(expectedWire, encoded)

        // Feed in tiny chunked slices (simulating fragmented RFCOMM reads) + back-to-back frame
        val decoder = MaestroProtocol.HdlcStreamDecoder()
        val combined = encoded + encoded
        val out = mutableListOf<MaestroProtocol.HdlcFrame>()
        var idx = 0
        while (idx < combined.size) {
            val slice = combined.copyOfRange(idx, (idx + 3).coerceAtMost(combined.size))
            out.addAll(decoder.feed(slice))
            idx += 3
        }
        assertEquals(2, out.size)
        val decoded = MaestroProtocol.decodeRpcPacket(out[0].data)
        assertEquals(21, decoded.channelId)
        assertEquals(pkt.serviceId, decoded.serviceId)
        assertEquals(pkt.methodId, decoded.methodId)
        assertArrayEquals(pkt.payload, decoded.payload)
    }

    @Test
    fun fastPairSetAncFrameMatchesSpec() {
        val frame = MaestroProtocol.buildFastPairSetAncMessage("ANC")
        assertEquals(24, frame.size)
        assertEquals(0x08.toByte(), frame[0])
        assertEquals(0x12.toByte(), frame[1])
        assertEquals(0x00.toByte(), frame[2])
        assertEquals(0x14.toByte(), frame[3])
        assertEquals(0x01.toByte(), frame[4])
        assertEquals(0xE8.toByte(), frame[5])
        assertEquals(0xE8.toByte(), frame[6])
        assertEquals(0x08.toByte(), frame[7])
        assertEquals("Transparency", MaestroProtocol.ancModeNameFromFastPairBit(0x80))
        assertEquals("Adaptive", MaestroProtocol.ancModeNameFromFastPairBit(0x40))
        assertEquals("Off", MaestroProtocol.ancModeNameFromFastPairBit(0x20))
        assertEquals("ANC", MaestroProtocol.ancModeNameFromFastPairBit(0x08))
    }

    @Test
    fun rpcPacketRoundTrips() {
        val pkt = MaestroProtocol.RpcPacket(
            type = 0,
            channelId = 19,
            serviceId = MaestroProtocol.hash65599("maestro_pw.Maestro"),
            methodId = MaestroProtocol.hash65599("WriteSetting"),
            payload = MaestroProtocol.buildWriteVarintSetting(13, 2),
            callId = 7,
        )
        val decoded = MaestroProtocol.decodeRpcPacket(MaestroProtocol.encodeRpcPacket(pkt))
        assertNotNull(decoded)
        assertEquals(19, decoded.channelId)
        assertEquals(pkt.serviceId, decoded.serviceId)
        assertEquals(pkt.methodId, decoded.methodId)
        assertEquals(7, decoded.callId)
        assertArrayEquals(pkt.payload, decoded.payload)
    }
}
