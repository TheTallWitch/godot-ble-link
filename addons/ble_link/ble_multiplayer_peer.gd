class_name BleMultiplayerPeer
extends MultiplayerPeerExtension
## Lets Godot's high-level multiplayer (RPCs, MultiplayerSynchronizer) run over a [BleLink].
##
## Create it once the link is connected, then assign it:
## [codeblock]
## func _on_link_connected(_is_host: bool, _info: PackedByteArray) -> void:
##     multiplayer.multiplayer_peer = BleMultiplayerPeer.new(link)
## [/codeblock]
## The host is peer 1 and the other side peer 2. Packets use the same ordered, acknowledged transport,
## whatever transfer mode is asked for: Bluetooth LE suits turn-based and event-driven
## games, not fast state streaming. While this peer is assigned it consumes all of the
## link's messages; do not also use [signal BleLink.message_received] for game data.

const HOST_ID := 1
const CLIENT_ID := 2

var link: BleLink

var _packets: Array[PackedByteArray] = []
var _status := CONNECTION_DISCONNECTED
var _announced := false
var _target := 0
var _mode := TRANSFER_MODE_RELIABLE
var _channel := 0
var _refusing := false
var _host := false
var _epoch := -1
var _packet_bytes := 0
const MAX_PACKETS := 128
const MAX_PACKET_BYTES := 2 * BleLink.MAX_MESSAGE


func _init(connected_link: BleLink) -> void:
	link = connected_link
	if link == null or not link.is_linked():
		push_error("BleMultiplayerPeer needs a connected BleLink.")
		return
	if link._peer_owner != null and link._peer_owner.get_ref() != null:
		push_error("BleLink already has a MultiplayerPeer.")
		return
	link._peer_owner = weakref(self)
	_host = link.is_host
	_epoch = link._epoch
	_status = CONNECTION_CONNECTED
	link.message_received.connect(_on_message)
	link.disconnected.connect(_on_disconnected)


func _get_available_packet_count() -> int:
	return _packets.size()


func _get_packet_script() -> PackedByteArray:
	if _packets.is_empty():
		return PackedByteArray()
	var packet: PackedByteArray = _packets.pop_front()
	_packet_bytes -= packet.size()
	return packet


func _put_packet_script(buffer: PackedByteArray) -> Error:
	if _status != CONNECTION_CONNECTED or not _owns_session():
		return ERR_UNCONFIGURED
	if buffer.size() > BleLink.MAX_MESSAGE:
		return ERR_INVALID_PARAMETER
	if _target == -_other_id():
		return OK
	if _target != 0 and _target != _other_id() and _target != -_get_unique_id():
		return ERR_INVALID_PARAMETER
	return OK if link.send(buffer) else ERR_BUSY


func _get_max_packet_size() -> int:
	return BleLink.MAX_MESSAGE


func _get_packet_peer() -> int:
	return _other_id()


func _get_packet_mode() -> TransferMode:
	return TRANSFER_MODE_RELIABLE


func _get_packet_channel() -> int:
	return 0


func _set_transfer_mode(mode: TransferMode) -> void:
	_mode = mode


func _get_transfer_mode() -> TransferMode:
	return _mode


func _set_transfer_channel(channel: int) -> void:
	_channel = channel


func _get_transfer_channel() -> int:
	return _channel


func _set_target_peer(peer: int) -> void:
	_target = peer


func _is_server() -> bool:
	return _host


func _get_unique_id() -> int:
	return HOST_ID if _host else CLIENT_ID


func _is_server_relay_supported() -> bool:
	return false


func _set_refuse_new_connections(enable: bool) -> void:
	_refusing = enable


func _is_refusing_new_connections() -> bool:
	return _refusing


func _get_connection_status() -> ConnectionStatus:
	return _status


func _poll() -> void:
	if _status != CONNECTION_CONNECTED:
		return
	if not _owns_session():
		_on_disconnected("session_changed")
		return
	link.poll()
	if _status == CONNECTION_CONNECTED and not _announced:
		_announced = true
		peer_connected.emit(_other_id())


func _owns_session() -> bool:
	return is_instance_valid(link) and link._epoch == _epoch and link.is_linked()


func _detach() -> void:
	if not is_instance_valid(link):
		return
	if link.message_received.is_connected(_on_message):
		link.message_received.disconnect(_on_message)
	if link.disconnected.is_connected(_on_disconnected):
		link.disconnected.disconnect(_on_disconnected)
	if link._peer_owner != null and link._peer_owner.get_ref() == self:
		link._peer_owner = null


func _close() -> void:
	_close_with_reason("local_stop")


func _close_with_reason(reason: String) -> void:
	var owns := _status == CONNECTION_CONNECTED and _owns_session()
	_status = CONNECTION_DISCONNECTED
	_packets.clear()
	_packet_bytes = 0
	_detach()
	if owns:
		link._stop_with_reason(reason)


func _disconnect_peer(peer: int, force: bool) -> void:
	if _status != CONNECTION_CONNECTED or peer != _other_id():
		return
	var announced := _announced
	_close()
	if announced and not force:
		peer_disconnected.emit(peer)


func _other_id() -> int:
	return CLIENT_ID if _host else HOST_ID


func _on_message(data: PackedByteArray) -> void:
	if _status != CONNECTION_CONNECTED or not _owns_session():
		return
	if _packets.size() >= MAX_PACKETS or _packet_bytes + data.size() > MAX_PACKET_BYTES:
		var announced := _announced
		_close_with_reason("packet_queue_full")
		if announced:
			peer_disconnected.emit(_other_id())
		return
	_packets.append(data)
	_packet_bytes += data.size()


func _on_disconnected(_reason: String) -> void:
	if _status == CONNECTION_DISCONNECTED:
		return
	_status = CONNECTION_DISCONNECTED
	_packets.clear()
	_packet_bytes = 0
	_detach()
	if _announced:
		peer_disconnected.emit(_other_id())
