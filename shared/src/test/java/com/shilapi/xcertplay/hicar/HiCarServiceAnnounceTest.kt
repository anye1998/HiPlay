package com.shilapi.xcertplay.hicar

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the phone is told about this car's services.
 *
 * Both announcements carry screen and audio numbers the phone acts on, and both have been wrong in
 * ways that only showed up on the car (a 480p desktop, navigation mixed into music). These assert the
 * shapes the reference implementation sends and that this phone was seen to accept.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class HiCarServiceAnnounceTest {

    @Test
    fun theSpeakerSaysItCanCarryMusicAndGuidanceApart() {
        val properties = announce(MASK_SPEAKER)
        assertEquals("speaker1", properties.getString("serviceId"))

        // All three are empty in the reference: everything the phone reads is in 2102.
        assertEquals("", properties.getJSONObject("properties").getString("2003"))
        assertEquals("", properties.getJSONObject("properties").getString("2004"))
        assertEquals("", properties.getJSONObject("properties").getString("2005"))

        val capabilities = JSONObject(properties.getJSONObject("properties").getString("2102"))
        assertEquals(0, capabilities.getJSONArray("codecs").length())
        assertEquals(0, capabilities.getJSONArray("profiles").length())
        assertEquals(0, capabilities.getInt("soundEffect"))
        assertFalse(capabilities.getJSONObject("currentVolume").getBoolean("a"))

        // The bus split, under the two named keys this phone reads. Numeric fields were tried first
        // and did nothing: navigation stayed mixed into music (2026-11-28).
        val extend = capabilities.getJSONObject("extendInfo")
        assertEquals("true", extend.getString("MultiAudioBusCap"))
        assertEquals("8:4096:1", extend.getString("MultiAudioBusPolicy"))
        assertFalse("the numeric spellings are not what the phone parses", extend.has("1000"))
        assertFalse(extend.has("1001"))
    }

    @Test
    fun theDisplayServiceCarriesTheCanvasAndItsDensity() {
        val properties = announce(MASK_DISPLAY, geometry = HiCarDisplayGeometry(HiCarDisplaySize(1920, 942), 288))
        assertEquals("display1", properties.getString("serviceId"))
        val display = properties.getJSONObject("properties")
        // 4001 is Android's density factor, not the ppi: 288 / 160.
        assertEquals(1.8, display.getDouble("4001"), 0.0001)
        assertEquals(1920, display.getInt("1009"))
        assertEquals(942, display.getInt("1010"))
    }

    @Test
    fun theDeviceObjectAlsoCarriesTheGeometry() {
        val identity = JSONObject()
        identity.put("deviceId", "0011223344556677")
        val business = business(HiCarDisplayGeometry(HiCarDisplaySize(1920, 942), 288))
        val reply = business.handle(
            HiCarCodes.DMSDP_MODULE_DEVICE.toLong(),
            HiCarCodes.DMSDP_TYPE_WILDCARD,
            withCommand(HiCarCodes.DMSDP_COMMAND_DEVICE_INFO, identity.toString().toByteArray()),
        ).single()
        val own = JSONObject(bodyOf(reply, HiCarCodes.DMSDP_COMMAND_DEVICE_INFO))
        val properties = own.getJSONObject("properties")
        assertEquals(1920, properties.getInt("1005"))
        assertEquals(942, properties.getInt("1006"))
        assertEquals(288, properties.getInt("1011"))
        assertEquals(1920, properties.getInt("1012"))
        assertEquals(942, properties.getInt("1013"))
        assertEquals("00040A04", properties.getString("2003"))
    }

    // ------------------------------------------------------------------ helpers

    private fun announce(mask: Int, geometry: HiCarDisplayGeometry = HiCarDisplayGeometry.DEFAULT): JSONObject {
        val business = business(geometry)
        business.handle(
            HiCarCodes.DMSDP_MODULE_DEVICE.toLong(),
            HiCarCodes.DMSDP_TYPE_WILDCARD,
            withCommand(
                HiCarCodes.DMSDP_COMMAND_DEVICE_INFO,
                JSONObject().put("deviceId", "0011223344556677").toString().toByteArray(),
            ),
        )
        val reply = business.handle(
            HiCarCodes.DMSDP_MODULE_DEVICE.toLong(),
            HiCarCodes.DMSDP_TYPE_WILDCARD,
            withCommand(HiCarCodes.DMSDP_COMMAND_SERVICE_REQUEST, byteArrayOf(0, 0, 0, mask.toByte())),
        ).single()
        return JSONObject(bodyOf(reply, HiCarCodes.DMSDP_COMMAND_SERVICE_ANNOUNCE))
    }

    private fun business(geometry: HiCarDisplayGeometry) = HiCarDeviceBusiness(
        deviceId = "0011223344556677",
        model = "00040A04",
        ownerAddress = "192.168.66.117",
        clientAddress = "192.168.66.47",
        onLog = {},
        displayReady = { true },
        speakerReady = { true },
        microphoneReady = { false },
        geometry = { geometry },
    )

    /** Every device-module body starts with the command as a varint. */
    private fun withCommand(command: Int, body: ByteArray): ByteArray =
        HiCarVarint.encode(command) + body

    /** Cuts the `$`-prefixed device packet down to its JSON body, checking the command on the way. */
    private fun bodyOf(packet: ByteArray, expectedCommand: Int): String {
        assertEquals('$'.code.toByte(), packet[0])
        var index = 11
        val command = packet[index].toInt() and 0x7F
        index++
        assertEquals(expectedCommand, command)
        return String(packet, index, packet.size - index)
    }

    private companion object {
        const val MASK_SPEAKER = 4
        const val MASK_DISPLAY = 8
    }
}
