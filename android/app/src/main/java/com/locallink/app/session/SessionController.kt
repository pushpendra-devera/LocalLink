package com.locallink.app.session

import com.locallink.app.protocol.Ice
import com.locallink.app.protocol.MediaFlags
import com.locallink.app.protocol.Message
import com.locallink.app.protocol.Type
import java.util.UUID

/**
 * The single authority for connection and call state on both sides.
 *
 * It is deliberately free of Android and WebRTC types so it can be unit tested on the JVM. It is
 * not thread safe: every method and callback must run on one thread (see AppGraph).
 *
 * Staleness rules: callbacks from a connection that is no longer current are ignored by comparing
 * the [Link] instance; messages and media callbacks for an old call are ignored by comparing the
 * call id; timers are cancelled when the thing they guard ends.
 */
class SessionController(
    private val transport: Transport,
    private val discovery: Discovery,
    private val media: MediaFactory,
    private val scheduler: Scheduler,
    private val clientId: String = UUID.randomUUID().toString(),
    private val newRoomId: () -> String = ::randomRoomId,
    private val onChange: (Snapshot) -> Unit = {},
) {
  var snapshot = Snapshot()
    private set

  /** The joined peer. Null while no room is shared. */
  private var link: Link? = null
  private val pending = mutableMapOf<Link, Cancellable>()
  private var peerClient: String? = null

  private var endpoint: Endpoint? = null
  private var lanAddress = ""
  private var connectAttempt: Cancellable? = null
  private var reconnectTimer: Cancellable? = null
  private var joinTimer: Cancellable? = null
  private var heartbeat: Cancellable? = null
  private var lastHeardMs = 0L
  private var everJoined = false
  /** Bumped whenever a connection attempt is abandoned, so late results are dropped. */
  private var generation = 0

  private var callId: String? = null
  private var session: MediaSession? = null
  private var sdpHandled = false
  private var remoteDescriptionSet = false
  private val pendingIce = mutableListOf<Ice>()
  private var ringTimer: Cancellable? = null
  private var connectTimer: Cancellable? = null
  private var mediaLossTimer: Cancellable? = null
  private var lastInbound = 0L
  private var background = false

  private val seenIds = LinkedHashSet<String>()

  private val linkListener =
      object : LinkListener {
        override fun onMessage(link: Link, message: Message) = receive(link, message)

        override fun onClosed(link: Link) = closed(link)
      }

  private val serverListener =
      object : ServerListener, LinkListener by linkListener {
        override fun onListening(port: Int) = listening(port)

        override fun onServerError(reason: String) {
          if (snapshot.role != Role.HOST) return
          shutdown()
          publish { copy(role = Role.HOST, conn = ConnState.FAILED, error = reason) }
        }

        override fun onConnection(link: Link) = accepted(link)
      }

  // ---- Host --------------------------------------------------------------------------------

  fun startHost() {
    if (snapshot.role == Role.HOST && snapshot.conn != ConnState.FAILED) return
    shutdown()
    publish { copy(role = Role.HOST, conn = ConnState.STARTING, roomId = newRoomId()) }
    transport.startServer(serverListener)
  }

  fun stopHost() {
    if (snapshot.role != Role.HOST) return
    shutdown()
  }

  private fun listening(port: Int) {
    if (snapshot.role != Role.HOST || snapshot.conn != ConnState.STARTING) return
    publish { copy(conn = ConnState.LISTENING, port = port, address = lanAddress) }
    advertise()
  }

  private fun advertise() {
    val room = snapshot.roomId
    discovery.unregister()
    publish { copy(advertised = false) }
    discovery.register(room, snapshot.port) { ok ->
      if (snapshot.role == Role.HOST && snapshot.roomId == room) {
        publish {
          copy(
              advertised = ok,
              notice = if (ok) notice else "Discovery unavailable. Share the address manually.",
          )
        }
      }
    }
  }

  private fun accepted(candidate: Link) {
    if (snapshot.role != Role.HOST || pending.size >= MAX_PENDING) {
      candidate.close()
      return
    }
    pending[candidate] =
        scheduler.schedule(JOIN_TIMEOUT_MS) {
          pending.remove(candidate)
          candidate.close()
        }
  }

  private fun handleJoin(candidate: Link, message: Message) {
    pending.remove(candidate)?.cancel()
    fun refuse(code: String) {
      candidate.send(newMessage(Type.ERROR, code = code))
      candidate.close()
    }
    if (message.type != Type.JOIN) return refuse("expected_join")
    if (message.room != snapshot.roomId) return refuse("wrong_room")
    val current = link
    if (current != null) {
      if (message.client != peerClient) return refuse("busy")
      // The same Client came back before we noticed its old socket had died.
      dropPeer("The other phone reconnected.")
    }
    link = candidate
    peerClient = message.client
    send(Type.JOIN_OK)
    startHeartbeat()
    publish { copy(conn = ConnState.JOINED, notice = "Client joined.", error = "") }
  }

  // ---- Client ------------------------------------------------------------------------------

  fun startDiscovery() {
    if (snapshot.role == Role.HOST) return
    publish { copy(discovering = true, services = emptyList()) }
    discovery.startDiscovery(
        onChange = { found -> publish { copy(services = found) } },
        onError = { reason -> publish { copy(discovering = false, error = reason) } },
    )
  }

  fun stopDiscovery() {
    discovery.stopDiscovery()
    publish { copy(discovering = false, services = emptyList()) }
  }

  fun join(target: Endpoint, room: String) {
    if (snapshot.role == Role.HOST) return
    val cleanRoom = room.trim().uppercase()
    val invalid = validateJoin(target, cleanRoom)
    if (invalid != null) {
      publish { copy(error = invalid) }
      return
    }
    shutdown(keepDiscovery = true)
    endpoint = target
    publish {
      copy(
          role = Role.CLIENT,
          roomId = cleanRoom,
          address = "",
          port = 0,
          conn = ConnState.CONNECTING,
      )
    }
    attemptConnect()
  }

  fun joinService(name: String) {
    val service = snapshot.services.firstOrNull { it.name == name }
    if (service == null) publish { copy(error = "That host is no longer visible. Refresh.") }
    else join(service.endpoint, service.room)
  }

  fun leave() {
    if (snapshot.role != Role.CLIENT) return
    shutdown()
  }

  fun retry() {
    when {
      snapshot.role == Role.HOST && snapshot.conn == ConnState.FAILED -> startHost()
      snapshot.role == Role.CLIENT &&
          (snapshot.conn == ConnState.FAILED || snapshot.conn == ConnState.RECONNECTING) -> {
        cancelConnectWork()
        publish { copy(conn = ConnState.CONNECTING, error = "", reconnectAttempt = 0) }
        attemptConnect()
      }
    }
  }

  private fun attemptConnect() {
    // A rediscovered service may have a new address after the network changed.
    snapshot.services
        .firstOrNull { it.room == snapshot.roomId }
        ?.let { endpoint = it.endpoint }
    val target = endpoint ?: return
    val mine = ++generation
    connectAttempt =
        transport.connect(target, linkListener) { opened ->
          if (mine != generation || snapshot.role != Role.CLIENT) {
            opened?.close()
          } else if (opened == null) {
            connectFailed("Host unreachable. Check both phones are on the same Wi-Fi or hotspot.")
          } else {
            // This handle cancels a pending connection by closing its socket.
            // Once connected, let Link.close flush BYE/HANGUP before closing.
            connectAttempt = null
            link = opened
            lastHeardMs = scheduler.now()
            publish { copy(conn = ConnState.JOINING, address = target.host, port = target.port) }
            opened.send(newMessage(Type.JOIN, client = clientId))
            joinTimer =
                scheduler.schedule(JOIN_TIMEOUT_MS) {
                  link?.close()
                  link = null
                  connectFailed("The host did not answer in time.")
                }
          }
        }
  }

  private fun connectFailed(reason: String) {
    cancelConnectWork()
    if (!everJoined) {
      publish { copy(conn = ConnState.FAILED, error = reason) }
      return
    }
    val next = snapshot.reconnectAttempt + 1
    if (next > BACKOFF_MS.size) {
      publish {
        copy(conn = ConnState.FAILED, error = "Could not reconnect. $reason", reconnectAttempt = 0)
      }
      return
    }
    publish { copy(conn = ConnState.RECONNECTING, reconnectAttempt = next, error = reason) }
    reconnectTimer = scheduler.schedule(BACKOFF_MS[next - 1]) { attemptConnect() }
  }

  private fun cancelConnectWork() {
    generation++
    connectAttempt?.cancel()
    connectAttempt = null
    reconnectTimer?.cancel()
    reconnectTimer = null
    joinTimer?.cancel()
    joinTimer = null
  }

  private fun joined() {
    joinTimer?.cancel()
    joinTimer = null
    val restored = everJoined
    everJoined = true
    startHeartbeat()
    if (snapshot.discovering) stopDiscovery()
    publish {
      copy(
          conn = ConnState.JOINED,
          reconnectAttempt = 0,
          error = "",
          notice = if (restored) "Connection restored. You can call again." else "Joined the room.",
          canRedial = restored,
      )
    }
  }

  // ---- Network -----------------------------------------------------------------------------

  /** [address] is null when the phone has no usable LAN interface. */
  fun onNetworkChanged(address: String?, label: String) {
    val previous = lanAddress
    lanAddress = address.orEmpty()
    val hadNetwork = snapshot.network.isNotEmpty()
    publish {
      copy(
          network = if (address == null) "" else label,
          address = if (role == Role.HOST) lanAddress else this.address,
      )
    }
    if (address == null) {
      if (hadNetwork && link != null) connectionLost("Local network lost.")
      return
    }
    when (snapshot.role) {
      Role.HOST ->
          if (address != previous && snapshot.port > 0) advertise()
      Role.CLIENT ->
          if (!hadNetwork && everJoined &&
              (snapshot.conn == ConnState.RECONNECTING || snapshot.conn == ConnState.FAILED)) {
            retry()
          }
      Role.NONE -> Unit
    }
  }

  // ---- Signaling ---------------------------------------------------------------------------

  private fun receive(from: Link, message: Message) {
    if (!remember(message.id)) return
    if (pending.containsKey(from)) return handleJoin(from, message)
    if (from !== link) return
    lastHeardMs = scheduler.now()

    if (message.type == Type.ERROR) return refused(message.code)
    if (message.room != snapshot.roomId) return

    when (message.type) {
      Type.PING -> send(Type.PONG)
      Type.PONG -> Unit
      Type.JOIN_OK ->
          if (snapshot.role == Role.CLIENT && snapshot.conn == ConnState.JOINING) joined()
      Type.BYE -> peerLeft()
      Type.JOIN, Type.ERROR -> Unit
      else -> if (snapshot.conn == ConnState.JOINED) receiveCall(message)
    }
  }

  private fun refused(code: String?) {
    if (snapshot.role != Role.CLIENT) return
    val reason =
        when (code) {
          "wrong_room" -> "Wrong room ID for this host."
          "busy" -> "The host is busy with another phone."
          else -> "The host refused the connection."
        }
    cancelConnectWork()
    teardownLink()
    // A returning client can be told "busy" briefly; keep retrying only in that case.
    if (everJoined && code == "busy") connectFailed(reason)
    else publish { copy(conn = ConnState.FAILED, error = reason) }
  }

  private fun peerLeft() {
    if (snapshot.role == Role.HOST) {
      dropPeer("The other phone left the room.")
    } else {
      cancelConnectWork()
      endCall("")
      teardownLink()
      everJoined = false
      publish { copy(conn = ConnState.FAILED, error = "The host closed the room.", notice = "") }
    }
  }

  private fun closed(which: Link) {
    pending.remove(which)?.cancel()
    if (which === link) connectionLost("Connection lost.")
  }

  private fun connectionLost(reason: String) {
    if (link == null) return
    if (snapshot.role == Role.HOST) {
      dropPeer("$reason Waiting for the other phone to return.")
      return
    }
    val wasJoined = snapshot.conn == ConnState.JOINED
    val hadCall = snapshot.call != CallState.IDLE
    cancelConnectWork()
    endCall("")
    teardownLink()
    if (wasJoined) {
      publish {
        copy(notice = if (hadCall) "Call dropped: $reason" else reason, reconnectAttempt = 0)
      }
      // Browse again while reconnecting: the Host may come back on a different address.
      startDiscovery()
    }
    connectFailed(reason)
  }

  /** Host only: forget the Client but keep the room open. */
  private fun dropPeer(reason: String) {
    endCall("")
    teardownLink()
    publish { copy(conn = ConnState.LISTENING, notice = reason) }
  }

  private fun teardownLink() {
    heartbeat?.cancel()
    heartbeat = null
    val old = link
    link = null
    peerClient = null
    old?.close()
  }

  private fun startHeartbeat() {
    heartbeat?.cancel()
    lastHeardMs = scheduler.now()
    heartbeat =
        scheduler.schedule(PING_MS) {
          if (link == null) return@schedule
          if (scheduler.now() - lastHeardMs > SILENCE_MS) {
            connectionLost("The other phone stopped responding.")
          } else {
            send(Type.PING)
            rescheduleHeartbeat()
          }
        }
  }

  private fun rescheduleHeartbeat() {
    val heard = lastHeardMs
    startHeartbeat()
    lastHeardMs = heard
  }

  // ---- Call --------------------------------------------------------------------------------

  fun startCall() {
    if (snapshot.role != Role.CLIENT ||
        snapshot.conn != ConnState.JOINED ||
        snapshot.call != CallState.IDLE) return
    val id = UUID.randomUUID().toString()
    callId = id
    publish { copy(call = CallState.OUTGOING, notice = "", error = "", canRedial = false) }
    send(Type.CALL_REQUEST, call = id)
    ringTimer =
        scheduler.schedule(RING_TIMEOUT_MS) {
          send(Type.CALL_CANCEL, call = id)
          endCall("No answer.", canRedial = true)
        }
  }

  fun cancelCall() {
    if (snapshot.call != CallState.OUTGOING) return
    send(Type.CALL_CANCEL, call = callId)
    endCall("Call cancelled.", canRedial = true)
  }

  fun acceptCall() {
    if (snapshot.role != Role.HOST || snapshot.call != CallState.INCOMING) return
    val id = callId ?: return
    ringTimer?.cancel()
    publish { copy(call = CallState.CONNECTING) }
    if (!openMedia(id)) return
    send(Type.CALL_ACCEPT, call = id)
    announceMedia()
    watchConnect(id)
  }

  fun rejectCall() {
    if (snapshot.call != CallState.INCOMING) return
    send(Type.CALL_REJECT, call = callId)
    endCall("Call declined.")
  }

  /** Safe to call any number of times, in any state. */
  fun hangUp() {
    when (snapshot.call) {
      CallState.IDLE -> Unit
      CallState.OUTGOING -> cancelCall()
      CallState.INCOMING -> rejectCall()
      else -> {
        send(Type.HANGUP, call = callId)
        endCall("Call ended.", canRedial = true)
      }
    }
  }

  private fun receiveCall(message: Message) {
    val id = message.call ?: return
    if (message.type == Type.CALL_REQUEST) {
      if (snapshot.role != Role.HOST) return
      if (snapshot.call != CallState.IDLE) {
        send(Type.CALL_REJECT, call = id, code = "busy")
        return
      }
      callId = id
      publish { copy(call = CallState.INCOMING, notice = "", error = "") }
      ringTimer =
          scheduler.schedule(RING_TIMEOUT_MS + 2_000) {
            send(Type.CALL_REJECT, call = id, code = "timeout")
            endCall("Missed call.")
          }
      return
    }

    // Everything below belongs to the current call only.
    if (id != callId) return
    val state = snapshot.call
    when (message.type) {
      Type.CALL_ACCEPT ->
          if (snapshot.role == Role.CLIENT && state == CallState.OUTGOING) {
            ringTimer?.cancel()
            publish { copy(call = CallState.CONNECTING) }
            if (!openMedia(id)) return
            announceMedia()
            watchConnect(id)
            session?.createOffer { sdp -> if (callId == id) send(Type.OFFER, call = id, sdp = sdp) }
          }
      Type.CALL_REJECT ->
          if (state == CallState.OUTGOING) {
            val why = if (message.code == "busy") "The host is busy." else "Call declined."
            endCall(why, canRedial = true)
          }
      Type.CALL_CANCEL -> endCall("The caller cancelled.")
      Type.OFFER ->
          if (snapshot.role == Role.HOST && state == CallState.CONNECTING && !sdpHandled) {
            sdpHandled = true
            session?.acceptOffer(
                message.sdp!!,
                onRemoteSet = { flushIce(id) },
                onAnswer = { sdp -> if (callId == id) send(Type.ANSWER, call = id, sdp = sdp) },
            )
          }
      Type.ANSWER ->
          if (snapshot.role == Role.CLIENT && state == CallState.CONNECTING && !sdpHandled) {
            sdpHandled = true
            session?.acceptAnswer(message.sdp!!) { flushIce(id) }
          }
      Type.ICE -> {
        val ice = message.ice ?: return
        if (remoteDescriptionSet) session?.addIce(ice)
        else if (pendingIce.size < MAX_PENDING_ICE) pendingIce.add(ice)
      }
      Type.HANGUP -> endCall("The other phone ended the call.", canRedial = true)
      Type.MEDIA_STATE -> {
        val flags = message.media ?: return
        publish {
          copy(remoteMuted = !flags.audio, remoteCameraOn = flags.video, remotePaused = flags.paused)
        }
      }
      else -> Unit
    }
  }

  private fun flushIce(id: String) {
    if (callId != id) return
    remoteDescriptionSet = true
    pendingIce.forEach { session?.addIce(it) }
    pendingIce.clear()
  }

  private fun openMedia(id: String): Boolean {
    val listener =
        object : MediaListener {
          override fun onLocalIce(ice: Ice) {
            if (callId == id) send(Type.ICE, call = id, ice = ice)
          }

          override fun onIceState(state: IceState) {
            if (callId == id) iceChanged(state)
          }

          override fun onStats(diagnostics: Diagnostics) {
            if (callId == id) statsChanged(diagnostics)
          }

          override fun onMediaError(reason: String) {
            if (callId == id) failCall(reason)
          }
        }
    return try {
      session = media.create(localFlags(), listener)
      true
    } catch (error: Exception) {
      failCall("Could not start camera or microphone: ${error.message}")
      false
    }
  }

  private fun watchConnect(id: String) {
    connectTimer =
        scheduler.schedule(CONNECT_TIMEOUT_MS) {
          if (callId == id) failCall("No media arrived. The network may block phone-to-phone traffic.")
        }
  }

  private fun failCall(reason: String) {
    send(Type.HANGUP, call = callId, code = "error")
    endCall("", canRedial = true)
    publish { copy(error = reason) }
  }

  private fun iceChanged(state: IceState) {
    publish { copy(ice = state) }
    when (state) {
      IceState.CONNECTED -> {
        mediaLossTimer?.cancel()
        mediaLossTimer = null
        if (snapshot.call == CallState.RECOVERING) {
          publish { copy(call = CallState.ACTIVE, notice = "Media restored.") }
        }
        promoteIfFlowing()
      }
      IceState.DISCONNECTED ->
          if (snapshot.call == CallState.ACTIVE) {
            publish { copy(call = CallState.RECOVERING, notice = "Media interrupted. Recovering…") }
            mediaLossTimer =
                scheduler.schedule(MEDIA_LOSS_MS) {
                  failCall("The media connection was lost. Call again when ready.")
                }
          }
      IceState.FAILED -> failCall("The media connection failed. Call again when ready.")
      else -> Unit
    }
  }

  private fun statsChanged(diagnostics: Diagnostics) {
    val inbound = diagnostics.audioIn + diagnostics.videoIn
    val flowing = inbound > lastInbound
    lastInbound = inbound
    publish { copy(diagnostics = diagnostics, remoteMedia = flowing) }
    promoteIfFlowing()
  }

  /** A call is only "live" once ICE is connected and packets are actually arriving. */
  private fun promoteIfFlowing() {
    if (snapshot.call == CallState.CONNECTING &&
        snapshot.ice == IceState.CONNECTED &&
        snapshot.remoteMedia) {
      connectTimer?.cancel()
      connectTimer = null
      publish { copy(call = CallState.ACTIVE, activeSinceMs = scheduler.now()) }
    }
  }

  private fun endCall(notice: String, canRedial: Boolean = false) {
    if (callId == null && snapshot.call == CallState.IDLE) return
    ringTimer?.cancel()
    connectTimer?.cancel()
    mediaLossTimer?.cancel()
    ringTimer = null
    connectTimer = null
    mediaLossTimer = null
    callId = null
    pendingIce.clear()
    sdpHandled = false
    remoteDescriptionSet = false
    lastInbound = 0
    val old = session
    session = null
    old?.close()
    publish {
      copy(
          call = CallState.IDLE,
          ice = IceState.NONE,
          remoteMedia = false,
          activeSinceMs = 0,
          muted = false,
          cameraOn = true,
          frontCamera = true,
          remoteMuted = false,
          remoteCameraOn = true,
          remotePaused = false,
          interrupted = false,
          diagnostics = Diagnostics(),
          notice = notice,
          canRedial = canRedial && role == Role.CLIENT,
      )
    }
  }

  // ---- Controls and lifecycle --------------------------------------------------------------

  fun setMuted(muted: Boolean) = changeFlags { copy(muted = muted) }

  fun setCameraOn(on: Boolean) = changeFlags { copy(cameraOn = on) }

  /** Another app took audio focus (for example a phone call). The user's mute choice is kept. */
  fun setInterrupted(interrupted: Boolean) {
    if (snapshot.interrupted == interrupted) return
    session?.setPlayout(!interrupted)
    changeFlags { copy(interrupted = interrupted) }
  }

  /** Backgrounded apps must not capture: camera and mic pause, the call stays up. */
  fun setBackground(value: Boolean) {
    if (background == value) return
    background = value
    changeFlags { this }
  }

  fun switchCamera() {
    val id = callId ?: return
    session?.switchCamera { front -> if (callId == id) publish { copy(frontCamera = front) } }
  }

  fun dismissNotice() = publish { copy(notice = "", error = "") }

  private fun localFlags() =
      MediaFlags(
          audio = !snapshot.muted && !snapshot.interrupted && !background,
          video = snapshot.cameraOn && !background,
          paused = background,
      )

  private fun changeFlags(change: Snapshot.() -> Snapshot) {
    publish(change)
    if (session == null) return
    session?.apply(localFlags())
    announceMedia()
  }

  private fun announceMedia() {
    val flags =
        MediaFlags(
            audio = !snapshot.muted && !snapshot.interrupted,
            video = snapshot.cameraOn,
            paused = background,
        )
    send(Type.MEDIA_STATE, call = callId, media = flags)
  }

  // ---- Plumbing ----------------------------------------------------------------------------

  /** Releases everything: call, sockets, server, advertisement. Idempotent. */
  fun shutdown(keepDiscovery: Boolean = false) {
    if (callId != null) send(Type.HANGUP, call = callId)
    if (link != null) send(Type.BYE)
    cancelConnectWork()
    endCall("")
    teardownLink()
    pending.forEach { (candidate, timer) ->
      timer.cancel()
      candidate.close()
    }
    pending.clear()
    if (snapshot.role == Role.HOST) {
      transport.stopServer()
      discovery.unregister()
    }
    if (!keepDiscovery) discovery.stopDiscovery()
    everJoined = false
    endpoint = null
    seenIds.clear()
    publish {
      Snapshot(
          network = network,
          services = if (keepDiscovery) services else emptyList(),
          discovering = keepDiscovery && discovering,
      )
    }
  }

  private fun newMessage(
      type: Type,
      call: String? = null,
      sdp: String? = null,
      ice: Ice? = null,
      media: MediaFlags? = null,
      code: String? = null,
      client: String? = null,
  ) =
      Message(
          type, snapshot.roomId, UUID.randomUUID().toString(), call, sdp, ice, media, code, client)

  private fun send(
      type: Type,
      call: String? = null,
      sdp: String? = null,
      ice: Ice? = null,
      media: MediaFlags? = null,
      code: String? = null,
  ) {
    if (type.needsCall && call == null) return
    link?.send(newMessage(type, call, sdp, ice, media, code))
  }

  private fun remember(id: String): Boolean {
    if (!seenIds.add(id)) return false
    if (seenIds.size > 512) seenIds.iterator().run { next(); remove() }
    return true
  }

  private fun publish(change: Snapshot.() -> Snapshot) {
    val next = snapshot.change()
    if (next == snapshot) return
    snapshot = next
    onChange(next)
  }

  companion object {
    const val JOIN_TIMEOUT_MS = 8_000L
    const val RING_TIMEOUT_MS = 30_000L
    const val CONNECT_TIMEOUT_MS = 20_000L
    const val MEDIA_LOSS_MS = 10_000L
    const val PING_MS = 2_000L
    const val SILENCE_MS = 8_000L
    val BACKOFF_MS = listOf(1_000L, 2_000L, 4_000L, 8_000L, 8_000L)
    private const val MAX_PENDING = 4
    private const val MAX_PENDING_ICE = 64
    private const val ROOM_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val ROOM = Regex("[A-Z0-9]{6}")
    private val IPV4 = Regex("""((25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(25[0-5]|2[0-4]\d|1?\d?\d)""")

    fun randomRoomId(): String {
      val random = java.security.SecureRandom()
      return (1..6).map { ROOM_ALPHABET[random.nextInt(ROOM_ALPHABET.length)] }.joinToString("")
    }

    fun validateJoin(target: Endpoint, room: String): String? =
        when {
          !IPV4.matches(target.host) -> "Enter the address as four numbers, like 192.168.1.5."
          target.port !in 1..65535 -> "Port must be between 1 and 65535."
          !ROOM.matches(room) -> "Room ID is 6 letters or digits."
          else -> null
        }
  }
}
