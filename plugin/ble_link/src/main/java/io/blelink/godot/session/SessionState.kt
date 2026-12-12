package io.blelink.godot

/** One handler owns transitions; readers see an atomic immutable snapshot. */
internal class SessionState {
    enum class Phase { IDLE, SEARCHING, CONNECTING, HANDSHAKING, CONNECTED }
    data class Snapshot(val phase: Phase, val role: Int = ROLE_NONE)
    @Volatile var snapshot = Snapshot(Phase.IDLE)
        private set
    val role get() = snapshot.role
    val running get() = snapshot.phase != Phase.IDLE
    val linked get() = snapshot.phase == Phase.CONNECTED
    fun begin() { check(!running); snapshot = Snapshot(Phase.SEARCHING) }
    fun connecting() {
        check(snapshot.phase in listOf(Phase.SEARCHING, Phase.CONNECTING))
        snapshot = Snapshot(Phase.CONNECTING)
    }
    fun transportReady(role: Int) {
        check(role == ROLE_HOST || role == ROLE_CLIENT)
        check(snapshot.phase == Phase.CONNECTING)
        snapshot = Snapshot(Phase.HANDSHAKING, role)
    }
    fun connected() {
        check(snapshot.phase == Phase.HANDSHAKING)
        snapshot = snapshot.copy(phase = Phase.CONNECTED)
    }
    fun retry() { check(running && !linked); snapshot = Snapshot(Phase.CONNECTING) }
    fun searching() { check(snapshot.phase == Phase.CONNECTING); snapshot = Snapshot(Phase.SEARCHING) }
    fun reset() { snapshot = Snapshot(Phase.IDLE) }
}
