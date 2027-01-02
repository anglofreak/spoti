/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

package com.music.spotui.desk

import com.music.spotui.tvsync.PhoneCompanionServer
import com.music.spotui.tvsync.TvLanDiscovery
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/** The addresses at which the listener's computers can reach this phone. */
object DeskAddresses {
    /** An address to type into a computer, with the port only when it is not the usual one. */
    data class Address(val text: String, val tailscale: Boolean)

    /** The one in the home network first, then the one that Tailscale gave the phone. */
    fun now(): List<String> = listOfNotNull(home(), tailscale()).distinct()

    /** The same for a page. */
    fun named(): List<Address> {
        val port = PhoneCompanionServer.boundPort.takeIf { it != 0 && it != PhoneCompanionServer.DEFAULT_PORT }
        val typed = { host: String -> if (port == null) host else "$host:$port" }
        val private = tailscale()
        return listOfNotNull(home()?.let { Address(typed(it), it == private) }, private?.let { Address(typed(it), true) }).distinct()
    }

    /** The address in the Wi-Fi or cable network. One that a mobile network or a VPN gave the phone cannot be reached from there. */
    private fun home(): String? {
        val host = TvLanDiscovery.advertisedHost() ?: return null
        val name = runCatching { NetworkInterface.getByInetAddress(InetAddress.getByName(host))?.name }.getOrNull().orEmpty()
        return host.takeIf { AWAY.none(name::startsWith) }
    }

    /**
     * The phone's address in the listener's Tailscale network, or null while it is not connected to one.
     * Mobile networks use the same range, so only the interface of a private network counts.
     */
    fun tailscale(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback && it.name.startsWith(TUNNEL) }
            .flatMap { it.inetAddresses.asSequence() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { isTailscale(it.address) }?.hostAddress
    }.getOrNull()

    /** Tailscale gives its devices addresses from 100.64.0.0/10. */
    internal fun isTailscale(address: ByteArray): Boolean =
        address.size == 4 && address[0].toInt() == 100 && (address[1].toInt() and 0xc0) == 0x40

    /** How Android names the interface of a VPN. */
    private const val TUNNEL = "tun"

    /** How the interfaces begin that lead to a mobile network or a VPN. */
    private val AWAY = listOf(TUNNEL, "rmnet", "v4-rmnet", "ccmni", "pdp", "ppp")
}
