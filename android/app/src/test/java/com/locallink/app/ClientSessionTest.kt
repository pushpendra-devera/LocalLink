package com.locallink.app

import com.locallink.app.protocol.Ice
import com.locallink.app.protocol.Message
import com.locallink.app.protocol.Type
import com.locallink.app.session.CallState
import com.locallink.app.session.ConnState
import com.locallink.app.session.Endpoint
import com.locallink.app.session.Role
import com.locallink.app.session.Service
import com.locallink.app.session.SessionController
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClientSessionTest {
  private val scheduler = FakeScheduler()
  private val transport = FakeTransport()
  private val discovery = FakeDiscovery()
  private val media = FakeMedia()
  private val client =
      SessionController(transport, discovery, media, scheduler, "client-a", { "UNUSED" })
  private val endpoint = Endpoint("192.168.1.10", 47100)
  private lateinit var link: FakeLink

  private fun deliver(type: Type, call: String? = null, code: String? = null, sdp: String? = null) =
      transport.clientListener!!.onMessage(
          link,
          Message(type, "ROOM22", UUID.randomUUID().toString(), call, sdp = sdp, code = code))

  private fun join() {
    client.join(endpoint, "room22")
    link = transport.succeed()
    deliver(Type.JOIN_OK)
  }

  private fun call(): String {
    client.startCall()
    return link.last(Type.CALL_REQUEST).call!!
  }

  @Test
  fun rejectsInvalidInputBeforeConnecting() {
    client.join(Endpoint("router.local", 47100), "ROOM22")
    client.join(Endpoint("192.168.1.300", 47100), "ROOM22")
    client.join(Endpoint("192.168.1.3", 70000), "ROOM22")
    client.join(endpoint, "bad")
    assertTrue(transport.attempts.isEmpty())
    assertEquals(Role.NONE, client.snapshot.role)
    assertTrue(client.snapshot.error.isNotEmpty())
  }

  @Test
  fun joinsAndSendsItsIdentity() {
    join()
    assertEquals(ConnState.JOINED, client.snapshot.conn)
    assertEquals("client-a", link.sent.first { it.type == Type.JOIN }.client)
    assertEquals("ROOM22", link.sent.first().room)
  }

  @Test
  fun leavingJoinedRoomFlushesByeWithoutCancellingTheOpenSocket() {
    join()
    client.leave()
    assertEquals(0, transport.cancelled)
    assertEquals(Type.BYE, link.types().last())
    assertTrue(link.closed)
    assertEquals(0, scheduler.pending)
  }

  @Test
  fun unreachableHostFailsWithoutLoopingAndCanBeRetried() {
    client.join(endpoint, "ROOM22")
    transport.fail()
    assertEquals(ConnState.FAILED, client.snapshot.conn)
    scheduler.advance(60_000)
    assertEquals(1, transport.attempts.size)
    client.retry()
    assertEquals(2, transport.attempts.size)
  }

  @Test
  fun refusalsAreExplained() {
    for ((code, word) in listOf("wrong_room" to "Wrong room", "busy" to "busy")) {
      client.join(endpoint, "ROOM22")
      link = transport.succeed()
      deliver(Type.ERROR, code = code)
      assertEquals(ConnState.FAILED, client.snapshot.conn)
      assertTrue(client.snapshot.error.contains(word))
      assertTrue(link.closed)
    }
  }

  @Test
  fun silentHostTimesOutDuringJoin() {
    client.join(endpoint, "ROOM22")
    link = transport.succeed()
    scheduler.advance(SessionController.JOIN_TIMEOUT_MS)
    assertEquals(ConnState.FAILED, client.snapshot.conn)
    assertTrue(link.closed)
  }

  @Test
  fun offersOnlyAfterAcceptanceAndQueuesEarlyIce() {
    join()
    val id = call()
    assertTrue(media.sessions.isEmpty())
    deliver(Type.CALL_ACCEPT, id)
    media.last.finishOffer()
    assertEquals(id, link.last(Type.OFFER).call)
    transport.clientListener!!.onMessage(
        link, Message(Type.ICE, "ROOM22", "ice-1", id, ice = Ice("0", 0, "early")))
    assertTrue(media.last.ice.isEmpty())
    deliver(Type.ANSWER, id, sdp = "answer")
    media.last.finishRemote()
    assertEquals(1, media.last.ice.size)
  }

  @Test
  fun rejectionAllowsImmediateRetry() {
    join()
    val first = call()
    deliver(Type.CALL_REJECT, first)
    assertEquals(CallState.IDLE, client.snapshot.call)
    val second = call()
    assertEquals(CallState.OUTGOING, client.snapshot.call)
    deliver(Type.CALL_REJECT, first) // late duplicate for the old call
    assertEquals(CallState.OUTGOING, client.snapshot.call)
    assertTrue(first != second)
  }

  @Test
  fun cancelThenLateAcceptDoesNotStartMedia() {
    join()
    val id = call()
    client.cancelCall()
    deliver(Type.CALL_ACCEPT, id)
    assertTrue(media.sessions.isEmpty())
    assertEquals(CallState.IDLE, client.snapshot.call)
  }

  @Test
  fun startCallIsRefusedUnlessJoinedAndIdle() {
    client.startCall()
    client.join(endpoint, "ROOM22")
    client.startCall()
    assertEquals(CallState.IDLE, client.snapshot.call)
    link = transport.succeed()
    deliver(Type.JOIN_OK)
    client.startCall()
    client.startCall()
    assertEquals(1, link.sent.count { it.type == Type.CALL_REQUEST })
  }

  @Test
  fun lostConnectionReconnectsWithBackoffAndOffersRedial() {
    join()
    val id = call()
    deliver(Type.CALL_ACCEPT, id)
    transport.clientListener!!.onClosed(link)
    assertEquals(1, media.last.closes)
    assertEquals(ConnState.RECONNECTING, client.snapshot.conn)

    scheduler.advance(SessionController.BACKOFF_MS[0])
    assertEquals(2, transport.attempts.size)
    transport.fail()
    assertEquals(2, client.snapshot.reconnectAttempt)
    scheduler.advance(SessionController.BACKOFF_MS[1])
    link = transport.succeed()
    deliver(Type.JOIN_OK)
    assertEquals(ConnState.JOINED, client.snapshot.conn)
    assertEquals(CallState.IDLE, client.snapshot.call)
    assertTrue(client.snapshot.canRedial)
    assertEquals(1, media.sessions.size) // capture was not silently restarted
  }

  @Test
  fun reconnectStopsAfterTheLastAttempt() {
    join()
    transport.clientListener!!.onClosed(link)
    for (delay in SessionController.BACKOFF_MS) {
      scheduler.advance(delay)
      transport.fail()
    }
    assertEquals(ConnState.FAILED, client.snapshot.conn)
    scheduler.advance(120_000)
    assertEquals(1 + SessionController.BACKOFF_MS.size, transport.attempts.size)
  }

  @Test
  fun reconnectUsesTheRediscoveredAddress() {
    client.startDiscovery()
    discovery.onServices!!(listOf(Service("LocalLink-ROOM22", "ROOM22", endpoint)))
    client.joinService("LocalLink-ROOM22")
    link = transport.succeed()
    deliver(Type.JOIN_OK)
    transport.clientListener!!.onClosed(link)
    val moved = Endpoint("192.168.1.77", 47100)
    discovery.onServices!!(listOf(Service("LocalLink-ROOM22", "ROOM22", moved)))
    scheduler.advance(SessionController.BACKOFF_MS[0])
    assertEquals(moved, transport.attempts.last())
  }

  @Test
  fun leavingCancelsPendingRetriesAndNeverReconnects() {
    join()
    transport.clientListener!!.onClosed(link)
    client.leave()
    scheduler.advance(120_000)
    assertEquals(1, transport.attempts.size)
    assertEquals(0, scheduler.pending)
  }

  @Test
  fun aConnectionThatArrivesAfterLeavingIsClosed() {
    client.join(endpoint, "ROOM22")
    client.leave()
    val late = transport.succeed()
    assertTrue(late.closed)
    assertEquals(Role.NONE, client.snapshot.role)
  }

  @Test
  fun hostClosingTheRoomDoesNotTriggerReconnect() {
    join()
    deliver(Type.BYE)
    scheduler.advance(120_000)
    assertEquals(ConnState.FAILED, client.snapshot.conn)
    assertEquals(1, transport.attempts.size)
  }

  @Test
  fun losingTheNetworkDropsTheLinkAndRestoringItRetriesAtOnce() {
    client.onNetworkChanged("192.168.1.20", "Wi-Fi")
    join()
    client.onNetworkChanged(null, "")
    assertEquals(ConnState.RECONNECTING, client.snapshot.conn)
    client.onNetworkChanged("192.168.1.21", "Wi-Fi")
    assertEquals(2, transport.attempts.size)
  }
}
