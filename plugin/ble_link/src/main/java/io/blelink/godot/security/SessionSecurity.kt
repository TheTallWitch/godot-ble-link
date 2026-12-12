package io.blelink.godot

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** PSK-only authenticated session. No passwords, no implicit downgrade, no forward secrecy.
 * Owner-thread confined. Caller must close on any error. */
internal class SessionSecurity(key: ByteArray, private val host: Boolean, service: UUID,
    info: ByteArray, random: SecureRandom = SecureRandom()) {
    companion object {
        const val KEY_SIZE = 32
        const val HELLO_LIMIT = 87
        const val OVERHEAD = 24 // 64-bit counter + 128-bit GCM tag
        const val ACK_TAG = 12 // fits default ATT MTU: 5 + 12
        private val DOMAIN = "Godot-BLE-Link/PSK/1".toByteArray(Charsets.US_ASCII)
        private fun mac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256")); doFinal(data)
        }
        internal fun extract(salt: ByteArray, key: ByteArray) = mac(salt, key)
        internal fun expand(prk: ByteArray, info: ByteArray) = mac(prk, info + byteArrayOf(1))
        private fun label(s: String) = DOMAIN + byteArrayOf(0) + s.toByteArray(Charsets.US_ASCII)
        private fun same(a: ByteArray, b: ByteArray) = MessageDigest.isEqual(a, b)
    }
    private enum class Phase { NEW, WAIT_CLIENT, WAIT_HOST, WAIT_PROOF, WAIT_CONFIRM, READY, CLOSED }
    private var phase = if (host) Phase.WAIT_CLIENT else Phase.NEW
    private val secret = key.copyOf().also { require(it.size == KEY_SIZE) }
    private val localInfo = info.copyOf().also { require(it.size <= FrameCodec.MAX_INFO) }
    private val nonce = ByteArray(32).also(random::nextBytes)
    private val context = DOMAIN + ByteBuffer.allocate(16).putLong(service.mostSignificantBits).putLong(service.leastSignificantBits).array()
    private var peerInfo = ByteArray(0)
    private var clientHello = ByteArray(0)
    private var transcript = ByteArray(0)
    private var proofKey = ByteArray(0)
    private var sendKey = ByteArray(0)
    private var receiveKey = ByteArray(0)
    private var sendAckKey = ByteArray(0)
    private var receiveAckKey = ByteArray(0)
    private var txCounter = 0L
    private var rxCounter = 0L
    val ready get() = phase == Phase.READY
    data class Step(val reply: ByteArray? = null, val authenticatedInfo: ByteArray? = null)

    fun begin(): ByteArray {
        require(phase == Phase.NEW)
        clientHello = byteArrayOf(1) + nonce + localInfo
        phase = Phase.WAIT_HOST
        return clientHello.copyOf()
    }
    private fun derive(client: ByteArray, server: ByteArray) {
        transcript = context + byteArrayOf(client.size.toByte()) + client + byteArrayOf(server.size.toByte()) + server
        val salt = MessageDigest.getInstance("SHA-256").digest(transcript)
        val prk = extract(salt, secret)
        try {
            proofKey = expand(prk, label("proof"))
            sendKey = expand(prk, label(if (host) "host-data" else "client-data"))
            receiveKey = expand(prk, label(if (host) "client-data" else "host-data"))
            sendAckKey = expand(prk, label(if (host) "host-ack" else "client-ack"))
            receiveAckKey = expand(prk, label(if (host) "client-ack" else "host-ack"))
        } finally { prk.fill(0); secret.fill(0) }
    }
    private fun proof(name: String) = mac(proofKey, label(name) + transcript)
    private fun finish(): ByteArray {
        proofKey.fill(0); phase = Phase.READY
        return peerInfo.copyOf()
    }
    fun receiveHello(message: ByteArray): Step = when (phase) {
        Phase.WAIT_CLIENT -> {
            require(message.size in 33..55 && message[0] == 1.toByte())
            peerInfo = message.copyOfRange(33, message.size)
            val server = byteArrayOf(2) + nonce + localInfo
            derive(message, server)
            phase = Phase.WAIT_PROOF
            Step(server + proof("host-proof"))
        }
        Phase.WAIT_HOST -> {
            require(message.size in 65..87 && message[0] == 2.toByte())
            val server = message.copyOfRange(0, message.size - 32)
            peerInfo = server.copyOfRange(33, server.size)
            derive(clientHello, server)
            require(same(proof("host-proof"), message.copyOfRange(server.size, message.size)))
            phase = Phase.WAIT_CONFIRM
            Step(byteArrayOf(3) + proof("client-proof"))
        }
        Phase.WAIT_PROOF -> {
            require(message.size == 33 && message[0] == 3.toByte() && same(proof("client-proof"), message.copyOfRange(1, 33)))
            val confirm = byteArrayOf(4) + proof("host-confirm")
            Step(confirm, finish())
        }
        Phase.WAIT_CONFIRM -> {
            require(message.size == 33 && message[0] == 4.toByte() && same(proof("host-confirm"), message.copyOfRange(1, 33)))
            Step(authenticatedInfo = finish())
        }
        else -> throw IllegalArgumentException("unexpected handshake")
    }
    private fun crypt(mode: Int, key: ByteArray, counter: Long, input: ByteArray): ByteArray {
        val iv = ByteBuffer.allocate(12).putInt(0).putLong(counter).array()
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            updateAAD(label("data")); doFinal(input)
        }
    }
    fun seal(data: ByteArray): ByteArray {
        require(ready && txCounter < Long.MAX_VALUE && data.size <= MAX_MESSAGE)
        val counter = txCounter
        val result = ByteBuffer.allocate(8).putLong(counter).array() + crypt(Cipher.ENCRYPT_MODE, sendKey, counter, data)
        txCounter++
        return result
    }
    fun open(data: ByteArray): ByteArray {
        require(ready && rxCounter < Long.MAX_VALUE && data.size in OVERHEAD..MAX_MESSAGE + OVERHEAD)
        val counter = ByteBuffer.wrap(data).long
        require(counter == rxCounter)
        val result = crypt(Cipher.DECRYPT_MODE, receiveKey, counter, data.copyOfRange(8, data.size))
        rxCounter++
        return result
    }
    fun ack(id: Int, counter: Long): ByteArray {
        require(ready)
        val header = FrameCodec.ack(id)
        return header + mac(sendAckKey, label("ack") + header + ByteBuffer.allocate(8).putLong(counter).array()).copyOf(ACK_TAG)
    }
    fun verifyAck(frame: ByteArray, counter: Long): Boolean {
        if (!ready || frame.size != FrameCodec.HEADER + ACK_TAG || frame[0] != FrameCodec.ACK) return false
        val header = frame.copyOfRange(0, FrameCodec.HEADER)
        return same(mac(receiveAckKey, label("ack") + header + ByteBuffer.allocate(8).putLong(counter).array()).copyOf(ACK_TAG), frame.copyOfRange(FrameCodec.HEADER, frame.size))
    }
    fun close() {
        listOf(secret, proofKey, sendKey, receiveKey, sendAckKey, receiveAckKey).forEach { it.fill(0) }
        phase = Phase.CLOSED
    }
}
