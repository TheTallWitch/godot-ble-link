package io.blelink.godot

/** Platform-independent V2 reliability state machine. All methods run on one owner thread.
 * The session owns admission budgets; this channel releases a reservation only on a valid ACK.
 * The failure callback must synchronously terminate/reset the owning session. */
internal class ReliableChannel(private val scheduler: Scheduler,
    private val transport: () -> FrameTransport?, private val mtu: () -> Int,
    private val active: () -> Boolean, private val linked: () -> Boolean,
    private val onGreeting: (ByteArray) -> Unit, private val onMessage: (ByteArray) -> Boolean,
    private val onRelease: (Int) -> Unit, private val onFailure: (String) -> Unit,
    private val guard: (() -> Unit) -> Unit = { it() },
    private val security: () -> SessionSecurity? = { null }) {
    private val outbox = GattOperationQueue()
    private val encoder = FrameCodec.Encoder()
    private data class PendingMessage(val cursor: FrameCodec.Encoder.Cursor, val releaseBytes: Int, val counter: Long)
    private val messages = ArrayDeque<PendingMessage>()
    private val decoder = MessageAssembler()
    private var generation = 0L
    private var sendAttempts = 0
    private var sendTimeout: Runnable? = null
    private var sendRetry: Runnable? = null
    private data class PendingAck(val bytes: Int, val counter: Long, var timeout: Runnable? = null)
    private val pendingAcks = HashMap<Int, PendingAck>()
    private var assemblyTimeout: Runnable? = null

    fun reset() {
        generation++
        outbox.reset(); messages.clear(); encoder.reset(); decoder.reset(); sendAttempts = 0
        sendRetry?.let(scheduler::cancel); sendRetry = null
        pendingAcks.values.forEach { it.timeout?.let(scheduler::cancel) }; pendingAcks.clear()
        sendTimeout?.let(scheduler::cancel); sendTimeout = null
        assemblyTimeout?.let(scheduler::cancel); assemblyTimeout = null
    }
    fun enqueue(message: ByteArray, hello: Boolean = false) {
        if (!active()) return
        // Session admission accounts for queued payloads until ACK. The channel retains
        // at most one encoded data frame, regardless of message size or MTU.
        val secure = security()
        val payload = try { if (!hello && secure != null) secure.seal(message) else message }
            catch (_: java.security.GeneralSecurityException) { return onFailure("security_crypto_error") }
            catch (_: IllegalArgumentException) { return onFailure("security_protocol_error") }
        messages.add(PendingMessage(encoder.cursor(payload, hello, secure != null), if (hello) -1 else message.size, if (secure != null && !hello) java.nio.ByteBuffer.wrap(payload).long else -1))
        pump()
    }
    private fun timer(delayMs: Long, action: () -> Unit): Runnable {
        val current = generation
        return Runnable { if (current == generation && active()) guard(action) }.also { scheduler.schedule(it, delayMs) }
    }
    private fun pump() {
        if (sendRetry != null || !active() || outbox.inFlight) return
        if (outbox.head() == null) {
            val pending = messages.firstOrNull() ?: return
            val data = try { pending.cursor.next(mtu()) } catch (_: IllegalArgumentException) { return onFailure("security_sequence_exhausted") }
            val last = pending.cursor.done
            outbox.append(GattOperationQueue.Frame(data, if (last) pending.releaseBytes else -1, pending.counter))
            if (last) messages.removeFirst()
        }
        val frame = outbox.head() ?: return
        val link = transport() ?: return onFailure("transport_unavailable")
        // A rejected frame is retried byte-for-byte. If the MTU shrank meanwhile,
        // fail closed instead of silently changing its already assigned sequence.
        if (frame.data.size > FrameCodec.frameLimit(mtu())) return onFailure("mtu_changed_during_retry")
        if (link.submit(frame.data)) {
            outbox.submitted()
            if (frame.releaseBytes >= 0) pendingAcks[FrameCodec.sequence(frame.data)] = PendingAck(frame.releaseBytes, frame.counter)
            sendTimeout = timer(FRAME_TIMEOUT_MS) { if (outbox.inFlight) onFailure("send_timeout") }
        } else if (++sendAttempts >= MAX_SEND_ATTEMPTS) onFailure("send_rejected")
        else sendRetry = timer(25L * sendAttempts) { sendRetry = null; pump() }
    }
    fun completeFrame(status: Int) {
        if (!active() || !outbox.inFlight) return
        sendTimeout?.let(scheduler::cancel); sendTimeout = null
        if (status != 0) return onFailure("send_failed_$status")
        val frame = outbox.complete() ?: return onFailure("send_state_error")
        if (frame.releaseBytes >= 0) {
            val id = FrameCodec.sequence(frame.data)
            pendingAcks[id]?.let { pending ->
                pending.timeout = timer(ACK_TIMEOUT_MS) { if (id in pendingAcks) onFailure("ack_timeout") }
            }
        }
        sendAttempts = 0
        pump()
    }
    fun receive(frame: ByteArray) {
        if (!active()) return
        val secure = security()
        if (frame.firstOrNull() == FrameCodec.ACK) {
            if (!linked()) return onFailure("bad_ack")
            if (frame.size != (if (secure != null) FrameCodec.HEADER + SessionSecurity.ACK_TAG else FrameCodec.HEADER)) return onFailure("bad_ack")
            val id = FrameCodec.sequence(frame)
            val pending = pendingAcks[id] ?: return onFailure("unexpected_ack")
            if (secure != null) {
                val valid = try { secure.verifyAck(frame, pending.counter) } catch (_: java.security.GeneralSecurityException) { false }
                if (!valid) return onFailure("security_bad_ack")
            }
            pendingAcks.remove(id)
            pending.timeout?.let(scheduler::cancel)
            onRelease(pending.bytes)
            return
        }
        val message = try { decoder.accept(frame, secure != null) } catch (_: IllegalArgumentException) { return onFailure("protocol_error") }
        assemblyTimeout?.let(scheduler::cancel); assemblyTimeout = null
        if (decoder.partial) assemblyTimeout = timer(ASSEMBLY_TIMEOUT_MS) { if (decoder.partial) onFailure("assembly_timeout") }
        if (message == null) return
        if (message.hello) onGreeting(message.data)
        else if (linked()) {
            val payload = try { secure?.open(message.data) ?: message.data }
                catch (_: java.security.GeneralSecurityException) { return onFailure("security_invalid_message") }
                catch (_: IllegalArgumentException) { return onFailure("security_invalid_message") }
            if (!onMessage(payload)) return onFailure("event_queue_full")
            if (!active()) return
            val ack = try { secure?.ack(message.id, java.nio.ByteBuffer.wrap(message.data).long) ?: FrameCodec.ack(message.id) }
                catch (_: java.security.GeneralSecurityException) { return onFailure("security_crypto_error") }
            if (!outbox.prioritizeAck(message.id, preserveHead = sendRetry != null, frame = ack)) return onFailure("ack_queue_full")
            pump()
        } else onFailure("unexpected_data")
    }
}
