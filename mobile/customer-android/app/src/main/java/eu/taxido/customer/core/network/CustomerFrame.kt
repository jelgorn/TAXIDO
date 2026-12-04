package eu.taxido.customer.core.network

import okio.BufferedSource
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

class CustomerFrame(val event: String, val cursor: String?, val data: String)

internal val customerCursor = Regex("[A-Za-z0-9_-]{66}")

/** RT-02 sends one UTF-8 data line and never gives an ephemeral frame a durable ID. */
internal fun readCustomerFrames(source: BufferedSource, accept: (CustomerFrame) -> Unit): Nothing {
    val decoder = StandardCharsets.UTF_8.newDecoder()
    var event = ""
    var cursor: String? = null
    var data: String? = null
    var bytes = 0L
    while (true) {
        val end = source.indexOf(10, 0, 16385)
        if (end < 0) {
            if (source.buffer.size > 16384) throw AuthException(Failure.PROTOCOL)
            throw EOFException()
        }
        bytes += end + 1
        if (bytes > 32768) throw AuthException(Failure.PROTOCOL)
        val line = decoder.decode(ByteBuffer.wrap(source.readByteArray(end))).toString().removeSuffix("\r")
        source.skip(1)
        if (line.isEmpty()) {
            if (data != null) {
                val ephemeral = event == "location.latest" || event == "resync-required"
                if (event.isEmpty() || ephemeral != (cursor == null)) throw AuthException(Failure.PROTOCOL)
                accept(CustomerFrame(event, cursor, data))
            } else if (cursor != null || event.isNotEmpty()) throw AuthException(Failure.PROTOCOL)
            event = ""
            data = null
            cursor = null
            bytes = 0
            continue
        }
        val value = line.substringAfter(':', "").removePrefix(" ")
        when (line.substringBefore(':')) {
            "event" -> {
                if (event.isNotEmpty()) throw AuthException(Failure.PROTOCOL)
                event = value
            }
            "id" -> {
                if (cursor != null || !customerCursor.matches(value)) throw AuthException(Failure.PROTOCOL)
                cursor = value
            }
            "data" -> {
                if (data != null) throw AuthException(Failure.PROTOCOL)
                data = value
            }
        }
    }
}
