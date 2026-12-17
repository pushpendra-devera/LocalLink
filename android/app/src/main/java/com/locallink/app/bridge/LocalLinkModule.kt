package com.locallink.app.bridge

import android.os.SystemClock
import android.view.WindowManager
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.LifecycleEventListener
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.UiThreadUtil
import com.facebook.react.bridge.WritableMap
import com.locallink.app.session.CallState
import com.locallink.app.session.Endpoint
import com.locallink.app.session.Role
import com.locallink.app.session.Snapshot
import com.locallink.app.spec.NativeLocalLinkSpec

/** Thin typed bridge: forwards actions to the controller and publishes its snapshots. */
class LocalLinkModule(context: ReactApplicationContext) :
    NativeLocalLinkSpec(context), LifecycleEventListener {
  private val graph = AppGraph.get(context)
  private var keepingScreenOn = false

  override fun initialize() {
    super.initialize()
    reactApplicationContext.addLifecycleEventListener(this)
    graph.start()
    graph.handler.post {
      graph.listener = { snapshot ->
        emitOnSnapshot(snapshot.toMap())
        keepScreenOn(snapshot.role == Role.HOST || snapshot.call != CallState.IDLE)
      }
    }
  }

  override fun invalidate() {
    reactApplicationContext.removeLifecycleEventListener(this)
    graph.stop()
    super.invalidate()
  }

  override fun onHostResume() = graph.resumed()

  override fun onHostPause() = graph.run { setBackground(true) }

  override fun onHostDestroy() = graph.run { shutdown() }

  override fun getSnapshot(promise: Promise) {
    graph.handler.post { promise.resolve(graph.controller.snapshot.toMap()) }
  }

  override fun startHost() = graph.run { startHost() }

  override fun stopHost() = graph.run { stopHost() }

  override fun startDiscovery() = graph.run { startDiscovery() }

  override fun stopDiscovery() = graph.run { stopDiscovery() }

  override fun joinByAddress(host: String, port: Double, room: String) = graph.run {
    join(Endpoint(host.trim(), port.toInt()), room)
  }

  override fun joinService(name: String) = graph.run { joinService(name) }

  override fun leave() = graph.run { leave() }

  override fun retry() = graph.run { retry() }

  override fun dismissNotice() = graph.run { dismissNotice() }

  override fun startCall() = graph.run { startCall() }

  override fun cancelCall() = graph.run { cancelCall() }

  override fun acceptCall() = graph.run { acceptCall() }

  override fun rejectCall() = graph.run { rejectCall() }

  override fun hangUp() = graph.run { hangUp() }

  override fun setMuted(muted: Boolean) = graph.run { setMuted(muted) }

  override fun setCameraOn(on: Boolean) = graph.run { setCameraOn(on) }

  override fun switchCamera() = graph.run { switchCamera() }

  private fun keepScreenOn(wanted: Boolean) {
    if (wanted == keepingScreenOn) return
    val activity = reactApplicationContext.currentActivity ?: return
    keepingScreenOn = wanted
    UiThreadUtil.runOnUiThread {
      val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
      if (wanted) activity.window.addFlags(flag) else activity.window.clearFlags(flag)
    }
  }

  private fun Snapshot.toMap(): WritableMap {
    val source = this
    return Arguments.createMap().apply {
      putString("role", source.role.name)
      putString("conn", source.conn.name)
      putString("call", source.call.name)
      putString("roomId", source.roomId)
      putString("address", source.address)
      putInt("port", source.port)
      putString("network", source.network)
      putBoolean("advertised", source.advertised)
      putBoolean("discovering", source.discovering)
      putArray(
          "services",
          Arguments.createArray().also { list ->
            source.services.forEach { service ->
              list.pushMap(
                  Arguments.createMap().apply {
                    putString("name", service.name)
                    putString("room", service.room)
                    putString("host", service.endpoint.host)
                    putInt("port", service.endpoint.port)
                  })
            }
          })
      putBoolean("muted", source.muted)
      putBoolean("cameraOn", source.cameraOn)
      putBoolean("frontCamera", source.frontCamera)
      putBoolean("remoteMuted", source.remoteMuted)
      putBoolean("remoteCameraOn", source.remoteCameraOn)
      putBoolean("remotePaused", source.remotePaused)
      putBoolean("interrupted", source.interrupted)
      putString("ice", source.ice.name)
      putBoolean("remoteMedia", source.remoteMedia)
      putDouble(
          "activeForMs",
          if (source.activeSinceMs == 0L) 0.0
          else (SystemClock.elapsedRealtime() - source.activeSinceMs).toDouble(),
      )
      putInt("reconnectAttempt", source.reconnectAttempt)
      putString("notice", source.notice)
      putString("error", source.error)
      putBoolean("canRedial", source.canRedial)
      putMap(
          "diagnostics",
          Arguments.createMap().apply {
            val d = source.diagnostics
            putString("localCandidate", d.localCandidate)
            putString("remoteCandidate", d.remoteCandidate)
            putDouble("audioIn", d.audioIn.toDouble())
            putDouble("videoIn", d.videoIn.toDouble())
            putDouble("audioOut", d.audioOut.toDouble())
            putDouble("videoOut", d.videoOut.toDouble())
          })
    }
  }
}
