package com.diy.automations.ext.pixelbuds

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** Verifies our Kotlin Maestro implementation matches qzed/pbpctrl's exact byte vectors. */
class MaestroProtocolTest {
    @Test
    fun hash65599MatchesPigweedKnownVectors() {
        assertEquals(0x7ede71ea, MaestroProtocol.hash65599("maestro_pw.Maestro"))
        assertEquals(0x7199fa44, MaestroProtocol.hash65599("GetSoftwareInfo"))
        assertEquals(0x2821adf5, MaestroProtocol.hash65599("SubscribeToSettingsChanges"))
    }

    @Test
    fun hdlcVarintMatchesPbpctrlTestVectors() {
        assertArrayEquals(byteArrayOf(0x01), MaestroProtocol.encodeHdlcVarint(0x00))
        assertArrayEquals(byteArrayOf(0x03), MaestroProtocol.encodeHdlcVarint(0x01))
        assertArrayEquals(byteArrayOf(0x68, 0x49), MaestroProtocol.encodeHdlcVarint(0x01234))
        assertArrayEquals(byteArrayOf(0x06, 0x08, 0x09), MaestroProtocol.encodeHdlcVarint(0x010203))
    }

    @Test
    fun hdlcFrameEncodeMatchesPbpctrlTestVectors() {
        val encoded = MaestroProtocol.encodeHdlcFrame(0x010203, 0x03, ByteArray(0))
        val expected = byteArrayOf(
            0x7e, 0x06, 0x08, 0x09, 0x03,
            0x8b.toByte(), 0x3b, 0xf7.toByte(), 0x42, 0x7e,
        )
        assertArrayEquals(expected, encoded)

        val payload = byteArrayOf(0x05, 0x06, 0x07, 0x7d, 0x7e, 0x7f, 0xff.toByte())
        val encoded2 = MaestroProtocol.encodeHdlcFrame(0x010203, 0x03, payload)
        val expected2 = byteArrayOf(
            0x7e, 0x06, 0x08, 0x09, 0x03, 0x05, 0x06, 0x07,
            0x7d, 0x5d, 0x7d, 0x5e, 0x7f, 0xff.toByte(),
            0xe6.toByte(), 0x2d, 0x17, 0xc6.toByte(), 0x7e,
        )
        assertArrayEquals(expected2, encoded2)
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
