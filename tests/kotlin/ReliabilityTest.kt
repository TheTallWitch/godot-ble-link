package io.blelink.godot

/** Deterministic fault injection; no sleeps, SDK, external dependency or radio claims. */
fun reliabilityTests() {
    var passed = 0
    fun test(name: String, block: () -> Unit) { block(); passed++; println("PASS $name") }
    test("incremental cursor preserves V2 bytes and sequence") {
        val payload = ByteArray(103) { it.toByte() }
        val expected = FrameCodec.Encoder().frames(payload, false, 23)
        val e = FrameCodec.Encoder(); val cursor = e.cursor(payload, false)
        val frames = mutableListOf<ByteArray>()
        while (!cursor.done) frames.add(cursor.next(23))
        check(frames.size == 7 && frames.zip(expected).all { (a,b) -> a.contentEquals(b) })
        check(frames[0].contentEquals(byteArrayOf(3,0,0,0,0) + payload.copyOfRange(0,15)))
        check(frames.last()[0] == FrameCodec.DATA_END && FrameCodec.sequence(frames.last()) == 6)
    }
    test("empty cursor allocates exactly one final frame") {
        val cursor = FrameCodec.Encoder().cursor(ByteArray(0), false)
        check(cursor.next(23).contentEquals(byteArrayOf(FrameCodec.DATA_END,0,0,0,0)))
        check(cursor.done && runCatching { cursor.next(23) }.isFailure)
    }
    test("queued payload adapts to shrinking and growing MTU") {
        val h = Harness(); h.mtu = 185; h.channel.enqueue(ByteArray(0), true); h.complete()
        val payload = ByteArray(1000) { (it % 251).toByte() }; h.send(payload)
        val d = FrameCodec.Decoder(); check(d.accept(h.frames[0])!!.hello)
        var index = 1; var result: FrameCodec.Message? = null
        while (index < h.frames.size) {
            result = d.accept(h.frames[index]); h.mtu = if (index % 2 == 0) 517 else 23
            h.complete(); index++
        }
        check(result!!.data.contentEquals(payload)); check(h.frames[2].size <= 20)
        h.ackLast(); check(h.released == listOf(payload.size) && h.failures.isEmpty())
    }
    test("ACK cannot change identity of a rejected frame under retry") {
        val h = Harness(); h.greet(); h.accept = false; h.send(byteArrayOf(9))
        h.remote.frames(byteArrayOf(5), false, 23).forEach(h.channel::receive)
        h.accept = true; h.scheduler.advance(25)
        check(h.attemptedFrames[0].contentEquals(h.attemptedFrames[1]))
        check(h.frames[0][0] == FrameCodec.DATA_END); h.complete()
        check(h.frames[1][0] == FrameCodec.ACK); h.complete()
        h.channel.receive(FrameCodec.ack(0)); check(h.released == listOf(1) && h.failures.isEmpty())
    }
    test("MTU shrink during rejected frame retry fails safely") {
        val h = Harness(); h.mtu = 185; h.accept = false; h.send(ByteArray(100)); h.mtu = 23
        h.accept = true; h.scheduler.advance(25)
        check(h.failures == listOf("mtu_changed_during_retry") && h.attempts == 1)
    }
    test("missing active transport fails rather than hanging") {
        val h = Harness(); h.available = false; h.send(byteArrayOf(5))
        check(h.failures == listOf("transport_unavailable") && h.scheduler.pendingCount == 0)
    }
    test("rejected admission terminates immediately with no ACK") {
        val h = Harness(); h.greet(); h.admit = false
        h.remote.frames(byteArrayOf(1), false, 23).forEach(h.channel::receive)
        check(h.frames.isEmpty() && h.failures == listOf("event_queue_full"))
    }
    test("reset invalidates even canceled old timer invocations") {
        val h = Harness(); h.scheduler.retainCanceled = true; h.send(byteArrayOf(1)); h.channel.reset()
        h.send(byteArrayOf(2)); h.scheduler.fireCanceled()
        check(h.failures.isEmpty() && h.frames.size == 2)
        h.complete(); h.ackLast(); check(h.released == listOf(1) && h.scheduler.pendingCount == 0)
    }
    test("event queue count overflow preserves admitted FIFO and terminal slots") {
        val q = SessionEventQueue()
        repeat(MAX_EVENTS - 2) { check(q.offer(mapOf("type" to "message", "id" to it))) }
        check(!q.offer(mapOf("type" to "message", "id" to 999)))
        check(q.offer(mapOf("type" to "disconnected"), terminal = true))
        check(q.offer(mapOf("type" to "state"), terminal = true))
        check(!q.offer(mapOf("type" to "state"), terminal = true))
        repeat(MAX_EVENTS - 2) { check(q.poll()!!["id"] == it) }
        check(q.poll()!!["type"] == "disconnected" && q.poll()!!["type"] == "state" && q.poll() == null)
    }
    test("event queue byte budget includes greeting info and recovers on poll") {
        val q = SessionEventQueue(); val payload = ByteArray(MAX_MESSAGE)
        check(q.offer(mapOf("data" to payload))); check(q.offer(mapOf("data" to payload)))
        check(!q.offer(mapOf("info" to byteArrayOf(1))))
        check(q.offer(mapOf("type" to "error"), true)); check(q.poll()!!["data"] === payload)
        check(q.offer(mapOf("info" to byteArrayOf(1)))); q.clear(); check(q.poll() == null)
        check(q.offer(mapOf("data" to payload)))
    }
    test("bidirectional stress with interleaved data and ACK frames") {
        val a = Harness(); val b = Harness(); a.mtu = 23; b.mtu = 64
        var ai = 0; var bi = 0
        fun drain() {
            var steps = 0
            while (ai < a.frames.size || bi < b.frames.size) {
                check(++steps < 100000)
                if (ai < a.frames.size) { b.channel.receive(a.frames[ai++]); a.complete() }
                if (bi < b.frames.size) { a.channel.receive(b.frames[bi++]); b.complete() }
            }
        }
        a.channel.enqueue(byteArrayOf(1), true); b.channel.enqueue(byteArrayOf(2), true); drain()
        val fromA = List(128) { n -> ByteArray(n * 3) { (n + it).toByte() } }
        val fromB = List(128) { n -> ByteArray(n * 5) { (n - it).toByte() } }
        fromA.forEach(a::send); fromB.forEach(b::send); drain()
        check(b.received.size == 128 && a.received.size == 128)
        check(b.received.zip(fromA).all { (x,y) -> x.contentEquals(y) })
        check(a.received.zip(fromB).all { (x,y) -> x.contentEquals(y) })
        check(a.released == fromA.map { it.size } && b.released == fromB.map { it.size })
        a.scheduler.advance(30000); b.scheduler.advance(30000)
        check(a.failures.isEmpty() && b.failures.isEmpty())
        check(a.scheduler.pendingCount == 0 && b.scheduler.pendingCount == 0)
    }
    test("one MiB transfer at default MTU through actual channel") {
        val h = Harness(); h.channel.enqueue(ByteArray(0), true); h.complete()
        val data = ByteArray(MAX_MESSAGE) { (it % 239).toByte() }; h.send(data)
        val d = FrameCodec.Decoder(); d.accept(h.frames.first()); var i = 1; var result: FrameCodec.Message? = null
        while (i < h.frames.size) { result = d.accept(h.frames[i++]); h.complete() }
        check(result!!.data.contentEquals(data)); check(i - 1 == (MAX_MESSAGE + 14) / 15)
        h.ackLast(); check(h.released == listOf(MAX_MESSAGE) && h.scheduler.pendingCount == 0)
    }
    test("100 interrupted sessions reset sequence and timers") {
        val h = Harness()
        repeat(100) {
            h.channel.enqueue(byteArrayOf(1), true); check(FrameCodec.sequence(h.frames.last()) == 0)
            h.complete(); h.send(ByteArray(50)); h.channel.reset(); check(h.scheduler.pendingCount == 0)
        }
        h.scheduler.advance(30000); check(h.failures.isEmpty() && h.released.isEmpty())
    }
    println("$passed focused reliability tests passed")
}
