package com.locallink.app.session

import com.locallink.app.protocol.Ice
import com.locallink.app.protocol.Message
import com.locallink.app.protocol.MediaFlags

enum class Role { NONE, HOST, CLIENT }

/** State of the signaling channel and room. Owned only by [SessionController]. */
enum class ConnState { IDLE, STARTING, LISTENING, CONNECTING, JOINING, JOINED, RECONNECTING, FAILED }

/** State of the current call. Owned only by [SessionController]. */
enum class CallState { IDLE, OUTGOING, INCOMING, CONNECTING, ACTIVE, RECOVERING }

enum class IceState { NONE, CHECKING, CONNECTED, DISCONNECTED, FAILED }

data class Endpoint(val host: String, val port: Int)

data class Service(val name: String, val room: String, val endpoint: Endpoint)

/** Counts and candidate types only. Never SDP or addresses. */
data class Diagnostics(
    val localCandidate: String = "",
    val remoteCandidate: String = "",
    val audioIn: Long = 0,
    val videoIn: Long = 0,
    val audioOut: Long = 0,
    val videoOut: Long = 0,
)

data class Snapshot(
    val role: Role = Role.NONE,
    val conn: ConnState = ConnState.IDLE,
    val call: CallState = CallState.IDLE,
    val roomId: String = "",
    val address: String = "",
    val port: Int = 0,
    val network: String = "",
    val advertised: Boolean = false,
    val discovering: Boolean = false,
    val services: List<Service> = emptyList(),
    val muted: Boolean = false,
    val cameraOn: Boolean = true,
    val frontCamera: Boolean = true,
    val remoteMuted: Boolean = false,
    val remoteCameraOn: Boolean = true,
    val remotePaused: Boolean = false,
    val interrupted: Boolean = false,
    val ice: IceState = IceState.NONE,
    val remoteMedia: Boolean = false,
    val activeSinceMs: Long = 0,
    val reconnectAttempt: Int = 0,
    val notice: String = "",
    val error: String = "",
    val canRedial: Boolean = false,
    val diagnostics: Diagnostics = Diagnostics(),
)

fun interface Cancellable {
  fun cancel()
}

/** All implementations must run the block on the controller's thread. */
interface Scheduler {
  fun schedule(delayMs: Long, block: () -> Unit): Cancellable

  fun now(): Long
}

/** One signaling TCP connection. */
interface Link {
  fun send(message: Message)

  /** Flushes queued writes, then closes. */
  fun close()
}

interface LinkListener {
  fun onMessage(link: Link, message: Message)

  fun onClosed(link: Link)
}

/** Listeners are always called back on the controller's thread. */
interface Transport {
  fun startServer(listener: ServerListener)

  fun stopServer()

  /** Returns immediately; reports through [onResult] with null on failure. */
  fun connect(endpoint: Endpoint, listener: LinkListener, onResult: (Link?) -> Unit): Cancellable
}

interface ServerListener : LinkListener {
  fun onListening(port: Int)

  fun onServerError(reason: String)

  fun onConnection(link: Link)
}

interface Discovery {
  fun register(room: String, port: Int, onResult: (Boolean) -> Unit)

  fun unregister()

  fun startDiscovery(onChange: (List<Service>) -> Unit, onError: (String) -> Unit)

  fun stopDiscovery()
}

/** Media callbacks arrive on the controller's thread. */
interface MediaListener {
  fun onLocalIce(ice: Ice)

  fun onIceState(state: IceState)

  fun onStats(diagnostics: Diagnostics)

  fun onMediaError(reason: String)
}

/** One peer connection plus its capture. Created per call, closed exactly once. */
interface MediaSession {
  fun createOffer(onSdp: (String) -> Unit)

  fun acceptOffer(sdp: String, onRemoteSet: () -> Unit, onAnswer: (String) -> Unit)

  fun acceptAnswer(sdp: String, onRemoteSet: () -> Unit)

  fun addIce(ice: Ice)

  fun apply(flags: MediaFlags)

  /** Silences remote audio while another app holds audio focus. */
  fun setPlayout(enabled: Boolean)

  fun switchCamera(onDone: (front: Boolean) -> Unit)

  fun close()
}

fun interface MediaFactory {
  fun create(initial: MediaFlags, listener: MediaListener): MediaSession
}
