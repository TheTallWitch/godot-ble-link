extends SceneTree
## Desktop regression tests for bounded queues, target semantics and restart.
var failures := 0

func _initialize() -> void:
	_run.call_deferred()

func _check(condition: bool, message: String) -> void:
	print(("PASS " if condition else "FAIL ") + message)
	if not condition:
		failures += 1

func _until(condition: Callable) -> bool:
	var deadline := Time.get_ticks_msec() + 20000
	while not condition.call():
		if Time.get_ticks_msec() > deadline:
			return false
		await process_frame
	return true

func _check_event_queue() -> void:
	var backend = preload("res://addons/ble_link/ble_link_loopback.gd").new()
	_check(backend.start("ab6d4f63-6d1a-4d0e-9b55-000000000001", BleLink.Mode.HOST, PackedByteArray()), "loopback fixture starts")
	# The initial searching event occupies one ordinary slot.
	var admitted := 0
	for i in range(253):
		if backend._emit({"type": "message", "data": PackedByteArray([i % 256])}):
			admitted += 1
	_check(admitted == 253, "ordinary event capacity bounded")
	_check(not backend._emit({"type": "message", "data": PackedByteArray([255])}), "event overflow rejects new message")
	_check(backend._events.size() == 256, "terminal slots reserved without discarding admitted events")
	_check(backend._events[1].data == PackedByteArray([0]), "first accepted message retained")
	_check(backend._events[254].message == "event_queue_full" and backend._events[255].state == "idle", "explicit terminal overflow reason")
	backend.stop()
	_check(backend._events.is_empty() and backend._event_bytes == 0, "explicit stop clears old queue")

func _run() -> void:
	_check_event_queue()
	var a := BleLink.new()
	var b := BleLink.new()
	root.add_child(a)
	root.add_child(b)
	a.service_uuid = "invalid"
	_check(not a.start(), "invalid UUID rejected")
	a.service_uuid = "ab6d4f63-6d1a-4d0e-9b55-%012d" % (Time.get_ticks_usec() % 1000000000000)
	b.service_uuid = a.service_uuid
	_check(a.start(BleLink.Mode.HOST), "host starts")
	_check(not a.start(), "active session cannot be replaced")
	b.peer_found.connect(func(id: String, _info: PackedByteArray, _rssi: int) -> void: b.connect_to(id))
	_check(b.start(BleLink.Mode.JOIN), "join starts")
	if not await _until(func() -> bool: return a.is_linked() and b.is_linked()):
		_check(false, "host/join handshake")
		quit(1)
		return
	var a_peer := BleMultiplayerPeer.new(a)
	var b_peer := BleMultiplayerPeer.new(b)
	var other := a_peer._other_id()
	var own := a_peer._get_unique_id()
	a_peer._set_target_peer(-other)
	_check(a_peer._put_packet_script(PackedByteArray([1])) == OK, "excluded peer skipped")
	a_peer._set_target_peer(99)
	_check(a_peer._put_packet_script(PackedByteArray([2])) == ERR_INVALID_PARAMETER, "unknown target rejected")
	a_peer._set_target_peer(-own)
	_check(a_peer._put_packet_script(PackedByteArray([3])) == OK, "exclude self sends to other")
	a_peer._set_target_peer(other)
	_check(a_peer._put_packet_script(PackedByteArray([4])) == OK, "explicit peer sends")
	a_peer._set_target_peer(0)
	_check(a_peer._put_packet_script(PackedByteArray()) == OK, "empty broadcast accepted")
	if await _until(func() -> bool: return b_peer._get_available_packet_count() >= 3):
		_check(b_peer._get_packet_script() == PackedByteArray([3]), "first target correct")
		_check(b_peer._get_packet_script() == PackedByteArray([4]), "second target correct")
		_check(b_peer._get_packet_script().is_empty(), "empty message intact")
		_check(b_peer._get_available_packet_count() == 0, "excluded packet not delivered")
	else:
		_check(false, "targeted messages delivered")
	# No frame processing during admission loop; count limit must reject excess work.
	var accepted := 0
	for i in 256:
		if a.send(PackedByteArray([i % 256])):
			accepted += 1
	_check(accepted == 128, "outbound queue count bounded")
	a_peer._disconnect_peer(99, false)
	_check(a.is_linked(), "invalid disconnect target ignored")
	a_peer._disconnect_peer(other, true)
	_check(not a.is_linked(), "forced disconnect closes own session")
	_check(await _until(func() -> bool: return b.state == BleLink.State.IDLE), "remote sees disconnect")
	_check(a.start(BleLink.Mode.HOST), "restart after stop")
	_check(b.start(BleLink.Mode.JOIN), "join after stop")
	_check(await _until(func() -> bool: return a.is_linked() and b.is_linked()), "new session links")
	a_peer._close()
	_check(a.is_linked(), "old peer cannot stop new session")
	a.stop()
	b.stop()
	quit(0 if failures == 0 else 1)
