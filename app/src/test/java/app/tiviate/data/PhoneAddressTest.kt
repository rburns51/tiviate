package app.tiviate.data

import app.tiviate.data.PhoneAddress.Candidate
import app.tiviate.data.PhoneAddress.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

/** Reddit (18 Dec 2026): "adding a playlist by phone/qr code isnt working. Url just doesn't open". */
class PhoneAddressTest {
    private fun pick(vararg c: Candidate) = PhoneAddress.pick(c.toList())

    @Test
    fun plainWifiShowsItsAddress() {
        assertEquals(listOf("192.168.1.9"), pick(Candidate("wlan0", "192.168.1.9", Kind.LAN, active = true)))
        assertEquals("as before, when Android isn't asked", listOf("192.168.1.9"), pick(Candidate("wlan0", "192.168.1.9")))
    }

    @Test
    fun nothingToShowWithoutANetwork() {
        assertEquals(emptyList<String>(), pick())
        assertEquals("loopback only", emptyList<String>(), pick(Candidate("lo", "127.0.0.1")))
    }

    /** Wi-Fi and Ethernet together: both are shown, the one in use first (only one was, whichever came first). */
    @Test
    fun wifiAndEthernetAreBothShownTheOneInUseFirst() {
        assertEquals(
            listOf("192.168.1.6", "192.168.1.5"),
            pick(Candidate("wlan0", "192.168.1.5", Kind.LAN), Candidate("eth0", "192.168.1.6", Kind.LAN, active = true)),
        )
    }

    /** A VPN on the TV: its address is never the one shown, whatever the interfaces are called or their order. */
    @Test
    fun aVpnAddressIsNeverShown() {
        assertEquals(
            "a USB Ethernet adapter after the tunnel",
            listOf("192.168.1.7"),
            pick(Candidate("tun0", "10.8.0.2", Kind.VPN, active = true), Candidate("usb0", "192.168.1.7", Kind.LAN)),
        )
        assertEquals("by name alone", listOf("192.168.1.7"), pick(Candidate("tun0", "10.8.0.2"), Candidate("usb0", "192.168.1.7")))
        assertEquals("only a VPN", emptyList<String>(), pick(Candidate("wg0", "10.8.0.2")))
    }

    /** Mobile data: its address came first when its interface did. Now it comes last, after Wi-Fi even when in use. */
    @Test
    fun aMobileNetworkAddressComesLast() {
        assertEquals(
            listOf("192.168.1.5", "10.54.3.2"),
            pick(Candidate("rmnet_data0", "10.54.3.2", Kind.MOBILE, active = true), Candidate("wlan0", "192.168.1.5", Kind.LAN)),
        )
        assertEquals("by name alone", listOf("192.168.1.5", "10.54.3.2"), pick(Candidate("rmnet_data0", "10.54.3.2"), Candidate("swlan0", "192.168.1.5")))
        assertEquals("a carrier's public address is no use", emptyList<String>(), pick(Candidate("rmnet_data0", "25.4.3.2", Kind.MOBILE, active = true)))
    }

    /** The test emulator's only network is eth0 10.0.2.15, which Android calls mobile: the panel must still open. */
    @Test
    fun aLoneNetworkAndroidCallsMobileIsStillShown() {
        assertEquals(listOf("10.0.2.15"), pick(Candidate("eth0", "10.0.2.15", Kind.MOBILE, active = true)))
    }

    /** Routers that hand out 100.64.x.x or public addresses: the panel said "connect this TV to your Wi-Fi". */
    @Test
    fun carrierGradeAndPublicLanAddressesAreShown() {
        assertEquals(listOf("100.72.3.4"), pick(Candidate("wlan0", "100.72.3.4", Kind.LAN, active = true)))
        assertEquals(listOf("100.72.3.4"), pick(Candidate("wlan0", "100.72.3.4")))
        assertEquals(listOf("145.20.3.4"), pick(Candidate("eth0", "145.20.3.4", Kind.LAN, active = true)))
        assertEquals("a home range first", listOf("192.168.1.5", "100.72.3.4"), pick(Candidate("wlan0", "100.72.3.4", Kind.LAN), Candidate("wlan0", "192.168.1.5", Kind.LAN)))
    }

    /** The TV's own hotspot or Wi-Fi Direct group came first when its interface did (wlan1 before wlan0). */
    @Test
    fun theNetworkInUseComesBeforeAHotspotAndWifiDirectIsLeftOut() {
        assertEquals(
            listOf("192.168.1.5", "192.168.43.1"),
            pick(Candidate("wlan1", "192.168.43.1"), Candidate("p2p-wlan0-0", "192.168.49.1"), Candidate("wlan0", "192.168.1.5", Kind.LAN, active = true)),
        )
    }

    /** No answer from the router (169.254), an IPv6-only network (192.0.0.4), IPv6 texts, rubbish: nothing to open. */
    @Test
    fun addressesNoPhoneCanOpenAreLeftOut() {
        assertEquals(emptyList<String>(), pick(
            Candidate("wlan0", "169.254.10.2", Kind.LAN, active = true), Candidate("v4-wlan0", "192.0.0.4"), Candidate("wlan0", "fe80::1%wlan0", Kind.LAN),
            Candidate("wlan0", "0.0.0.0"), Candidate("wlan0", "224.0.0.1"), Candidate("wlan0", ""), Candidate("wlan0", "1.2.3"), Candidate("wlan0", "999.1.1.1"),
        ))
    }

    @Test
    fun anAddressIsShownOnceAndTheListStaysShort() {
        assertEquals(listOf("192.168.1.5"), pick(Candidate("wlan0", "192.168.1.5", Kind.LAN, active = true), Candidate("wlan0", "192.168.1.5")))
        assertEquals(3, PhoneAddress.pick((1..9).map { Candidate("eth$it", "192.168.$it.2", Kind.LAN) }).size)
    }
}
