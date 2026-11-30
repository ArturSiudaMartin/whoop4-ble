package dev.whoop4.bloop.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WHOOP 5.0 frames from the MIT-licensed community fixtures github.com/LeonardSEO/wearable5.0
 * (fixtures/golden.json and protocol/whoop5_protocol.json). "real_" frames were captured from a band.
 */
class Gen5Test {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private val clientHello = "aa0108000001e67123019101363e5c8d"
    private val realR18 = "aa01740001003fb12f1280733d8401b69f266a66460066025a0265020000000000007b0a8d656463ff0012163cf6a439bf2924fd3ed763fe3e3200aa000000000000000000f7000901f10b0007010c020c00000000000000000000000000000000000000000000000100656f1e1e0000009d61a7c00000003e862817"
    private val realR26 = "aa015000010035412f1a80ad418401f0a3266aae470100c3c5050068faccfa8dfb46fc8bfd4cfebafedafe6dff56ffd5fffbff37ff6afce5f9d7f8dffa5efc98fddbfe5afe84fe15ff5cff405fb33c50080101006cb67c17"
    private val realHistoryEnd = "aa011c00010023d1316a0284a3266a0a373d00000041b601001000000000000044d21e3d"
    private val realtimeHr = "aa011400010021b12800803bb16a00003d02e8034c040000dd324f54"
    private val wristOn = "aa0110000100208130030901803bb16a00000000ad723be6"
    private val battery = "aa01240001002eb130090300803bb16a000014000241020000570f0000000000000000000000000097f7768e"
    private val historyComplete = "aa01080001002621310c03007feae44b"

    @Test fun encoderReproducesGoldenClientHello() {
        assertEquals(clientHello, hex(Framing.frame5(PacketType.COMMAND, 1, 0x91, byteArrayOf(0x01))))
    }

    @Test fun crc32OfGoldenFramesMatches() {
        for (h in listOf(clientHello, realR18, realR26, realHistoryEnd, realtimeHr, wristOn, battery, historyComplete)) {
            val f = unhex(h)
            val crc = Crc.crc32(f.copyOfRange(8, f.size - 4))
            assertEquals(h, hex(Framing.u32le(crc)), hex(f.copyOfRange(f.size - 4, f.size)))
        }
    }

    @Test fun gen5HeadersAreRecognised_gen4AreNot() {
        assertTrue(Packet.isGen5Header(unhex(realR18)))
        assertFalse(Packet.isGen5Header(Commands.sendHistoricalData()))
        assertFalse(Packet.parse(Commands.sendHistoricalData())!!.gen5)
    }

    @Test fun biometricRecordGivesHrAndRr() {
        val p = Packet.parse(unhex(realR18))!!
        assertTrue(p.gen5)
        assertEquals(PacketType.HISTORICAL_DATA, p.type)
        val r = HistoricalParser.parse(p)!!
        assertEquals(102, r.hr)
        assertEquals(listOf(602, 613), r.rrMs)
        assertEquals(1780916150L, r.timestamp)
        assertEquals(25443699L, r.sequence)
    }

    @Test fun opticalRecordIsNotAHeartRateSample() {
        assertNull(HistoricalParser.parse(Packet.parse(unhex(realR26))!!))
    }

    @Test fun historyEndTokenAndAck() {
        val m = MetadataParser.parse(Packet.parse(unhex(realHistoryEnd))!!)!!
        assertEquals(MetadataType.HISTORY_END, m.kind)
        assertEquals(112193L, m.trim)
        assertEquals("41b6010010000000", hex(m.endToken!!))
        val ack = Packet.parse(Commands.historicalDataResult5(m.endToken!!))!!
        assertTrue(ack.gen5)
        assertEquals(CommandNumber.HISTORICAL_DATA_RESULT, ack.cmd)
        assertEquals("0141b6010010000000", hex(ack.data))
    }

    @Test fun historyComplete() {
        assertEquals(MetadataType.HISTORY_COMPLETE, MetadataParser.parse(Packet.parse(unhex(historyComplete))!!)!!.kind)
    }

    @Test fun realtimeHr() {
        val r = RealtimeHr.parse(Packet.parse(unhex(realtimeHr))!!)!!
        assertEquals(61, r.hr)
        assertEquals(1790000000L, r.timestampS)
    }

    @Test fun events() {
        assertEquals("wrist_on", EventParser.parse(Packet.parse(unhex(wristOn))!!)!!.name)
        val b = EventParser.parse(Packet.parse(unhex(battery))!!)!!
        assertEquals(57.7, b.batteryPct!!, 0.001)
        assertNull(b.skinTempC)   // bytes 5-6 are millivolts on 5.0
    }

    @Test fun assemblerJoinsSplitGen5Frames() {
        val out = ArrayList<ByteArray>()
        val asm = FrameAssembler { out.add(it) }
        val f = unhex(realR18)
        f.toList().chunked(20).forEach { asm.feed(it.toByteArray()) }
        assertEquals(1, out.size)
        assertArrayEquals(f, out[0])
    }

    @Test fun gen4CommandsAreReencoded() {
        val p = Packet.parse(Framing.toGen5(Commands.sendHistoricalData()))
        assertNotNull(p); assertTrue(p!!.gen5)
        assertEquals(CommandNumber.SEND_HISTORICAL_DATA, p.cmd)
    }
}
