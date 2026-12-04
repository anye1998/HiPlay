package com.shilapi.xcertplay.hicar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * `ParaAudio` is the only thing that says what the phone will accept, and its `Codec` numbering is the
 * opposite of the one our own `OPTIONS` uses. Both halves get pinned down here.
 */
class HiCarMicFormatTest {
    @Test
    fun theAnnouncedProfileIsSixteenKilohertzMonoPcm() {
        val format = HiCarMicFormat.ANNOUNCED
        assertEquals(16_000, format.sampleRate)
        assertEquals(1, format.channels)
        assertEquals(HiCarMicCodec.PCM, format.codec)
        assertEquals("20 ms of mono 16-bit", 640, format.chunkBytes)
    }

    @Test
    fun aRequestWithoutPrefixesStillParses() {
        val format = HiCarMicFormat.parse("samplerate=48000,channelnum=1,format=16,codec=1")!!
        assertEquals(48_000, format.sampleRate)
        assertEquals(1, format.channels)
        assertEquals(HiCarMicCodec.PCM, format.codec)
        assertEquals("20 ms of 48 kHz mono 16-bit", 1_920, format.chunkBytes)
    }

    @Test
    fun codecZeroFromThePhoneMeansAacWhileOneMeansPcm() {
        assertEquals(HiCarMicCodec.AAC, HiCarMicFormat.parse("SampleRate=16000;ChannelNum=1;Codec=0")!!.codec)
        assertEquals(HiCarMicCodec.PCM, HiCarMicFormat.parse("SampleRate=16000;ChannelNum=1;Codec=1")!!.codec)
        assertEquals("and the OPTIONS header flips them back", 1, HiCarMicCodec.AAC.compressedFlag)
        assertEquals(0, HiCarMicCodec.PCM.compressedFlag)
    }

    @Test
    fun withoutACodecNumberTheBitrateDecides() {
        assertEquals(
            "256 kbps fits the phone's PCM rule",
            HiCarMicCodec.PCM,
            HiCarMicFormat.parse("SampleRate=16000;ChannelNum=1;Format=16")!!.codec,
        )
        assertEquals(
            "1.5 Mbps does not",
            HiCarMicCodec.AAC,
            HiCarMicFormat.parse("SampleRate=48000;ChannelNum=2;Format=16")!!.codec,
        )
    }

    @Test
    fun silenceFromThePhoneIsARequestForTheAnnouncedProfile() {
        assertEquals(HiCarMicFormat.ANNOUNCED, HiCarMicFormat.parse(null))
        assertEquals(HiCarMicFormat.ANNOUNCED, HiCarMicFormat.parse(""))
        assertEquals(HiCarMicFormat.ANNOUNCED, HiCarMicFormat.parse("   "))
    }

    @Test
    fun formatsThisUnitCannotRecordAreRejectedRatherThanApproximated() {
        assertNull("24-bit", HiCarMicFormat.parse("SampleRate=16000;Format=24;ChannelNum=1;Codec=1"))
        assertNull("96 kHz", HiCarMicFormat.parse("SampleRate=96000;Format=16;ChannelNum=1;Codec=1"))
        assertNull("six channels", HiCarMicFormat.parse("SampleRate=16000;Format=16;ChannelNum=6;Codec=1"))
        assertNull("unknown codec", HiCarMicFormat.parse("SampleRate=16000;Format=16;ChannelNum=1;Codec=7"))
        assertNull("non-numeric", HiCarMicFormat.parse("SampleRate=x;Format=16;ChannelNum=1"))
        assertNull("zero rate", HiCarMicFormat.parse("SampleRate=0;Format=16;ChannelNum=1"))
    }

    @Test
    fun stereoAt48kAsksForFourTimesTheBytesOfTheAnnouncedProfile() {
        val format = HiCarMicFormat.parse("SampleRate=48000;Format=16;ChannelNum=2;Codec=1")!!
        assertEquals(4, format.frameBytes)
        assertEquals(3_840, format.chunkBytes)
    }
}
