package eu.taxido.mobile.core.network

import okio.BufferedSource
import java.io.EOFException

class DriverFrame(val event: String, val cursor: String?, val data: String)

internal fun readDriverFrames(source: BufferedSource, heartbeat: () -> Unit, accept: (DriverFrame) -> Unit) {
    var event = ""
    var cursor: String? = null
    val data = StringBuilder()
    var bytes = 0L
    var heartbeatBlock = false
    while (!source.exhausted()) {
        val end = source.indexOf(10, 0, 16385)
        if (end < 0) {
            if (source.buffer.size >= 16385) throw AuthException(Failure.PROTOCOL)
            throw EOFException()
        }
        bytes += end + 1
        if (bytes > 32768) throw AuthException(Failure.PROTOCOL)
        val line = source.readUtf8LineStrict()
        if (line.isEmpty()) {
            if (data.isNotEmpty()) accept(DriverFrame(event, cursor, data.substring(0, data.length - 1)))
            else if (cursor != null) throw AuthException(Failure.PROTOCOL)
            else if (heartbeatBlock) heartbeat()
            event = ""
            cursor = null
            data.clear()
            bytes = 0
            heartbeatBlock = false
            continue
        }
        heartbeatBlock = bytes == end + 1 && line == ": heartbeat"
        val value = line.substringAfter(':', "").removePrefix(" ")
        when (line.substringBefore(':')) {
            "id" -> {
                if (cursor != null || value.length !in 1..2048 || value.any { it.code !in 33..126 })
                    throw AuthException(Failure.PROTOCOL)
                cursor = value
            }
            "event" -> event = value
            "data" -> data.append(value).append('\n')
        }
    }
}
