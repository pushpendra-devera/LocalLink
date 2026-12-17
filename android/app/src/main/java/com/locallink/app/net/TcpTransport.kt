package com.locallink.app.net

import com.locallink.app.protocol.FrameDecoder
import com.locallink.app.protocol.Message
import com.locallink.app.session.Cancellable
import com.locallink.app.session.Endpoint
import com.locallink.app.session.Link
import com.locallink.app.session.LinkListener
import com.locallink.app.session.ServerListener
import com.locallink.app.session.Transport
import java.io.IOException
import java.net.BindException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.concurrent.thread

/**
 * Framed JSON over plain TCP. All blocking work happens on background threads; every listener call
 * is handed to [post], which must run it on the controller's thread.
 *
 * No Android types here, so tests exercise it with real loopback sockets. [prepareClient] lets the
 * app bind the socket to the Wi-Fi network before connecting.
 */
class TcpTransport(
    private val post: (() -> Unit) -> Unit,
    private val preferredPort: Int = DEFAULT_PORT,
    private val prepareClient: (Socket, Endpoint) -> Unit = { _, _ -> },
) : Transport {
  @Volatile private var server: ServerSocket? = null

  override fun startServer(listener: ServerListener) {
    stopServer()
    val socket = ServerSocket()
    server = socket
    thread(name = "locallink-accept", isDaemon = true) {
      try {
        socket.reuseAddress = true
        try {
          socket.bind(InetSocketAddress(preferredPort))
        } catch (_: BindException) {
          socket.bind(InetSocketAddress(0)) // preferred port is taken: use any free one
        }
        val port = socket.localPort
        post { if (server === socket) listener.onListening(port) }
        while (!socket.isClosed) {
          val link = TcpLink(socket.accept())
          post { if (server === socket) listener.onConnection(link) else link.close() }
          link.startReading(listener)
        }
      } catch (error: IOException) {
        if (!socket.isClosed) {
          post {
            if (server === socket) listener.onServerError("The server stopped: ${error.javaClass.simpleName}")
          }
        }
      }
    }
  }

  override fun stopServer() {
    server?.closeQuietly()
    server = null
  }

  override fun connect(
      endpoint: Endpoint,
      listener: LinkListener,
      onResult: (Link?) -> Unit,
  ): Cancellable {
    val socket = Socket()
    thread(name = "locallink-connect", isDaemon = true) {
      try {
        prepareClient(socket, endpoint)
        socket.connect(InetSocketAddress(endpoint.host, endpoint.port), CONNECT_TIMEOUT_MS)
        val link = TcpLink(socket)
        post { onResult(link) }
        link.startReading(listener)
      } catch (_: IOException) {
        socket.closeQuietly()
        post { onResult(null) }
      }
    }
    return Cancellable { socket.closeQuietly() }
  }

  private inner class TcpLink(private val socket: Socket) : Link {
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "locallink-write") }

    init {
      socket.tcpNoDelay = true
    }

    override fun send(message: Message) {
      submit {
        try {
          socket.getOutputStream().apply {
            write(FrameDecoder.encode(message.encode()))
            flush()
          }
        } catch (_: Exception) {
          socket.closeQuietly() // the reader thread reports the loss
        }
      }
    }

    override fun close() {
      submit { socket.closeQuietly() }
      writer.shutdown()
      // If a write is stuck on a dead peer, close underneath it.
      thread(isDaemon = true) {
        Thread.sleep(CLOSE_GRACE_MS)
        socket.closeQuietly()
      }
    }

    private fun submit(task: () -> Unit) {
      try {
        writer.execute(task)
      } catch (_: RejectedExecutionException) {
        // Already closed.
      }
    }

    fun startReading(listener: LinkListener) {
      thread(name = "locallink-read", isDaemon = true) {
        val decoder = FrameDecoder()
        val buffer = ByteArray(4096)
        try {
          val input = socket.getInputStream()
          while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            for (frame in decoder.feed(buffer, count)) {
              val message = Message.decode(frame) ?: throw IOException("Malformed message")
              post { listener.onMessage(this@TcpLink, message) }
            }
          }
        } catch (_: IOException) {
          // Fall through: any failure ends the connection.
        } finally {
          socket.closeQuietly()
          writer.shutdown()
          post { listener.onClosed(this@TcpLink) }
        }
      }
    }
  }

  private fun java.io.Closeable.closeQuietly() {
    try {
      close()
    } catch (_: IOException) {}
  }

  companion object {
    const val DEFAULT_PORT = 47100
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val CLOSE_GRACE_MS = 1_000L
  }
}
