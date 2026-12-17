package com.locallink.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import com.locallink.app.session.Endpoint
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Socket

/**
 * Finds this phone's LAN address. Internet validation is deliberately ignored: a router or hotspot
 * with no internet is the normal case here.
 */
class LanMonitor(
    context: Context,
    private val handler: Handler,
    private val onChange: (address: String?, label: String) -> Unit,
) {
  private val connectivity = context.getSystemService(ConnectivityManager::class.java)
  private var last: Pair<String?, String>? = null

  private val refresh =
      object : Runnable {
        override fun run() {
          if (!started) return
          handler.removeCallbacks(this)
          publish()
          // A phone acting as the hotspot gets no ConnectivityManager callbacks, so also poll.
          handler.postDelayed(this, POLL_MS)
        }
      }

  private val callback =
      object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
          handler.post(refresh)
        }

        override fun onLost(network: Network) {
          handler.post(refresh)
        }

        override fun onLinkPropertiesChanged(
            network: Network,
            linkProperties: android.net.LinkProperties,
        ) {
          handler.post(refresh)
        }
      }

  private var started = false

  fun start() {
    if (started) return
    started = true
    val request =
        NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
    connectivity.registerNetworkCallback(request, callback)
    handler.post(refresh)
  }

  fun stop() {
    if (!started) return
    started = false
    try {
      connectivity.unregisterNetworkCallback(callback)
    } catch (_: IllegalArgumentException) {
      // Not registered.
    }
    handler.removeCallbacks(refresh)
  }

  /** Routes the client socket over Wi-Fi even when mobile data is the default network. */
  fun bindToLan(socket: Socket, endpoint: Endpoint) {
    val target = InetAddress.getByName(endpoint.host) // numeric address, no DNS lookup
    lanNetworks()
        .firstOrNull { network ->
          connectivity.getLinkProperties(network)?.routes?.any {
            !it.isDefaultRoute && it.matches(target)
          } == true
        }
        ?.let { network ->
          try {
            network.bindSocket(socket)
          } catch (_: IOException) {
            // Fall back to the default route rather than failing the connection.
          }
        }
  }

  @Suppress("DEPRECATION")
  private fun lanNetworks(): List<Network> =
      connectivity.allNetworks.filter { network ->
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return@filter false
        !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
      }

  private fun publish() {
    val current = current()
    if (current != last) {
      last = current
      onChange(current.first, current.second)
    }
  }

  private fun current(): Pair<String?, String> {
    for (network in lanNetworks()) {
      val address =
          connectivity
              .getLinkProperties(network)
              ?.linkAddresses
              ?.map { it.address }
              ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
      if (address != null) return address.hostAddress to "Wi-Fi / LAN"
    }
    return hotspotAddress()?.let { it to "Hotspot" } ?: (null to "")
  }

  private fun hotspotAddress(): String? =
      try {
        NetworkInterface.getNetworkInterfaces()
            ?.toList()
            .orEmpty()
            .filter { it.isUp && !it.isLoopback && LAN_INTERFACE.matches(it.name) }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress
      } catch (_: Exception) {
        null
      }

  private companion object {
    const val POLL_MS = 3_000L
    /** Wi-Fi, soft-AP, ethernet and USB tethering names; excludes mobile data and VPN. */
    val LAN_INTERFACE = Regex("(wlan|swlan|softap|ap|eth|rndis|ncm)[0-9_-]*.*")
  }
}
