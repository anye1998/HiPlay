package com.shilapi.xcertplay.hicar

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Which phones this car may dial.
 *
 * The eviction used to be random: a `StringSet` has no order, so "drop the oldest" dropped an
 * arbitrary address and the phone just used could be the one forgotten. The order is now stored
 * explicitly, and these cases pin the two things that matter — the newest is last, and an update
 * from a build that only wrote the set still sees its phones.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class HiCarPhoneRegistryTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun forgetEverything() = HiCarPhoneRegistry.forget(context)

    @Test
    fun aRememberedPhoneIsKnownAndIsTheLatest() {
        HiCarPhoneRegistry.remember(context, "aa:bb:cc:dd:ee:01")
        assertTrue(HiCarPhoneRegistry.known(context).contains("AA:BB:CC:DD:EE:01"))
        assertEquals("AA:BB:CC:DD:EE:01", HiCarPhoneRegistry.latest(context))
    }

    @Test
    fun theOldestIsTheOneDroppedNotAnArbitraryOne() {
        val addresses = (1..5).map { "AA:BB:CC:DD:EE:0$it" }
        for (address in addresses) HiCarPhoneRegistry.remember(context, address)
        val known = HiCarPhoneRegistry.known(context)
        assertEquals(4, known.size)
        assertFalse("the first one is the oldest and has to go", known.contains(addresses[0]))
        assertTrue("the one just used must survive", known.contains(addresses[4]))
        assertEquals(addresses[4], HiCarPhoneRegistry.latest(context))
    }

    @Test
    fun rememberingTheSamePhoneAgainMovesItToTheEnd() {
        val a = "AA:BB:CC:DD:EE:0A"
        val b = "AA:BB:CC:DD:EE:0B"
        val c = "AA:BB:CC:DD:EE:0C"
        val d = "AA:BB:CC:DD:EE:0D"
        val e = "AA:BB:CC:DD:EE:0E"
        for (address in listOf(a, b, c)) HiCarPhoneRegistry.remember(context, address)
        // a is the oldest; using it again makes b the oldest, so b is what the limit drops.
        HiCarPhoneRegistry.remember(context, a)
        HiCarPhoneRegistry.remember(context, d)
        HiCarPhoneRegistry.remember(context, e)
        val known = HiCarPhoneRegistry.known(context)
        assertEquals(4, known.size)
        assertFalse("b became the oldest when a was used again", known.contains(b))
        assertTrue(known.contains(a))
        assertEquals(e, HiCarPhoneRegistry.latest(context))
    }

    @Test
    fun somethingThatIsNotAnAddressIsIgnored() {
        HiCarPhoneRegistry.remember(context, "not an address")
        assertTrue(HiCarPhoneRegistry.known(context).isEmpty())
        assertNull(HiCarPhoneRegistry.latest(context))
    }

    @Test
    fun forgetClearsBothTheListAndTheLatest() {
        HiCarPhoneRegistry.remember(context, "AA:BB:CC:DD:EE:01")
        HiCarPhoneRegistry.forget(context)
        assertTrue(HiCarPhoneRegistry.known(context).isEmpty())
        assertNull(HiCarPhoneRegistry.latest(context))
        // A second forget, and a forget on a fresh install, must not throw.
        HiCarPhoneRegistry.forget(context)
    }

    @Test
    fun phonesRecordedByAnOlderBuildAreStillKnown() {
        // What the previous version left behind: the set, with no order anywhere.
        context.getSharedPreferences("hicar-phones", Context.MODE_PRIVATE).edit()
            .putStringSet("addresses", setOf("AA:BB:CC:DD:EE:09"))
            .apply()
        assertTrue(HiCarPhoneRegistry.known(context).contains("AA:BB:CC:DD:EE:09"))
        // The next session writes the ordered list, and the phone from before is carried into it.
        HiCarPhoneRegistry.remember(context, "AA:BB:CC:DD:EE:0A")
        assertEquals("AA:BB:CC:DD:EE:0A", HiCarPhoneRegistry.latest(context))
        assertTrue(HiCarPhoneRegistry.known(context).contains("AA:BB:CC:DD:EE:09"))
    }
}
