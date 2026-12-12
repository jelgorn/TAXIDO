package eu.taxido.mobile

import eu.taxido.mobile.core.network.*
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.*
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class DriverFrameTest {
    @Test fun fragmentedCrlfAndCommentsDispatchOnlyCompleteData() {
        val input = Buffer().writeUtf8(": other\n\n: heartbeat\r\n\r\nevent:\n\nevent: ride.changed\r\nid: signed\r\ndata: one\r\ndata: two\r\n\r\ndata: incomplete\n")
        val fragmented = object : ForwardingSource(input) {
            override fun read(sink: Buffer, byteCount: Long) = super.read(sink, minOf(1, byteCount))
        }.buffer()
        val frames = mutableListOf<DriverFrame>()
        var heartbeats = 0
        readDriverFrames(fragmented, { heartbeats++ }, frames::add)
        readDriverFrames(Buffer().writeUtf8(": heartbeat\n"), { fail("incomplete heartbeat") }) { fail("unexpected event") }
        assertEquals(1, heartbeats)
        assertEquals(1, frames.size)
        assertEquals("ride.changed", frames.single().event)
        assertEquals("signed", frames.single().cursor)
        assertEquals("one\ntwo", frames.single().data)
    }

    @Test fun streamProofAndReceiptCarrySessionCursorInHeaders() = kotlinx.coroutines.runBlocking {
        mockwebserver3.MockWebServer().use { server ->
            server.enqueue(mockwebserver3.MockResponse.Builder().addHeader("Content-Type", "text/event-stream")
                .body(": heartbeat\n\nevent: offer.changed\nid: signed-event\ndata: {}\n\n").build())
            server.enqueue(mockwebserver3.MockResponse.Builder().addHeader("Content-Type", "application/json").body("{}").build())
            server.enqueue(mockwebserver3.MockResponse(code = 204))
            server.start()
            val api = MobileHttpApi(server.url("/").toString(), true)
            val event = java.util.UUID.randomUUID()
            val offer = java.util.UUID.randomUUID()
            val frames = mutableListOf<DriverFrame>()
            val signals = mutableListOf<String>()
            api.stream("signed-snapshot", "access", 1, { signals += "open" }, { signals += "heartbeat" }) {
                signals += "event"
                frames += it
            }
            assertEquals(listOf("open", "heartbeat", "event"), signals)
            val cursor = requireNotNull(frames.single().cursor)
            api.realtime(DriverRealtimeRequest.Proof(event, cursor), "access", 1)
            api.realtime(DriverRealtimeRequest.Receipt(offer, event, cursor), "access", 1)
            val stream = server.takeRequest()
            assertEquals("text/event-stream", stream.headers["Accept"])
            assertEquals("signed-snapshot", stream.headers["Last-Event-ID"])
            val proof = server.takeRequest()
            val receipt = server.takeRequest()
            assertEquals("/api/v1/realtime/driver/active-v2/events/$event", proof.url.encodedPath)
            assertEquals("/api/v1/realtime/driver/offers/$offer/receipts/$event", receipt.url.encodedPath)
            assertEquals("POST", receipt.method)
            listOf(stream, proof, receipt).forEach {
                assertNull(it.url.query)
                assertEquals("Bearer access", it.headers["Authorization"])
            }
            listOf(proof, receipt).forEach { assertEquals(cursor, it.headers["X-Realtime-Cursor"]) }
        }
    }

    @Test fun realtimeAdmissionErrorsRetainRetryAfterAndNeverDispatchAFrame() = kotlinx.coroutines.runBlocking {
        mockwebserver3.MockWebServer().use { server ->
            server.start()
            val api = MobileHttpApi(server.url("/").toString(), true)
            val cases = listOf(Triple(401, "UNAUTHORIZED", Failure.UNAUTHORIZED),
                Triple(403, "FORBIDDEN", Failure.FORBIDDEN), Triple(409, "RESYNC_REQUIRED", Failure.CONFLICT),
                Triple(429, "REALTIME_CAPACITY", Failure.RATE_LIMITED), Triple(503, "REALTIME_DISABLED", Failure.UNAVAILABLE),
                Triple(503, "REALTIME_SNAPSHOT_LIMIT", Failure.UNAVAILABLE))
            for ((status, code, failure) in cases) {
                val response = mockwebserver3.MockResponse.Builder().code(status).addHeader("Content-Type", "application/json")
                    .body("""{"status":$status,"code":"$code"}""")
                if (status == 429) response.addHeader("Retry-After", "9")
                if (status == 503) response.addHeader("Retry-After", "0")
                server.enqueue(response.build())
                val error = runCatching {
                    if (code == "REALTIME_SNAPSHOT_LIMIT") api.realtime(DriverRealtimeRequest.Snapshot, "access", 1)
                    else api.stream("snapshot", "access", 1, { fail("unexpected admission") }, { fail("unexpected heartbeat") }, { fail("unexpected frame") })
                }.exceptionOrNull() as AuthException
                assertEquals(failure, error.failure)
                assertEquals(if (status == 429) 9000L else 0L, error.retryAfterMillis)
            }
        }
    }

    @Test fun cancellingAnOpenStreamClosesTheLoopbackSocket() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val closed = async(Dispatchers.IO) {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val input = socket.getInputStream().bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) { }
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: 4096\r\n\r\n".toByteArray())
                        flush()
                    }
                    input.read()
                }
            }
            val opened = CompletableDeferred<Unit>()
            val api = MobileHttpApi("http://127.0.0.1:${server.localPort}", true)
            val stream = launch { api.stream("cursor", "access", 1, { opened.complete(Unit) }, {}, {}) }
            try {
                withTimeout(5000) { opened.await() }
            } finally { stream.cancelAndJoin() }
            assertEquals(-1, closed.await())
        }
    }

    @Test fun oversizedLineAndOversizedFrameStopBeforePublication() {
        for (input in listOf("x".repeat(17000), ": comment\n".repeat(4000))) {
            try {
                readDriverFrames(Buffer().writeUtf8(input), { fail("unexpected heartbeat") }) { fail("unexpected frame") }
                fail("expected protocol failure")
            } catch (expected: AuthException) {
                assertEquals(Failure.PROTOCOL, expected.failure)
            }
        }
    }
}
