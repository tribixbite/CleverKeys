package tribixbite.cleverkeys.stt.gemini

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Raised when the WebSocket handshake fails with an HTTP error (e.g. 401/403/429). */
class GeminiHttpException(val statusCode: Int, message: String) : IOException("HTTP $statusCode: $message")

/**
 * Minimal, zero-dependency RFC 6455 WebSocket client for Gemini's `BidiGenerateContent` endpoint.
 *
 * CleverKeys avoids pulling new Gradle/lockfile dependencies, so this implements just what the
 * Gemini Live protocol needs over standard JDK TLS sockets:
 *  - TLS handshake + strict hostname verification ([HttpsURLConnection.getDefaultHostnameVerifier])
 *  - HTTP/1.1 Upgrade with `x-goog-api-key` header (so the key never appears in URL query strings)
 *  - `Sec-WebSocket-Accept` verification
 *  - Client-masked text, pong, and close frames
 *  - Reading both text (`0x1`) and binary (`0x2`) UTF-8 frames (Gemini Live may send JSON in
 *    either frame type), fragmented continuation frames (`FIN=0`), pings (`0x9`), and close (`0x8`)
 */
class GeminiWebSocket(
    private val host: String = GeminiLiveProtocol.WS_HOST,
    private val port: Int = GeminiLiveProtocol.WS_PORT,
    private val path: String = GeminiLiveProtocol.WS_PATH,
    private val apiKey: String,
    private val useTls: Boolean = true,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val socketFactory: () -> Socket = {
        if (useTls) SSLSocketFactory.getDefault().createSocket() else Socket()
    },
    private val hostnameVerifier: HostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier(),
) : Closeable {

    sealed interface Frame {
        data class Message(val text: String) : Frame
        data class Closed(val code: Int, val reason: String) : Frame
    }

    private val random = SecureRandom()
    private val writeLock = Any()

    @Volatile
    private var socket: Socket? = null

    private var input: BufferedInputStream? = null
    private var output: OutputStream? = null

    @Volatile
    private var closed = false

    val isClosed: Boolean get() = closed

    /** Connect, verify TLS hostname, and complete the RFC 6455 HTTP/1.1 Upgrade handshake. */
    fun connect() {
        check(!closed) { "WebSocket already closed" }
        val sock = socketFactory()
        socket = sock
        try {
            sock.soTimeout = connectTimeoutMs
            sock.connect(InetSocketAddress(host, port), connectTimeoutMs)
            if (useTls && sock is SSLSocket) {
                sock.startHandshake()
                if (!hostnameVerifier.verify(host, sock.session)) {
                    throw IOException("TLS hostname verification failed for $host")
                }
            }
            val ins = BufferedInputStream(sock.getInputStream())
            val outs = sock.getOutputStream()
            input = ins
            output = outs

            val keyBytes = ByteArray(16).also { random.nextBytes(it) }
            val wsKey = GeminiLiveProtocol.base64Encode(keyBytes)
            val expectedAccept = computeAcceptKey(wsKey)

            val hostHeader = if ((useTls && port == 443) || (!useTls && port == 80)) host else "$host:$port"
            val request = buildString {
                append("GET ").append(path).append(" HTTP/1.1\r\n")
                append("Host: ").append(hostHeader).append("\r\n")
                append("Upgrade: websocket\r\n")
                append("Connection: Upgrade\r\n")
                append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
                append("Sec-WebSocket-Version: 13\r\n")
                append("x-goog-api-key: ").append(apiKey).append("\r\n")
                append("\r\n")
            }
            outs.write(request.toByteArray(StandardCharsets.US_ASCII))
            outs.flush()

            val statusLine = readAsciiLine(ins) ?: throw EOFException("Unexpected EOF during WebSocket handshake")
            val headers = HashMap<String, String>()
            while (true) {
                val line = readAsciiLine(ins) ?: throw EOFException("Unexpected EOF in WebSocket headers")
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }

            val statusCode = parseStatusCode(statusLine)
            if (statusCode != 101) {
                val snippet = readErrorSnippet(ins, headers["content-length"]?.toIntOrNull())
                throw GeminiHttpException(statusCode, snippet.ifBlank { statusLine })
            }
            val accept = headers["sec-websocket-accept"]
            if (accept != expectedAccept) {
                throw IOException("Invalid Sec-WebSocket-Accept header")
            }
            sock.soTimeout = readTimeoutMs
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    /** Send a masked UTF-8 text frame. Thread-safe. */
    fun sendText(text: String) {
        sendFrame(OPCODE_TEXT, text.toByteArray(StandardCharsets.UTF_8))
    }

    /**
     * Block until the next complete text/binary message or close frame arrives.
     * Automatically replies to server Ping frames with Pong.
     */
    fun readMessage(): Frame {
        val ins = input ?: return Frame.Closed(1006, "Not connected")
        var assemblingOpcode = -1
        val messageBuffer = ByteArrayOutputStream()
        while (!closed) {
            val b0 = ins.read()
            if (b0 < 0) return Frame.Closed(1006, "EOF")
            val b1 = ins.read()
            if (b1 < 0) return Frame.Closed(1006, "EOF")

            val fin = (b0 and 0x80) != 0
            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) {
                val hi = readByte(ins)
                val lo = readByte(ins)
                len = ((hi shl 8) or lo).toLong()
            } else if (len == 127L) {
                len = 0L
                repeat(8) { len = (len shl 8) or readByte(ins).toLong() }
            }
            if (len < 0 || len > MAX_FRAME_BYTES) {
                throw IOException("WebSocket frame too large: $len")
            }
            val maskKey = if (masked) readFully(ins, 4) else null
            val payload = readFully(ins, len.toInt())
            if (maskKey != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor maskKey[i and 3].toInt()).toByte()
                }
            }

            when (opcode) {
                OPCODE_PING -> {
                    runCatching { sendFrame(OPCODE_PONG, payload) }
                }
                OPCODE_PONG -> { /* ignore */ }
                OPCODE_CLOSE -> {
                    val code = if (payload.size >= 2) {
                        ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
                    } else {
                        1000
                    }
                    val reason = if (payload.size > 2) {
                        String(payload, 2, payload.size - 2, StandardCharsets.UTF_8)
                    } else {
                        ""
                    }
                    runCatching { sendFrame(OPCODE_CLOSE, payload.take(2).toByteArray()) }
                    close()
                    return Frame.Closed(code, reason)
                }
                OPCODE_TEXT, OPCODE_BINARY -> {
                    if (fin) {
                        return Frame.Message(String(payload, StandardCharsets.UTF_8))
                    } else {
                        assemblingOpcode = opcode
                        messageBuffer.reset()
                        messageBuffer.write(payload)
                    }
                }
                OPCODE_CONTINUATION -> {
                    if (assemblingOpcode >= 0) {
                        messageBuffer.write(payload)
                        if (fin) {
                            val text = String(messageBuffer.toByteArray(), StandardCharsets.UTF_8)
                            messageBuffer.reset()
                            assemblingOpcode = -1
                            return Frame.Message(text)
                        }
                    }
                }
            }
        }
        return Frame.Closed(1000, "Closed")
    }

    /** Send a graceful Close frame (best-effort) and close the socket. Safe from any thread. */
    override fun close() {
        if (closed) return
        closed = true
        try {
            val payload = byteArrayOf(0x03, 0xE8.toByte()) // 1000 normal closure
            synchronized(writeLock) {
                output?.let { writeRawFrame(it, OPCODE_CLOSE, payload) }
            }
        } catch (_: Exception) {
            // Already disconnected.
        }
        try {
            socket?.close()
        } catch (_: Exception) {
            // Ignore.
        }
        socket = null
    }

    private fun sendFrame(opcode: Int, payload: ByteArray) {
        synchronized(writeLock) {
            if (closed) throw IOException("WebSocket is closed")
            val outs = output ?: throw IOException("WebSocket not connected")
            writeRawFrame(outs, opcode, payload)
        }
    }

    private fun writeRawFrame(outs: OutputStream, opcode: Int, payload: ByteArray) {
        val header = ByteArrayOutputStream(14)
        header.write(0x80 or (opcode and 0x0F))
        val len = payload.size
        when {
            len < 126 -> header.write(0x80 or len)
            len <= 0xFFFF -> {
                header.write(0x80 or 126)
                header.write((len ushr 8) and 0xFF)
                header.write(len and 0xFF)
            }
            else -> {
                header.write(0x80 or 127)
                val l = len.toLong()
                for (shift in 56 downTo 0 step 8) {
                    header.write(((l ushr shift) and 0xFFL).toInt())
                }
            }
        }
        val mask = ByteArray(4).also { random.nextBytes(it) }
        header.write(mask)
        val masked = ByteArray(len)
        for (i in 0 until len) {
            masked[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
        }
        outs.write(header.toByteArray())
        outs.write(masked)
        outs.flush()
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
        const val DEFAULT_READ_TIMEOUT_MS = 60_000
        private const val MAX_FRAME_BYTES = 8 * 1024 * 1024
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        private const val OPCODE_CONTINUATION = 0x0
        private const val OPCODE_TEXT = 0x1
        private const val OPCODE_BINARY = 0x2
        private const val OPCODE_CLOSE = 0x8
        private const val OPCODE_PING = 0x9
        private const val OPCODE_PONG = 0xA

        internal fun computeAcceptKey(wsKey: String): String {
            val sha1 = MessageDigest.getInstance("SHA-1")
            val digest = sha1.digest((wsKey + WS_GUID).toByteArray(StandardCharsets.US_ASCII))
            return GeminiLiveProtocol.base64Encode(digest)
        }

        private fun parseStatusCode(statusLine: String): Int {
            val parts = statusLine.split(' ')
            return if (parts.size >= 2) parts[1].toIntOrNull() ?: 0 else 0
        }

        private fun readAsciiLine(ins: InputStream): String? {
            val out = ByteArrayOutputStream()
            while (true) {
                val b = ins.read()
                if (b < 0) return if (out.size() == 0) null else out.toString("US-ASCII")
                if (b == '\n'.code) {
                    val bytes = out.toByteArray()
                    val end = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                    return String(bytes, 0, end, StandardCharsets.US_ASCII)
                }
                if (out.size() < 8192) out.write(b)
            }
        }

        private fun readErrorSnippet(ins: InputStream, contentLength: Int?): String {
            val maxBytes = minOf(contentLength ?: 512, 1024)
            if (maxBytes <= 0) return ""
            val buf = ByteArray(maxBytes)
            var total = 0
            while (total < maxBytes) {
                val avail = if (contentLength == null && ins.available() == 0 && total > 0) break else maxBytes - total
                val n = ins.read(buf, total, avail)
                if (n <= 0) break
                total += n
            }
            return String(buf, 0, total, StandardCharsets.UTF_8).trim()
        }

        private fun readByte(ins: InputStream): Int {
            val b = ins.read()
            if (b < 0) throw EOFException("Unexpected EOF in WebSocket frame")
            return b
        }

        private fun readFully(ins: InputStream, count: Int): ByteArray {
            if (count == 0) return ByteArray(0)
            val buf = ByteArray(count)
            var off = 0
            while (off < count) {
                val n = ins.read(buf, off, count - off)
                if (n < 0) throw EOFException("Unexpected EOF in WebSocket frame payload")
                off += n
            }
            return buf
        }
    }
}
