package io.blelink.godot

internal class FakeScheduler : Scheduler {
    private data class Job(val time: Long, val task: Runnable)
    private val jobs = mutableListOf<Job>()
    private var now = 0L
    private val canceled = mutableListOf<Runnable>()
    var retainCanceled = false
    val pendingCount get() = jobs.size
    fun fireCanceled() { val tasks = canceled.toList(); canceled.clear(); tasks.forEach { it.run() } }
    override fun schedule(task: Runnable, delayMs: Long) { jobs.add(Job(now + delayMs, task)) }
    override fun cancel(task: Runnable) { if (jobs.removeAll { it.task === task } && retainCanceled) canceled.add(task) }
    fun advance(ms: Long) {
        val end = now + ms
        while (true) {
            val job = jobs.filter { it.time <= end }.minByOrNull { it.time } ?: break
            jobs.remove(job); now = job.time; job.task.run()
        }
        now = end
    }
}
internal class Harness {
    val scheduler = FakeScheduler()
    val frames = mutableListOf<ByteArray>()
    val failures = mutableListOf<String>()
    val received = mutableListOf<ByteArray>()
    val released = mutableListOf<Int>()
    val greetings = mutableListOf<ByteArray>()
    var accept = true
    var mtu = 23
    var available = true
    val attemptedFrames = mutableListOf<ByteArray>()
    var attempts = 0
    var active = true
    var linked = true
    var admit = true
    private val transport = FrameTransport { attempts++; attemptedFrames.add(it.copyOf()); if (accept) frames.add(it.copyOf()); accept }
    val channel: ReliableChannel = ReliableChannel(scheduler, { if (available) transport else null }, { mtu }, { active }, { linked },
        { greetings.add(it) }, { if (admit) received.add(it); admit }, { released.add(it) }, ::fail)
    private fun fail(reason: String) { failures.add(reason); channel.reset() }
    val remote = FrameCodec.Encoder()
    fun greet() { remote.frames(byteArrayOf(7), true, 23).forEach(channel::receive) }
    fun send(payload: ByteArray) = channel.enqueue(payload)
    fun ackLast() = channel.receive(FrameCodec.ack(FrameCodec.sequence(frames.last())))
    fun complete() = channel.completeFrame(0)
}
fun architectureTests() {
    var passed = 0
    fun test(name: String, block: () -> Unit) { block(); passed++; println("PASS $name") }
    test("state machine legal host lifecycle") {
        val s = SessionState(); s.begin(); s.connecting(); s.transportReady(ROLE_HOST); s.connected()
        check(s.linked && s.role == ROLE_HOST); s.reset(); check(!s.running && s.role == ROLE_NONE)
    }
    test("state machine retry returns to searching") {
        val s = SessionState(); s.begin(); s.connecting(); s.transportReady(ROLE_CLIENT); s.retry(); s.connecting(); s.retry(); s.searching()
        check(s.snapshot.phase == SessionState.Phase.SEARCHING && s.role == ROLE_NONE)
    }
    test("state machine rejects illegal transition") {
        val s = SessionState(); check(runCatching { s.connected() }.exceptionOrNull() is IllegalStateException)
        s.begin(); check(runCatching { s.transportReady(ROLE_HOST) }.isFailure)
    }
    test("operation queue never preempts in-flight frame; ACK FIFO") {
        val q = GattOperationQueue(); val f = byteArrayOf(3,0,0,0,0)
        q.append(GattOperationQueue.Frame(f)); q.append(GattOperationQueue.Frame(f)); q.submitted()
        check(q.head() == null); check(q.prioritizeAck(5)); check(q.prioritizeAck(6))
        check(q.complete()!!.data === f); check(FrameCodec.sequence(q.head()!!.data) == 5)
        q.submitted(); q.complete(); check(FrameCodec.sequence(q.head()!!.data) == 6)
    }
    test("ACK queue capped and reset clears queue") {
        val q = GattOperationQueue(); repeat(MAX_QUEUED_MESSAGES) { check(q.prioritizeAck(it)) }
        check(!q.prioritizeAck(999)); q.reset(); check(q.head() == null && q.prioritizeAck(1))
    }
    test("single in-flight fragment, release only after ACK") {
        val h = Harness(); h.send(ByteArray(40)); check(h.frames.size == 1)
        h.complete(); check(h.frames.size == 2); h.complete(); check(h.frames.size == 3); h.complete()
        check(h.released.isEmpty()); h.ackLast(); check(h.released == listOf(40)); h.scheduler.advance(30000); check(h.failures.isEmpty())
    }
    test("ACK arriving before ATT completion accepted once") {
        val h = Harness(); h.send(byteArrayOf(8)); h.ackLast(); h.complete(); h.scheduler.advance(30000)
        check(h.released == listOf(1) && h.failures.isEmpty()); h.ackLast(); check(h.failures == listOf("unexpected_ack"))
    }
    test("submission rejection retries exact frame") {
        val h = Harness(); h.accept = false; h.send(byteArrayOf(4)); check(h.attempts == 1)
        h.accept = true; h.scheduler.advance(25); check(h.attempts == 2 && h.frames.size == 1); h.complete(); h.ackLast(); check(h.released == listOf(1))
    }
    test("submission retry exhausted after eight attempts") {
        val h = Harness(); h.accept = false; h.send(byteArrayOf(4)); h.scheduler.advance(10000)
        check(h.attempts == 8 && h.failures == listOf("send_rejected"))
    }
    test("asynchronous GATT failure not retried") {
        val h = Harness(); h.send(byteArrayOf(4)); h.channel.completeFrame(133); h.scheduler.advance(30000)
        check(h.attempts == 1 && h.failures == listOf("send_failed_133") && h.released.isEmpty())
    }
    test("missing completion times out") {
        val h = Harness(); h.send(byteArrayOf(4)); h.scheduler.advance(FRAME_TIMEOUT_MS - 1); check(h.failures.isEmpty())
        h.scheduler.advance(1); check(h.failures == listOf("send_timeout"))
    }
    test("missing ACK times out after frame completion") {
        val h = Harness(); h.send(byteArrayOf(4)); h.complete(); h.scheduler.advance(ACK_TIMEOUT_MS - 1); check(h.failures.isEmpty())
        h.scheduler.advance(1); check(h.failures == listOf("ack_timeout"))
    }
    test("incoming message admitted before ACK") {
        val h = Harness(); h.greet(); val data = ByteArray(40) { it.toByte() }; h.remote.frames(data, false, 23).forEach(h.channel::receive)
        check(h.greetings.size == 1 && h.received.single().contentEquals(data)); check(h.frames.single()[0] == FrameCodec.ACK)
    }
    test("rejected incoming message not acknowledged") {
        val h = Harness(); h.greet(); h.admit = false; h.remote.frames(byteArrayOf(4), false, 23).forEach(h.channel::receive)
        check(h.received.isEmpty() && h.frames.isEmpty())
    }
    test("partial assembly deadline") {
        val h = Harness(); h.greet(); h.channel.receive(h.remote.frames(ByteArray(40), false, 23).first()); h.scheduler.advance(ASSEMBLY_TIMEOUT_MS)
        check(h.failures == listOf("assembly_timeout"))
    }
    test("reset cancels timers and clears pending ACKs") {
        val h = Harness(); h.send(byteArrayOf(4)); h.complete(); h.channel.reset(); h.scheduler.advance(30000); check(h.failures.isEmpty())
        h.ackLast(); check(h.failures == listOf("unexpected_ack"))
    }
    test("inactive epoch ignores callbacks and timeout") {
        val h = Harness(); h.send(byteArrayOf(4)); h.active = false; h.complete(); h.ackLast(); h.scheduler.advance(30000)
        check(h.failures.isEmpty() && h.released.isEmpty())
    }
    test("malformed ACK fails closed") {
        val h = Harness(); h.channel.receive(byteArrayOf(FrameCodec.ACK)); check(h.failures == listOf("bad_ack"))
    }
    println("$passed architecture tests passed")
}
