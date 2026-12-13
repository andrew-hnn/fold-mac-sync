package com.henry.kite.airplay.session

import android.util.Log
import com.henry.kite.airplay.crypto.ChaChaPolyCipher
import com.henry.kite.airplay.crypto.HkdfSha512
import com.henry.kite.airplay.crypto.Srp6aClient
import com.henry.kite.airplay.discovery.AirPlayReceiver
import com.henry.kite.airplay.pairing.PairSetup
import com.henry.kite.airplay.pairing.PairVerify
import com.henry.kite.airplay.pairing.PairingException
import com.henry.kite.airplay.pairing.PairingTransport
import com.henry.kite.airplay.pairing.SessionKeys
import com.henry.kite.airplay.pairing.Tlv8
import com.henry.kite.airplay.pairing.TlvError
import com.henry.kite.airplay.pairing.TlvType
import com.henry.kite.airplay.plist.BinaryPlistReader
import com.henry.kite.airplay.plist.BinaryPlistWriter
import com.henry.kite.airplay.plist.PlistValue
import com.henry.kite.airplay.plist.asArray
import com.henry.kite.airplay.plist.asBool
import com.henry.kite.airplay.plist.asDict
import com.henry.kite.airplay.plist.asInt
import com.henry.kite.airplay.plist.asLong
import com.henry.kite.airplay.rtsp.EncryptedStream
import com.henry.kite.airplay.rtsp.RtspClient
import com.henry.kite.airplay.rtsp.RtspException
import com.henry.kite.airplay.rtsp.RtspRequest
import com.henry.kite.airplay.rtsp.RtspResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * AirPlay 2 audio session — the dialect HomePod, Apple TV and AirPlay 2
 * speakers speak, following pyatv's `airplayv2.py` sender flow.
 *
 * No ANNOUNCE, no FairPlay: pair-verify turns the stored credentials (or a
 * one-time transient handshake) into session keys, the RTSP control channel
 * switches to ChaCha20-Poly1305 framing, and two plist SETUPs bring up the
 * event channel and the audio stream. Audio rides UDP as 352-sample L16
 * frames sealed per packet with ChaCha20-Poly1305, the 8-byte nonce counter
 * appended after the tag.
 *
 * PTP-capable speakers get a TimeAnnounce on their advertised clock timeline.
 * Older receivers use NTP timing.
 */
class AirPlay2Session(
    private val receiver: AirPlayReceiver,
    private val credentialStore: CredentialStore,
    /** The user's device name — receivers remember it for their AirPlay prompts. */
    private val clientName: String,
) : Closeable {

    private val client = RtspClient(receiver.address, receiver.port, clientName = clientName)
    private val timingServer = TimingServer()
    private val usesPtp = receiver.features.supportsPtp

    private data class BaseSetup(val eventPort: Int, val skipRecord: Boolean, val clock: MirrorClock?)

    /** 32-bit stream identity: SETUP echoes it back as our RTP SSRC. */
    private val streamConnectionId = Random.nextLong(0, 1L shl 32)

    private val sessionUuid = UUID.randomUUID().toString().uppercase()

    private var sessionUri: String = ""
    private var sessionHeader: String? = null
    private var eventSocket: Socket? = null
    private var eventDrain: Thread? = null
    private var eventChannel: EventChannel? = null
    private var control: AudioControlServer? = null

    /** Carries the 2-second feedback beat for as long as the session is up. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var feedbackJob: Job? = null

    var audioStream: AirPlay2AudioStream? = null
        private set

    /** Called once when two feedback beats in a row fail: the receiver is gone. */
    var onConnectionLost: ((Throwable) -> Unit)? = null

    /** Kept from authenticate so the sender identity derives per pairing. */
    private var activeCredentials: com.henry.kite.airplay.pairing.PairingCredentials? = null

    /**
     * Runs the handshake and returns the audio stream to pump PCM into.
     *
     * [pinProvider] is asked on screen if the receiver has never been paired
     * and refuses transient pairing; returning null aborts.
     */
    suspend fun connect(pinProvider: suspend () -> String?): AirPlay2AudioStream {
        // Reconnect-safe on the same instance after a rejected PIN.
        if (!client.isConnected) client.connect()

        val keys = authenticate(pinProvider)
        client.enableEncryption(keys)

        // macOS 400s SETUPs carrying the identity headers (the mirror flow
        // strips them for the same reason); pairing keeps them, setup does not.
        client.sendIdentityHeaders = false

        if (!usesPtp) timingServer.start()
        val localAddress = client.localAddress?.hostAddress ?: "0.0.0.0"
        sessionUri = "rtsp://$localAddress/$streamConnectionId"

        val base = setupBase(localAddress)
        connectEventChannel(base.eventPort, keys.sharedSecret, base.clock)

        if (usesPtp) sendSetPeers(localAddress)
        val stream = setupAudioStream(keys.sharedSecret, base.clock)
        audioStream = stream

        sendRecordAndFlush(stream, base.skipRecord)
        startFeedbackLoop()
        return stream
    }

    /**
     * Authenticates the control channel.
     *
     * Stored credentials mean pair-verify alone. Otherwise receivers
     * advertising system pairing (bits 43/48 — Apple TV, HomePod) negotiate an
     * ephemeral audio session. If the receiver declines, offer normal code pairing.
     */
    private suspend fun authenticate(pinProvider: suspend () -> String?): SessionKeys {
        val stored = runCatching { credentialStore.load(receiver.stableId) }.getOrNull()
        if (stored != null) {
            Log.i(TAG, "Pair-verify with stored credentials for ${receiver.name}")
            activeCredentials = stored
            return PairVerify(client, stored, stored.protocol).verify()
        }

        if (receiver.features.supportsSystemPairing || receiver.features.supportsCoreUtilsPairingAndEncryption) {
            try {
                return authenticateTransientAudio()
            } catch (error: PairingException) {
                if (error.tlvError in setOf(TlvError.BACKOFF, TlvError.MAX_TRIES, TlvError.BUSY)) throw error
                Log.i(TAG, "Transient audio pairing declined: ${error.message}")
                client.close()
                client.connect()
            }
        }

        val setup = PairSetup(client)
        setup.begin()
        val pin = pinProvider() ?: throw PairingException("Pairing cancelled before the PIN was entered")
        val credentials = setup.complete(pin.trim())
        val keys = PairVerify(client, credentials, credentials.protocol).verify()
        runCatching { credentialStore.save(receiver.stableId, credentials, receiver.name) }
        Log.i(TAG, "Paired with ${receiver.name}; credentials stored")
        return keys
    }

    /** pyatv's AirPlayHapTransientPairVerifyProcedure uses the M1–M4 SRP secret directly. */
    @Suppress("ThrowsCount") // Identify the specific failed stage before attempting code pairing.
    private suspend fun authenticateTransientAudio(): SessionKeys {
        val headers = mapOf("X-Apple-HKP" to PairingTransport.HKP_TRANSIENT)
        val start = client.send(
            RtspRequest("POST", "/pair-pin-start", headers + ("Content-Type" to "application/octet-stream")),
        )
        if (start.statusCode == 429) throw RtspException("Transient audio pairing throttled", start.statusCode)
        if (!start.isSuccess) throw PairingException("Transient audio start returned ${start.statusCode}")
        val m1 = Tlv8.builder()
            .put(TlvType.METHOD, METHOD_PAIR_SETUP)
            .put(TlvType.STATE, STATE_M1)
            .put(TlvType.FLAGS, FLAG_TRANSIENT)
            .build()
        val m2 = exchangeTransient(m1, headers)
        m2.error?.let { throw PairingException("Transient audio pairing was declined: $it", it) }
        val salt = m2[TlvType.SALT] ?: throw PairingException("Missing transient SRP salt")
        val publicKey = m2[TlvType.PUBLIC_KEY] ?: throw PairingException("Missing transient SRP key")
        val srp = Srp6aClient()
        val m3 = Tlv8.builder()
            .put(TlvType.STATE, STATE_M3)
            .put(TlvType.PUBLIC_KEY, srp.generatePublicKey())
            .put(TlvType.PROOF, srp.computeProof(salt, publicKey, TRANSIENT_PIN))
            .build()
        val m4 = exchangeTransient(m3, headers)
        m4.error?.let { throw PairingException("Transient audio proof was declined: $it", it) }
        val proof = m4[TlvType.PROOF] ?: throw PairingException("Missing transient server proof")
        if (!srp.verifyServerProof(proof)) throw PairingException("Invalid transient server proof")
        Log.i(TAG, "Transient audio pairing succeeded")
        val secret = srp.sharedSecret
        return SessionKeys(
            sharedSecret = secret,
            writeKey = HkdfSha512.derive(secret, SALT_CONTROL, INFO_WRITE),
            readKey = HkdfSha512.derive(secret, SALT_CONTROL, INFO_READ),
        )
    }

    private suspend fun exchangeTransient(request: Tlv8, headers: Map<String, String>): Tlv8 = try {
        Tlv8.decode(client.postTlv(PairingTransport.PAIR_SETUP, request.encode(), headers))
    } catch (error: RtspException) {
        // Surface receiver throttling as-is. A PIN attempt would consume another pairing attempt.
        if (error.statusCode == 429) throw error
        throw PairingException(error.message ?: "Transient audio exchange failed").apply { initCause(error) }
    }

    /**
     * First SETUP: session identity and timing (pyatv `_setup_base`). The
     * reply names the event port to open.
     */
    private suspend fun setupBase(localAddress: String): BaseSetup {
        val timingPort = if (usesPtp) null else timingServer.port
        val setup = MediaAudioSetupRequests.mediaSessionSetup(
            sessionUri,
            senderDeviceId(),
            sessionUuid,
            clientName,
            localAddress,
            timingPort,
        )
        val response = client.send(setup).requireSuccess("SETUP (base)")
        sessionHeader = response["Session"]
        val root = BinaryPlistReader.read(response.body).asDict()
        val port = root?.get("eventPort").asInt() ?: 0
        val clock = if (usesPtp) ptpClock(response, root) else null
        val skipRecord = root?.get("skipRecord").asBool() ?: false
        Log.i(TAG, "SETUP base accepted: PTP=$usesPtp, skipRecord=$skipRecord, eventPort=$port")
        return BaseSetup(port, skipRecord, clock)
    }

    /** Use the same receiver-clock anchor as doubletake's modern mirroring path. */
    @Suppress("ThrowsCount") // Each field is required to form the PTP anchor.
    private fun ptpClock(response: RtspResponse, root: PlistValue.Dict?): MirrorClock {
        val clockId = root?.get("timingPeerInfo").asDict()?.get("ClockID").asLong()?.takeUnless { it == 0L }
            ?: throw RtspException("Receiver omitted its PTP clock ID")
        val receivedMs = response["X-Apple-RequestReceivedTimestamp"]?.toLongOrNull()
            ?: throw RtspException("Receiver omitted its PTP timestamp")
        val processingMs = response["X-Apple-ProcessingTime"]?.toLongOrNull() ?: 0L
        val anchorMs = receivedMs + processingMs
        val seconds = anchorMs / 1_000
        val fraction = (anchorMs % 1_000) * 4_294_967_296L / 1_000
        return MirrorClock().apply {
            configurePtpAnchor((seconds shl 32) or fraction, clockId, System.nanoTime())
        }
    }

    /**
     * Stable per-pairing sender identity (locally-administered MAC form) from
     * the stored credentials. A CONSTANT id made macOS cache whatever name it
     * first saw for this sender — including "Kite" — forever.
     */
    private fun senderDeviceId(): String {
        val hex = (activeCredentials?.clientId ?: UUID.randomUUID().toString())
            .replace("-", "").lowercase().padEnd(12, '0').take(12)
        val first = (hex.substring(0, 2).toInt(16) and 0xFC) or 0x02
        return (listOf("%02x".format(first)) + (1 until 6).map { hex.substring(it * 2, it * 2 + 2) })
            .joinToString(":")
            .uppercase()
    }

    /**
     * Opens the encrypted event channel the receiver pushes status over.
     *
     * The keys are labelled from the receiver's side, so what we write is
     * derived with "Events-Read-Encryption-Key" (pyatv's deliberate reversal).
     * Some receivers open the listener only after replying, so the connect is
     * retried; events themselves are drained and ignored.
     */
    private fun connectEventChannel(port: Int, sharedSecret: ByteArray, clock: MirrorClock?) {
        if (port <= 0) {
            Log.i(TAG, "Receiver offered no event channel; continuing without it")
            return
        }
        // PTP receivers (HomePod) send RTSP commands here and drop the session
        // after ~30 s when none is answered; EventChannel acknowledges each one.
        if (clock != null) {
            val channel = runCatching { EventChannel.connect(receiver.address, port, sharedSecret, clock) }
                .onFailure { Log.w(TAG, "Event channel unreachable; continuing without it", it) }
                .getOrNull()
            if (channel != null) {
                eventChannel = channel
                Log.i(TAG, "Event channel up on TCP $port (answering receiver commands)")
            }
            return
        }
        val keys = SessionKeys(
            sharedSecret = sharedSecret,
            writeKey = HkdfSha512.derive(sharedSecret, SALT_EVENTS, INFO_EVENTS_READ),
            readKey = HkdfSha512.derive(sharedSecret, SALT_EVENTS, INFO_EVENTS_WRITE),
        )
        var lastError: Exception? = null
        repeat(EVENT_CONNECT_RETRIES) { attempt ->
            try {
                val socket = Socket()
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(receiver.address, port), EVENT_CONNECT_TIMEOUT_MS)
                eventSocket = socket
                eventDrain = thread(name = "kite-ap2-events") {
                    drainEvents(socket, keys)
                }
                Log.i(TAG, "Event channel up on TCP $port")
                return
            } catch (e: Exception) {
                lastError = e
                Log.d(TAG, "Event channel connect attempt ${attempt + 1} failed: ${e.message}")
                runCatching { Thread.sleep(EVENT_CONNECT_RETRY_DELAY_MS) }
            }
        }
        // pyatv treats a dead event channel as fatal; in practice audio still
        // plays, so it is only logged here.
        Log.w(TAG, "Event channel unreachable after $EVENT_CONNECT_RETRIES attempts", lastError)
    }

    private fun drainEvents(socket: Socket, keys: SessionKeys) {
        try {
            val stream = EncryptedStream(socket.getInputStream(), socket.getOutputStream(), keys)
            while (stream.readFrame().isNotEmpty()) {
                // Events are pushed as encrypted frames; none matter for playback.
            }
        } catch (e: Exception) {
            if (eventSocket === socket && !socket.isClosed) {
                Log.d(TAG, "Event channel closed: ${e.message}")
            }
        }
    }

    /**
     * Second SETUP: the audio stream itself (pyatv `setup_audio_stream`).
     * `ct=1` with `spf=352`/`sr=44100` is how pyatv asks for raw L16 PCM;
     * `shk` is a derived key the receiver uses as the audio cipher key.
     */
    private suspend fun setupAudioStream(sharedSecret: ByteArray, clock: MirrorClock?): AirPlay2AudioStream {
        val shk = HkdfSha512.derive(sharedSecret, SALT_EVENTS, INFO_EVENTS_WRITE)
        val audioControl = AudioControlServer().also { it.start() }
        control = audioControl

        val request = MediaAudioSetupRequests.mediaAudioSetup(sessionUri, streamConnectionId, audioControl.port, shk)
        val response = client.send(request).requireSuccess("SETUP (audio)")
        sessionHeader = response["Session"] ?: sessionHeader

        val root = BinaryPlistReader.read(response.body).asDict()
        val stream = root?.get("streams").asArray()?.firstOrNull().asDict()
        // Accept both reply shapes: modern receivers answer with
        // streamConnections.{RTP,RTCP}.streamConnectionKeyPort, older ones
        // with top-level dataPort/controlPort.
        val connections = stream?.get("streamConnections").asDict()
        val dataPort = connections?.get("streamConnectionTypeRTP").asDict()
            ?.get("streamConnectionKeyPort")?.asInt()
            ?: stream?.get("dataPort").asInt()
            ?: throw RtspException("AirPlay 2 SETUP reply carried no dataPort")
        val receiverControlPort = connections?.get("streamConnectionTypeRTCP").asDict()
            ?.get("streamConnectionKeyPort")?.asInt()
            ?: stream?.get("controlPort").asInt() ?: 0
        Log.i(TAG, "Audio stream up: data UDP $dataPort, receiver control $receiverControlPort")

        return AirPlay2AudioStream(
            address = receiver.address,
            port = dataPort,
            receiverControlPort = receiverControlPort,
            cipherKey = shk,
            ssrc = streamConnectionId.toInt(),
            control = audioControl,
            clock = clock,
        )
    }

    /**
     * Names the PTP timing group (receiver and sender), as Apple senders do
     * after the base SETUP. Without it HomePods drop the session after 30 s.
     * A refusal is logged, not fatal.
     */
    private suspend fun sendSetPeers(localAddress: String) {
        val peers = listOf(receiver.address.hostAddress, localAddress)
            .filterNotNull()
            .distinct()
            .map { PlistValue.Str(it) }
        val request = RtspRequest(
            method = "SETPEERS",
            uri = sessionUri,
            headers = buildMap {
                put("Content-Type", SetupRequests.CONTENT_TYPE_PLIST)
                sessionHeader?.let { put("Session", it) }
            },
            body = BinaryPlistWriter.write(PlistValue.Array(peers)),
        )
        runCatching { client.send(request) }
            .onSuccess { Log.i(TAG, "SETPEERS ${peers.map { it.value }} -> ${it.statusCode}") }
            .onFailure { Log.w(TAG, "SETPEERS failed; continuing", it) }
    }

    /** Caps the setup the way pyatv's send_audio does: RECORD, then FLUSH. */
    private suspend fun sendRecordAndFlush(stream: AirPlay2AudioStream, skipRecord: Boolean) {
        if (!skipRecord) client.send(RtspRequest("RECORD", sessionUri)).requireSuccess("RECORD")
        val flush = RtspRequest(
            method = "FLUSH",
            uri = sessionUri,
            headers = buildMap {
                put("Range", "npt=0-")
                sessionHeader?.let { put("Session", it) }
                put("RTP-Info", "seq=${stream.startingSequence};rtptime=${AirPlay2AudioStream.FIRST_TIMESTAMP}")
            },
        )
        runCatching { client.send(flush) }
            .onFailure { Log.w(TAG, "FLUSH rejected; continuing", it) }
    }

    private fun startFeedbackLoop() {
        feedbackJob?.cancel()
        feedbackJob = scope.launch {
            var failures = 0
            while (isActive && client.isConnected) {
                delay(FEEDBACK_INTERVAL_MS)
                if (!isActive || !client.isConnected) break
                runCatching { client.send(SetupRequests.feedback()) }
                    .onSuccess { failures = 0 }
                    .onFailure { error ->
                        failures++
                        Log.w(TAG, "AirPlay 2 feedback failed ($failures)", error)
                        if (failures >= 2) {
                            onConnectionLost?.invoke(error)
                            return@launch
                        }
                    }
            }
        }
    }

    private fun RtspResponse.requireSuccess(what: String): RtspResponse {
        if (!isSuccess) throw RtspException("$what failed: $statusCode $reason", statusCode)
        return this
    }

    /** Sets the receiver's volume in AirPlay dB (-30..0, -144 mutes). */
    suspend fun setVolume(db: Double): Boolean {
        if (!client.isConnected || sessionUri.isEmpty()) return false
        val base = ModernSetupRequests.modernVolume(sessionUri, db)
        val request = sessionHeader?.let { base.copy(headers = base.headers + ("Session" to it)) } ?: base
        return runCatching { client.send(request).requireSuccess("SET_PARAMETER (volume)") }
            .onFailure { Log.w(TAG, "Volume change failed", it) }
            .isSuccess
    }

    override fun close() {
        feedbackJob?.cancel()
        scope.cancel()
        runCatching {
            if (client.isConnected && sessionUri.isNotEmpty()) {
                kotlinx.coroutines.runBlocking {
                    val teardown = sessionHeader?.let {
                        RtspRequest("TEARDOWN", sessionUri, mapOf("Session" to it))
                    } ?: RtspRequest("TEARDOWN", sessionUri)
                    client.send(teardown)
                }
            }
        }
        audioStream?.close()
        audioStream = null
        runCatching { control?.close() }
        control = null
        eventDrain?.interrupt()
        eventDrain = null
        runCatching { eventChannel?.close() }
        eventChannel = null
        runCatching { eventSocket?.close() }
        eventSocket = null
        timingServer.close()
        client.close()
        Log.i(TAG, "AirPlay 2 session closed")
    }

    private companion object {
        const val TAG = "AirPlay2Session"

        const val METHOD_PAIR_SETUP = 0x00
        const val STATE_M1 = 0x01
        const val STATE_M3 = 0x03

        /** kTLVType_Flags value that asks for transient (PIN-free) pairing. */
        const val FLAG_TRANSIENT = 0x10

        /** The fixed transient PIN the receivers themselves accept. */
        const val TRANSIENT_PIN = "3939"

        const val SALT_CONTROL = "Control-Salt"
        const val INFO_WRITE = "Control-Write-Encryption-Key"
        const val INFO_READ = "Control-Read-Encryption-Key"
        const val SALT_EVENTS = "Events-Salt"
        const val INFO_EVENTS_WRITE = "Events-Write-Encryption-Key"
        const val INFO_EVENTS_READ = "Events-Read-Encryption-Key"

        const val FEEDBACK_INTERVAL_MS = 2_000L
        const val EVENT_CONNECT_RETRIES = 5
        const val EVENT_CONNECT_TIMEOUT_MS = 2_000
        const val EVENT_CONNECT_RETRY_DELAY_MS = 1_000L
    }
}

/**
 * The UDP socket that carries AirPlay 2 audio.
 *
 * Wire format per pyatv's `send_audio_packet`: a 12-byte RTP header (SSRC is
 * the session's `streamConnectionID`), the L16 frame sealed with
 * ChaCha20-Poly1305 under the `shk` key (AAD = header bytes 4..12, nonce =
 * four zero bytes + 8-byte little-endian counter), then the 8 nonce counter
 * bytes appended after the tag.
 *
 * The one-second sync beats on the receiver's control port use the same
 * packet layout as the AirPlay 1 path; without them AirPort-class hardware
 * never starts playout.
 */
class AirPlay2AudioStream(
    private val address: InetAddress,
    private val port: Int,
    private val receiverControlPort: Int,
    cipherKey: ByteArray,
    private val ssrc: Int,
    private val control: AudioControlServer,
    private val clock: MirrorClock?,
) : Closeable {

    private val socket = QosSockets.audio() // FoldSync: voice-priority DSCP
    private val cipherKey = cipherKey.copyOf()
    private val seq = AtomicInteger(Random.nextInt(SEQ_SPACE))

    /** The randomized sequence the stream starts at, echoed in FLUSH's RTP-Info. */
    val startingSequence: Int = seq.get()
    private val outCounter = AtomicLong(0)
    private val framesSent = AtomicLong(0)

    private val baseNtpSeconds: Long
    private val baseNtpFraction: Long

    @Volatile private var closed = false

    /** Bytes on the wire so far; the service layer turns this into a bitrate. */
    val bytesSent: Long get() = bytesCounter.get()
    private val bytesCounter = AtomicLong(0)

    private val syncThread: Thread

    /** Wire packets by sequence number, for answering retransmit requests. */
    private val resendCache = ArrayDeque<ByteArray>()
    private val resendLock = Any()

    init {
        control.onResend = { startSeq, count -> resend(startSeq, count) }
        val millis = System.currentTimeMillis()
        baseNtpSeconds = millis / 1000 + NTP_UNIX_OFFSET_SECONDS
        baseNtpFraction = millis % 1000 * (1L shl 32) / 1000
        syncThread = thread(name = "kite-ap2-sync") { syncLoop() }
        Log.i(TAG, "AirPlay 2 audio ready: %s:%d, ssrc=%08x".format(address.hostAddress, port, ssrc))
    }

    /**
     * Encrypts, frames and sends one [FRAME_BYTES]-byte stereo L16 frame.
     * Input is little-endian PCM as produced by AudioRecord.
     */
    fun send(frame: ByteArray) {
        require(frame.size == FRAME_BYTES) { "Expected $FRAME_BYTES bytes, got ${frame.size}" }

        val frames = framesSent.getAndIncrement()
        val timestamp = FIRST_TIMESTAMP + frames * SAMPLES_PER_FRAME
        val s = seq.getAndIncrement() and 0xFFFF
        val counter = outCounter.getAndIncrement()
        if (frames == 0L && receiverControlPort > 0) sendSyncPacket(true)

        val header = ByteArray(RTP_HEADER_BYTES)
        header[0] = 0x80.toByte()
        header[1] = 0x60.toByte()
        header[2] = (s ushr 8).toByte()
        header[3] = s.toByte()
        writeInt(header, 4, timestamp.toInt())
        writeInt(header, 8, ssrc)

        // L16 is big-endian on the wire; AudioRecord gives little-endian.
        val payload = ByteArray(frame.size)
        for (i in 0 until frame.size step 2) {
            payload[i] = frame[i + 1]
            payload[i + 1] = frame[i]
        }

        val sealed = ChaChaPolyCipher.seal(
            key = cipherKey,
            nonce = ChaChaPolyCipher.nonce(counter),
            plaintext = payload,
            aad = header.copyOfRange(4, RTP_HEADER_BYTES),
        )

        val packet = ByteArray(RTP_HEADER_BYTES + sealed.size + NONCE_TAIL_BYTES)
        header.copyInto(packet)
        sealed.copyInto(packet, RTP_HEADER_BYTES)
        writeLongLE(packet, RTP_HEADER_BYTES + sealed.size, counter)

        socket.send(DatagramPacket(packet, packet.size, InetSocketAddress(address, port)))
        bytesCounter.addAndGet(packet.size.toLong())
        synchronized(resendLock) {
            resendCache.addLast(packet)
            if (resendCache.size > RESEND_CACHE_SIZE) resendCache.removeFirst()
        }
    }

    /** Collects cached wire packets for the receiver's retransmit requests. */
    private fun resend(startSeq: Int, count: Int): List<ByteArray> {
        val found = mutableListOf<ByteArray>()
        val snapshot = synchronized(resendLock) { resendCache.toList() }
        for (cached in snapshot) {
            val cachedSeq = ((cached[2].toInt() and 0xFF) shl 8) or (cached[3].toInt() and 0xFF)
            if (((cachedSeq - startSeq) and 0xFFFF) < count) found.add(cached)
        }
        return found
    }

    /** First beat immediately, then one per second on the receiver's control port. */
    private fun syncLoop() {
        while (!closed) {
            try {
                Thread.sleep(SYNC_INTERVAL_MS)
            } catch (e: InterruptedException) {
                return
            }
            if (!closed && receiverControlPort > 0 && framesSent.get() > 0) sendSyncPacket(false)
        }
    }

    /** Same 20-byte layout as the AirPlay 1 sync beat (pyatv `SyncPacket`). */
    private fun sendSyncPacket(first: Boolean) {
        val mediaFrames = (framesSent.get() - 1) * SAMPLES_PER_FRAME
        val wireTimestamp = FIRST_TIMESTAMP + mediaFrames

        val packet = clock?.let {
            ptpSyncPacket(
                it,
                wireTimestamp,
                first,
            )
        } ?: ntpSyncPacket(mediaFrames, wireTimestamp, first)
        runCatching {
            control.send(DatagramPacket(packet, packet.size, InetSocketAddress(address, receiverControlPort)))
        }.onFailure { if (!closed) Log.w(TAG, "Sync packet failed", it) }
    }

    private fun ptpSyncPacket(clock: MirrorClock, wireTimestamp: Long, first: Boolean): ByteArray {
        val stamp = clock.now()
        val nanoseconds = (stamp ushr 32) * 1_000_000_000L + ((stamp and 0xFFFFFFFFL) * 1_000_000_000L ushr 32)
        val playhead = (wireTimestamp - LATENCY_FRAMES).toInt()
        return java.nio.ByteBuffer.allocate(28)
            .put((if (first) 0x90 else 0x80).toByte())
            .put(0xd7.toByte())
            .putShort(4)
            .putInt(playhead)
            .putLong(nanoseconds)
            .putInt(playhead)
            .putLong(clock.ptpTimelineId())
            .array()
    }

    private fun ntpSyncPacket(mediaFrames: Long, wireTimestamp: Long, first: Boolean): ByteArray {
        var seconds = baseNtpSeconds + mediaFrames / SAMPLE_RATE
        var fraction = baseNtpFraction + mediaFrames % SAMPLE_RATE * (1L shl 32) / SAMPLE_RATE
        if (fraction >= 1L shl 32) {
            fraction -= 1L shl 32
            seconds += 1
        }

        val packet = ByteArray(SYNC_PACKET_BYTES)
        packet[0] = (if (first) 0x90 else 0x80).toByte()
        packet[1] = SYNC_PACKET_TYPE.toByte()
        packet[3] = 0x07
        writeInt(packet, 4, (wireTimestamp - LATENCY_FRAMES).toInt())
        writeInt(packet, 8, seconds.toInt())
        writeInt(packet, 12, fraction.toInt())
        writeInt(packet, 16, wireTimestamp.toInt())

        return packet
    }

    private fun writeInt(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value ushr 24).toByte()
        target[offset + 1] = (value ushr 16).toByte()
        target[offset + 2] = (value ushr 8).toByte()
        target[offset + 3] = value.toByte()
    }

    private fun writeLongLE(target: ByteArray, offset: Int, value: Long) {
        var v = value
        for (i in 0 until 8) {
            target[offset + i] = (v and 0xFF).toByte()
            v = v ushr 8
        }
    }

    override fun close() {
        closed = true
        runCatching { socket.close() }
        runCatching { syncThread.interrupt() }
    }

    companion object {
        private const val TAG = "AirPlay2AudioStream"
        private const val SAMPLE_RATE = 44_100L
        const val SAMPLES_PER_FRAME = 352L
        const val FRAME_BYTES = 352 * 2 * 2 // stereo, 16-bit
        const val RTP_HEADER_BYTES = 12
        const val RESEND_CACHE_SIZE = 2_000

        /**
         * Wire timestamps start at the receiver-buffer latency, like pyatv's. 2 s (pyatv uses 1.5 s): a receiver
         * that runs dry stays silent, and the Fold's sender can stall for about a second. With the Fold's slider
         * setting the loudness, volume changes and pauses wait this long to be heard. 0.5 s went silent for good
         * on a HomePod after a few minutes.
         */
        const val FIRST_TIMESTAMP = SAMPLE_RATE.toLong() * 2

        private const val LATENCY_FRAMES = FIRST_TIMESTAMP
        private const val NTP_UNIX_OFFSET_SECONDS = 2_208_988_800L
        private const val SYNC_INTERVAL_MS = 1_000L
        private const val SYNC_PACKET_BYTES = 20
        private const val SYNC_PACKET_TYPE = 0xD4
        private const val NONCE_TAIL_BYTES = 8
        private const val SEQ_SPACE = 0x10000
    }
}
