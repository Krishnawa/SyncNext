package com.homelab.tgsync.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

object Network {
    /** True on Wi-Fi or Ethernet, including when a VPN such as Tailscale runs on top of it. */
    fun onWifiOrEthernet(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val active = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        fun local(c: NetworkCapabilities) = c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        if (local(active)) return true
        if (active.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return false
        // A VPN that does not report what it runs over: look at the networks underneath.
        @Suppress("DEPRECATION")
        return active.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            manager.allNetworks.mapNotNull { manager.getNetworkCapabilities(it) }.any { local(it) }
    }
}
