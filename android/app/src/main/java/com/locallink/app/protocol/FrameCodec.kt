package com.locallink.app.protocol

import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * TCP is a byte stream, so each message is framed as a 4-byte big-endian length followed by that
 * many bytes of UTF-8 JSON. [feed] copes with frames split across reads or several in one read.
 */
class FrameDecoder(private val maxFrame: Int = MAX_FRAME) {
  private val header = ByteArray(4)
  private var headerFilled = 0
  private var expected = -1
  private val body = ByteArrayOutputStream()

  fun feed(chunk: ByteArray, length: Int = chunk.size): List<String> {
    val frames = mutableListOf<String>()
    var offset = 0
    while (offset < length) {
      if (expected < 0) {
        header[headerFilled++] = chunk[offset++]
        if (headerFilled == 4) {
          expected = header.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }
          if (expected <= 0 || expected > maxFrame) throw IOException("Invalid frame length")
        }
      } else {
        val take = minOf(expected - body.size(), length - offset)
        body.write(chunk, offset, take)
        offset += take
        if (body.size() == expected) {
          frames.add(body.toString(Charsets.UTF_8.name()))
          body.reset()
          headerFilled = 0
          expected = -1
        }
      }
    }
    return frames
  }

  companion object {
    const val MAX_FRAME = 64 * 1024

    fun encode(text: String): ByteArray {
      val bytes = text.toByteArray(Charsets.UTF_8)
      require(bytes.isNotEmpty() && bytes.size <= MAX_FRAME) { "Frame size out of range" }
      val out = ByteArray(4 + bytes.size)
      for (i in 0..3) out[i] = (bytes.size ushr (24 - 8 * i)).toByte()
      bytes.copyInto(out, 4)
      return out
    }
  }
}
