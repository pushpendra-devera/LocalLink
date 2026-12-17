package com.locallink.app.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler

/**
 * Owns audio focus and routing for the duration of one call, then restores what it found. Video
 * calls play through the loudspeaker unless a headset is attached.
 */
class AudioRouter(context: Context, private val handler: Handler) {
  private val audio = context.getSystemService(AudioManager::class.java)
  private var previousMode: Int? = null
  private var request: AudioFocusRequest? = null
  private var onInterrupted: (Boolean) -> Unit = {}

  private val focusListener =
      AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
          AudioManager.AUDIOFOCUS_LOSS,
          AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> onInterrupted(true)
          AudioManager.AUDIOFOCUS_GAIN -> onInterrupted(false)
          // Ducking (notification sounds) needs no action during a call.
        }
      }

  @Suppress("DEPRECATION")
  fun start(interrupted: (Boolean) -> Unit) {
    stop()
    onInterrupted = interrupted
    previousMode = audio.mode
    if (!requestFocus()) handler.post { onInterrupted(true) }
    audio.mode = AudioManager.MODE_IN_COMMUNICATION
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val devices = audio.availableCommunicationDevices
      val headset = devices.firstOrNull { it.type in HEADSETS }
      val speaker = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
      (headset ?: speaker)?.let { audio.setCommunicationDevice(it) }
    } else {
      val headset =
          audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADSETS }
      audio.isSpeakerphoneOn = !headset
    }
  }

  /** After a permanent focus loss no GAIN arrives, so ask again when the app returns. */
  fun reclaim() {
    if (previousMode == null) return
    if (requestFocus()) {
      audio.mode = AudioManager.MODE_IN_COMMUNICATION
      onInterrupted(false)
    }
  }

  @Suppress("DEPRECATION")
  fun stop() {
    val mode = previousMode ?: return
    previousMode = null
    onInterrupted = {}
    request?.let { audio.abandonAudioFocusRequest(it) }
    request = null
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) audio.clearCommunicationDevice()
    else audio.isSpeakerphoneOn = false
    audio.mode = mode
  }

  private fun requestFocus(): Boolean {
    request?.let { audio.abandonAudioFocusRequest(it) }
    val next =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
            .setOnAudioFocusChangeListener(focusListener, handler)
            .build()
    request = next
    return audio.requestAudioFocus(next) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
  }

  private companion object {
    val HEADSETS =
        setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )
  }
}
