extends RefCounted
## Local TCP stand-in; not a radio simulator. All I/O is bounded and nonblocking.
enum { ROLE_NONE, ROLE_HOST, ROLE_CLIENT }
const MODE_AUTO := 0
const MODE_HOST := 1
const MODE_JOIN := 2
const FRAME_HELLO := 1
const FRAME_DATA := 2
const FRAME_BEACON := 5
const RETRY_MS := 500
const PEER_ID := "loopback"
const MAX_MESSAGE := 1 << 20
const MAX_BYTES := 2 * MAX_MESSAGE
const MAX_EVENTS := 256
const IO_BUDGET := 65536
const MAX_CONTROL := 128
const HANDSHAKE_MS := 30000
const WRITE_TIMEOUT_MS := 8000
const ASSEMBLY_TIMEOUT_MS := 15000

var _events: Array[Dictionary] = []
var _event_bytes := 0
var _mode := MODE_AUTO
var _port := 0
var _service := ""
var _info := PackedByteArray()
var _running := false
var _role := ROLE_NONE
var _linked := false
var _greeted := false
var _beacon_seen := false
var _chosen := false
var _server: TCPServer
var _stream: StreamPeerTCP
var _buffer := PackedByteArray()
var _output: Array[PackedByteArray] = []
var _output_bytes := 0
var _output_offset := 0
var _retry_at := 0
var _deadline := 0
var _write_progress := 0
var _read_progress := 0

func getStatus() -> String:
	return "ready"

func prepare() -> void:
	_emit({"type": "status", "status": "ready"})

func openSettings(_page: String) -> void:
	pass

func start(service: String, mode: int, info: PackedByteArray) -> bool:
	if _running or mode < MODE_AUTO or mode > MODE_JOIN or info.size() > 22 or not _valid_uuid(service):
		return false
	_reset()
	_service = service.to_lower()
	_mode = mode
	_info = info
	_port = 20000 + absi(_service.hash()) % 20000
	_running = true
	_retry_at = 0
	_emit({"type": "state", "state": "searching"})
	return true

func _valid_uuid(service: String) -> bool:
	if service.length() != 36:
		return false
	for i in 36:
		if i in [8, 13, 18, 23]:
			if service[i] != "-":
				return false
		elif not "0123456789abcdefABCDEF".contains(service[i]):
			return false
	return true

func connectTo(peer_id: String) -> void:
	if peer_id == PEER_ID and _role == ROLE_CLIENT and _beacon_seen and not _greeted:
		_chosen = true

func stop() -> void:
	_reset()

func send(data: PackedByteArray) -> bool:
	return _linked and data.size() <= MAX_MESSAGE and _write(FRAME_DATA, data)

func poll() -> Dictionary:
	_step()
	if _events.is_empty():
		return {}
	var event: Dictionary = _events.pop_front()
	_event_bytes -= _size(event)
	return event

func _step() -> void:
	if not _running:
		return
	if _stream == null:
		_seek()
		return
	if not _linked and Time.get_ticks_msec() >= _deadline:
		_lost("handshake_timeout")
		return
	if _stream.poll() != OK:
		_lost("peer_left")
		return
	match _stream.get_status():
		StreamPeerTCP.STATUS_CONNECTED:
			_exchange()
			if _stream != null:
				_flush()
		StreamPeerTCP.STATUS_ERROR, StreamPeerTCP.STATUS_NONE:
			_lost("peer_left")

func _seek() -> void:
	if _server != null:
		if _server.is_connection_available():
			_stream = _server.take_connection()
			_server.stop()
			_server = null
			_role = ROLE_HOST
			_deadline = Time.get_ticks_msec() + HANDSHAKE_MS
			if _emit({"type": "state", "state": "connecting"}):
				if not _write(FRAME_BEACON, _service.to_utf8_buffer() + _info):
					_lost("send_queue_full")
		return
	if Time.get_ticks_msec() < _retry_at:
		return
	_retry_at = Time.get_ticks_msec() + RETRY_MS
	if _mode != MODE_JOIN:
		var server := TCPServer.new()
		if server.listen(_port, "127.0.0.1") == OK:
			_server = server
			return
	if _mode == MODE_HOST:
		return
	var stream := StreamPeerTCP.new()
	if stream.connect_to_host("127.0.0.1", _port) == OK:
		_stream = stream
		_role = ROLE_CLIENT
		_deadline = Time.get_ticks_msec() + HANDSHAKE_MS

func _exchange() -> void:
	var available := mini(_stream.get_available_bytes(), IO_BUDGET)
	if available > 0:
		var result := _stream.get_partial_data(available)
		if result[0] != OK:
			_lost("read_failed")
			return
		if not result[1].is_empty():
			_buffer.append_array(result[1])
			_read_progress = Time.get_ticks_msec()
	for i in 32:
		if _buffer.size() < 5:
			break
		var length := _buffer.decode_u32(0)
		var kind := _buffer[4]
		if length > MAX_MESSAGE or (kind != FRAME_DATA and length > MAX_CONTROL):
			_lost("invalid_frame_size")
			return
		if _buffer.size() < 5 + length:
			break
		var payload := _buffer.slice(5, 5 + length)
		_buffer = _buffer.slice(5 + length)
		_frame(kind, payload)
		if _stream == null:
			return
	if _buffer.size() > MAX_MESSAGE + IO_BUDGET + 5:
		_lost("receive_queue_full")
		return
	# Only time out an incomplete first frame, not complete frames waiting in the
	# bounded processing budget. TCP emulation is not the BLE wire protocol.
	if not _buffer.is_empty():
		var incomplete := _buffer.size() < 5
		if not incomplete:
			incomplete = _buffer.size() < 5 + _buffer.decode_u32(0)
		if incomplete and Time.get_ticks_msec() - _read_progress >= ASSEMBLY_TIMEOUT_MS:
			_lost("assembly_timeout")
			return
	if _role == ROLE_CLIENT and _chosen and not _greeted:
		_greeted = true
		if not _write(FRAME_HELLO, _service.to_utf8_buffer() + _info):
			_lost("send_queue_full")

func _frame(kind: int, payload: PackedByteArray) -> void:
	if kind == FRAME_DATA:
		if not _linked:
			_lost("unexpected_data")
			return
		_emit({"type": "message", "data": payload})
		return
	if kind not in [FRAME_BEACON, FRAME_HELLO] or payload.size() < 36 or payload.size() > 58:
		_lost("bad_handshake")
		return
	if payload.slice(0, 36).get_string_from_utf8() != _service:
		_lost("service_mismatch")
		return
	var peer_info := payload.slice(36)
	if kind == FRAME_BEACON:
		if _role != ROLE_CLIENT or _beacon_seen:
			_lost("unexpected_beacon")
			return
		_beacon_seen = true
		_emit({"type": "peer", "id": PEER_ID, "info": peer_info, "rssi": -40})
		_chosen = _chosen or _mode == MODE_AUTO
		if _chosen:
			_emit({"type": "state", "state": "connecting"})
		return
	if _linked or (_role == ROLE_CLIENT and not _greeted):
		_lost("unexpected_hello")
		return
	if _role == ROLE_HOST and not _write(FRAME_HELLO, _service.to_utf8_buffer() + _info):
		_lost("send_queue_full")
		return
	if _emit({"type": "connected", "is_host": _role == ROLE_HOST, "info": peer_info}):
		_linked = true

func _lost(reason: String) -> void:
	var was_linked := _linked
	if _stream != null:
		_stream.disconnect_from_host()
	_stream = null
	_role = ROLE_NONE
	_linked = false
	_greeted = false
	_beacon_seen = false
	_chosen = false
	_buffer.clear()
	_output.clear()
	_output_offset = 0
	_output_bytes = 0
	if was_linked or reason not in ["peer_left", "handshake_timeout"]:
		_running = false
		if _server != null:
			_server.stop()
			_server = null
		_emit({"type": "disconnected", "reason": reason} if was_linked else {"type": "error", "message": reason}, true)
		_emit({"type": "state", "state": "idle"}, true)
	else:
		_retry_at = Time.get_ticks_msec() + RETRY_MS
		_emit({"type": "state", "state": "searching"})

func _write(kind: int, payload: PackedByteArray) -> bool:
	if _output.size() >= 128 or _output_bytes + 5 + payload.size() > MAX_BYTES + 1024:
		return false
	var header := PackedByteArray()
	header.resize(5)
	header.encode_u32(0, payload.size())
	header[4] = kind
	if _output.is_empty():
		_write_progress = Time.get_ticks_msec()
	_output.append(header + payload)
	_output_bytes += 5 + payload.size()
	return true

func _flush() -> void:
	if _output.is_empty():
		return
	var packet := _output[0]
	var result := _stream.put_partial_data(packet.slice(_output_offset, mini(packet.size(), _output_offset + IO_BUDGET)))
	if result[0] != OK:
		_lost("write_failed")
		return
	var written: int = result[1]
	if written > 0:
		_write_progress = Time.get_ticks_msec()
		_output_offset += written
	elif Time.get_ticks_msec() - _write_progress >= WRITE_TIMEOUT_MS:
		_lost("send_timeout")
		return
	if _output_offset == packet.size():
		_output_bytes -= packet.size()
		_output.pop_front()
		_output_offset = 0

func _reset() -> void:
	if _stream != null:
		_stream.disconnect_from_host()
	if _server != null:
		_server.stop()
	_stream = null
	_server = null
	_running = false
	_role = ROLE_NONE
	_linked = false
	_greeted = false
	_beacon_seen = false
	_chosen = false
	_buffer.clear()
	_output.clear()
	_output_offset = 0
	_output_bytes = 0
	_events.clear()
	_event_bytes = 0

func _size(event: Dictionary) -> int:
	var data: PackedByteArray = event.get("data", PackedByteArray())
	var info: PackedByteArray = event.get("info", PackedByteArray())
	return data.size() + info.size()

func _emit(event: Dictionary, terminal := false) -> bool:
	var bytes := _size(event)
	var limit := MAX_EVENTS if terminal else MAX_EVENTS - 2
	if _events.size() >= limit or _event_bytes + bytes > MAX_BYTES:
		if not terminal and _running and event.get("type") not in ["peer", "status"]:
			_lost("event_queue_full")
		return false
	_events.append(event)
	_event_bytes += bytes
	return true
