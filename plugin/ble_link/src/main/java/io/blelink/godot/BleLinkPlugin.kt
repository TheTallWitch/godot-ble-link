package io.blelink.godot

import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import org.godotengine.godot.Dictionary
import org.godotengine.godot.Godot
import org.godotengine.godot.plugin.GodotPlugin
import org.godotengine.godot.plugin.UsedByGodot

/** Godot API adapter; owns engine lifecycle, not BLE protocol state. */
class BleLinkPlugin(godot: Godot) : GodotPlugin(godot) {
    private val thread = HandlerThread("BleLink").apply { start() }
    private val handler = Handler(thread.looper)
    private val permissions: PermissionManager by lazy { PermissionManager(context, { activity }, handler,
        { controller.statusEvent(it) }, { controller.errorEvent(it) }) }
    private val controller: SessionController by lazy { SessionController(context, handler,
        permissions::adapter, permissions::manager, permissions::missingPermissions, permissions::getStatus) }
    override fun getPluginName() = "BleLinkAndroid"
    @UsedByGodot fun poll(): Dictionary = Dictionary().apply {
        controller.poll().forEach { (key, value) -> this[key] = value }
    }
    @UsedByGodot fun getStatus(): String = permissions.getStatus()
    @UsedByGodot fun prepare() = permissions.prepare()
    @UsedByGodot fun openSettings(page: String) = permissions.openSettings(page)
    @UsedByGodot fun start(service: String, mode: Int, info: ByteArray): Boolean = controller.start(service, mode, info)
    @UsedByGodot fun startSecure(service: String, mode: Int, info: ByteArray, key: ByteArray): Boolean = controller.start(service, mode, info, key)
    @UsedByGodot fun connectTo(peerId: String) = controller.connectTo(peerId)
    @UsedByGodot fun stop() = controller.stop()
    @UsedByGodot fun send(data: ByteArray): Boolean = controller.send(data)
    override fun onMainRequestPermissionsResult(requestCode: Int, permissions: Array<String>?, grantResults: IntArray?) {
        this.permissions.onMainRequestPermissionsResult(requestCode, permissions, grantResults)
    }
    override fun onMainActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        permissions.onMainActivityResult(requestCode, resultCode, data)
    }
    override fun onMainDestroy() { controller.destroy(); thread.quitSafely() }
}
