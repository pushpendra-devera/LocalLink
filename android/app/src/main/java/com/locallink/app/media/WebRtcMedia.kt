package com.locallink.app.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.util.Log
import com.locallink.app.protocol.Ice
import com.locallink.app.protocol.MediaFlags
import com.locallink.app.session.Diagnostics
import com.locallink.app.session.IceState
import com.locallink.app.session.MediaFactory
import com.locallink.app.session.MediaListener
import com.locallink.app.session.MediaSession
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RTCStatsReport
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule

/**
 * WebRTC over Android's Camera2 and AudioRecord/AudioTrack. No ICE servers are configured, so only
 * host candidates exist and media travels directly between the two phones.
 */
class WebRtcMedia(
    private val context: Context,
    private val handler: Handler,
    private val audioRouter: AudioRouter,
    private val onInterrupted: (Boolean) -> Unit,
) : MediaFactory {
  init {
    // Loads the native library before any video view can be created.
    PeerConnectionFactory.initialize(
        PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
  }

  private val factory: PeerConnectionFactory by lazy {
    val options =
        PeerConnectionFactory.Options().apply {
          // The default Android network monitor only lists networks known to
          // ConnectivityManager. A phone that provides the hotspot has no such network for
          // its own hotspot interface, so it offered no usable address and media never
          // arrived. Enumerating interfaces directly includes it.
          disableNetworkMonitor = true
          // LAN only: never gather on mobile data, VPN or loopback.
          networkIgnoreMask =
              PeerConnectionFactory.Options.ADAPTER_TYPE_CELLULAR or
                  PeerConnectionFactory.Options.ADAPTER_TYPE_VPN or
                  PeerConnectionFactory.Options.ADAPTER_TYPE_LOOPBACK
        }
    PeerConnectionFactory.builder()
        .setOptions(options)
        .setAudioDeviceModule(
            JavaAudioDeviceModule.builder(context).createAudioDeviceModule())
        .setVideoEncoderFactory(
            DefaultVideoEncoderFactory(VideoHub.egl.eglBaseContext, true, false))
        .setVideoDecoderFactory(DefaultVideoDecoderFactory(VideoHub.egl.eglBaseContext))
        .createPeerConnectionFactory()
  }

  override fun create(initial: MediaFlags, listener: MediaListener): MediaSession {
    for (permission in listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)) {
      check(context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
        "Camera and microphone permission is required."
      }
    }
    return Session(listener).apply {
      try {
        open(initial)
      } catch (error: Exception) {
        close()
        throw error
      }
    }
  }

  private inner class Session(private val listener: MediaListener) : MediaSession {
    private var closed = false
    private var peer: PeerConnection? = null
    private var capturer: CameraVideoCapturer? = null
    private var textureHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var remoteVideo: VideoTrack? = null
    private var capturing = false

    private val statsTick =
        object : Runnable {
          override fun run() {
            peer?.getStats { report -> post { listener.onStats(summarise(report)) } }
            handler.postDelayed(this, STATS_MS)
          }
        }

    fun open(initial: MediaFlags) {
      audioRouter.start(onInterrupted)

      val configuration =
          PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
          }
      val connection =
          checkNotNull(factory.createPeerConnection(configuration, Observer())) {
            "Peer connection could not be created."
          }
      peer = connection

      audioSource = factory.createAudioSource(MediaConstraints())
      audioTrack = factory.createAudioTrack("audio", audioSource)

      val enumerator = Camera2Enumerator(context)
      val names = enumerator.deviceNames
      val camera =
          names.firstOrNull { enumerator.isFrontFacing(it) }
              ?: checkNotNull(names.firstOrNull()) { "No camera found." }
      val events = CameraEvents()
      capturer = enumerator.createCapturer(camera, events)
      textureHelper = SurfaceTextureHelper.create("locallink-capture", VideoHub.egl.eglBaseContext)
      videoSource = factory.createVideoSource(false)
      capturer!!.initialize(textureHelper, context, videoSource!!.capturerObserver)
      videoTrack = factory.createVideoTrack("video", videoSource).apply { addSink(VideoHub.local) }

      connection.addTrack(audioTrack, listOf(STREAM))
      connection.addTrack(videoTrack, listOf(STREAM))
      apply(initial)
      handler.postDelayed(statsTick, STATS_MS)
    }

    override fun createOffer(onSdp: (String) -> Unit) {
      peer?.createOffer(
          created { description -> setLocal(description) { onSdp(description.description) } },
          MediaConstraints())
    }

    override fun acceptOffer(sdp: String, onRemoteSet: () -> Unit, onAnswer: (String) -> Unit) {
      setRemote(SessionDescription(SessionDescription.Type.OFFER, sdp)) {
        onRemoteSet()
        peer?.createAnswer(
            created { description -> setLocal(description) { onAnswer(description.description) } },
            MediaConstraints())
      }
    }

    override fun acceptAnswer(sdp: String, onRemoteSet: () -> Unit) {
      setRemote(SessionDescription(SessionDescription.Type.ANSWER, sdp), onRemoteSet)
    }

    override fun addIce(ice: Ice) {
      peer?.addIceCandidate(IceCandidate(ice.mid, ice.index, ice.candidate))
    }

    override fun apply(flags: MediaFlags) {
      if (closed) return
      peer?.setAudioRecording(!flags.paused)
      audioTrack?.setEnabled(flags.audio)
      videoTrack?.setEnabled(flags.video)
      // Stop the camera itself when video is off so the privacy indicator goes out.
      setCapturing(flags.video)
    }

    override fun setPlayout(enabled: Boolean) {
      peer?.setAudioPlayout(enabled)
    }

    override fun switchCamera(onDone: (front: Boolean) -> Unit) {
      capturer?.switchCamera(
          object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) = post { onDone(isFrontCamera) }

            override fun onCameraSwitchError(error: String) {
              Log.w(TAG, "Camera switch failed")
            }
          })
    }

    /** Order matters: stop producing frames, detach sinks, then dispose peer, tracks, sources. */
    override fun close() {
      if (closed) return
      closed = true
      handler.removeCallbacks(statsTick)
      setCapturing(false)
      videoTrack?.removeSink(VideoHub.local)
      remoteVideo?.removeSink(VideoHub.remote)
      remoteVideo = null
      peer?.dispose()
      peer = null
      videoTrack?.dispose()
      audioTrack?.dispose()
      capturer?.dispose()
      videoSource?.dispose()
      audioSource?.dispose()
      textureHelper?.dispose()
      videoTrack = null
      audioTrack = null
      capturer = null
      videoSource = null
      audioSource = null
      textureHelper = null
      audioRouter.stop()
      Log.i(TAG, "Call media released")
    }

    private fun setCapturing(wanted: Boolean) {
      val camera = capturer ?: return
      if (wanted == capturing) return
      capturing = wanted
      if (wanted) {
        camera.startCapture(WIDTH, HEIGHT, FPS)
      } else {
        try {
          camera.stopCapture()
        } catch (_: InterruptedException) {
          Thread.currentThread().interrupt()
        }
      }
    }

    private fun post(block: () -> Unit) {
      handler.post { if (!closed) block() }
    }

    private fun setLocal(description: SessionDescription, done: () -> Unit) {
      peer?.setLocalDescription(applied(done), description)
    }

    private fun setRemote(description: SessionDescription, done: () -> Unit) {
      // onTrack's transceiver belongs to the callback. Instead, take the
      // peer-owned receiver once, after remote SDP has been applied. Calling
      // getReceivers again would dispose the previous receiver wrappers.
      peer?.setRemoteDescription(
          applied {
            if (remoteVideo == null) {
              remoteVideo = peer?.receivers?.firstNotNullOfOrNull { it.track() as? VideoTrack }
              remoteVideo?.addSink(VideoHub.remote)
            }
            done()
          },
          description)
    }

    private fun created(done: (SessionDescription) -> Unit) =
        object : SdpObserver {
          override fun onCreateSuccess(description: SessionDescription) = post { done(description) }

          override fun onCreateFailure(error: String) =
              post { listener.onMediaError("Could not negotiate the call.") }

          override fun onSetSuccess() = Unit

          override fun onSetFailure(error: String) = Unit
        }

    private fun applied(done: () -> Unit) =
        object : SdpObserver {
          override fun onSetSuccess() = post(done)

          override fun onSetFailure(error: String) =
              post { listener.onMediaError("Could not negotiate the call.") }

          override fun onCreateSuccess(description: SessionDescription) = Unit

          override fun onCreateFailure(error: String) = Unit
        }

    private inner class Observer : PeerConnection.Observer {
      override fun onIceCandidate(candidate: IceCandidate) = post {
        listener.onLocalIce(Ice(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp))
      }

      override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = post {
        listener.onIceState(
            when (state) {
              PeerConnection.IceConnectionState.CHECKING -> IceState.CHECKING
              PeerConnection.IceConnectionState.CONNECTED,
              PeerConnection.IceConnectionState.COMPLETED -> IceState.CONNECTED
              PeerConnection.IceConnectionState.DISCONNECTED -> IceState.DISCONNECTED
              PeerConnection.IceConnectionState.FAILED -> IceState.FAILED
              else -> IceState.NONE
            })
      }

      override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit

      override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit

      override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit

      override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit

      override fun onAddStream(stream: MediaStream) = Unit

      override fun onRemoveStream(stream: MediaStream) = Unit

      override fun onDataChannel(channel: DataChannel) = Unit

      override fun onRenegotiationNeeded() = Unit
    }

    private inner class CameraEvents : CameraVideoCapturer.CameraEventsHandler {
      override fun onCameraError(error: String) =
          post { listener.onMediaError("The camera stopped working or is in use.") }

      override fun onCameraDisconnected() = post {
        if (capturing) listener.onMediaError("Camera disconnected. Check camera access and call again.")
      }

      override fun onCameraFreezed(error: String) = post {
        if (capturing) listener.onMediaError("Camera stopped sending frames. Please call again.")
      }

      override fun onCameraOpening(name: String) = Unit

      override fun onFirstFrameAvailable() = Unit

      override fun onCameraClosed() = Unit
    }
  }

  private fun summarise(report: RTCStatsReport): Diagnostics {
    val stats = report.statsMap.values
    fun packets(type: String, kind: String, member: String) =
        stats
            .filter { it.type == type && it.members["kind"] == kind }
            .sumOf { (it.members[member] as? Number)?.toLong() ?: 0L }

    val pairId =
        stats.firstNotNullOfOrNull { it.members["selectedCandidatePairId"] as? String }
    val pair = pairId?.let { report.statsMap[it] }
    fun candidateType(key: String): String {
      val id = pair?.members?.get(key) as? String ?: return ""
      return report.statsMap[id]?.members?.get("candidateType") as? String ?: ""
    }

    return Diagnostics(
        localCandidate = candidateType("localCandidateId"),
        remoteCandidate = candidateType("remoteCandidateId"),
        audioIn = packets("inbound-rtp", "audio", "packetsReceived"),
        videoIn = packets("inbound-rtp", "video", "packetsReceived"),
        audioOut = packets("outbound-rtp", "audio", "packetsSent"),
        videoOut = packets("outbound-rtp", "video", "packetsSent"),
    )
  }

  private companion object {
    const val TAG = "LocalLink"
    const val STREAM = "locallink"
    const val WIDTH = 1280
    const val HEIGHT = 720
    const val FPS = 30
    const val STATS_MS = 1_000L
  }
}
