package app.geminibridge.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class P2pPeerMatcherTest {
    @Test
    fun matchesPeerByMacSuffixOrOfficialName() {
        assertTrue(
            P2pPeerMatcher.matchesPairedPeer(
                peerName = "M08T_020000AABBCC",
                peerAddress = "06:00:00:AA:BB:CC",
                pairedName = "M08T_BBCC",
                pairedMac = "02:00:00:AA:BB:CC",
            ),
        )
        assertTrue(
            P2pPeerMatcher.matchesPairedPeer(
                peerName = "W610_BBCC",
                peerAddress = "AA:BB:CC:DD:EE:FF",
                pairedName = null,
                pairedMac = "02:00:00:AA:BB:CC",
            ),
        )
        assertFalse(
            P2pPeerMatcher.matchesPairedPeer(
                peerName = "LivingRoomTV",
                peerAddress = "11:22:33:44:55:66",
                pairedName = "M08T_BBCC",
                pairedMac = "02:00:00:AA:BB:CC",
            ),
        )
    }

    @Test
    fun verifiesP2pInterfaceByNameOrSubnet() {
        assertEquals("192.168.49.", P2pPeerMatcher.subnetPrefix("192.168.49.40"))
        assertTrue(P2pPeerMatcher.isVerifiedP2pInterface("p2p-wlan0-0", listOf("192.168.49.1"), "192.168.49.40"))
        assertTrue(P2pPeerMatcher.isVerifiedP2pInterface("wlan1", listOf("192.168.49.1"), "192.168.49.40"))
        assertFalse(P2pPeerMatcher.isVerifiedP2pInterface("wlan0", listOf("192.168.1.50"), "192.168.49.40"))
    }
}
