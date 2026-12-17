package com.locallink.app

import com.locallink.app.protocol.FrameDecoder
import com.locallink.app.protocol.Ice
import com.locallink.app.protocol.Message
import com.locallink.app.protocol.Type
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ProtocolTest {
  private val frames = listOf("""{"a":1}""", "héllo ✓", "third")
  private val bytes = frames.map(FrameDecoder::encode).reduce(ByteArray::plus)

  @Test
  fun coalescedFramesInOneReadAreAllDelivered() {
    assertEquals(frames, FrameDecoder().feed(bytes))
  }

  @Test
  fun framesSplitAtEveryByteBoundaryAreReassembled() {
    val decoder = FrameDecoder()
    val out = bytes.flatMap { decoder.feed(byteArrayOf(it)) }
    assertEquals(frames, out)
    for (cut in 1 until bytes.size) {
      val split = FrameDecoder()
      val result =
          split.feed(bytes.copyOfRange(0, cut)) + split.feed(bytes.copyOfRange(cut, bytes.size))
      assertEquals(frames, result)
    }
  }

  @Test
  fun onlyTheReportedLengthOfTheBufferIsRead() {
    val buffer = FrameDecoder.encode("hi") + ByteArray(20) { 7 }
    assertEquals(listOf("hi"), FrameDecoder().feed(buffer, 6))
  }

  @Test
  fun oversizedZeroAndNegativeLengthsAreRejected() {
    for (header in listOf(intArrayOf(0, 2, 0, 0), intArrayOf(0, 0, 0, 0), intArrayOf(255, 0, 0, 0))) {
      val frame = ByteArray(4) { header[it].toByte() }
      assertThrows(IOException::class.java) { FrameDecoder().feed(frame) }
    }
  }

  @Test
  fun messagesRoundTrip() {
    val message =
        Message(Type.ICE, "ABCDEF", "m1", call = "c1", ice = Ice("0", 0, "candidate:1 1 udp"))
    assertEquals(message, Message.decode(message.encode()))
  }

  @Test
  fun malformedMessagesAreRejected() {
    val bad =
        listOf(
            "not json",
            "[]",
            """{"type":"ping","room":"A","id":"1"}""",
            """{"v":2,"type":"ping","room":"A","id":"1"}""",
            """{"v":1,"type":"nope","room":"A","id":"1"}""",
            """{"v":1,"type":"ping","id":"1"}""",
            """{"v":1,"type":"hangup","room":"A","id":"1"}""",
            """{"v":1,"type":"offer","room":"A","id":"1","call":"c"}""",
            """{"v":1,"type":"ice","room":"A","id":"1","call":"c","mid":"0","index":99,"candidate":"x"}""",
            """{"v":1,"type":"join","room":"A","id":"1"}""",
            """{"v":1,"type":"media_state","room":"A","id":"1","call":"c","audio":"yes"}""",
            """{"v":1,"type":"ping","room":"${"A".repeat(200)}","id":"1"}""",
        )
    bad.forEach { assertNull(it, Message.decode(it)) }
  }
}
