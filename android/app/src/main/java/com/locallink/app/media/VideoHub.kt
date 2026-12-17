package com.locallink.app.media

import android.content.Context
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/**
 * Joins video tracks to on-screen surfaces. Tracks always write to a stable sink, so views can be
 * mounted, unmounted and recreated without touching the peer connection.
 */
object VideoHub {
  class ProxySink : VideoSink {
    private var target: SurfaceViewRenderer? = null

    @Synchronized
    override fun onFrame(frame: VideoFrame) {
      target?.onFrame(frame)
    }

    @Synchronized
    fun attach(renderer: SurfaceViewRenderer) {
      target = renderer
    }

    @Synchronized
    fun detach(renderer: SurfaceViewRenderer) {
      if (target === renderer) target = null
    }
  }

  val local = ProxySink()
  val remote = ProxySink()

  /** One EGL context for capture, encoding, decoding and rendering; lives with the process. */
  val egl: EglBase by lazy { EglBase.create() }

  // Fabric creates a view before supplying its local prop. Binding a new preview
  // to the remote sink even briefly would displace the full-screen renderer.
  class CallSurface(context: Context) : SurfaceViewRenderer(context) {
    var localPreview = false
      set(value) {
        if (field == value) return
        field = value
        setZOrderMediaOverlay(value)
        if (isAttachedToWindow) bind(this, value)
      }

    override fun onAttachedToWindow() {
      super.onAttachedToWindow()
      bind(this, localPreview)
    }

    override fun onDetachedFromWindow() {
      local.detach(this)
      remote.detach(this)
      super.onDetachedFromWindow()
    }
  }

  fun createView(context: Context): SurfaceViewRenderer =
      CallSurface(context).apply {
        init(egl.eglBaseContext, null)
        setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
        setEnableHardwareScaler(true)
      }

  private fun bind(view: SurfaceViewRenderer, isLocal: Boolean) {
    local.detach(view)
    remote.detach(view)
    (if (isLocal) local else remote).attach(view)
  }

  fun release(view: SurfaceViewRenderer) {
    local.detach(view)
    remote.detach(view)
    view.release()
  }
}
