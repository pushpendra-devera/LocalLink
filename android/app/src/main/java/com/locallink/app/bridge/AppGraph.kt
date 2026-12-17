package com.locallink.app.bridge

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.locallink.app.media.AudioRouter
import com.locallink.app.media.WebRtcMedia
import com.locallink.app.net.LanMonitor
import com.locallink.app.net.NsdDiscovery
import com.locallink.app.net.TcpTransport
import com.locallink.app.session.Cancellable
import com.locallink.app.session.Scheduler
import com.locallink.app.session.SessionController
import com.locallink.app.session.Snapshot

/**
 * Process-wide wiring. One background thread runs the controller and every callback into it, which
 * is why the controller needs no locks and nothing blocks the UI thread.
 */
class AppGraph private constructor(context: Context) {
  private val thread = HandlerThread("locallink").apply { start() }
  val handler = Handler(thread.looper)

  /** Set by the React module while JavaScript is alive. Called on [handler]'s thread. */
  var listener: ((Snapshot) -> Unit)? = null

  private val scheduler =
      object : Scheduler {
        override fun schedule(delayMs: Long, block: () -> Unit): Cancellable {
          val task = Runnable(block)
          handler.postDelayed(task, delayMs)
          return Cancellable { handler.removeCallbacks(task) }
        }

        override fun now(): Long = SystemClock.elapsedRealtime()
      }

  private val lan: LanMonitor =
      LanMonitor(context, handler) { address, label -> controller.onNetworkChanged(address, label) }

  private val audio = AudioRouter(context, handler)

  val controller: SessionController =
      SessionController(
          transport =
              TcpTransport(
                  post = { handler.post(it) },
                  prepareClient = { socket, endpoint -> lan.bindToLan(socket, endpoint) },
              ),
          discovery = NsdDiscovery(context, handler),
          media = WebRtcMedia(context, handler, audio) { controller.setInterrupted(it) },
          scheduler = scheduler,
          onChange = { listener?.invoke(it) },
      )

  /** Registers the network callback; paired with [stop] by the React module's lifetime. */
  fun start() {
    handler.post { lan.start() }
  }

  fun stop() {
    handler.post {
      listener = null
      controller.shutdown()
      lan.stop()
    }
  }

  fun run(action: SessionController.() -> Unit) {
    handler.post { controller.action() }
  }

  fun resumed() {
    handler.post {
      controller.setBackground(false)
      audio.reclaim()
    }
  }

  companion object {
    @Volatile private var instance: AppGraph? = null

    fun get(context: Context): AppGraph =
        instance
            ?: synchronized(this) {
              instance ?: AppGraph(context.applicationContext).also { instance = it }
            }
  }
}
