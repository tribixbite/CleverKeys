package tribixbite.cleverkeys.stt.gemini

import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import org.junit.Assert.fail
import org.junit.Test
import tribixbite.cleverkeys.stt.SpeechHypothesis
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Pure-JVM tests for Gemini Live Transcribe protocol helpers, RFC 6455 WebSocket framing,
 * and [GeminiLiveSession] SMART/VERBATIM state handling.
 */
class GeminiLiveTest {

    // ---- GeminiLiveProtocol -----------------------------------------------------------------

    @Test
    fun setupMessage_defaultsToSmartAndOmitsLanguageCodesWhenBlank() {
        val json = GeminiLiveProtocol.buildSetupMessage(languageCode = "   ")
        val setup = JsonParser.parseString(json).asJsonObject.getAsJsonObject("setup")
        assertThat(setup.get("model").asString).isEqualTo("models/gemini-transcribe-live-1")
        assertThat(setup.getAsJsonObject("generationConfig").getAsJsonArray("responseModalities")[0].asString)
            .isEqualTo("TEXT")
        val tx = setup.getAsJsonObject("inputAudioTranscription")
        assertThat(tx.get("mode").asString).isEqualTo("SMART")
        assertThat(tx.has("languageCodes")).isFalse()
        assertThat(tx.has("wordTimestamp")).isFalse()
        assertThat(tx.has("diarization")).isFalse()
    }

    @Test
    fun setupMessage_verbatimWithMalayLanguageHint() {
        val json = GeminiLiveProtocol.buildSetupMessage(mode = "verbatim", languageCode = "ms-MY")
        val tx = JsonParser.parseString(json).asJsonObject
            .getAsJsonObject("setup")
            .getAsJsonObject("inputAudioTranscription")
        assertThat(tx.get("mode").asString).isEqualTo("VERBATIM")
        assertThat(tx.getAsJsonArray("languageCodes")[0].asString).isEqualTo("ms-MY")
    }

    @Test
    fun audioChunkAndStreamEndMessages_matchWireSchema() {
        val chunk = GeminiLiveProtocol.buildAudioChunkMessage(byteArrayOf(0x01, 0x00, 0xFF.toByte(), 0x7F), 16_000)
        val audio = JsonParser.parseString(chunk).asJsonObject
            .getAsJsonObject("realtimeInput")
            .getAsJsonObject("audio")
        assertThat(audio.get("mimeType").asString).isEqualTo("audio/pcm;rate=16000")
        assertThat(audio.get("data").asString).isEqualTo("AQD/fw==")

        val end = GeminiLiveProtocol.buildAudioStreamEndMessage()
        val endFlag = JsonParser.parseString(end).asJsonObject
            .getAsJsonObject("realtimeInput")
            .get("audioStreamEnd").asBoolean
        assertThat(endFlag).isTrue()
    }

    @Test
    fun floatPcmToLe16Bytes_clampsAndEncodesLittleEndian() {
        val pcm = floatArrayOf(0f, 1f, -1f, 2f, -2f)
        val bytes = GeminiLiveProtocol.floatPcmToLe16Bytes(pcm)
        assertThat(bytes.size).isEqualTo(10)
        fun sample(i: Int): Int = ((bytes[i * 2 + 1].toInt() shl 8) or (bytes[i * 2].toInt() and 0xFF)).toShort().toInt()
        assertThat(sample(0)).isEqualTo(0)
        assertThat(sample(1)).isEqualTo(32767)
        assertThat(sample(2)).isEqualTo(-32767)
        assertThat(sample(3)).isEqualTo(32767)
        assertThat(sample(4)).isEqualTo(-32767)
    }

    @Test
    fun parseServerMessage_handlesSetupInterimFinalNullAndTurnComplete() {
        assertThat(GeminiLiveProtocol.parseServerMessage("""{"setupComplete":{}}"""))
            .containsExactly(GeminiLiveProtocol.ServerEvent.SetupComplete)

        val events = GeminiLiveProtocol.parseServerMessage(
            """{"serverContent":{"interimInputTranscription":{"text":"Saya nak"},"inputTranscription":{"languageCode":"ms-MY"},"generationComplete":true}}"""
        )
        assertThat(events).containsExactly(
            GeminiLiveProtocol.ServerEvent.InterimTranscript("Saya nak", null),
            GeminiLiveProtocol.ServerEvent.FinalTranscript("", "ms-MY"),
            GeminiLiveProtocol.ServerEvent.TurnComplete,
        ).inOrder()

        val err = GeminiLiveProtocol.parseServerMessage("""{"error":{"code":401,"message":"API key invalid"}}""")
        assertThat(err).containsExactly(GeminiLiveProtocol.ServerEvent.Error(401, "API key invalid"))
    }

    // ---- GeminiWebSocket & GeminiLiveSession loopback ---------------------------------------

    @Test
    fun webSocket_handlesHandshakeHeaderBinaryFrameFragmentAndPing() {
        val received = Collections.synchronizedList(mutableListOf<String>())
        val serverHeaders = Collections.synchronizedMap(mutableMapOf<String, String>())
        val server = ServerSocket(0)
        val serverThread = thread(isDaemon = true) {
            server.use { ss ->
                ss.accept().use { sock ->
                    val ins = BufferedInputStream(sock.getInputStream())
                    val outs = sock.getOutputStream()
                    val wsKey = completeServerHandshake(ins, outs, serverHeaders)
                    assertThat(wsKey).isNotNull()

                    // Read client text frame
                    val (op, payload) = readClientFrame(ins)
                    assertThat(op).isEqualTo(0x1)
                    received += String(payload, StandardCharsets.UTF_8)

                    // Send ping, expect pong
                    writeUnmaskedFrame(outs, fin = true, opcode = 0x9, payload = "hi".toByteArray())
                    val (pongOp, pongPayload) = readClientFrame(ins)
                    assertThat(pongOp).isEqualTo(0xA)
                    assertThat(String(pongPayload)).isEqualTo("hi")

                    // Send fragmented binary UTF-8 JSON message
                    val msg = """{"setupComplete":{}}""".toByteArray(StandardCharsets.UTF_8)
                    writeUnmaskedFrame(outs, fin = false, opcode = 0x2, payload = msg.copyOfRange(0, 6))
                    writeUnmaskedFrame(outs, fin = true, opcode = 0x0, payload = msg.copyOfRange(6, msg.size))

                    // Wait for client close
                    readClientFrame(ins)
                }
            }
        }

        val ws = GeminiWebSocket(
            host = "127.0.0.1",
            port = server.localPort,
            path = GeminiLiveProtocol.WS_PATH,
            apiKey = "test-secret-key",
            useTls = false,
            socketFactory = { Socket() },
        )
        ws.connect()
        ws.sendText("hello-gemini")
        val frame = ws.readMessage()
        assertThat(frame).isEqualTo(GeminiWebSocket.Frame.Message("""{"setupComplete":{}}"""))
        ws.close()
        serverThread.join(2_000)

        assertThat(serverHeaders["x-goog-api-key"]).isEqualTo("test-secret-key")
        assertThat(received).containsExactly("hello-gemini")
    }

    @Test
    fun webSocket_throwsGeminiHttpExceptionOn401() {
        val server = ServerSocket(0)
        val serverThread = thread(isDaemon = true) {
            server.use { ss ->
                ss.accept().use { sock ->
                    val ins = BufferedInputStream(sock.getInputStream())
                    val outs = sock.getOutputStream()
                    // Drain request headers
                    while (true) {
                        val line = readAsciiLine(ins) ?: break
                        if (line.isEmpty()) break
                    }
                    val body = "Invalid API key"
                    val resp = "HTTP/1.1 401 Unauthorized\r\nContent-Length: ${body.length}\r\n\r\n$body"
                    outs.write(resp.toByteArray(StandardCharsets.US_ASCII))
                    outs.flush()
                }
            }
        }

        val ws = GeminiWebSocket(
            host = "127.0.0.1",
            port = server.localPort,
            apiKey = "bad-key",
            useTls = false,
            socketFactory = { Socket() },
        )
        try {
            ws.connect()
            fail("Expected GeminiHttpException")
        } catch (e: GeminiHttpException) {
            assertThat(e.statusCode).isEqualTo(401)
            assertThat(e.message).contains("Invalid API key")
        }
        serverThread.join(2_000)
    }

    @Test
    fun liveSession_smartModeReplacesTranscriptOnEachFinalAndFlushesOnFinish() {
        val partials = CopyOnWriteArrayList<SpeechHypothesis>()
        val finals = CopyOnWriteArrayList<SpeechHypothesis>()
        val clientMessages = CopyOnWriteArrayList<String>()
        val midSessionDelivered = CountDownLatch(3)
        val serverDone = CountDownLatch(1)
        val server = ServerSocket(0)

        thread(isDaemon = true) {
            server.use { ss ->
                ss.accept().use { sock ->
                    val ins = BufferedInputStream(sock.getInputStream())
                    val outs = sock.getOutputStream()
                    completeServerHandshake(ins, outs, mutableMapOf())

                    // 1. Setup
                    clientMessages += String(readClientFrame(ins).second, StandardCharsets.UTF_8)
                    writeUnmaskedFrame(outs, true, 0x1, """{"setupComplete":{}}""".toByteArray())

                    // 2. Audio chunk -> interim + SMART cumulative update #1 -> update #2 (replacement!)
                    clientMessages += String(readClientFrame(ins).second, StandardCharsets.UTF_8)
                    writeUnmaskedFrame(
                        outs, true, 0x1,
                        """{"serverContent":{"interimInputTranscription":{"text":"Saya nak makan"}}}""".toByteArray(),
                    )
                    writeUnmaskedFrame(
                        outs, true, 0x1,
                        """{"serverContent":{"inputTranscription":{"text":"Saya nak makan nasi."}}}""".toByteArray(),
                    )
                    writeUnmaskedFrame(
                        outs, true, 0x1,
                        """{"serverContent":{"inputTranscription":{"text":"Saya nak makan mee."}}}""".toByteArray(),
                    )

                    // 3. audioStreamEnd -> turnComplete
                    clientMessages += String(readClientFrame(ins).second, StandardCharsets.UTF_8)
                    writeUnmaskedFrame(outs, true, 0x1, """{"serverContent":{"turnComplete":true}}""".toByteArray())
                    serverDone.countDown()
                }
            }
        }

        val session = GeminiLiveSession(
            apiKey = "test-key",
            mode = GeminiVoiceConfig.MODE_SMART,
            languageCode = "ms-MY",
            listener = object : GeminiLiveSession.Listener {
                override fun onPartial(hypothesis: SpeechHypothesis) {
                    partials += hypothesis
                    midSessionDelivered.countDown()
                }

                override fun onSegmentFinal(hypothesis: SpeechHypothesis) {
                    finals += hypothesis
                }

                override fun onError(message: String, cause: Throwable?) {
                    fail("Unexpected error: $message")
                }
            },
            webSocketFactory = {
                GeminiWebSocket(
                    host = "127.0.0.1",
                    port = server.localPort,
                    apiKey = "test-key",
                    useTls = false,
                    socketFactory = { Socket() },
                )
            },
        )
        session.connect()
        session.sendAudio(FloatArray(160) { 0.1f })
        assertThat(midSessionDelivered.await(3, TimeUnit.SECONDS)).isTrue()
        val final = session.finish()
        assertThat(serverDone.await(3, TimeUnit.SECONDS)).isTrue()

        // SMART mode replaces rather than appending, and emits no SegmentFinal mid-session.
        assertThat(finals).isEmpty()
        assertThat(partials.map { it.text }).containsAtLeast(
            "Saya nak makan",
            "Saya nak makan nasi.",
            "Saya nak makan mee.",
        ).inOrder()
        assertThat(final.text).isEqualTo("Saya nak makan mee.")
        assertThat(final.isFinal).isTrue()
        assertThat(clientMessages[2]).contains("audioStreamEnd")
    }

    @Test
    fun liveSession_verbatimModeEmitsSegmentFinalPerUtterance() {
        val segmentFinals = CopyOnWriteArrayList<SpeechHypothesis>()
        val firstSegmentDelivered = CountDownLatch(1)
        val server = ServerSocket(0)

        thread(isDaemon = true) {
            server.use { ss ->
                ss.accept().use { sock ->
                    val ins = BufferedInputStream(sock.getInputStream())
                    val outs = sock.getOutputStream()
                    completeServerHandshake(ins, outs, mutableMapOf())
                    readClientFrame(ins) // setup
                    writeUnmaskedFrame(outs, true, 0x1, """{"setupComplete":{}}""".toByteArray())
                    readClientFrame(ins) // audio
                    writeUnmaskedFrame(
                        outs, true, 0x1,
                        """{"serverContent":{"inputTranscription":{"text":"satu dua"}}}""".toByteArray(),
                    )
                    readClientFrame(ins) // audioStreamEnd
                    writeUnmaskedFrame(
                        outs, true, 0x1,
                        """{"serverContent":{"inputTranscription":{"text":"tiga"},"turnComplete":true}}""".toByteArray(),
                    )
                }
            }
        }

        val session = GeminiLiveSession(
            apiKey = "test-key",
            mode = GeminiVoiceConfig.MODE_VERBATIM,
            listener = object : GeminiLiveSession.Listener {
                override fun onPartial(hypothesis: SpeechHypothesis) = Unit
                override fun onSegmentFinal(hypothesis: SpeechHypothesis) {
                    segmentFinals += hypothesis
                    firstSegmentDelivered.countDown()
                }
                override fun onError(message: String, cause: Throwable?) {
                    fail("Unexpected error: $message")
                }
            },
            webSocketFactory = {
                GeminiWebSocket(
                    host = "127.0.0.1",
                    port = server.localPort,
                    apiKey = "test-key",
                    useTls = false,
                    socketFactory = { Socket() },
                )
            },
        )
        session.connect()
        session.sendAudio(FloatArray(160) { 0.05f })
        assertThat(firstSegmentDelivered.await(3, TimeUnit.SECONDS)).isTrue()
        val final = session.finish()
        assertThat(segmentFinals.map { it.text }).containsExactly("satu dua")
        assertThat(final.text).isEqualTo("tiga")
        assertThat(final.isFinal).isTrue()
    }

    // ---- Test loopback RFC 6455 helpers -----------------------------------------------------

    @Test
    fun translateProtocol_buildsValidBidiTranslateSetupAndParsesOutputTranscription() {
        val jsonEn = GeminiLiveProtocol.buildTranslateSetupMessage(targetLanguageCode = "en")
        val setup = com.google.gson.JsonParser.parseString(jsonEn).asJsonObject.getAsJsonObject("setup")
        assertThat(setup.get("model").asString).isEqualTo("models/gemini-4-live-translate")
        assertThat(setup.has("outputAudioTranscription")).isTrue()
        assertThat(setup.has("systemInstruction")).isTrue()
        val gen = setup.getAsJsonObject("generationConfig")
        assertThat(gen.getAsJsonArray("responseModalities").get(0).asString).isEqualTo("AUDIO")
        val tc = gen.getAsJsonObject("translationConfig")
        assertThat(tc.get("targetLanguageCode").asString).isEqualTo("en")
        assertThat(tc.get("echoTargetLanguage").asBoolean).isTrue()

        val jsonId = GeminiLiveProtocol.buildTranslateSetupMessage(targetLanguageCode = "id")
        assertThat(jsonId).contains("Bahasa Indonesia")

        val transcribeJson = GeminiLiveProtocol.buildSetupMessage(
            customVocabulary = listOf("CleverKeys", " Din ", "CleverKeys", ""),
        )
        val vocab = com.google.gson.JsonParser.parseString(transcribeJson).asJsonObject
            .getAsJsonObject("setup")
            .getAsJsonObject("inputAudioTranscription")
            .getAsJsonArray("customVocabulary")
        assertThat(vocab.map { it.asString }).containsExactly("CleverKeys", "Din").inOrder()

        val events = GeminiLiveProtocol.parseServerMessage(
            """{"serverContent":{"outputTranscription":{"text":"I want to eat","languageCode":"en"}}}"""
        )
        assertThat(events).containsExactly(
            GeminiLiveProtocol.ServerEvent.OutputTranscript("I want to eat", "en")
        )
    }

    @Test
    fun appendTranslateChunk_handlesSpacingAndPunctuation() {
        assertThat(GeminiLiveSession.appendTranslateChunk("", " Hello")).isEqualTo("Hello")
        assertThat(GeminiLiveSession.appendTranslateChunk("Hello", "world")).isEqualTo("Hello world")
        assertThat(GeminiLiveSession.appendTranslateChunk("Hello", ", world")).isEqualTo("Hello, world")
        assertThat(GeminiLiveSession.appendTranslateChunk("Hello ", "world")).isEqualTo("Hello world")
    }

    @Test
    fun liveSession_translateModeAccumulatesOutputTranscriptionAndReturnsOnFinish() {
        val partials = CopyOnWriteArrayList<SpeechHypothesis>()
        val clientMessages = CopyOnWriteArrayList<String>()
        val delivered = CountDownLatch(2)
        val server = ServerSocket(0)

        thread(isDaemon = true) {
            server.use { ss ->
                ss.accept().use { sock ->
                    val ins = BufferedInputStream(sock.getInputStream())
                    val outs = sock.getOutputStream()
                    completeServerHandshake(ins, outs, mutableMapOf())

                    clientMessages += String(readClientFrame(ins).second, StandardCharsets.UTF_8)
                    writeUnmaskedFrame(outs, true, 0x1, """{"setupComplete":{}}""".toByteArray())

                    // Audio chunk -> two translated outputTranscription chunks
                    clientMessages += String(readClientFrame(ins).second, StandardCharsets.UTF_8)
                    writeUnmaskedFrame(
                        outs, true, 0x1,
                        """{"serverContent":{"outputTranscription":{"text":"Good morning","languageCode":"en"}}}""".toByteArray(),
                    )
                    writeUnmaskedFrame(
                        outs, true, 0x1,
                        """{"serverContent":{"outputTranscription":{"text":"everyone.","languageCode":"en"}}}""".toByteArray(),
                    )

                    // Wait for audioStreamEnd then complete turn
                    clientMessages += String(readClientFrame(ins).second, StandardCharsets.UTF_8)
                    writeUnmaskedFrame(outs, true, 0x1, """{"serverContent":{"turnComplete":true}}""".toByteArray())
                }
            }
        }

        val session = GeminiLiveSession(
            apiKey = "test-key",
            translateTargetCode = "en",
            listener = object : GeminiLiveSession.Listener {
                override fun onPartial(hypothesis: SpeechHypothesis) {
                    partials += hypothesis
                    delivered.countDown()
                }
                override fun onSegmentFinal(hypothesis: SpeechHypothesis) = Unit
                override fun onError(message: String, cause: Throwable?) = fail("Unexpected error: $message")
            },
            webSocketFactory = {
                GeminiWebSocket(
                    host = "127.0.0.1",
                    port = server.localPort,
                    apiKey = "test-key",
                    useTls = false,
                    socketFactory = { Socket() },
                )
            },
        )
        session.connect()
        session.sendAudio(floatArrayOf(0.1f, -0.1f))
        assertThat(delivered.await(3, java.util.concurrent.TimeUnit.SECONDS)).isTrue()
        val finalHyp = session.finish()

        assertThat(clientMessages[0]).contains("models/gemini-4-live-translate")
        assertThat(partials.last().text).isEqualTo("Good morning everyone.")
        assertThat(finalHyp.text).isEqualTo("Good morning everyone.")
        assertThat(finalHyp.isFinal).isTrue()
    }

    private fun completeServerHandshake(
        ins: InputStream,
        outs: OutputStream,
        headers: MutableMap<String, String>,
    ): String? {
        readAsciiLine(ins) // GET ...
        while (true) {
            val line = readAsciiLine(ins) ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        val key = headers["sec-websocket-key"] ?: return null
        val accept = GeminiWebSocket.computeAcceptKey(key)
        val resp = "HTTP/1.1 101 Switching Protocols\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: $accept\r\n\r\n"
        outs.write(resp.toByteArray(StandardCharsets.US_ASCII))
        outs.flush()
        return key
    }

    private fun readClientFrame(ins: InputStream): Pair<Int, ByteArray> {
        val b0 = ins.read()
        val b1 = ins.read()
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        var len = (b1 and 0x7F).toLong()
        if (len == 126L) len = ((ins.read() shl 8) or ins.read()).toLong()
        else if (len == 127L) {
            len = 0L
            repeat(8) { len = (len shl 8) or ins.read().toLong() }
        }
        val mask = if (masked) readN(ins, 4) else null
        val payload = readN(ins, len.toInt())
        if (mask != null) {
            for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
        }
        return opcode to payload
    }

    private fun writeUnmaskedFrame(outs: OutputStream, fin: Boolean, opcode: Int, payload: ByteArray) {
        outs.write((if (fin) 0x80 else 0) or opcode)
        if (payload.size < 126) {
            outs.write(payload.size)
        } else {
            outs.write(126)
            outs.write((payload.size ushr 8) and 0xFF)
            outs.write(payload.size and 0xFF)
        }
        outs.write(payload)
        outs.flush()
    }

    private fun readAsciiLine(ins: InputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = ins.read()
            if (b < 0) return if (out.size() == 0) null else out.toString("US-ASCII")
            if (b == '\n'.code) {
                val arr = out.toByteArray()
                val end = if (arr.isNotEmpty() && arr.last() == '\r'.code.toByte()) arr.size - 1 else arr.size
                return String(arr, 0, end, StandardCharsets.US_ASCII)
            }
            out.write(b)
        }
    }

    private fun readN(ins: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = ins.read(buf, off, n - off)
            if (r < 0) throw IllegalStateException("EOF")
            off += r
        }
        return buf
    }
}
