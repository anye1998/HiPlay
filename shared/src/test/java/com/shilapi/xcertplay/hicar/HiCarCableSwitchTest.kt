package com.shilapi.xcertplay.hicar

import com.shilapi.xcertplay.hicar.HiCarCableSwitch.Device
import com.shilapi.xcertplay.hicar.HiCarCableSwitch.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The wait that 2026-12-10 22:02 spent on a device that had already left.
 *
 * Every case below is one snapshot of the USB bus; the loop that takes them lives in
 * `HiCarWiredLink.awaitSwitch`.
 */
class HiCarCableSwitchTest {

    private fun ncm(name: String) = Device(name, ncm = true, phone = true)
    private fun phone(name: String) = Device(name, ncm = false, phone = true)
    private fun other(name: String) = Device(name, ncm = false, phone = false)

    @Test
    fun thePhoneComingBackInTheNcmLayoutIsFound() {
        val verdict = HiCarCableSwitch.look(
            source = "/001/008",
            stale = setOf("/001/007"),
            present = listOf(phone("/001/008"), ncm("/001/010")),
        )
        assertEquals(Verdict.Found("/001/010"), verdict)
    }

    @Test
    fun aDeviceThatWasAlreadyNcmBeforeTheSwitchIsNotTheAnswer() {
        // /001/007 was NCM before the block went out; if the phone has not switched yet, that old
        // object is still on the bus and must not be mistaken for the new one.
        val verdict = HiCarCableSwitch.look(
            source = "/001/008",
            stale = setOf("/001/007"),
            present = listOf(ncm("/001/007"), phone("/001/008")),
        )
        assertEquals(Verdict.Waiting, verdict)
    }

    @Test
    fun aPhoneThatIsStillThereIsWaitedForEvenWhenAnotherDeviceAppears() {
        // Two phones on one port: the one the block went to is the one being talked to.
        val verdict = HiCarCableSwitch.look(
            source = "/001/008",
            stale = emptySet(),
            present = listOf(phone("/001/008"), phone("/001/009")),
        )
        assertEquals(Verdict.Waiting, verdict)
    }

    @Test
    fun theSourceLeavingHandsOverToWhateverReplacedIt() {
        // This is the 22:02 case: the phone left the port four seconds in and came back as /001/009.
        val verdict = HiCarCableSwitch.look(
            source = "/001/008",
            stale = emptySet(),
            present = listOf(phone("/001/009")),
        )
        assertEquals(Verdict.Moved("/001/009"), verdict)
    }

    @Test
    fun theSourceLeavingWithNothingInItsPlaceIsReportedAsSuch() {
        val verdict = HiCarCableSwitch.look(
            source = "/001/008",
            stale = emptySet(),
            present = listOf(other("/001/005")),
        )
        assertEquals(Verdict.Moved(null), verdict)
    }

    @Test
    fun aDeviceThatIsNotAPhoneIsNeitherFoundNorTakenAsTheReplacement() {
        // An NCM device this side cannot recognise as the phone — a dock, a hub, a stick — is not the
        // answer, and driving it would spend the insertion on something that cannot answer.
        val verdict = HiCarCableSwitch.look(
            source = "/001/008",
            stale = emptySet(),
            present = listOf(Device("/001/005", ncm = true, phone = false)),
        )
        assertEquals(Verdict.Moved(null), verdict)
    }

    @Test
    fun anEmptyBusMeansTheSourceLeftWithNothingBehind() {
        val verdict = HiCarCableSwitch.look("/001/008", emptySet(), emptyList())
        assertEquals(Verdict.Moved(null), verdict)
    }
}
