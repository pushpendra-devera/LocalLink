package com.locallink.app

import com.locallink.app.protocol.Ice
import com.locallink.app.protocol.MediaFlags
import com.locallink.app.protocol.Message
import com.locallink.app.protocol.Type
import com.locallink.app.session.Cancellable
import com.locallink.app.session.Diagnostics
import com.locallink.app.session.Discovery
import com.locallink.app.session.Endpoint
import com.locallink.app.session.IceState
import com.locallink.app.session.Link
import com.locallink.app.session.LinkListener
import com.locallink.app.session.MediaFactory
import com.locallink.app.session.MediaListener
import com.locallink.app.session.MediaSession
import com.locallink.app.session.Scheduler
import com.locallink.app.session.ServerListener
import com.locallink.app.session.Service
import com.locallink.app.session.Transport

class FakeScheduler : Scheduler {
  private class Task(val at: Long, val block: () -> Unit)

  private val tasks = mutableListOf<Task>()
  private var time = 1_000L

  override fun schedule(delayMs: Long, block: () -> Unit): Cancellable {
    val task = Task(time + delayMs, block)
    tasks.add(task)
    return Cancellable { tasks.remove(task) }
  }

  override fun now() = time

  val pending get() = tasks.size

  fun advance(ms: Long) {
    val end = time + ms
    while (true) {
      val next = tasks.filter { it.at <= end }.minByOrNull { it.at } ?: break
      tasks.remove(next)
      time = next.at
      next.block()
    }
    time = end
  }
}

class FakeLink : Link {
  val sent = mutableListOf<Message>()
  var closed = false

  override fun send(message: Message) {
    sent.add(message)
  }

  override fun close() {
    closed = true
  }

  fun types() = sent.map { it.type }.filter { it != Type.PING && it != Type.PONG }

  fun last(type: Type) = sent.last { it.type == type }
}

class FakeTransport : Transport {
  var server: ServerListener? = null
  var serverStops = 0
  var clientListener: LinkListener? = null
  var attempts = mutableListOf<Endpoint>()
  private var result: ((Link?) -> Unit)? = null
  var cancelled = 0

  override fun startServer(listener: ServerListener) {
    server = listener
  }

  override fun stopServer() {
    serverStops++
    server = null
  }

  override fun connect(
      endpoint: Endpoint,
      listener: LinkListener,
      onResult: (Link?) -> Unit,
  ): Cancellable {
    attempts.add(endpoint)
    clientListener = listener
    result = onResult
    return Cancellable { cancelled++ }
  }

  fun succeed(): FakeLink = FakeLink().also { result!!(it) }

  fun fail() = result!!(null)
}

class FakeDiscovery : Discovery {
  var registered: Pair<String, Int>? = null
  var onServices: ((List<Service>) -> Unit)? = null

  override fun register(room: String, port: Int, onResult: (Boolean) -> Unit) {
    registered = room to port
    onResult(true)
  }

  override fun unregister() {
    registered = null
  }

  override fun startDiscovery(onChange: (List<Service>) -> Unit, onError: (String) -> Unit) {
    onServices = onChange
  }

  override fun stopDiscovery() {
    onServices = null
  }
}

class FakeMediaSession(val listener: MediaListener, initial: MediaFlags) : MediaSession {
  val calls = mutableListOf<String>()
  val ice = mutableListOf<Ice>()
  var flags = initial
  var closes = 0
  private var offerDone: ((String) -> Unit)? = null
  private var remoteSet: (() -> Unit)? = null
  private var answerDone: ((String) -> Unit)? = null

  override fun createOffer(onSdp: (String) -> Unit) {
    calls.add("createOffer")
    offerDone = onSdp
  }

  override fun acceptOffer(sdp: String, onRemoteSet: () -> Unit, onAnswer: (String) -> Unit) {
    calls.add("acceptOffer")
    remoteSet = onRemoteSet
    answerDone = onAnswer
  }

  override fun acceptAnswer(sdp: String, onRemoteSet: () -> Unit) {
    calls.add("acceptAnswer")
    remoteSet = onRemoteSet
  }

  override fun addIce(ice: Ice) {
    this.ice.add(ice)
  }

  override fun apply(flags: MediaFlags) {
    this.flags = flags
  }

  override fun setPlayout(enabled: Boolean) {
    calls.add("playout=$enabled")
  }

  override fun switchCamera(onDone: (front: Boolean) -> Unit) = onDone(false)

  override fun close() {
    closes++
  }

  fun finishOffer() = offerDone!!("offer-sdp")

  fun finishRemote() = remoteSet!!()

  fun finishAnswer() = answerDone!!("answer-sdp")

  fun connectWithMedia(packets: Long = 10) {
    listener.onIceState(IceState.CONNECTED)
    listener.onStats(Diagnostics(audioIn = packets))
  }
}

class FakeMedia : MediaFactory {
  val sessions = mutableListOf<FakeMediaSession>()
  var failure: Exception? = null

  override fun create(initial: MediaFlags, listener: MediaListener): MediaSession {
    failure?.let { throw it }
    return FakeMediaSession(listener, initial).also { sessions.add(it) }
  }

  val last get() = sessions.last()
}
