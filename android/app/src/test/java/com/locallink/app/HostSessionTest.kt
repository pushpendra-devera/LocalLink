package com.locallink.app

import com.locallink.app.protocol.Ice
import com.locallink.app.protocol.MediaFlags
import com.locallink.app.protocol.Message
import com.locallink.app.protocol.Type
import com.locallink.app.session.CallState
import com.locallink.app.session.ConnState
import com.locallink.app.session.IceState
import com.locallink.app.session.Role
import com.locallink.app.session.SessionController
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HostSessionTest {
  private val scheduler = FakeScheduler()
  private val transport = FakeTransport()
  private val discovery = FakeDiscovery()
  private val media = FakeMedia()
  private val host =
      SessionController(transport, discovery, media, scheduler, "host-id", { "ROOM22" })
  private lateinit var peer: FakeLink

  private fun message(
      type: Type,
      call: String? = null,
      room: String = "ROOM22",
      client: String? = null,
      id: String = UUID.randomUUID().toString(),
      sdp: String? = null,
      ice: Ice? = null,
      flags: MediaFlags? = null,
  ) = Message(type, room, id, call, sdp, ice, flags, null, client)

  private fun deliver(link: FakeLink, message: Message) = transport.server!!.onMessage(link, message)

  private fun connect(client: String = "client-a"): FakeLink {
    val link = FakeLink()
    transport.server!!.onConnection(link)
    deliver(link, message(Type.JOIN, client = client))
    return link
  }

  /** Keeps the peer talking so the heartbeat does not expire. */
  private fun alive(ms: Long) {
    var left = ms
    while (left > 0) {
      scheduler.advance(minOf(left, 2_000))
      left -= 2_000
      deliver(peer, message(Type.PING))
    }
  }

  private fun answerCall(call: String = "call-1") {
    deliver(peer, message(Type.CALL_REQUEST, call))
    host.acceptCall()
    deliver(peer, message(Type.OFFER, call, sdp = "offer"))
  }

  @Before
  fun startRoom() {
    host.onNetworkChanged("192.168.1.10", "Wi-Fi")
    host.startHost()
    transport.server!!.onListening(47100)
    peer = connect()
  }

  @Test
  fun publishesEndpointAndAdvertisesTheRoom() {
    assertEquals("192.168.1.10", host.snapshot.address)
    assertEquals(47100, host.snapshot.port)
    assertEquals("ROOM22" to 47100, discovery.registered)
    assertEquals(ConnState.JOINED, host.snapshot.conn)
    assertEquals(listOf(Type.JOIN_OK), peer.types())
  }

  @Test
  fun joinedRoomIsNotALiveCall() {
    assertEquals(CallState.IDLE, host.snapshot.call)
    assertFalse(host.snapshot.remoteMedia)
  }

  @Test
  fun refusesWrongRoomAndASecondClient() {
    val wrong = FakeLink()
    transport.server!!.onConnection(wrong)
    deliver(wrong, message(Type.JOIN, room = "OTHER2", client = "x"))
    assertEquals("wrong_room", wrong.sent.single().code)
    assertTrue(wrong.closed)

    val second = connect("client-b")
    assertEquals("busy", second.sent.single().code)
    assertTrue(second.closed)
    assertFalse(peer.closed)
  }

  @Test
  fun sameClientReconnectingReplacesItsDeadConnection() {
    val again = connect("client-a")
    assertTrue(peer.closed)
    assertEquals(listOf(Type.JOIN_OK), again.types())
    // The old socket closing later must not disturb the new one.
    transport.server!!.onClosed(peer)
    assertEquals(ConnState.JOINED, host.snapshot.conn)
  }

  @Test
  fun silentConnectionThatNeverJoinsIsDropped() {
    val idle = FakeLink()
    transport.server!!.onConnection(idle)
    alive(SessionController.JOIN_TIMEOUT_MS)
    assertTrue(idle.closed)
  }

  @Test
  fun rejectThenAcceptAFreshCallWithoutRestarting() {
    deliver(peer, message(Type.CALL_REQUEST, "first"))
    assertEquals(CallState.INCOMING, host.snapshot.call)
    host.rejectCall()
    assertEquals(CallState.IDLE, host.snapshot.call)
    assertTrue(media.sessions.isEmpty())

    answerCall("second")
    assertEquals(CallState.CONNECTING, host.snapshot.call)
    media.last.finishRemote()
    media.last.finishAnswer()
    assertEquals("second", peer.last(Type.ANSWER).call)
  }

  @Test
  fun earlyIceWaitsForTheRemoteDescription() {
    answerCall()
    deliver(peer, message(Type.ICE, "call-1", ice = Ice("0", 0, "a")))
    deliver(peer, message(Type.ICE, "call-1", ice = Ice("0", 0, "b")))
    assertTrue(media.last.ice.isEmpty())
    media.last.finishRemote()
    assertEquals(listOf("a", "b"), media.last.ice.map { it.candidate })
    deliver(peer, message(Type.ICE, "call-1", ice = Ice("0", 0, "c")))
    assertEquals(3, media.last.ice.size)
  }

  @Test
  fun queuedIceIsDiscardedWithItsCall() {
    answerCall("old")
    deliver(peer, message(Type.ICE, "old", ice = Ice("0", 0, "stale")))
    host.hangUp()
    answerCall("new")
    media.last.finishRemote()
    assertTrue(media.last.ice.isEmpty())
  }

  @Test
  fun delayedHangUpAndCandidatesForAnOldCallAreIgnored() {
    answerCall("old")
    host.hangUp()
    answerCall("new")
    deliver(peer, message(Type.HANGUP, "old"))
    deliver(peer, message(Type.CALL_CANCEL, "old"))
    deliver(peer, message(Type.ICE, "old", ice = Ice("0", 0, "x")))
    assertEquals(CallState.CONNECTING, host.snapshot.call)
    assertEquals(0, media.last.closes)
  }

  @Test
  fun staleMediaCallbacksCannotTouchTheNextCall() {
    answerCall("old")
    val old = media.last
    host.hangUp()
    answerCall("new")
    old.listener.onIceState(IceState.FAILED)
    old.listener.onLocalIce(Ice("0", 0, "old"))
    old.finishRemote()
    assertEquals(CallState.CONNECTING, host.snapshot.call)
    assertEquals(0, media.last.closes)
    assertFalse(peer.sent.any { it.type == Type.ICE })
  }

  @Test
  fun duplicateOffersAndRepeatedMessagesActOnce() {
    val request = message(Type.CALL_REQUEST, "c", id = "same")
    deliver(peer, request)
    host.acceptCall()
    host.acceptCall()
    deliver(peer, request)
    deliver(peer, message(Type.OFFER, "c", sdp = "one"))
    deliver(peer, message(Type.OFFER, "c", sdp = "two"))
    assertEquals(1, media.sessions.size)
    assertEquals(listOf("acceptOffer"), media.last.calls)
  }

  @Test
  fun hangUpIsIdempotentAndReleasesMediaOnce() {
    answerCall()
    repeat(3) { host.hangUp() }
    deliver(peer, message(Type.HANGUP, "call-1"))
    assertEquals(1, media.last.closes)
    assertEquals(1, peer.sent.count { it.type == Type.HANGUP })
    assertEquals(CallState.IDLE, host.snapshot.call)
  }

  @Test
  fun callIsActiveOnlyWhenIceConnectedAndPacketsArrive() {
    answerCall()
    media.last.listener.onIceState(IceState.CONNECTED)
    assertEquals(CallState.CONNECTING, host.snapshot.call)
    media.last.connectWithMedia()
    assertEquals(CallState.ACTIVE, host.snapshot.call)
    assertTrue(host.snapshot.activeSinceMs > 0)
  }

  @Test
  fun callFailsWhenNoMediaEverArrives() {
    answerCall()
    alive(SessionController.CONNECT_TIMEOUT_MS)
    assertEquals(CallState.IDLE, host.snapshot.call)
    assertEquals(1, media.last.closes)
    assertTrue(host.snapshot.error.startsWith("No media arrived"))
  }

  @Test
  fun briefIceLossRecoversButALongOneEndsTheCall() {
    answerCall()
    media.last.connectWithMedia()
    media.last.listener.onIceState(IceState.DISCONNECTED)
    assertEquals(CallState.RECOVERING, host.snapshot.call)
    media.last.listener.onIceState(IceState.CONNECTED)
    assertEquals(CallState.ACTIVE, host.snapshot.call)

    media.last.listener.onIceState(IceState.DISCONNECTED)
    alive(SessionController.MEDIA_LOSS_MS)
    assertEquals(CallState.IDLE, host.snapshot.call)
  }

  @Test
  fun unansweredInvitationTimesOut() {
    deliver(peer, message(Type.CALL_REQUEST, "c"))
    alive(SessionController.RING_TIMEOUT_MS + 4_000)
    assertEquals(CallState.IDLE, host.snapshot.call)
    assertEquals("timeout", peer.last(Type.CALL_REJECT).code)
  }

  @Test
  fun silentPeerIsDroppedAndTheRoomStaysOpen() {
    answerCall()
    scheduler.advance(SessionController.SILENCE_MS + SessionController.PING_MS)
    assertEquals(ConnState.LISTENING, host.snapshot.conn)
    assertEquals(CallState.IDLE, host.snapshot.call)
    assertEquals(1, media.last.closes)
    assertEquals("ROOM22", host.snapshot.roomId)
  }

  @Test
  fun cameraFailureEndsTheCallWithAnError() {
    media.failure = IllegalStateException("camera busy")
    deliver(peer, message(Type.CALL_REQUEST, "c"))
    host.acceptCall()
    assertEquals(CallState.IDLE, host.snapshot.call)
    assertTrue(host.snapshot.error.contains("camera busy"))
    assertEquals(Type.HANGUP, peer.sent.last().type)
  }

  @Test
  fun backgroundAndInterruptionPauseCaptureButKeepTheMuteChoice() {
    answerCall()
    host.setMuted(true)
    host.setBackground(true)
    assertEquals(MediaFlags(audio = false, video = false, paused = true), media.last.flags)
    assertTrue(peer.last(Type.MEDIA_STATE).media!!.paused)
    host.setBackground(false)
    assertEquals(MediaFlags(audio = false, video = true, paused = false), media.last.flags)

    host.setMuted(false)
    host.setInterrupted(true)
    assertFalse(media.last.flags.audio)
    host.setInterrupted(false)
    assertTrue(media.last.flags.audio)
    assertTrue(media.last.calls.containsAll(listOf("playout=false", "playout=true")))
  }

  @Test
  fun remoteMediaStateIsReflected() {
    answerCall()
    deliver(peer, message(Type.MEDIA_STATE, "call-1", flags = MediaFlags(false, false, false)))
    assertTrue(host.snapshot.remoteMuted)
    assertFalse(host.snapshot.remoteCameraOn)
  }

  @Test
  fun stopHostCancelsEverythingAndReleasesTheListener() {
    answerCall()
    val waiting = FakeLink()
    transport.server!!.onConnection(waiting)
    host.stopHost()
    host.stopHost()
    assertEquals(Role.NONE, host.snapshot.role)
    assertEquals(1, media.last.closes)
    assertTrue(peer.closed && waiting.closed)
    assertEquals(listOf(Type.HANGUP, Type.BYE), peer.types().takeLast(2))
    assertNull(discovery.registered)
    assertNull(transport.server)
    assertEquals(0, scheduler.pending)
  }

  @Test
  fun repeatedCallsLeaveNoTimersOrOpenSessions() {
    repeat(5) {
      answerCall("call-$it")
      media.last.finishRemote()
      media.last.connectWithMedia()
      host.hangUp()
    }
    assertEquals(5, media.sessions.size)
    assertTrue(media.sessions.all { it.closes == 1 })
    assertEquals(1, scheduler.pending) // only the heartbeat
  }
}
