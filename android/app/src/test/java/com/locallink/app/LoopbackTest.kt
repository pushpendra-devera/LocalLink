package com.locallink.app

import com.locallink.app.net.TcpTransport
import com.locallink.app.session.CallState
import com.locallink.app.session.Cancellable
import com.locallink.app.session.ConnState
import com.locallink.app.session.Endpoint
import com.locallink.app.session.Scheduler
import com.locallink.app.session.SessionController
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * Two real controllers talking over real loopback sockets. Only WebRTC and NSD are faked, so this
 * covers framing, threading and the whole signaling exchange. It is not a two-phone test.
 */
class LoopbackTest {
  private class Phone(id: String, port: Int) {
    private val thread = Executors.newSingleThreadScheduledExecutor()
    val media = FakeMedia()
    val transport = TcpTransport(post = { thread.execute(it) }, preferredPort = port)
    val controller =
        SessionController(
            transport,
            FakeDiscovery(),
            media,
            object : Scheduler {
              override fun schedule(delayMs: Long, block: () -> Unit): Cancellable {
                val future = thread.schedule(block, delayMs, TimeUnit.MILLISECONDS)
                return Cancellable { future.cancel(false) }
              }

              override fun now() = System.nanoTime() / 1_000_000
            },
            id,
            { "ROOM22" },
        )

    fun <T> on(block: SessionController.() -> T): T = thread.submit<T> { controller.block() }.get()

    fun await(what: String, check: SessionController.() -> Boolean) {
      val deadline = System.currentTimeMillis() + 5_000
      while (System.currentTimeMillis() < deadline) {
        if (on(check)) return
        Thread.sleep(10)
      }
      fail("Timed out waiting for $what: ${on { snapshot }}")
    }

    fun stop() {
      on { shutdown() }
      thread.shutdown()
    }
  }

  @Test
  fun joinCallHangUpRedialAndHostStopOverRealSockets() {
    val host = Phone("host", 0)
    val client = Phone("client", 0)
    try {
      host.on { startHost() }
      host.await("listening") { snapshot.conn == ConnState.LISTENING }
      val endpoint = Endpoint("127.0.0.1", host.on { snapshot.port })

      client.on { join(endpoint, "ROOM22") }
      client.await("joined") { snapshot.conn == ConnState.JOINED }
      host.await("peer") { snapshot.conn == ConnState.JOINED }

      repeat(2) { round ->
        client.on { startCall() }
        host.await("ringing") { snapshot.call == CallState.INCOMING }
        host.on { acceptCall() }
        client.await("offer creation") {
          client.media.sessions.size == round + 1 && client.media.last.calls.contains("createOffer")
        }
        client.on { client.media.last.finishOffer() }
        host.await("offer") { host.media.last.calls.contains("acceptOffer") }
        host.on {
          host.media.last.finishRemote()
          host.media.last.finishAnswer()
        }
        client.await("answer") { client.media.last.calls.contains("acceptAnswer") }
        if (round == 0) client.on { hangUp() } else host.on { hangUp() }
        host.await("idle") { snapshot.call == CallState.IDLE }
        client.await("idle") { snapshot.call == CallState.IDLE }
      }

      host.on { stopHost() }
      client.await("host gone") { snapshot.conn == ConnState.FAILED }
    } finally {
      client.stop()
      host.stop()
    }
  }

  @Test
  fun fallsBackToAFreePortWhenThePreferredOneIsTaken() {
    ServerSocket(0).use { taken ->
      val host = Phone("host", taken.localPort)
      try {
        host.on { startHost() }
        host.await("listening") { snapshot.conn == ConnState.LISTENING }
        assertNotEquals(taken.localPort, host.on { snapshot.port })
      } finally {
        host.stop()
      }
    }
  }

  @Test
  fun refusedConnectionReportsFailure() {
    val port = ServerSocket(0).use { it.localPort }
    val client = Phone("client", 0)
    try {
      client.on { join(Endpoint("127.0.0.1", port), "ROOM22") }
      client.await("failure") { snapshot.conn == ConnState.FAILED }
      assertEquals(CallState.IDLE, client.on { snapshot.call })
    } finally {
      client.stop()
    }
  }
}
