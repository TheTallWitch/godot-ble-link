package io.blelink.godot

import java.util.UUID
import java.nio.ByteBuffer

private val service = UUID.fromString("5106015c-e0e5-4a44-9cef-1eb67e904b9e")
private val psk = ByteArray(32) { (it + 1).toByte() } // test fixture only
private fun pair(): Pair<SessionSecurity, SessionSecurity> =
    SessionSecurity(psk, false, service, byteArrayOf(1)) to SessionSecurity(psk, true, service, byteArrayOf(2))
private fun establish(c: SessionSecurity, h: SessionSecurity) {
    val a = c.begin(); val b = h.receiveHello(a); val d = c.receiveHello(b.reply!!)
    check(!h.ready && !c.ready && b.authenticatedInfo == null && d.authenticatedInfo == null)
    val e = h.receiveHello(d.reply!!); check(h.ready && !c.ready)
    check(e.authenticatedInfo!!.contentEquals(byteArrayOf(1)))
    check(c.receiveHello(e.reply!!).authenticatedInfo!!.contentEquals(byteArrayOf(2)))
    check(c.ready && h.ready)
}
private fun reject(block: () -> Unit) { check(runCatching(block).isFailure) }
private fun tamper(a: ByteArray) = a.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

private class SecureEndpoint(val secure: SessionSecurity, val mtu: Int) {
    val frames = ArrayDeque<ByteArray>()
    val received = mutableListOf<ByteArray>()
    val released = mutableListOf<Int>()
    val failures = mutableListOf<String>()
    val scheduler = FakeScheduler()
    var active = true
    var linked = false
    var admit = true
    private val transport = FrameTransport { frames.add(it.copyOf()); true }
    val channel = ReliableChannel(scheduler, { transport }, { mtu }, { active }, { linked },
        ::greet, { if (admit) received.add(it); admit }, { released.add(it) }, ::fail, security = { secure })
    private fun greet(data: ByteArray) {
        val step = try { secure.receiveHello(data) } catch (_: Exception) { return fail("security_auth_failed") }
        step.reply?.let { channel.enqueue(it, true) }
        if (active && step.authenticatedInfo != null) linked = true
    }
    private fun fail(reason: String) { failures.add(reason); active = false; linked = false; channel.reset(); secure.close(); frames.clear() }
}
private fun drain(c: SecureEndpoint, h: SecureEndpoint) {
    var count = 0
    while (c.frames.isNotEmpty() || h.frames.isNotEmpty()) {
        check(++count < 200000)
        if (c.frames.isNotEmpty()) { val f = c.frames.removeFirst(); check(f.size <= FrameCodec.frameLimit(c.mtu)); h.channel.receive(f); c.channel.completeFrame(0) }
        if (h.frames.isNotEmpty()) { val f = h.frames.removeFirst(); check(f.size <= FrameCodec.frameLimit(h.mtu)); c.channel.receive(f); h.channel.completeFrame(0) }
    }
}
private fun endpoints(mtu: Int = 23): Pair<SecureEndpoint, SecureEndpoint> {
    val (c,h) = pair(); val ce = SecureEndpoint(c, mtu); val he = SecureEndpoint(h, mtu)
    ce.channel.enqueue(c.begin(), true); drain(ce, he)
    check(ce.linked && he.linked && ce.failures.isEmpty() && he.failures.isEmpty())
    return ce to he
}
fun securityTests() {
    var passed = 0
    fun test(name: String, block: () -> Unit) { block(); passed++; println("PASS security: $name") }
    test("RFC 5869 SHA-256 extract and first expand block") {
        val prk = SessionSecurity.extract(hex("000102030405060708090a0b0c"), ByteArray(22) { 0x0b })
        check(prk.contentEquals(hex("077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5")))
        check(SessionSecurity.expand(prk, hex("f0f1f2f3f4f5f6f7f8f9")).contentEquals(hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf")))
    }
    test("mutual authentication and role-specific info") { val (c,h) = pair(); establish(c,h) }
    test("invalid key length") { reject { SessionSecurity(ByteArray(6), false, service, ByteArray(0)) } }
    test("wrong key fails host proof") {
        val (c,_) = pair(); val h = SessionSecurity(ByteArray(32), true, service, byteArrayOf(2))
        reject { c.receiveHello(h.receiveHello(c.begin()).reply!!) }; check(!c.ready && !h.ready)
    }
    test("service UUID bound to transcript") {
        val (c,_) = pair(); val h = SessionSecurity(psk, true, UUID.randomUUID(), byteArrayOf(2))
        reject { c.receiveHello(h.receiveHello(c.begin()).reply!!) }
    }
    test("modified client metadata fails proof") {
        val (c,h) = pair(); reject { c.receiveHello(h.receiveHello(tamper(c.begin())).reply!!) }
    }
    test("modified client proof never authenticates host") {
        val (c,h) = pair(); val a = h.receiveHello(c.begin()).reply!!; val b = c.receiveHello(a).reply!!
        reject { h.receiveHello(tamper(b)) }; check(!h.ready && !c.ready)
    }
    test("modified final confirmation never authenticates client") {
        val (c,h) = pair(); val a = h.receiveHello(c.begin()).reply!!; val b = c.receiveHello(a).reply!!
        reject { c.receiveHello(tamper(h.receiveHello(b).reply!!)) }; check(!c.ready)
    }
    test("no plaintext or encryption before proof") {
        val (c,h) = pair(); reject { c.seal(byteArrayOf(1)) }; reject { h.open(ByteArray(24)) }
        reject { h.receiveHello(byteArrayOf(1,2)) }; check(!h.ready)
    }
    test("old open greeting never authenticates secure mode") { val (c,h) = pair(); reject { h.receiveHello(ByteArray(22)) }; c.begin(); reject { c.receiveHello(ByteArray(22)) } }
    test("bidirectional data, empty data, counters, and direction separation") {
        val (c,h) = pair(); establish(c,h); val a = c.seal(byteArrayOf(9)); val b = h.seal(byteArrayOf(9))
        check(!a.contentEquals(b)); reject { c.open(a) }; check(c.open(b).contentEquals(byteArrayOf(9)))
        check(h.open(a).contentEquals(byteArrayOf(9))); val empty = c.seal(ByteArray(0)); check(ByteBuffer.wrap(empty).long == 1L && h.open(empty).isEmpty())
    }
    test("tampered ciphertext or tag never delivered") {
        val (c,h) = pair(); establish(c,h); val a = c.seal(byteArrayOf(1,2)); reject { h.open(tamper(a)) }; check(h.open(a).contentEquals(byteArrayOf(1,2)))
    }
    test("duplicate, skipped, and modified counter rejected") {
        val (c,h) = pair(); establish(c,h); val a = c.seal(byteArrayOf(1)); val b = c.seal(byteArrayOf(2))
        reject { h.open(b) }; reject { h.open(a.copyOf().apply { this[7] = 1 }) }; h.open(a); reject { h.open(a) }; h.open(b)
    }
    test("fresh sessions reject recorded ciphertext and client proof") {
        val (c,h) = pair(); val oldProof = c.receiveHello(h.receiveHello(c.begin()).reply!!).reply!!; c.receiveHello(h.receiveHello(oldProof).reply!!)
        val old = c.seal(byteArrayOf(1)); val (c2,h2) = pair(); h2.receiveHello(c2.begin()); reject { h2.receiveHello(oldProof) }
        val (c3,h3) = pair(); establish(c3,h3); reject { h3.open(old) }
    }
    test("authenticated ACK binds direction, sequence, and message counter") {
        val (c,h) = pair(); establish(c,h); val a = h.ack(17, 0)
        check(a.size == 17 && c.verifyAck(a,0) && !h.verifyAck(a,0) && !c.verifyAck(a,1))
        check(!c.verifyAck(FrameCodec.ack(17),0) && !c.verifyAck(tamper(a),0) && !c.verifyAck(a.copyOf().apply { this[4] = 18 },0))
        val (c2,h2) = pair(); establish(c2,h2); check(!c2.verifyAck(a,0))
    }
    test("close invalidates all operations") { val (c,h) = pair(); establish(c,h); c.close(); check(!c.ready && !c.verifyAck(h.ack(0,0),0)); reject { c.seal(ByteArray(0)) } }
    test("real reliable channels handshake and exchange encrypted messages at MTU 23") {
        val (c,h) = endpoints(); val a = ByteArray(1024) { it.toByte() }; val b = ByteArray(257) { (it * 3).toByte() }
        c.channel.enqueue(a); h.channel.enqueue(b); drain(c,h)
        check(h.received.single().contentEquals(a) && c.received.single().contentEquals(b)); check(c.released == listOf(a.size) && h.released == listOf(b.size))
        check(c.scheduler.pendingCount == 0 && h.scheduler.pendingCount == 0 && c.failures.isEmpty() && h.failures.isEmpty())
    }
    test("real channels reject forged unauthenticated ACK") {
        val (c,h) = endpoints(185); c.channel.enqueue(byteArrayOf(5)); val f = c.frames.removeFirst(); c.channel.completeFrame(0)
        c.channel.receive(FrameCodec.ack(FrameCodec.sequence(f))); check(c.released.isEmpty() && c.failures == listOf("bad_ack")); h.secure.close()
    }
    test("real channels reject tampered encrypted payload without ACK") {
        val (c,h) = endpoints(185); c.channel.enqueue(byteArrayOf(5)); h.channel.receive(tamper(c.frames.removeFirst())); check(h.received.isEmpty() && h.frames.isEmpty() && h.failures == listOf("security_invalid_message"))
    }
    test("real channels preserve maximum payload and backpressure") {
        val (c,h) = endpoints(517); val data = ByteArray(MAX_MESSAGE) { (it % 251).toByte() }; c.channel.enqueue(data); drain(c,h)
        check(h.received.single().contentEquals(data) && c.released == listOf(MAX_MESSAGE)); h.admit = false; c.channel.enqueue(byteArrayOf(5)); drain(c,h)
        check(h.received.size == 1 && h.failures == listOf("event_queue_full") && c.released == listOf(MAX_MESSAGE))
    }
    test("secure assembler rejects mixed fragment kinds") {
        val e = FrameCodec.Encoder(); val d = MessageAssembler(); val h = e.cursor(ByteArray(33), true, true)
        d.accept(h.next(23), true); val data = e.cursor(byteArrayOf(5), false, true); reject { d.accept(data.next(23), true) }
    }
    test("wrong keys fail through real channels without delivery or downgrade") {
        val c = SecureEndpoint(SessionSecurity(psk, false, service, ByteArray(0)), 23)
        val h = SecureEndpoint(SessionSecurity(ByteArray(32) { 0x55 }, true, service, ByteArray(0)), 23)
        c.channel.enqueue(c.secure.begin(), true); drain(c,h)
        check(!c.linked && !h.linked && c.failures == listOf("security_auth_failed"))
        check(c.received.isEmpty() && h.received.isEmpty() && c.released.isEmpty() && h.released.isEmpty())
        h.secure.close(); h.channel.reset()
    }
    test("secure channel rejects actual open hello before authentication") {
        val h = SecureEndpoint(SessionSecurity(psk, true, service, ByteArray(0)), 23)
        FrameCodec.Encoder().frames(ByteArray(22), true, 23).forEach(h.channel::receive)
        check(!h.linked && h.failures == listOf("security_auth_failed") && h.frames.isEmpty())
    }
    test("host data queued before confirmation completes cannot overtake confirmation") {
        val (cs,hs) = pair(); val c = SecureEndpoint(cs, 23); val h = SecureEndpoint(hs, 23)
        c.channel.enqueue(cs.begin(), true)
        var count = 0
        while (!h.linked) {
            check(++count < 100)
            if (c.frames.isNotEmpty()) { h.channel.receive(c.frames.removeFirst()); c.channel.completeFrame(0) }
            if (!h.linked && h.frames.isNotEmpty()) { c.channel.receive(h.frames.removeFirst()); h.channel.completeFrame(0) }
        }
        check(!c.linked)
        h.channel.enqueue(byteArrayOf(42)); drain(c,h)
        check(c.linked && c.received.single().contentEquals(byteArrayOf(42)) && h.released == listOf(1))
        check(c.failures.isEmpty() && h.failures.isEmpty())
    }
    test("authenticated ACK replay cannot release a second reservation") {
        val (c,h) = endpoints(185); c.channel.enqueue(byteArrayOf(9))
        h.channel.receive(c.frames.removeFirst()); c.channel.completeFrame(0)
        val ack = h.frames.removeFirst(); h.channel.completeFrame(0)
        c.channel.receive(ack); check(c.released == listOf(1))
        c.channel.receive(ack); check(c.released == listOf(1) && c.failures == listOf("unexpected_ack"))
    }
    test("deterministic malformed frame corpus never escapes protocol validation") {
        val random = java.util.Random(917L)
        repeat(2048) {
            val frame = ByteArray(random.nextInt(530)).also(random::nextBytes)
            val d = MessageAssembler()
            try { d.accept(frame, it % 2 == 0) } catch (_: IllegalArgumentException) { }
        }
    }
    println("$passed security tests passed")
}
