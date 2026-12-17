package com.locallink.app.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import com.locallink.app.session.Discovery
import com.locallink.app.session.Endpoint
import com.locallink.app.session.Service
import java.net.Inet4Address

/** Android Network Service Discovery. All callbacks are re-posted to [handler]. */
@Suppress("DEPRECATION") // resolveService/getHost are the API 24-compatible calls.
class NsdDiscovery(context: Context, private val handler: Handler) : Discovery {
  private val nsd = context.getSystemService(NsdManager::class.java)
  private val multicastLock =
      context.applicationContext
          .getSystemService(WifiManager::class.java)
          .createMulticastLock("locallink")
          .apply { setReferenceCounted(false) }

  private var registration: NsdManager.RegistrationListener? = null
  private var browser: NsdManager.DiscoveryListener? = null
  private val found = linkedMapOf<String, Service>()
  private val resolveQueue = ArrayDeque<NsdServiceInfo>()
  private var resolving = false

  override fun register(room: String, port: Int, onResult: (Boolean) -> Unit) {
    unregister()
    val info =
        NsdServiceInfo().apply {
          serviceName = "LocalLink-$room"
          serviceType = SERVICE_TYPE
          this.port = port
          setAttribute("room", room)
        }
    val listener =
        object : NsdManager.RegistrationListener {
          override fun onServiceRegistered(info: NsdServiceInfo) = deliver(true)

          override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) = deliver(false)

          override fun onServiceUnregistered(info: NsdServiceInfo) = Unit

          override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit

          private fun deliver(ok: Boolean) {
            handler.post { if (registration === this) onResult(ok) }
          }
        }
    registration = listener
    try {
      nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
    } catch (_: RuntimeException) {
      registration = null
      onResult(false)
    }
  }

  override fun unregister() {
    registration?.let {
      try {
        nsd.unregisterService(it)
      } catch (_: IllegalArgumentException) {}
    }
    registration = null
  }

  override fun startDiscovery(onChange: (List<Service>) -> Unit, onError: (String) -> Unit) {
    stopDiscovery()
    val listener =
        object : NsdManager.DiscoveryListener {
          override fun onDiscoveryStarted(serviceType: String) = Unit

          override fun onDiscoveryStopped(serviceType: String) = Unit

          override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            handler.post {
              if (browser === this) {
                stopDiscovery()
                onError("Discovery could not start. Enter the address manually.")
              }
            }
          }

          override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

          override fun onServiceFound(info: NsdServiceInfo) {
            handler.post {
              if (browser !== this) return@post
              resolveQueue.add(info)
              resolveNext(this, onChange)
            }
          }

          override fun onServiceLost(info: NsdServiceInfo) {
            handler.post {
              if (browser !== this) return@post
              resolveQueue.removeAll { it.serviceName == info.serviceName }
              if (found.remove(info.serviceName) != null) onChange(found.values.toList())
            }
          }
        }
    browser = listener
    multicastLock.acquire()
    try {
      nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
    } catch (_: RuntimeException) {
      stopDiscovery()
      onError("Discovery could not start. Enter the address manually.")
    }
  }

  override fun stopDiscovery() {
    browser?.let {
      try {
        nsd.stopServiceDiscovery(it)
      } catch (_: IllegalArgumentException) {}
    }
    browser = null
    found.clear()
    resolveQueue.clear()
    resolving = false
    if (multicastLock.isHeld) multicastLock.release()
  }

  /** NsdManager allows only one resolve at a time on older releases, so queue them. */
  private fun resolveNext(owner: NsdManager.DiscoveryListener, onChange: (List<Service>) -> Unit) {
    if (resolving) return
    val next = resolveQueue.removeFirstOrNull() ?: return
    resolving = true
    nsd.resolveService(
        next,
        object : NsdManager.ResolveListener {
          override fun onServiceResolved(info: NsdServiceInfo) {
            handler.post {
              if (browser !== owner) return@post
              resolving = false
              toService(info)?.let {
                found[it.name] = it
                onChange(found.values.toList())
              }
              resolveNext(owner, onChange)
            }
          }

          override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
            handler.postDelayed(
                {
                  if (browser !== owner) return@postDelayed
                  resolving = false
                  if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE) resolveQueue.add(next)
                  resolveNext(owner, onChange)
                },
                RESOLVE_RETRY_MS,
            )
          }
        },
    )
  }

  private fun toService(info: NsdServiceInfo): Service? {
    val addresses =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) info.hostAddresses
        else listOfNotNull(info.host)
    val host = addresses.firstOrNull { it is Inet4Address }?.hostAddress ?: return null
    val room =
        info.attributes["room"]?.toString(Charsets.UTF_8)
            ?: info.serviceName.removePrefix("LocalLink-").take(6)
    return Service(info.serviceName, room, Endpoint(host, info.port))
  }

  private companion object {
    const val SERVICE_TYPE = "_locallink._tcp"
    const val RESOLVE_RETRY_MS = 500L
  }
}
