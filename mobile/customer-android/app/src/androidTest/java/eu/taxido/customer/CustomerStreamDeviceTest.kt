package eu.taxido.customer

import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.network.MobileHttpApi
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Only synthetic bytes on emulator loopback. Keep the stream open until the epoch is retired. */
class CustomerStreamDeviceTest {
    @Test fun epochChangeClosesBearerStreamAndDiscardsIncompleteFrame() = runBlocking {
        withTimeout(12000) {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 5000
                val applied = "A".repeat(66)
                val received = "B".repeat(66)
                val api = MobileHttpApi("http://127.0.0.1:" + server.localPort, true)
                val published = CompletableDeferred<String>()
                val upstream = async(Dispatchers.IO) {
                    server.accept().use { socket ->
                        socket.soTimeout = 5000
                        val input = socket.getInputStream().bufferedReader()
                        val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        assertEquals("GET /api/v1/realtime/customer/stream HTTP/1.1", headers.first())
                        assertTrue(headers.contains("Authorization: Bearer synthetic"))
                        assertTrue(headers.contains("Last-Event-ID: $applied"))
                        val output = socket.getOutputStream()
                        output.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n: heartbeat\n\neve".toByteArray())
                        output.flush()
                        output.write("nt: booking.changed\nid: $received\ndata: {}\n\nevent: booking.changed\n".toByteArray())
                        output.flush()
                        assertEquals(-1, input.read())
                    }
                }
                val stream = async {
                    try {
                        api.customerStream(applied, "synthetic", 7) { frame ->
                            assertTrue(published.complete(frame.event + frame.cursor))
                        }
                        fail("Expected the old epoch to close")
                    } catch (error: AuthException) { assertEquals(Failure.STALE, error.failure) }
                }
                assertEquals("booking.changed$received", published.await())
                api.cancelBefore(8)
                stream.await()
                upstream.await()
            }
        }
    }
}
