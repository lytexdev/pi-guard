package de.lytex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnPlanTest {
    private fun steps(plan: VpnPlan, count: Int, valid: Boolean) =
        (1..count).map { plan.next(valid).let { step -> step.way to step.lastKey } }

    @Test
    fun eachWayGetsTheLastKeyThenTheStartingOne() {
        assertEquals(listOf(0 to true, 0 to false, 1 to true, 1 to false, 0 to true), steps(VpnPlan(2), 5, true))
    }

    @Test
    fun withoutALastKeyOnlyTheStartingOneIsTried() {
        assertEquals(listOf(0 to false, 1 to false, 0 to false), steps(VpnPlan(2), 3, false))
    }

    @Test
    fun aKeyThatRunsOutBetweenTwoStepsIsLeftAlone() {
        val plan = VpnPlan(1)
        assertTrue(plan.next(true).lastKey)
        assertFalse(plan.next(false).lastKey)
        assertFalse(plan.next(false).lastKey)
    }

    @Test
    fun theFirstRoundIsQuickThenItSlowsDown() {
        val plan = VpnPlan(2)
        val waits = (1..14).map { plan.next(false); plan.wait }
        assertEquals(listOf(8_000L, 8_000L, 16_000L, 16_000L, 32_000L), waits.take(5))
        assertEquals(VpnPlan.LONGEST_WAIT, waits.last())
    }

    @Test
    fun itStaysQuickWhileTwoKeysAreInQuestion() {
        val plan = VpnPlan(2)
        assertTrue((1..20).all { plan.next(true); plan.wait == VpnPlan.WAY_WAIT })
    }

    @Test
    fun aKeyIsOnlyTrustedForLessTimeThanThePiKeepsIt() {
        assertTrue(VpnPlan.KEY_VALID < 200_000L) // STALE_SECONDS in vpn/src/server.rs
        assertTrue(VpnPlan.keyValid(1_000, 1_000 + VpnPlan.KEY_VALID - 1))
        assertFalse(VpnPlan.keyValid(1_000, 1_000 + VpnPlan.KEY_VALID))
        assertFalse("a clock set back", VpnPlan.keyValid(5_000, 1_000))
    }

    @Test
    fun onlyAHomeAddressBecomesALocalWay() {
        assertEquals("192.168.1.5:51820", VpnPlan.localEndpoint("https://192.168.1.5:8443", "51820"))
        assertEquals("10.0.0.2:51820", VpnPlan.localEndpoint("https://10.0.0.2", "51820"))
        for (url in listOf("https://10.8.0.1:8443", "https://100.64.1.2:8443", "https://pi.example.org", "https://8.8.8.8", "https://[fd00::1]:8443", null)) {
            assertNull(url, VpnPlan.localEndpoint(url, "51820"))
        }
        assertNull(VpnPlan.localEndpoint("https://192.168.1.5:8443", null))
    }
}
