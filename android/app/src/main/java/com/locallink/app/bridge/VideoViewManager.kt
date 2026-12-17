package com.locallink.app.bridge

import com.facebook.react.module.annotations.ReactModule
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.ViewManagerDelegate
import com.facebook.react.uimanager.annotations.ReactProp
import com.facebook.react.viewmanagers.LocalLinkVideoManagerDelegate
import com.facebook.react.viewmanagers.LocalLinkVideoManagerInterface
import com.locallink.app.media.VideoHub
import org.webrtc.SurfaceViewRenderer

@ReactModule(name = VideoViewManager.NAME)
class VideoViewManager :
    SimpleViewManager<SurfaceViewRenderer>(), LocalLinkVideoManagerInterface<SurfaceViewRenderer> {
  private val delegate = LocalLinkVideoManagerDelegate(this)

  override fun getDelegate(): ViewManagerDelegate<SurfaceViewRenderer> = delegate

  override fun getName() = NAME

  override fun createViewInstance(context: ThemedReactContext): SurfaceViewRenderer =
      VideoHub.createView(context)

  @ReactProp(name = "local")
  override fun setLocal(view: SurfaceViewRenderer, value: Boolean) {
    (view as VideoHub.CallSurface).localPreview = value
  }

  @ReactProp(name = "mirror")
  override fun setMirror(view: SurfaceViewRenderer, value: Boolean) {
    view.setMirror(value)
  }

  override fun onDropViewInstance(view: SurfaceViewRenderer) {
    super.onDropViewInstance(view)
    VideoHub.release(view)
  }

  companion object {
    const val NAME = "LocalLinkVideo"
  }
}
