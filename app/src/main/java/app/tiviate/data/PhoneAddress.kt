package app.tiviate.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Which of this device's addresses a phone on the home network can open ("Easier with your phone"). [pick] is
 * plain logic over plain data, so tests can describe any box: Wi-Fi and Ethernet together, a VPN, mobile data.
 * Nothing here talks to the network; it only reads what Android already knows about its own interfaces.
 */
object PhoneAddress {
    /** What Android says an interface is; UNKNOWN when it isn't one of its networks (a hotspot, or no [Context]). */
    enum class Kind { LAN, MOBILE, VPN, UNKNOWN }

    /** One address of one interface. [active]: it is on the network Android sends traffic through by default. */
    data class Candidate(val iface: String, val host: String, val kind: Kind = Kind.UNKNOWN, val active: Boolean = false)

    /** The addresses to show, best first, and whether a VPN is on (it can keep the phone from reaching this device). */
    data class Reach(val hosts: List<String> = emptyList(), val vpn: Boolean = false)

    /**
     * The addresses worth showing, best first: the network in use, then other Wi-Fi or Ethernet, then interfaces
     * Android doesn't count as networks (a hotspot). Home ranges (192.168, 10, 172.16) come before carrier-grade
     * and public ones. Never a VPN's address (the phone can't reach it), nor loopback or 169.254 (no router
     * answered). A mobile network's address comes last and is not hidden: no other phone can open it, but some
     * boxes and every emulator call their only network "mobile", and hiding it would leave them with nothing.
     */
    fun pick(candidates: List<Candidate>): List<String> = candidates
        .filter { usable(it) }
        .sortedWith(compareBy({ tier(it) }, { range(it.host) }))
        .map { it.host }.distinct().take(MAX_SHOWN)

    private fun usable(c: Candidate): Boolean {
        val ip = parse(c.host) ?: return false
        if (c.kind == Kind.VPN) return false
        // Loopback, "this network", 169.254 (no DHCP answer), the 192.0.0.x of an IPv6-only network, multicast and up.
        if (ip[0] == 127 || ip[0] == 0 || ip[0] >= 224 || (ip[0] == 169 && ip[1] == 254) || (ip[0] == 192 && ip[1] == 0 && ip[2] == 0)) return false
        if (c.kind == Kind.LAN) return true
        if (mobile(c)) return range(c.host) == 0
        val name = c.iface.lowercase()
        if (NOT_HOME.any { name.startsWith(it) }) return false
        // Without Android's word for it, a public address is only believed on Wi-Fi or Ethernet.
        return range(c.host) < 2 || wired(name)
    }

    private fun tier(c: Candidate) = when {
        c.kind == Kind.LAN && c.active -> 0
        c.kind == Kind.LAN -> 1
        mobile(c) -> 4
        wired(c.iface.lowercase()) -> 2
        else -> 3
    }

    private fun mobile(c: Candidate) = c.kind == Kind.MOBILE || (c.kind == Kind.UNKNOWN && MOBILE_NAMES.any { c.iface.lowercase().startsWith(it) })

    private fun wired(name: String) = name.startsWith("wlan") || name.startsWith("eth")

    /** 0: a home range; 1: carrier-grade (100.64/10, some routers hand it out); 2: anything else. */
    private fun range(host: String): Int {
        val ip = parse(host) ?: return 2
        return when {
            ip[0] == 10 || (ip[0] == 192 && ip[1] == 168) || (ip[0] == 172 && ip[1] in 16..31) -> 0
            ip[0] == 100 && ip[1] in 64..127 -> 1
            else -> 2
        }
    }

    private fun parse(host: String): List<Int>? = host.split('.').takeIf { it.size == 4 }
        ?.map { part -> part.takeIf { it.length in 1..3 && it.all(Char::isDigit) }?.toInt()?.takeIf { it <= 255 } ?: return null }

    /** What this device has now. With a [context] Android says which interface is Wi-Fi, Ethernet, mobile or a VPN. */
    fun find(context: Context?): Reach {
        val kinds = HashMap<String, Pair<Kind, Boolean>>()
        var vpn = false
        runCatching {
            val cm = context?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching
            val active = cm.activeNetwork
            @Suppress("DEPRECATION") // allNetworks: read once, nothing is registered that could leak.
            for (network in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                val kind = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> Kind.VPN
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Kind.LAN
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Kind.MOBILE
                    else -> Kind.UNKNOWN
                }
                if (kind == Kind.VPN) vpn = true
                cm.getLinkProperties(network)?.interfaceName?.let { kinds[it] = kind to (network == active) }
            }
        }
        // With a VPN as the network in use, no Wi-Fi or Ethernet is "active": they keep their own order.
        val candidates = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .flatMap { nif ->
                    val (kind, active) = kinds[nif.name] ?: (Kind.UNKNOWN to false)
                    nif.inetAddresses.toList().filterIsInstance<Inet4Address>().mapNotNull { a -> a.hostAddress?.let { Candidate(nif.name, it, kind, active) } }
                }
        }.getOrDefault(emptyList())
        return Reach(pick(candidates), vpn)
    }

    /**
     * [find] now and again every [everyMs] while collected, passed on only when the answer changed. It is looked up on a
     * background thread and waits in real time, not on Compose's frame clock: a screen showing it has nothing to redraw
     * while the network stays the same, and a UI test's clock, which runs ahead while it waits for the screen to settle,
     * doesn't make it ask again and again.
     */
    fun updates(everyMs: Long, find: () -> Reach): Flow<Reach> = flow {
        while (true) {
            emit(find())
            delay(everyMs)
        }
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    private const val MAX_SHOWN = 3

    /** Interface names that are never the home network: tunnels, Wi-Fi Direct, containers. */
    private val NOT_HOME = listOf("lo", "tun", "tap", "ppp", "ipsec", "wg", "utun", "clat", "v4-", "dummy", "p2p", "docker", "veth", "br-", "sit", "gre", "ip6")

    /** Interface names of mobile data. */
    private val MOBILE_NAMES = listOf("rmnet", "ccmni", "pdp")
}
