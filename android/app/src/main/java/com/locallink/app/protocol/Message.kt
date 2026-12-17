package com.locallink.app.protocol

import org.json.JSONException
import org.json.JSONObject

const val PROTOCOL_VERSION = 1

/** Every message type the signaling channel understands. */
enum class Type(val wire: String, val needsCall: Boolean = false) {
  JOIN("join"),
  JOIN_OK("join_ok"),
  ERROR("error"),
  BYE("bye"),
  PING("ping"),
  PONG("pong"),
  CALL_REQUEST("call_request", true),
  CALL_ACCEPT("call_accept", true),
  CALL_REJECT("call_reject", true),
  CALL_CANCEL("call_cancel", true),
  OFFER("offer", true),
  ANSWER("answer", true),
  ICE("ice", true),
  HANGUP("hangup", true),
  MEDIA_STATE("media_state", true);

  companion object {
    fun fromWire(value: String): Type? = entries.firstOrNull { it.wire == value }
  }
}

data class Ice(val mid: String, val index: Int, val candidate: String)

data class MediaFlags(val audio: Boolean, val video: Boolean, val paused: Boolean)

data class Message(
    val type: Type,
    val room: String,
    val id: String,
    val call: String? = null,
    val sdp: String? = null,
    val ice: Ice? = null,
    val media: MediaFlags? = null,
    /** Error code or hang-up reason. */
    val code: String? = null,
    /** Random per app install session; lets a Host recognise a returning Client. */
    val client: String? = null,
) {
  fun encode(): String {
    val json =
        JSONObject().put("v", PROTOCOL_VERSION).put("type", type.wire).put("room", room).put("id", id)
    call?.let { json.put("call", it) }
    sdp?.let { json.put("sdp", it) }
    ice?.let { json.put("mid", it.mid).put("index", it.index).put("candidate", it.candidate) }
    media?.let { json.put("audio", it.audio).put("video", it.video).put("paused", it.paused) }
    code?.let { json.put("code", it) }
    client?.let { json.put("client", it) }
    return json.toString()
  }

  companion object {
    private const val MAX_ID = 64
    private const val MAX_SDP = 48 * 1024
    private const val MAX_CANDIDATE = 1024

    /** Returns null for anything malformed; the caller drops the connection or ignores it. */
    fun decode(text: String): Message? {
      val json =
          try {
            JSONObject(text)
          } catch (_: JSONException) {
            return null
          }
      if (json.opt("v") != PROTOCOL_VERSION) return null
      val type = Type.fromWire(json.string("type", 32) ?: return null) ?: return null
      val room = json.string("room", MAX_ID) ?: return null
      val id = json.string("id", MAX_ID) ?: return null
      val call = json.string("call", MAX_ID)
      if (type.needsCall && call == null) return null

      var sdp: String? = null
      var ice: Ice? = null
      var media: MediaFlags? = null
      when (type) {
        Type.OFFER, Type.ANSWER -> sdp = json.string("sdp", MAX_SDP) ?: return null
        Type.ICE -> {
          val index = json.opt("index") as? Int ?: return null
          if (index !in 0..16) return null
          ice =
              Ice(
                  json.string("mid", MAX_ID) ?: return null,
                  index,
                  json.string("candidate", MAX_CANDIDATE) ?: return null,
              )
        }
        Type.MEDIA_STATE ->
            media =
                MediaFlags(
                    json.opt("audio") as? Boolean ?: return null,
                    json.opt("video") as? Boolean ?: return null,
                    json.opt("paused") as? Boolean ?: return null,
                )
        Type.JOIN -> if (json.string("client", MAX_ID) == null) return null
        else -> Unit
      }
      return Message(
          type, room, id, call, sdp, ice, media, json.string("code", MAX_ID), json.string("client", MAX_ID))
    }

    private fun JSONObject.string(key: String, max: Int): String? =
        (opt(key) as? String)?.takeIf { it.isNotEmpty() && it.length <= max }
  }
}
